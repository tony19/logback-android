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

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Marker;
import org.slf4j.helpers.BasicMarkerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ClassPackagingData;
import ch.qos.logback.classic.spi.LoggerContextVO;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.spi.LoggingEventVO;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import ch.qos.logback.classic.spi.ThrowableProxy;

/**
 * Wrote the frozen fixtures that {@link SerializationPinsTest} compares against: the shape
 * of every {@code Serializable} class (<code>serialization-shape.txt</code>) and three serialized
 * streams (<code>logging-event-vo-full.ser</code>, <code>logging-event-vo-empty.ser</code> and
 * <code>level-warn.ser</code>) in <code>src/test/input/serialization</code>.
 *
 * <p>It was run once, on the library sources of {@code main} at 5eec283b6 (before any class was
 * converted to Kotlin), on OpenJDK 21.0.13, as
 * {@code main(new String[] {"src/test/input/serialization"})} with the working directory at the
 * {@code logback-android} module. Two runs produced byte-identical files. Everything written is
 * built through explicit constructors and setters: no live logger, thread, clock, MDC or class
 * path scan, so the output does not depend on where it runs.
 *
 * <p>The streams depend on the JDK that wrote them: on JDK 21, {@code StackTraceElement} has the
 * serialized fields {@code classLoaderName}, {@code moduleName}, {@code moduleVersion} and
 * {@code format} besides the four that JDK 8 has (declaring class, method name, file name, line
 * number), so the committed bytes contain them and a JDK 8 or Android runtime would not write
 * them. This does not affect what the test proves: the library's own classes read the streams
 * back field for field on both flavors.
 *
 * <p><strong>Do not run this class again.</strong> The files it wrote are the record of what the
 * unconverted Java classes serialize; running it after the classes are converted would replace
 * that record with what the converted classes serialize, and the test would then pass whatever
 * the conversion broke. Nothing in the test sources calls it, and the test never writes a file.
 */
public final class SerializationFixtureGenerator {

  static final String FULL_EVENT = "logging-event-vo-full.ser";
  static final String EMPTY_EVENT = "logging-event-vo-empty.ser";
  static final String LEVEL = "level-warn.ser";

  private SerializationFixtureGenerator() {
  }

  public static void main(String[] args) throws Exception {
    File dir = new File(args[0]);

    List<String> shape = new ArrayList<>();
    for (String name : SerializationShape.readClassNames(
        new File(dir, SerializationShape.CLASS_LIST).toPath())) {
      shape.addAll(SerializationShape.describe(name));
    }
    Files.write(new File(dir, SerializationShape.SHAPE_GOLDEN).toPath(), shape,
        StandardCharsets.UTF_8);

    writeObject(new File(dir, FULL_EVENT), LoggingEventVO.build(fullEvent()));
    writeObject(new File(dir, EMPTY_EVENT), LoggingEventVO.build(emptyEvent()));
    writeObject(new File(dir, LEVEL), Level.WARN);
  }

  private static void writeObject(File file, Object o) throws IOException {
    try (OutputStream out = new FileOutputStream(file);
         ObjectOutputStream oos = new ObjectOutputStream(out)) {
      oos.writeObject(o);
    }
  }

  private static LoggingEvent fullEvent() {
    Map<String, String> contextProperties = new LinkedHashMap<>();
    contextProperties.put("app", "demo");
    contextProperties.put("env", "test");

    Map<String, String> mdc = new LinkedHashMap<>();
    mdc.put("user", "alice");
    mdc.put("request", "r-42");

    BasicMarkerFactory markerFactory = new BasicMarkerFactory();
    Marker security = markerFactory.getMarker("SECURITY");
    security.add(markerFactory.getDetachedMarker("AUDIT"));
    List<Marker> markers = new ArrayList<>();
    markers.add(security);
    markers.add(markerFactory.getDetachedMarker("PLAIN"));

    LoggingEvent event = new LoggingEvent();
    event.setLoggerName("com.example.Service");
    event.setThreadName("worker-7");
    event.setLevel(Level.ERROR);
    event.setMessage("Hello {} and {} count {} café");
    event.setArgumentArray(new Object[] {"Alice", null, Integer.valueOf(42)});
    event.setTimeStamp(1700000000123L);
    event.setLoggerContextRemoteView(new LoggerContextVO("demoContext", contextProperties, 1699999999000L));
    event.setMDCPropertyMap(mdc);
    event.setMarkers(markers);
    event.setCallerData(new StackTraceElement[] {
        new StackTraceElement("com.example.Service", "handle", "Service.java", 101),
        new StackTraceElement("com.example.Main", "main", "Main.java", 12)
    });
    event.setThrowableProxy(throwableProxy());
    return event;
  }

  private static LoggingEvent emptyEvent() {
    LoggingEvent event = new LoggingEvent();
    event.setThreadName("t");
    event.setLevel(Level.INFO);
    event.setLoggerContextRemoteView(new LoggerContextVO("c", new LinkedHashMap<String, String>(), 0L));
    event.setMDCPropertyMap(new LinkedHashMap<String, String>());
    return event;
  }

  /**
   * An outer exception with a cause and one suppressed exception. Each shares its last frames
   * with the outer one, so the common frame counts are not zero.
   */
  private static ThrowableProxy throwableProxy() {
    StackTraceElement main = new StackTraceElement("com.example.Main", "main", "Main.java", 30);
    StackTraceElement call = new StackTraceElement("com.example.Util", "call", "Util.java", 20);

    Exception cause = new IllegalStateException("root cause");
    cause.setStackTrace(new StackTraceElement[] {
        new StackTraceElement("com.example.Db", "open", "Db.java", 5), call, main});

    Exception suppressed = new java.io.IOException("close failed");
    suppressed.setStackTrace(new StackTraceElement[] {
        new StackTraceElement("com.example.Res", "close", "Res.java", 7), main});

    Exception outer = new RuntimeException("outer failure", cause);
    outer.addSuppressed(suppressed);
    outer.setStackTrace(new StackTraceElement[] {
        new StackTraceElement("com.example.Service", "run", "Service.java", 10), call, main});

    ThrowableProxy proxy = new ThrowableProxy(outer);
    setPackagingData(proxy, "outer");
    setPackagingData((ThrowableProxy) proxy.getCause(), "cause");
    setPackagingData((ThrowableProxy) proxy.getSuppressed()[0], "suppressed");
    return proxy;
  }

  /** Frame i gets location {@code <tag>-<i>.jar}, version {@code 1.<i>}, exact if i is even. */
  private static void setPackagingData(ThrowableProxy proxy, String tag) {
    StackTraceElementProxy[] frames = proxy.getStackTraceElementProxyArray();
    for (int i = 0; i < frames.length; i++) {
      frames[i].setClassPackagingData(
          new ClassPackagingData(tag + "-" + i + ".jar", "1." + i, i % 2 == 0));
    }
  }
}
