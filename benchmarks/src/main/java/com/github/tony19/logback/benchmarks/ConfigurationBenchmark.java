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

import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.core.joran.spi.JoranException;

/**
 * B8: configuring a context from {@code logback.xml}: the XML parse, the Joran
 * rules, and the reflection that instantiates and wires each bean. An app
 * pays this once, during startup, usually on the main thread.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
public class ConfigurationBenchmark {

  private byte[] config;
  private File logDir;

  @Setup
  public void setUp() throws IOException, JoranException {
    try (InputStream in = ConfigurationBenchmark.class.getResourceAsStream("/benchmark-logback.xml")) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      for (int n = in.read(buffer); n != -1; n = in.read(buffer)) {
        out.write(buffer, 0, n);
      }
      config = out.toByteArray();
    }
    logDir = Fixtures.tempDir();

    LoggerContext context = configured();
    Fixtures.requireCleanStatus(context);
    Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
    if (root.getAppender("ASYNC") == null || root.getAppender("ERRORS") == null
        || context.getLogger("com.example.app.ui").getLevel() != Level.WARN) {
      throw new IllegalStateException("benchmark-logback.xml was not applied");
    }
    context.stop();
  }

  @TearDown
  public void tearDown() {
    Fixtures.deleteRecursively(logDir);
  }

  private LoggerContext configured() throws JoranException {
    LoggerContext context = new LoggerContext();
    context.putProperty("LOG_DIR", logDir.getPath());
    JoranConfigurator configurator = new JoranConfigurator();
    configurator.setContext(context);
    configurator.doConfigure(new ByteArrayInputStream(config));
    return context;
  }

  @Benchmark
  public LoggerContext configure() throws JoranException {
    LoggerContext context = configured();
    context.stop();
    return context;
  }
}
