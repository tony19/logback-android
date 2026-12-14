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

import ch.qos.logback.classic.AsyncAppender;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.helpers.NOPAppender;

/**
 * B6: the cost, on the calling thread, of handing an event to an
 * {@code AsyncAppender}. The appender never blocks, so when the worker falls
 * behind the event is dropped and the call still returns at once. The worker hands
 * events to an appender that does nothing, so that the allocation figure is
 * the calling thread's alone and does not depend on how many events were
 * dropped.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
public class AsyncAppenderBenchmark {

  private LoggerContext context;
  private Logger logger;
  private String arg;

  @Setup
  public void setUp() {
    context = new LoggerContext();
    AsyncAppender async = new AsyncAppender();
    async.setContext(context);
    async.setName("ASYNC");
    async.setQueueSize(1024);
    async.setDiscardingThreshold(0);
    async.setNeverBlock(true);
    NOPAppender<ILoggingEvent> downstream = new NOPAppender<>();
    downstream.setContext(context);
    downstream.setName("NOP");
    downstream.start();
    async.addAppender(downstream);
    async.start();

    Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
    root.setLevel(Level.INFO);
    root.addAppender(async);
    logger = context.getLogger(Fixtures.LOGGER_NAME);
    arg = "order-7731";
  }

  @TearDown
  public void tearDown() {
    context.stop();
  }

  @Benchmark
  public void enqueue() {
    logger.info("processing {}", arg);
  }
}
