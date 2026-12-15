/*
 * Public API dump and check for the release classes of both flavors.
 *
 * Run by the tasks in gradle/api-check.gradle on a class path of its own (the
 * Kotlin Build Tools ABI validator and ASM), so nothing here reaches the
 * library's runtime class path or the build script's class path.
 *
 * The dump itself (the BCV text format, one block per class) comes from the
 * Kotlin Build Tools API, which reads Kotlin metadata: it leaves out Kotlin
 * `internal` members and synthetic accessors, whose JVM names embed the
 * variant name and so differ per flavor. Everything the dump format cannot
 * say (generic signatures, `throws`, constant values, varargs, not-null
 * parameters) is read here from the class files with ASM, for exactly the
 * classes and members the dump lists.
 *
 * Commands (each class is named by its internal name, e.g. ch/qos/logback/Foo):
 *
 *   dump      --aar A --out FILE                  write the dump of one AAR
 *   snapshot  --aar NAME=A ... --out-dir DIR      write candidate frozen files, after
 *                                                 checking the flavors agree
 *   refresh   --aar NAME=A ... --api FILE         rewrite the current dump
 *   check     --aar NAME=A ... --api FILE --frozen-api FILE
 *             --frozen-signatures FILE --approved FILE
 */

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.jetbrains.kotlin.buildtools.api.KotlinToolchains;
import org.jetbrains.kotlin.buildtools.api.abi.AbiValidationToolchain;
import org.jetbrains.kotlin.buildtools.api.abi.operations.DumpJvmAbiToStringOperation;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

public final class ApiTool {

  /** Marker for "no such fact" in a reported change. */
  private static final String NONE = "(none)";

  /** Pseudo member naming a class itself rather than one of its members. */
  private static final String HEADER = "header";

  /** Annotations that say a parameter is not null (descriptor form). */
  private static final Set<String> NOT_NULL_ANNOTATIONS = new HashSet<>(Arrays.asList(
      "Lorg/jetbrains/annotations/NotNull;",
      "Landroidx/annotation/NonNull;",
      "Ljavax/annotation/Nonnull;"));

  // ---------------------------------------------------------------------
  // entry point

  public static void main(String[] args) throws Exception {
    if (args.length == 0) {
      throw new IllegalArgumentException("missing command");
    }
    Map<String, List<String>> opts = parseOptions(args);
    int status;
    switch (args[0]) {
      case "dump": {
        Flavor f = flavors(opts).get(0);
        write(Paths.get(one(opts, "out")), f.dumpText);
        status = 0;
        break;
      }
      case "snapshot":
        status = snapshot(opts);
        break;
      case "refresh":
        status = refresh(opts);
        break;
      case "check":
        status = check(opts);
        break;
      default:
        throw new IllegalArgumentException("unknown command " + args[0]);
    }
    System.exit(status);
  }

  // ---------------------------------------------------------------------
  // commands

  /** Writes the dump of both flavors to --api, but only if they are identical. */
  private static int refresh(Map<String, List<String>> opts) throws IOException {
    List<Flavor> flavors = flavors(opts);
    String mismatch = flavorMismatch(flavors);
    if (mismatch != null) {
      System.err.println(mismatch);
      return 1;
    }
    Path api = Paths.get(one(opts, "api"));
    write(api, flavors.get(0).dumpText);
    System.out.println("Wrote " + api + " (" + flavors.get(0).dump.classes.size() + " classes)");
    return 0;
  }

  /** Writes the dump and signatures of the current tree, for freezing by hand. */
  private static int snapshot(Map<String, List<String>> opts) throws IOException {
    List<Flavor> flavors = flavors(opts);
    String mismatch = flavorMismatch(flavors);
    if (mismatch != null) {
      System.err.println(mismatch);
      return 1;
    }
    List<String> first = null;
    for (Flavor f : flavors) {
      List<String> lines = signatureLines(f);
      if (first == null) {
        first = lines;
      } else if (!first.equals(lines)) {
        System.err.println("The signature facts of flavors " + flavors.get(0).name + " and "
            + f.name + " differ; the frozen files must be identical for both.");
        return 1;
      }
    }
    Path dir = Paths.get(one(opts, "out-dir"));
    write(dir.resolve("pre-migration.api"), flavors.get(0).dumpText);
    write(dir.resolve("pre-migration.signatures"), String.join("\n", first) + "\n");
    System.out.println("Wrote " + dir.resolve("pre-migration.api") + " ("
        + flavors.get(0).dump.classes.size() + " classes) and "
        + dir.resolve("pre-migration.signatures") + " (" + first.size() + " facts)");
    return 0;
  }

  private static int check(Map<String, List<String>> opts) throws IOException {
    List<Flavor> flavors = flavors(opts);
    String committedText = read(Paths.get(one(opts, "api")));
    Dump committed = Dump.parse(committedText, "logback-android.api");
    Dump frozen = Dump.parse(read(Paths.get(one(opts, "frozen-api"))), "pre-migration.api");
    Map<String, Fact> frozenFacts = readSignatures(Paths.get(one(opts, "frozen-signatures")));
    List<Approval> approvals = readApprovals(Paths.get(one(opts, "approved")));

    boolean failed = false;

    // 1. Drift: the committed dump must describe the current classes.
    for (Flavor f : flavors) {
      System.out.println(f.name + ": " + f.dump.classes.size() + " classes in the dump, "
          + f.publicClassCount + " public or protected classes among the "
          + f.classCount + " in classes.jar");
      if (!f.hidden.isEmpty()) {
        System.out.println("  public in bytecode but not Kotlin-public, so not in the dump: " + f.hidden);
      }
      if (!f.dumpText.equals(committedText)) {
        failed = true;
        System.err.println();
        System.err.println("DRIFT: the public API of " + f.name + " differs from logback-android.api.");
        for (String line : diff(committed, f.dump, 40)) {
          System.err.println("  " + line);
        }
        System.err.println("  If the change is intended, run ./gradlew apiDump and review the diff"
            + " of logback-android/api/logback-android.api.");
      }
    }

    // 2. The frozen reference must still hold.
    Map<String, Set<String>> violations = new TreeMap<>();  // canonical change -> flavors
    for (Flavor f : flavors) {
      for (String v : frozenViolations(frozen, frozenFacts, f)) {
        violations.computeIfAbsent(v, k -> new TreeSet<>()).add(f.name);
      }
    }
    Set<String> approvedKeys = new HashSet<>();
    for (Approval a : approvals) {
      approvedKeys.add(a.change);
    }
    List<String> unapproved = new ArrayList<>();
    for (Map.Entry<String, Set<String>> e : violations.entrySet()) {
      if (!approvedKeys.contains(e.getKey())) {
        unapproved.add(e.getKey() + " | <reason>"
            + (e.getValue().size() == flavors.size() ? "" : "\n    (occurs only in " + String.join(", ", e.getValue()) + ")"));
      }
    }
    if (!unapproved.isEmpty()) {
      failed = true;
      System.err.println();
      System.err.println("API CHANGED: " + unapproved.size() + " difference(s) from the pre-migration API"
          + " (logback-android/api/pre-migration.api and pre-migration.signatures, which are never edited).");
      System.err.println("Either fix the conversion, or add each line below to"
          + " logback-android/api/approved-changes.txt"
          + " with a reason, for the owner to accept in review:");
      for (String u : unapproved) {
        System.err.println("  " + u);
      }
    }

    // 3. Approvals must each match a difference that still occurs.
    Set<String> seen = new HashSet<>();
    for (Approval a : approvals) {
      String problem = null;
      if (a.reason.isEmpty()) {
        problem = "has no reason";
      } else if (!seen.add(a.change)) {
        problem = "appears more than once";
      } else if (!violations.containsKey(a.change)) {
        problem = "approves a difference that does not occur (stale; delete it)";
      }
      if (problem != null) {
        failed = true;
        System.err.println();
        System.err.println("approved-changes.txt line " + a.lineNumber + " " + problem + ":");
        System.err.println("  " + a.raw);
      }
    }

    if (failed) {
      System.err.println();
      System.err.println("API check FAILED.");
      return 1;
    }
    System.out.println("API check passed: " + flavors.size() + " flavors match logback-android.api;"
        + " " + violations.size() + " approved difference(s) from the pre-migration API.");
    return 0;
  }

  private static String flavorMismatch(List<Flavor> flavors) {
    Flavor first = flavors.get(0);
    for (Flavor f : flavors) {
      if (!f.dumpText.equals(first.dumpText)) {
        StringBuilder sb = new StringBuilder("The public API of flavors " + first.name + " and "
            + f.name + " differ:\n");
        for (String line : diff(first.dump, f.dump, 40)) {
          sb.append("  ").append(line).append('\n');
        }
        return sb.toString();
      }
    }
    return null;
  }

  // ---------------------------------------------------------------------
  // the frozen comparison

  /**
   * Every way in which the current API of one flavor no longer matches the frozen reference,
   * each as one canonical line {@code class | member | fact: old -> new}.
   */
  private static Set<String> frozenViolations(Dump frozen, Map<String, Fact> frozenFacts, Flavor cur) {
    Set<String> out = new TreeSet<>();
    // Facts by "class | member" for the members the frozen dump lists.
    Map<String, Map<String, String>> frozenByMember = new HashMap<>();
    for (Fact f : frozenFacts.values()) {
      frozenByMember.computeIfAbsent(f.cls + " | " + f.member, k -> new TreeMap<>()).put(f.name, f.value);
    }
    Map<String, Map<String, String>> curByMember = new HashMap<>();
    for (Fact f : readFacts(cur.dump, cur.classBytes).values()) {
      curByMember.computeIfAbsent(f.cls + " | " + f.member, k -> new TreeMap<>()).put(f.name, f.value);
    }
    Set<String> varargsBefore = new HashSet<>();
    for (Fact f : frozenFacts.values()) {
      if (f.name.equals("varargs")) {
        varargsBefore.add(f.cls + " | " + f.member);
      }
    }

    for (ApiClass old : frozen.classes.values()) {
      ApiClass now = cur.dump.classes.get(old.name);
      if (now == null) {
        out.add(old.name + " | " + HEADER + " | class: present -> removed");
        continue;
      }
      compareHeader(old, now, frozenByMember, curByMember, out);
      for (Member om : old.members.values()) {
        Member nm = now.members.get(om.key);
        String where = old.name + " | " + om.key;
        if (nm == null) {
          out.add(where + " | member: present -> removed");
          continue;
        }
        String oldMods = om.modifiers;
        String newMods = nm.modifiers;
        if (om.isMethod) {
          // Normalization (the only one): a method that was `static` and is now
          // `static final` is the same method. Kotlin's @JvmStatic bridge in a
          // companion is final, and Java callers cannot tell.
          if (oldMods.contains("static") && !oldMods.contains("final")
              && newMods.equals(withFinal(oldMods))) {
            newMods = oldMods;
          }
        }
        if (!oldMods.equals(newMods)) {
          out.add(where + " | access: " + oldMods + " -> " + nm.modifiers);
        }
        Map<String, String> oldFacts = frozenByMember.getOrDefault(where, Collections.emptyMap());
        Map<String, String> newFacts = curByMember.getOrDefault(where, Collections.emptyMap());
        compareFacts(where, oldFacts, newFacts, varargsBefore.contains(where), om, out);
      }
    }
    return out;
  }

  private static void compareHeader(ApiClass old, ApiClass now,
      Map<String, Map<String, String>> frozenByMember, Map<String, Map<String, String>> curByMember,
      Set<String> out) {
    String where = old.name + " | " + HEADER;
    if (!old.kind.equals(now.kind)) {
      out.add(where + " | kind: " + old.kind + " -> " + now.kind);
    }
    if (!old.modifiers.equals(now.modifiers)) {
      out.add(where + " | access: " + old.modifiers + " -> " + now.modifiers);
    }
    if (!old.supertypes.equals(now.supertypes)) {
      out.add(where + " | supertypes: " + listOrNone(old.supertypes) + " -> "
          + listOrNone(now.supertypes));
    }
    compareFacts(where, frozenByMember.getOrDefault(where, Collections.emptyMap()),
        curByMember.getOrDefault(where, Collections.emptyMap()), false, null, out);
  }

  private static void compareFacts(String where, Map<String, String> oldFacts,
      Map<String, String> newFacts, boolean wasVarargs, Member oldMember, Set<String> out) {
    Set<String> names = new TreeSet<>(oldFacts.keySet());
    names.addAll(newFacts.keySet());
    for (String name : names) {
      String o = oldFacts.get(name);
      String n = newFacts.get(name);
      if (java.util.Objects.equals(o, n)) {
        continue;
      }
      if (name.startsWith(NOT_NULL_PREFIX)) {
        // Only "became not-null" is a break; a parameter that stops being not-null
        // accepts everything it did before.
        if (n == null) {
          continue;
        }
        // Kotlin cannot make a vararg array nullable, so the last parameter of a
        // method that was varargs and still is gets a not-null array for free.
        if (wasVarargs && newFacts.containsKey("varargs") && oldMember != null
            && Integer.parseInt(name.substring(NOT_NULL_PREFIX.length())) == oldMember.paramCount - 1) {
          continue;
        }
        out.add(where + " | " + name + ": " + (o == null ? "no" : o) + " -> " + n);
        continue;
      }
      out.add(where + " | " + name + ": " + (o == null ? NONE : o) + " -> " + (n == null ? NONE : n));
    }
  }

  private static String listOrNone(Set<String> set) {
    return set.isEmpty() ? NONE : String.join(", ", set);
  }

  private static String withFinal(String mods) {
    return mods.replace("static", "static final");
  }

  // ---------------------------------------------------------------------
  // the dump format

  static final class Member {
    final String key;        // name + descriptor, or name:descriptor for a field
    final String name;
    final String descriptor;
    final String modifiers;  // as printed, e.g. "public static final"
    final boolean isMethod;
    final int paramCount;

    Member(String modifiers, boolean isMethod, String name, String descriptor) {
      this.modifiers = modifiers;
      this.isMethod = isMethod;
      this.name = name;
      this.descriptor = descriptor;
      this.key = isMethod ? name + descriptor : name + ":" + descriptor;
      this.paramCount = isMethod ? Type.getArgumentTypes(descriptor).length : 0;
    }
  }

  static final class ApiClass {
    String name;
    String kind;       // class or interface
    String modifiers;  // as printed, e.g. "public abstract"
    final Set<String> supertypes = new TreeSet<>();  // superclass and interfaces together
    final Map<String, Member> members = new LinkedHashMap<>();
  }

  static final class Dump {
    final Map<String, ApiClass> classes = new TreeMap<>();

    /** Parses BCV text; fails loudly on anything it does not understand. */
    static Dump parse(String text, String what) {
      Dump d = new Dump();
      ApiClass cur = null;
      int n = 0;
      for (String line : text.split("\n", -1)) {
        n++;
        if (line.isEmpty()) {
          continue;
        }
        if (line.equals("}")) {
          cur = null;
        } else if (line.startsWith("\t")) {
          if (cur == null) {
            throw new IllegalStateException(what + ":" + n + ": member outside a class: " + line);
          }
          String[] t = line.trim().split(" ");
          int i = 0;
          while (i < t.length && !t[i].equals("fun") && !t[i].equals("field")) {
            i++;
          }
          if (i + 3 != t.length) {
            throw new IllegalStateException(what + ":" + n + ": cannot parse member: " + line);
          }
          Member m = new Member(String.join(" ", Arrays.copyOfRange(t, 0, i)), t[i].equals("fun"), t[i + 1], t[i + 2]);
          if (cur.members.put(m.key, m) != null) {
            throw new IllegalStateException(what + ":" + n + ": duplicate member: " + line);
          }
        } else if (line.endsWith(" {")) {
          String h = line.substring(0, line.length() - 2);
          String supers = null;
          int colon = h.indexOf(" : ");
          if (colon >= 0) {
            supers = h.substring(colon + 3);
            h = h.substring(0, colon);
          }
          String[] t = h.split(" ");
          if (t.length < 2) {
            throw new IllegalStateException(what + ":" + n + ": cannot parse header: " + line);
          }
          cur = new ApiClass();
          cur.name = t[t.length - 1];
          cur.kind = t[t.length - 2];
          if (!cur.kind.equals("class") && !cur.kind.equals("interface")) {
            throw new IllegalStateException(what + ":" + n + ": unknown class kind: " + line);
          }
          cur.modifiers = String.join(" ", Arrays.copyOfRange(t, 0, t.length - 2));
          if (supers != null) {
            cur.supertypes.addAll(Arrays.asList(supers.split(", ")));
          }
          if (d.classes.put(cur.name, cur) != null) {
            throw new IllegalStateException(what + ":" + n + ": duplicate class: " + line);
          }
        } else {
          throw new IllegalStateException(what + ":" + n + ": cannot parse: " + line);
        }
      }
      return d;
    }
  }

  /** What the dump says about each class and member, as readable lines. */
  private static List<String> diff(Dump a, Dump b, int limit) {
    List<String> out = new ArrayList<>();
    Set<String> names = new TreeSet<>(a.classes.keySet());
    names.addAll(b.classes.keySet());
    for (String c : names) {
      ApiClass x = a.classes.get(c);
      ApiClass y = b.classes.get(c);
      if (x == null) {
        out.add("+ class " + c);
      } else if (y == null) {
        out.add("- class " + c);
      } else {
        if (!x.modifiers.equals(y.modifiers) || !x.kind.equals(y.kind) || !x.supertypes.equals(y.supertypes)) {
          out.add("~ class " + c + ": " + x.modifiers + " " + x.kind + " " + x.supertypes + " -> "
              + y.modifiers + " " + y.kind + " " + y.supertypes);
        }
        Set<String> keys = new TreeSet<>(x.members.keySet());
        keys.addAll(y.members.keySet());
        for (String k : keys) {
          Member p = x.members.get(k);
          Member q = y.members.get(k);
          if (p == null) {
            out.add("+ " + c + ": " + q.modifiers + " " + k);
          } else if (q == null) {
            out.add("- " + c + ": " + p.modifiers + " " + k);
          } else if (!p.modifiers.equals(q.modifiers)) {
            out.add("~ " + c + ": " + k + ": " + p.modifiers + " -> " + q.modifiers);
          }
        }
      }
    }
    if (out.isEmpty()) {
      out.add("(only the order or whitespace of the file differs)");
    }
    if (out.size() > limit) {
      int more = out.size() - limit;
      out = new ArrayList<>(out.subList(0, limit));
      out.add("... and " + more + " more");
    }
    return out;
  }

  // ---------------------------------------------------------------------
  // the facts the dump format cannot say

  private static final String NOT_NULL_PREFIX = "not-null parameter ";

  static final class Fact {
    final String cls;
    final String member;
    final String name;
    final String value;

    Fact(String cls, String member, String name, String value) {
      this.cls = cls;
      this.member = member;
      this.name = name;
      this.value = value;
    }

    String line() {
      return cls + " | " + member + " | " + name + ": " + value;
    }
  }

  /** Sorted fact lines for every class and member the dump lists. */
  private static List<String> signatureLines(Flavor f) {
    List<String> lines = new ArrayList<>();
    for (Fact fact : readFacts(f.dump, f.classBytes).values()) {
      lines.add(fact.line());
    }
    Collections.sort(lines);
    return lines;
  }

  private static Map<String, Fact> readSignatures(Path file) throws IOException {
    Map<String, Fact> facts = new TreeMap<>();
    int n = 0;
    for (String line : read(file).split("\n")) {
      n++;
      if (line.isEmpty()) {
        continue;
      }
      String[] p = line.split(" \\| ", 3);
      int colon = p.length == 3 ? p[2].indexOf(": ") : -1;
      if (colon < 0) {
        throw new IllegalStateException(file + ":" + n + ": cannot parse: " + line);
      }
      Fact fact = new Fact(p[0], p[1], p[2].substring(0, colon), p[2].substring(colon + 2));
      facts.put(fact.cls + " | " + fact.member + " | " + fact.name, fact);
    }
    return facts;
  }

  /**
   * Reads the facts of exactly the classes and members that {@code dump} lists from the class
   * files, keyed by "class | member | fact name".
   */
  private static Map<String, Fact> readFacts(Dump dump, Map<String, byte[]> classBytes) {
    Map<String, Fact> facts = new TreeMap<>();
    for (ApiClass c : dump.classes.values()) {
      byte[] bytes = classBytes.get(c.name);
      if (bytes == null) {
        throw new IllegalStateException("the dump lists " + c.name + " but classes.jar has no such class");
      }
      ClassFacts cf = ClassFacts.read(bytes);
      add(facts, c.name, HEADER, "signature", cf.signature);
      for (Member m : c.members.values()) {
        MemberFacts mf = m.isMethod ? cf.methods.get(m.key) : cf.fields.get(m.key);
        if (mf == null) {
          throw new IllegalStateException("the dump lists " + c.name + "." + m.key
              + " but the class file has no such member");
        }
        add(facts, c.name, m.key, "signature", mf.signature);
        if (m.isMethod) {
          if (mf.exceptions != null) {
            add(facts, c.name, m.key, "exceptions", mf.exceptions);
          }
          if ((mf.access & Opcodes.ACC_VARARGS) != 0) {
            add(facts, c.name, m.key, "varargs", "yes");
          }
          for (int index : mf.notNull) {
            add(facts, c.name, m.key, NOT_NULL_PREFIX + index, "yes");
          }
        } else if (mf.constant != null) {
          add(facts, c.name, m.key, "constant", mf.constant);
        }
      }
    }
    return facts;
  }

  private static void add(Map<String, Fact> facts, String cls, String member, String name, String value) {
    if (value == null) {
      return;
    }
    facts.put(cls + " | " + member + " | " + name, new Fact(cls, member, name, value));
  }

  static final class MemberFacts {
    int access;
    String signature;
    String exceptions;   // sorted, comma separated; null if none declared
    String constant;     // rendered ConstantValue; null if none
    final Set<Integer> notNull = new TreeSet<>();
  }

  static final class ClassFacts {
    String signature;
    final Map<String, MemberFacts> methods = new HashMap<>();
    final Map<String, MemberFacts> fields = new HashMap<>();

    static ClassFacts read(byte[] bytes) {
      ClassFacts cf = new ClassFacts();
      new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
        @Override
        public void visit(int version, int access, String name, String signature, String superName,
            String[] interfaces) {
          cf.signature = signature;
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature,
            Object value) {
          MemberFacts mf = new MemberFacts();
          mf.access = access;
          mf.signature = signature;
          mf.constant = value == null ? null : render(value);
          cf.fields.put(name + ":" + descriptor, mf);
          return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
            String[] exceptions) {
          MemberFacts mf = new MemberFacts();
          mf.access = access;
          mf.signature = signature;
          if (exceptions != null && exceptions.length > 0) {
            String[] sorted = exceptions.clone();
            Arrays.sort(sorted);
            mf.exceptions = String.join(",", sorted);
          }
          int params = Type.getArgumentTypes(descriptor).length;
          cf.methods.put(name + descriptor, mf);
          return new MethodVisitor(Opcodes.ASM9) {
            // A parameter annotation table may omit leading synthetic parameters (the
            // outer instance of an inner class's constructor, say), and says how many
            // it covers; align it to the end of the descriptor's parameter list.
            private int visibleCount = params;
            private int invisibleCount = params;

            @Override
            public void visitAnnotableParameterCount(int parameterCount, boolean visible) {
              if (visible) {
                visibleCount = parameterCount;
              } else {
                invisibleCount = parameterCount;
              }
            }

            @Override
            public AnnotationVisitor visitParameterAnnotation(int parameter, String desc, boolean visible) {
              if (NOT_NULL_ANNOTATIONS.contains(desc)) {
                mf.notNull.add(parameter + params - (visible ? visibleCount : invisibleCount));
              }
              return null;
            }
          };
        }
      }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
      return cf;
    }
  }

  /** Renders a ConstantValue so that equal constants render equally and none contains " | ". */
  private static String render(Object v) {
    if (v instanceof String) {
      StringBuilder sb = new StringBuilder("\"");
      String s = (String) v;
      for (int i = 0; i < s.length(); i++) {
        char ch = s.charAt(i);
        if (ch == '"' || ch == '\\') {
          sb.append('\\').append(ch);
        } else if (ch < 0x20 || ch > 0x7e || ch == '|') {
          sb.append(String.format("\\u%04x", (int) ch));
        } else {
          sb.append(ch);
        }
      }
      return sb.append('"').toString();
    }
    if (v instanceof Float) {
      return v + "f";
    }
    if (v instanceof Long) {
      return v + "L";
    }
    return String.valueOf(v);
  }

  // ---------------------------------------------------------------------
  // approved-changes.txt

  static final class Approval {
    final int lineNumber;
    final String raw;
    final String change;  // class | member | fact: old -> new
    final String reason;

    Approval(int lineNumber, String raw, String change, String reason) {
      this.lineNumber = lineNumber;
      this.raw = raw;
      this.change = change;
      this.reason = reason;
    }
  }

  private static List<Approval> readApprovals(Path file) throws IOException {
    List<Approval> out = new ArrayList<>();
    int n = 0;
    for (String line : read(file).split("\n")) {
      n++;
      String t = line.trim();
      if (t.isEmpty() || t.startsWith("#")) {
        continue;
      }
      String[] p = t.split(" \\| ", 4);
      if (p.length < 3) {
        throw new IllegalStateException(file + ":" + n
            + ": expected `<class> | <member> | <fact>: <old> -> <new> | <reason>`, got: " + line);
      }
      out.add(new Approval(n, t, p[0].trim() + " | " + p[1].trim() + " | " + p[2].trim(),
          p.length == 4 ? p[3].trim() : ""));
    }
    return out;
  }

  // ---------------------------------------------------------------------
  // one flavor's classes

  static final class Flavor {
    final String name;
    final String dumpText;
    final Dump dump;
    final Map<String, byte[]> classBytes = new TreeMap<>();
    int classCount;
    int publicClassCount;
    /** Public or protected in bytecode, yet not in the dump (Kotlin `internal` classes). */
    final Set<String> hidden = new TreeSet<>();

    Flavor(String name, Path aar) throws IOException {
      this.name = name;
      Path jar = extractClassesJar(aar);
      try {
        this.dumpText = dump(jar);
        this.dump = Dump.parse(dumpText, name + " dump");
        try (ZipFile zip = new ZipFile(jar.toFile())) {
          for (ZipEntry e : Collections.list(zip.entries())) {
            if (e.getName().endsWith(".class")) {
              try (InputStream in = zip.getInputStream(e)) {
                classBytes.put(e.getName().substring(0, e.getName().length() - ".class".length()),
                    in.readAllBytes());
              }
            }
          }
        }
        classCount = classBytes.size();
        for (Map.Entry<String, byte[]> e : classBytes.entrySet()) {
          if (isPublicOrProtected(e.getKey(), e.getValue())) {
            publicClassCount++;
            if (!dump.classes.containsKey(e.getKey())) {
              hidden.add(e.getKey());
            }
          }
        }
      } finally {
        Files.deleteIfExists(jar);
      }
    }
  }

  /** Whether a class is public or protected, as nested classes record it in InnerClasses. */
  private static boolean isPublicOrProtected(String name, byte[] bytes) {
    int[] access = {0};
    new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
      @Override
      public void visit(int version, int acc, String n, String sig, String sup, String[] ifs) {
        access[0] = acc;
      }

      @Override
      public void visitInnerClass(String n, String outer, String inner, int acc) {
        if (n.equals(name)) {
          access[0] = acc;
        }
      }
    }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    return (access[0] & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0;
  }

  private static Path extractClassesJar(Path aar) throws IOException {
    Path jar = Files.createTempFile("classes", ".jar");
    try (ZipFile zip = new ZipFile(aar.toFile())) {
      ZipEntry e = zip.getEntry("classes.jar");
      if (e == null) {
        throw new IOException(aar + " has no classes.jar");
      }
      try (InputStream in = zip.getInputStream(e)) {
        Files.copy(in, jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      }
    }
    return jar;
  }

  /** The BCV-format dump of one jar, through the Kotlin Build Tools API. */
  private static String dump(Path jar) throws IOException {
    KotlinToolchains tc = KotlinToolchains.loadImplementation(ApiTool.class.getClassLoader());
    AbiValidationToolchain abi = tc.getToolchain(AbiValidationToolchain.class);
    StringBuilder out = new StringBuilder();
    DumpJvmAbiToStringOperation op =
        abi.dumpJvmAbiToStringOperationBuilder(out, Collections.singletonList(jar)).build();
    try (KotlinToolchains.BuildSession session = tc.createBuildSession()) {
      session.executeOperation(op);
    } catch (RuntimeException | Error e) {
      throw e;
    } catch (Exception e) {
      throw new IOException(e);
    }
    return out.toString();
  }

  // ---------------------------------------------------------------------
  // plumbing

  private static List<Flavor> flavors(Map<String, List<String>> opts) throws IOException {
    List<Flavor> flavors = new ArrayList<>();
    for (String spec : opts.getOrDefault("aar", Collections.emptyList())) {
      int eq = spec.indexOf('=');
      String name = eq < 0 ? spec : spec.substring(0, eq);
      Path aar = Paths.get(eq < 0 ? spec : spec.substring(eq + 1));
      flavors.add(new Flavor(name, aar));
    }
    if (flavors.isEmpty()) {
      throw new IllegalArgumentException("no --aar given");
    }
    return flavors;
  }

  private static Map<String, List<String>> parseOptions(String[] args) {
    Map<String, List<String>> opts = new HashMap<>();
    for (int i = 1; i < args.length; i += 2) {
      if (!args[i].startsWith("--") || i + 1 >= args.length) {
        throw new IllegalArgumentException("bad arguments near " + args[i]);
      }
      opts.computeIfAbsent(args[i].substring(2), k -> new ArrayList<>()).add(args[i + 1]);
    }
    return opts;
  }

  private static String one(Map<String, List<String>> opts, String name) {
    List<String> v = opts.get(name);
    if (v == null || v.size() != 1) {
      throw new IllegalArgumentException("expected exactly one --" + name);
    }
    return v.get(0);
  }

  private static String read(Path p) throws IOException {
    return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
  }

  private static void write(Path p, String text) throws IOException {
    Files.createDirectories(p.toAbsolutePath().getParent());
    Files.write(p, text.getBytes(StandardCharsets.UTF_8));
  }

  private ApiTool() {
  }
}
