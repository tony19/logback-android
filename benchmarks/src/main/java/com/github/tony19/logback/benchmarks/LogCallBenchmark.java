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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import org.slf4j.MDC;
import org.slf4j.Marker;
import org.slf4j.helpers.BasicMarkerFactory;

/**
 * The cost of one log call, from {@code Logger.info(...)} to encoded bytes:
 * the disabled-level check, event creation, the pattern converter chain and
 * the encoder. The bytes are discarded, so no I/O is measured.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
public class LogCallBenchmark {

  private static final String MDC_PATTERN =
      "%d{HH:mm:ss.SSS} %-5level %logger{36} %marker user=%X{user} session=%X{session} - %msg%n";
  private static final String CALLER_PATTERN = "%d{HH:mm:ss.SSS} %-5level %class{0}.%method:%line - %msg%n";

  private LoggerContext plainContext;
  private LoggerContext mdcContext;
  private LoggerContext callerContext;
  private Logger plain;
  private Logger withMdc;
  private Logger withCaller;
  private Marker marker;
  private String arg;
  private Integer count;
  private Throwable throwable;

  @Setup
  public void setUp() {
    arg = "order-7731";
    count = 42;
    throwable = failure();
    MDC.put("user", "u-1842");
    MDC.put("session", "5f2c9a");
    marker = new BasicMarkerFactory().getMarker("NETWORK");

    plainContext = Fixtures.contextWithPattern(Fixtures.PATTERN, Level.INFO);
    plain = plainContext.getLogger(Fixtures.LOGGER_NAME);
    mdcContext = Fixtures.contextWithPattern(MDC_PATTERN, Level.INFO);
    withMdc = mdcContext.getLogger(Fixtures.LOGGER_NAME);
    callerContext = Fixtures.contextWithPattern(CALLER_PATTERN, Level.INFO);
    withCaller = callerContext.getLogger(Fixtures.LOGGER_NAME);

    Fixtures.requireOutput(Fixtures.PATTERN, logger -> logger.info("processing {}", arg),
        "INFO  c.e.a.f.checkout.CheckoutViewModel - processing order-7731");
    Fixtures.requireOutput(Fixtures.PATTERN, logger -> logger.error("processing {} failed", arg, throwable),
        "processing order-7731 failed", "IllegalStateException: request failed",
        "Caused by: java.io.IOException: connection reset",
        "at okhttp3.internal.connection.RealCall.call19(Source.java:119)");
    Fixtures.requireOutput(MDC_PATTERN, logger -> logger.info(marker, "processing {}", arg),
        "NETWORK", "user=u-1842 session=5f2c9a - processing order-7731");
    Fixtures.requireOutput(CALLER_PATTERN, logger -> logger.info("processing {}", arg),
        "LogCallBenchmark.lambda$setUp$", " - processing order-7731");
  }

  @TearDown
  public void tearDown() {
    MDC.clear();
    plainContext.stop();
    mdcContext.stop();
    callerContext.stop();
  }

  /**
   * An exception with a cause, as apps log them. Its stack traces are set by
   * hand: a real one is as deep as the JMH frames above this call, which
   * differ from fork to fork and would make the allocation figure wander.
   */
  private static Throwable failure() {
    Throwable cause = new java.io.IOException("connection reset");
    cause.setStackTrace(frames("okhttp3.internal.connection.RealCall", 20));
    Throwable failure = new IllegalStateException("request failed", cause);
    failure.setStackTrace(frames("com.example.app.network.ApiClient", 30));
    return failure;
  }

  private static StackTraceElement[] frames(String className, int depth) {
    StackTraceElement[] frames = new StackTraceElement[depth];
    for (int i = 0; i < depth; i++) {
      frames[i] = new StackTraceElement(className, "call" + i, "Source.java", 100 + i);
    }
    return frames;
  }

  /** B1: a call below the logger's level. This is most log calls in a release build. */
  @Benchmark
  public void disabledLevel() {
    plain.debug("processing {}", arg);
  }

  /** B1: the same, with two arguments. */
  @Benchmark
  public void disabledLevelTwoArgs() {
    plain.debug("processing {} attempt {}", arg, count);
  }

  /** B2: an enabled call, formatted by the usual pattern. */
  @Benchmark
  public void enabled() {
    plain.info("processing {}", arg);
  }

  /** B2: an enabled call with no arguments to format. */
  @Benchmark
  public void enabledNoArgs() {
    plain.info("processing started");
  }

  /** B3: an enabled call with an exception, whose stack trace is rendered. */
  @Benchmark
  public void enabledWithThrowable() {
    plain.error("processing {} failed", arg, throwable);
  }

  /** B4: an enabled call with MDC values and a marker in the pattern. */
  @Benchmark
  public void enabledWithMdcAndMarker() {
    withMdc.info(marker, "processing {}", arg);
  }

  /** B5: an enabled call whose pattern needs caller data, i.e. a stack walk. */
  @Benchmark
  public void enabledWithCallerData() {
    withCaller.info("processing {}", arg);
  }
}
