/**
 * Copyright 2019 Anthony Trinh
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
package com.github.tony19.logback.benchmarks;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.function.Consumer;
import java.util.stream.Stream;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.OutputStreamAppender;
import ch.qos.logback.core.status.StatusUtil;

/**
 * Builds the logging setups the benchmarks share. Contexts are created
 * directly, not through SLF4J's {@code LoggerFactory}, so that nothing depends
 * on the Android auto-configuration, which needs a device.
 */
final class Fixtures {

  static final String LOGGER_NAME = "com.example.app.feature.checkout.CheckoutViewModel";

  /** The pattern most configurations in the wild are a variation of. */
  static final String PATTERN = "%d{HH:mm:ss.SSS} [%thread] %-5level %logger{36} - %msg%n";

  private Fixtures() {
  }

  /** A stream that discards its input, so that only the library is measured. */
  static final class NullOutputStream extends OutputStream {
    @Override
    public void write(int b) {
      // discard
    }

    @Override
    public void write(byte[] b, int off, int len) {
      // discard
    }
  }

  static PatternLayoutEncoder encoder(LoggerContext context, String pattern) {
    PatternLayoutEncoder encoder = new PatternLayoutEncoder();
    encoder.setContext(context);
    encoder.setPattern(pattern);
    encoder.start();
    return encoder;
  }

  /** An appender that formats every event with {@code pattern} and discards the bytes. */
  static OutputStreamAppender<ILoggingEvent> discardingAppender(LoggerContext context, String pattern) {
    OutputStreamAppender<ILoggingEvent> appender = new OutputStreamAppender<>();
    appender.setContext(context);
    appender.setName("DISCARD");
    appender.setEncoder(encoder(context, pattern));
    appender.setOutputStream(new NullOutputStream());
    appender.start();
    return appender;
  }

  /** A context whose root logger, at {@code level}, formats events with {@code pattern}. */
  static LoggerContext contextWithPattern(String pattern, Level level) {
    LoggerContext context = new LoggerContext();
    Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
    root.setLevel(level);
    root.addAppender(discardingAppender(context, pattern));
    return context;
  }

  /**
   * Fails unless one call through {@code pattern} renders every string in
   * {@code expected}. Each benchmark checks its setup this way before it is
   * measured, so that a benchmark cannot go on reporting how fast the library
   * does nothing: a broken setup fails the run instead.
   */
  static void requireOutput(String pattern, Consumer<Logger> call, String... expected) {
    LoggerContext context = new LoggerContext();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    OutputStreamAppender<ILoggingEvent> appender = discardingAppender(context, pattern);
    appender.setOutputStream(out);
    context.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(appender);
    call.accept(context.getLogger(LOGGER_NAME));
    context.stop();

    String rendered = new String(out.toByteArray(), StandardCharsets.UTF_8);
    for (String part : expected) {
      if (!rendered.contains(part)) {
        throw new IllegalStateException("expected \"" + part + "\" in the output of " + pattern + ": " + rendered);
      }
    }
  }

  /** Fails unless {@code context} was configured without a warning or an error. */
  static void requireCleanStatus(LoggerContext context) {
    if (!new StatusUtil(context).isWarningOrErrorFree(0)) {
      throw new IllegalStateException("configuration reported problems: " + context.getStatusManager().getCopyOfStatusList());
    }
  }

  static File tempDir() {
    try {
      return Files.createTempDirectory("logback-benchmark").toFile();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  static void deleteRecursively(File dir) {
    try (Stream<java.nio.file.Path> paths = Files.walk(dir.toPath())) {
      paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
