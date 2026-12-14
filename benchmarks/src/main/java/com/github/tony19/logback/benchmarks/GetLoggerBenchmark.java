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

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import org.openjdk.jmh.infra.Blackhole;

/**
 * B7: looking loggers up. Apps do the cached lookup constantly (a logger per
 * class, often per instance) and the first-time lookup once per class, mostly
 * during startup.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
public class GetLoggerBenchmark {

  private static final int NEW_LOGGERS = 200;

  private LoggerContext context;
  private String[] names;

  @Setup
  public void setUp() {
    context = new LoggerContext();
    context.getLogger(Fixtures.LOGGER_NAME);

    String[] packages = {"com.example.app.network", "com.example.app.database", "com.example.app.ui.checkout",
        "com.example.app.ui.catalog", "com.example.sdk.analytics", "okhttp3.internal.connection",
        "kotlinx.coroutines.scheduling", "androidx.work.impl"};
    names = new String[NEW_LOGGERS];
    for (int i = 0; i < NEW_LOGGERS; i++) {
      names[i] = packages[i % packages.length] + ".Class" + i;
    }
  }

  @TearDown
  public void tearDown() {
    context.stop();
  }

  /** A logger that already exists. */
  @Benchmark
  public Logger cached() {
    return context.getLogger(Fixtures.LOGGER_NAME);
  }

  /** A new context and its first 200 loggers, which builds the logger tree. */
  @Benchmark
  public void newContextWith200Loggers(Blackhole blackhole) {
    LoggerContext fresh = new LoggerContext();
    for (String name : names) {
      blackhole.consume(fresh.getLogger(name));
    }
  }
}
