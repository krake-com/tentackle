/*
 * Tentackle - https://tentackle.org
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place, Suite 330, Boston, MA  02111-1307  USA
 */

package org.tentackle.log;

import org.testng.annotations.Test;

import org.tentackle.log.Logger.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

/**
 * Tests the {@link LogThrottle}.
 */
@SuppressWarnings({ "missing-explicit-ctor", "exports" })
public class LogThrottleTest {

  private static Logger createLogger() {
    return LoggerFactory.getLogger(LogCapture.uniqueLoggerName(LogThrottleTest.class));
  }


  @Test
  public void throttlesWithinInterval() {
    AtomicLong now = new AtomicLong(1000);
    LogThrottle throttle = new LogThrottle("tests", 3, 1000, now::get);
    Logger logger = createLogger();

    try (LogCapture capture = LogCapture.attach(logger, Level.WARNING)) {
      for (int i = 0; i < 3; i++) {
        assertTrue(throttle.isLoggable(logger, Level.WARNING));
      }
      assertFalse(throttle.isLoggable(logger, Level.WARNING));
      assertFalse(throttle.isLoggable(logger, Level.WARNING));

      now.addAndGet(999);
      assertFalse(throttle.isLoggable(logger, Level.WARNING));
      assertEquals(capture.messages(), List.of());

      now.addAndGet(1);   // next interval: logs the summary and starts over
      for (int i = 0; i < 3; i++) {
        assertTrue(throttle.isLoggable(logger, Level.WARNING));
      }
      assertFalse(throttle.isLoggable(logger, Level.WARNING));
      assertEquals(capture.messages(), List.of("3 more messages about tests suppressed in 1,000 ms"));
    }
  }

  @Test
  public void noSummaryIfNothingSuppressed() {
    AtomicLong now = new AtomicLong();    // 0 is a valid time as well
    LogThrottle throttle = new LogThrottle("tests", 1, 1000, now::get);
    Logger logger = createLogger();

    try (LogCapture capture = LogCapture.attach(logger, Level.WARNING)) {
      assertTrue(throttle.isLoggable(logger, Level.WARNING));
      now.addAndGet(1000);
      assertTrue(throttle.isLoggable(logger, Level.WARNING));
      assertFalse(throttle.isLoggable(logger, Level.WARNING));
      assertEquals(capture.messages(), List.of());
    }
  }

  @Test
  public void unlimited() {
    Logger logger = createLogger();
    LogThrottle noMax = new LogThrottle("tests", 0, 1000, () -> 1000);
    LogThrottle noInterval = new LogThrottle("tests", 1, 0, () -> 1000);
    for (int i = 0; i < 1000; i++) {
      assertTrue(noMax.isLoggable(logger, Level.WARNING));
      assertTrue(noInterval.isLoggable(logger, Level.WARNING, "key"));
    }
  }

  @Test
  public void limitPerKey() {
    AtomicLong now = new AtomicLong(1000);
    LogThrottle throttle = new LogThrottle("tests", 1, 1000, now::get);
    Logger logger = createLogger();

    try (LogCapture capture = LogCapture.attach(logger, Level.WARNING)) {
      assertTrue(throttle.isLoggable(logger, Level.WARNING, "a"));
      assertFalse(throttle.isLoggable(logger, Level.WARNING, "a"));
      assertTrue(throttle.isLoggable(logger, Level.WARNING, "b"));
      assertTrue(throttle.isLoggable(logger, Level.WARNING));

      now.addAndGet(1000);
      assertTrue(throttle.isLoggable(logger, Level.WARNING, "b"));
      assertTrue(throttle.isLoggable(logger, Level.WARNING, "a"));
      assertEquals(capture.messages(), List.of("1 more messages about tests (a) suppressed in 1,000 ms"));
    }
  }

  @Test
  public void keysAreLimited() {
    LogThrottle throttle = new LogThrottle("tests", 1, 1000, () -> 1000);
    Logger logger = createLogger();
    for (int i = 0; i < LogThrottle.MAX_KEYS; i++) {
      assertTrue(throttle.isLoggable(logger, Level.WARNING, i));
    }
    assertTrue(throttle.isLoggable(logger, Level.WARNING, "x"));    // all further keys share a limit
    assertFalse(throttle.isLoggable(logger, Level.WARNING, "y"));
    assertFalse(throttle.isLoggable(logger, Level.WARNING, 0));     // known keys still have their own
  }

  @Test
  public void levelNotLoggable() {
    AtomicLong now = new AtomicLong(1000);
    LogThrottle throttle = new LogThrottle("tests", 1, 1000, now::get);
    Logger logger = createLogger();

    try (LogCapture capture = LogCapture.attach(logger, Level.WARNING)) {
      assertFalse(throttle.isLoggable(logger, Level.FINE));
      assertFalse(throttle.isLoggable(logger, Level.FINE));
      assertTrue(throttle.isLoggable(logger, Level.WARNING));   // the others weren't counted...
      now.addAndGet(1000);
      assertTrue(throttle.isLoggable(logger, Level.WARNING));
      assertEquals(capture.messages(), List.of());              // ...neither as logged nor as suppressed
    }
  }

  @Test
  public void concurrent() throws Exception {
    LogThrottle throttle = new LogThrottle("tests", 10, 1000, () -> 1000);
    Logger logger = createLogger();
    try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
      List<Callable<Integer>> tasks = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        tasks.add(() -> {
          int count = 0;
          for (int j = 0; j < 1000; j++) {
            if (throttle.isLoggable(logger, Level.WARNING, "key")) {
              count++;
            }
          }
          return count;
        });
      }
      int total = 0;
      for (Future<Integer> future : executor.invokeAll(tasks)) {
        total += future.get();
      }
      assertEquals(total, 10);
    }
  }

}
