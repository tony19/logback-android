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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;
import org.slf4j.Marker;

import ch.qos.logback.classic.ClassicTestConstants;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.net.server.HardenedLoggingEventInputStream;
import ch.qos.logback.classic.spi.ClassPackagingData;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.LoggerContextVO;
import ch.qos.logback.classic.spi.LoggingEventVO;
import ch.qos.logback.classic.spi.StackTraceElementProxy;

/**
 * Pins what the library's serializable classes put on the wire, so that rewriting them (for
 * example in Kotlin) cannot silently change it. The expectations are committed files written once
 * from the Java classes (see {@link SerializationFixtureGenerator}); this test only reads them
 * and never writes a file, so a missing or different file fails the test.
 *
 * <ul>
 * <li>The shape of each listed class: {@code serialVersionUID}, serialized fields, and the
 * serialization hook methods with their modifiers.
 * <li>Streams written by the Java classes still read, through the stream class that a receiver
 * uses, and every field of what comes back equals a literal written below.
 * </ul>
 */
public class SerializationPinsTest {

  private static final String DIR = ClassicTestConstants.INPUT_PREFIX + "serialization/";

  private static File fixture(String name) {
    File f = new File(DIR + name);
    if (!f.isFile()) {
      fail("Missing fixture " + f.getPath() + ". It is a committed record of the unconverted "
          + "classes and is never regenerated; restore it from version control.");
    }
    return f;
  }

  @Test
  public void shapeOfEverySerializableClassIsUnchanged() throws Exception {
    List<String> classNames = SerializationShape.readClassNames(
        fixture(SerializationShape.CLASS_LIST).toPath());
    assertFalse("class list is empty", classNames.isEmpty());

    Map<String, List<String>> expected = new LinkedHashMap<>();
    for (String line : Files.readAllLines(
        fixture(SerializationShape.SHAPE_GOLDEN).toPath(), StandardCharsets.UTF_8)) {
      String className = line.substring(0, line.indexOf(' '));
      List<String> lines = expected.get(className);
      if (lines == null) {
        lines = new ArrayList<>();
        expected.put(className, lines);
      }
      lines.add(line);
    }
    assertEquals("classes in the golden shape file differ from the class list",
        classNames, new ArrayList<>(expected.keySet()));

    for (String className : classNames) {
      Class<?> cls;
      try {
        cls = Class.forName(className, false, getClass().getClassLoader());
      } catch (ClassNotFoundException | LinkageError e) {
        throw new AssertionError("Listed class does not load: " + className, e);
      }
      assertTrue(className + " is no longer Serializable",
          java.io.Serializable.class.isAssignableFrom(cls));
      assertEquals("Serialized shape of " + className + " changed",
          join(expected.get(className)), join(SerializationShape.describe(className)));
    }
  }

  private static String join(List<String> lines) {
    StringBuilder sb = new StringBuilder();
    for (String line : lines) {
      sb.append(line).append('\n');
    }
    return sb.toString();
  }

  private static Object read(String name) throws Exception {
    try (InputStream in = new FileInputStream(fixture(name))) {
      HardenedLoggingEventInputStream ois = new HardenedLoggingEventInputStream(in);
      Object o = ois.readObject();
      assertEquals("unread bytes left in " + name, 0, in.available());
      return o;
    }
  }

  @Test
  public void levelStreamReadsAsTheSingleton() throws Exception {
    assertSame(Level.WARN, read(SerializationFixtureGenerator.LEVEL));
  }

  @Test
  public void fullEventStreamReadsFieldForField() throws Exception {
    LoggingEventVO e = (LoggingEventVO) read(SerializationFixtureGenerator.FULL_EVENT);

    assertEquals("com.example.Service", e.getLoggerName());
    assertEquals("worker-7", e.getThreadName());
    assertSame(Level.ERROR, e.getLevel());
    assertEquals("Hello {} and {} count {} café", e.getMessage());
    assertEquals("Hello Alice and null count 42 café", e.getFormattedMessage());
    // arguments travel as their string form
    Object[] args = e.getArgumentArray();
    assertEquals(3, args.length);
    assertEquals("Alice", args[0]);
    assertNull(args[1]);
    assertEquals("42", args[2]);
    assertEquals(1700000000123L, e.getTimeStamp());

    LoggerContextVO context = e.getLoggerContextVO();
    assertEquals("demoContext", context.getName());
    assertEquals(1699999999000L, context.getBirthTime());
    assertEquals(1699999999000L, e.getContextBirthTime());
    Map<String, String> props = context.getPropertyMap();
    assertEquals(2, props.size());
    assertEquals("demo", props.get("app"));
    assertEquals("test", props.get("env"));

    Map<String, String> mdc = e.getMDCPropertyMap();
    assertEquals(2, mdc.size());
    assertEquals("alice", mdc.get("user"));
    assertEquals("r-42", mdc.get("request"));

    List<Marker> markers = e.getMarkers();
    assertEquals(2, markers.size());
    Marker security = markers.get(0);
    assertEquals("SECURITY", security.getName());
    assertTrue(security.hasReferences());
    Iterator<Marker> refs = security.iterator();
    assertEquals("AUDIT", refs.next().getName());
    assertFalse(refs.hasNext());
    Marker plain = markers.get(1);
    assertEquals("PLAIN", plain.getName());
    assertFalse(plain.hasReferences());

    assertTrue(e.hasCallerData());
    StackTraceElement[] caller = e.getCallerData();
    assertEquals(2, caller.length);
    assertFrame("com.example.Service", "handle", "Service.java", 101, caller[0]);
    assertFrame("com.example.Main", "main", "Main.java", 12, caller[1]);

    IThrowableProxy outer = e.getThrowableProxy();
    assertThrowable(outer, "java.lang.RuntimeException", "outer failure", 0,
        new String[] {
            "at com.example.Service.run(Service.java:10)",
            "at com.example.Util.call(Util.java:20)",
            "at com.example.Main.main(Main.java:30)"},
        "outer");

    IThrowableProxy cause = outer.getCause();
    assertThrowable(cause, "java.lang.IllegalStateException", "root cause", 2,
        new String[] {
            "at com.example.Db.open(Db.java:5)",
            "at com.example.Util.call(Util.java:20)",
            "at com.example.Main.main(Main.java:30)"},
        "cause");
    assertNull(cause.getCause());
    assertEquals(0, cause.getSuppressed().length);

    IThrowableProxy[] suppressed = outer.getSuppressed();
    assertEquals(1, suppressed.length);
    assertThrowable(suppressed[0], "java.io.IOException", "close failed", 1,
        new String[] {
            "at com.example.Res.close(Res.java:7)",
            "at com.example.Main.main(Main.java:30)"},
        "suppressed");
    assertNull(suppressed[0].getCause());
    assertEquals(0, suppressed[0].getSuppressed().length);
  }

  @Test
  public void emptyEventStreamReadsFieldForField() throws Exception {
    LoggingEventVO e = (LoggingEventVO) read(SerializationFixtureGenerator.EMPTY_EVENT);

    assertNull(e.getLoggerName());
    assertEquals("t", e.getThreadName());
    assertSame(Level.INFO, e.getLevel());
    assertNull(e.getMessage());
    assertNull(e.getFormattedMessage());
    assertNull(e.getArgumentArray());
    assertEquals(0L, e.getTimeStamp());
    assertEquals("c", e.getLoggerContextVO().getName());
    assertEquals(0L, e.getLoggerContextVO().getBirthTime());
    assertTrue(e.getLoggerContextVO().getPropertyMap().isEmpty());
    assertTrue(e.getMDCPropertyMap().isEmpty());
    assertNull(e.getMarkers());
    assertFalse(e.hasCallerData());
    assertNull(e.getCallerData());
    assertNull(e.getThrowableProxy());
  }

  private static void assertFrame(String cls, String method, String file, int line,
      StackTraceElement actual) {
    assertEquals(cls, actual.getClassName());
    assertEquals(method, actual.getMethodName());
    assertEquals(file, actual.getFileName());
    assertEquals(line, actual.getLineNumber());
  }

  /**
   * Frame i of a throwable has packaging data location {@code <tag>-<i>.jar}, version
   * {@code 1.<i>}, exact if i is even; the frame's class, method, file and line are all in its
   * string form.
   */
  private static void assertThrowable(IThrowableProxy t, String className, String message,
      int commonFrames, String[] frames, String tag) {
    assertNotNull(t);
    assertEquals(className, t.getClassName());
    assertEquals(message, t.getMessage());
    assertEquals(commonFrames, t.getCommonFrames());
    StackTraceElementProxy[] actual = t.getStackTraceElementProxyArray();
    assertEquals(frames.length, actual.length);
    for (int i = 0; i < frames.length; i++) {
      assertEquals(frames[i], actual[i].getSTEAsString());
      ClassPackagingData cpd = actual[i].getClassPackagingData();
      assertNotNull(tag + " frame " + i + " has no packaging data", cpd);
      assertEquals(tag + "-" + i + ".jar", cpd.getCodeLocation());
      assertEquals("1." + i, cpd.getVersion());
      assertEquals(i % 2 == 0, cpd.isExact());
    }
  }
}
