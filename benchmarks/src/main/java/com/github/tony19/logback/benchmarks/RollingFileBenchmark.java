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
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import java.io.File;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.rolling.RollingFileAppender;
import ch.qos.logback.core.rolling.SizeAndTimeBasedRollingPolicy;
import ch.qos.logback.core.util.FileSize;

/**
 * B9: writing through a {@code RollingFileAppender} with a size-and-time
 * policy, the usual file setup. Unlike the other benchmarks this one does
 * real file I/O, including rollovers, so its timings are the noisiest.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
public class RollingFileBenchmark {

  private File logDir;
  private LoggerContext context;
  private Logger logger;
  private String arg;

  // Per iteration, so that the files an iteration writes are deleted before
  // the next one starts and the benchmark's disk use stays bounded.
  @Setup(Level.Iteration)
  public void setUp() {
    logDir = Fixtures.tempDir();
    context = new LoggerContext();

    RollingFileAppender<ILoggingEvent> appender = new RollingFileAppender<>();
    appender.setContext(context);
    appender.setName("ROLLING");
    appender.setFile(new File(logDir, "app.log").getPath());
    appender.setImmediateFlush(false);
    appender.setEncoder(Fixtures.encoder(context, Fixtures.PATTERN));

    SizeAndTimeBasedRollingPolicy<ILoggingEvent> policy = new SizeAndTimeBasedRollingPolicy<>();
    policy.setContext(context);
    policy.setParent(appender);
    policy.setFileNamePattern(new File(logDir, "app.%d{yyyy-MM-dd}.%i.log").getPath());
    policy.setMaxFileSize(FileSize.valueOf("20MB"));
    policy.setMaxHistory(1);
    policy.start();

    appender.setRollingPolicy(policy);
    appender.start();

    Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
    root.setLevel(ch.qos.logback.classic.Level.INFO);
    root.addAppender(appender);
    logger = context.getLogger(Fixtures.LOGGER_NAME);
    arg = "order-7731";
  }

  @TearDown(Level.Iteration)
  public void tearDown() {
    context.stop();
    Fixtures.deleteRecursively(logDir);
  }

  @Benchmark
  public void write() {
    logger.info("processing {}", arg);
  }
}
