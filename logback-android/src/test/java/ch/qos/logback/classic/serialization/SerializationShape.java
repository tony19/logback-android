/**
 * Copyright 2026 Anthony Trinh
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package ch.qos.logback.classic.serialization;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.io.ObjectStreamField;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Describes how a class presents itself to Java serialization, one fact per line, in a form that
 * can be compared with a committed golden text file. The facts are those that a rewrite of the
 * class can change without any compiler or API check noticing, because the members involved are
 * private: the {@code serialVersionUID}, the serialized fields (name and type signature, in the
 * order the stream uses), and whether the class declares {@code writeObject}, {@code readObject},
 * {@code readResolve} and {@code writeReplace}, and with which modifiers.
 *
 * <p>Both the test and the generator of the golden file use this class, so the format is defined
 * once. The golden file itself is frozen; see {@link SerializationFixtureGenerator}.
 */
final class SerializationShape {

  private SerializationShape() {
  }

  /** The text file that names the classes to pin, one name per line; {@code #} starts a comment. */
  static final String CLASS_LIST = "serializable-classes.txt";

  /** The golden text file with the expected {@link #describe} lines of every listed class. */
  static final String SHAPE_GOLDEN = "serialization-shape.txt";

  static List<String> readClassNames(Path file) throws IOException {
    List<String> names = new ArrayList<>();
    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
      String trimmed = line.trim();
      if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
        names.add(trimmed);
      }
    }
    return names;
  }

  /**
   * Returns the facts about {@code cls}, each line starting with the class name followed by a
   * space.
   *
   * @throws ClassNotFoundException if the class cannot be loaded
   */
  static List<String> describe(String className) throws ClassNotFoundException {
    Class<?> cls = Class.forName(className, false, SerializationShape.class.getClassLoader());
    ObjectStreamClass osc = ObjectStreamClass.lookupAny(cls);
    List<String> lines = new ArrayList<>();
    lines.add(className + " serialVersionUID=" + osc.getSerialVersionUID());
    ObjectStreamField[] fields = osc.getFields();
    for (int i = 0; i < fields.length; i++) {
      ObjectStreamField f = fields[i];
      String signature = f.isPrimitive() ? String.valueOf(f.getTypeCode()) : f.getTypeString();
      lines.add(className + " field[" + i + "]=" + f.getName() + " " + signature);
    }
    lines.add(className + " writeObject=" + modifiersOf(cls, "writeObject", ObjectOutputStream.class));
    lines.add(className + " readObject=" + modifiersOf(cls, "readObject", ObjectInputStream.class));
    lines.add(className + " readResolve=" + modifiersOf(cls, "readResolve"));
    lines.add(className + " writeReplace=" + modifiersOf(cls, "writeReplace"));
    return lines;
  }

  private static String modifiersOf(Class<?> cls, String name, Class<?>... parameterTypes) {
    try {
      Method m = cls.getDeclaredMethod(name, parameterTypes);
      String modifiers = Modifier.toString(m.getModifiers());
      return modifiers.isEmpty() ? "package-private" : modifiers;
    } catch (NoSuchMethodException e) {
      return "absent";
    }
  }
}
