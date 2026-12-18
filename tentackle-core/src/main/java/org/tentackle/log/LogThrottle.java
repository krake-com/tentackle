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

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Throttles log messages that could otherwise flood the log.
 * <p>
 * Within each {@link #setInterval(long) interval}, at most {@link #setMaxMessages(int) maxMessages} are logged.
 * The first message of a later interval is preceded by a summary of how many were suppressed.
 * <pre>{@code
 *   private static final LogThrottle THROTTLE = new LogThrottle("broken sensors", 10, 60000);
 *   ...
 *   if (THROTTLE.isLoggable(LOGGER, Level.WARNING)) {
 *     LOGGER.warning("sensor {0} is broken", sensor);
 *   }
 * }</pre>
 * Optionally, messages are throttled per key, so that a frequent message doesn't suppress the others:
 * <pre>
 *   if (THROTTLE.isLoggable(LOGGER, Level.WARNING, sensor.getId())) ...
 * </pre>
 * Each key gets its own limit and is kept for the lifetime of the throttle. Thus, keys must be immutable
 * and provide {@link Object#equals(Object)} and {@link Object#hashCode()}. The number of keys is limited to
 * {@link #MAX_KEYS}. Any further keys share a single limit. However, if a peer can choose the keys, don't
 * use them at all: the keys would multiply the limit.
 * <p>
 * Throttles are threadsafe.
 */
public final class LogThrottle {

  /** Maximum number of keys with a limit of their own. */
  public static final int MAX_KEYS = 1000;

  /** Messages counted for a key. */
  private static final class Counter {
    private boolean started;        // true if first interval started
    private long intervalStart;     // start of the current interval
    private int logged;             // messages logged in the current interval
    private long suppressed;        // messages suppressed in the current interval
  }


  private final String topic;
  private final LongSupplier clock;
  private final Counter sharedCounter = new Counter();      // for messages without a key or if there are too many keys
  private final ConcurrentHashMap<Object, Counter> counters = new ConcurrentHashMap<>();

  private volatile int maxMessages;
  private volatile long interval;


  /**
   * Creates a throttle.
   *
   * @param topic what the messages are about, used in the summary of the suppressed messages
   * @param maxMessages the maximum number of messages per interval, 0 to log all
   * @param interval the interval in milliseconds, 0 to log all
   */
  public LogThrottle(String topic, int maxMessages, long interval) {
    this(topic, maxMessages, interval, System::currentTimeMillis);
  }

  /**
   * Creates a throttle with a given clock.<br>
   * Usually for tests only.
   *
   * @param topic what the messages are about, used in the summary of the suppressed messages
   * @param maxMessages the maximum number of messages per interval, 0 to log all
   * @param interval the interval in milliseconds, 0 to log all
   * @param clock the clock in milliseconds
   */
  public LogThrottle(String topic, int maxMessages, long interval, LongSupplier clock) {
    this.topic = Objects.requireNonNull(topic, "topic");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.maxMessages = maxMessages;
    this.interval = interval;
  }


  /**
   * Returns whether the next message may be logged.<br>
   * Counts the message as logged if so, as suppressed otherwise.
   *
   * @param logger the logger the message will be logged to
   * @param level the level of the message
   * @return true if the message may be logged, false if suppressed or the logger doesn't log this level
   */
  public boolean isLoggable(Logger logger, Logger.Level level) {
    return isLoggable(logger, level, null);
  }

  /**
   * Returns whether the next message for the given key may be logged.<br>
   * Counts the message as logged if so, as suppressed otherwise.
   *
   * @param logger the logger the message will be logged to
   * @param level the level of the message
   * @param key the key, null if none
   * @return true if the message may be logged, false if suppressed or the logger doesn't log this level
   */
  public boolean isLoggable(Logger logger, Logger.Level level, Object key) {
    if (!logger.isLoggable(level)) {
      return false;
    }
    int max = maxMessages;
    long intervalMillis = interval;
    if (max <= 0 || intervalMillis <= 0) {
      return true;
    }

    long suppressedBefore = 0;
    boolean loggable;
    Counter counter = getCounter(key);
    synchronized (counter) {
      long now = clock.getAsLong();
      if (!counter.started || now - counter.intervalStart >= intervalMillis) {
        suppressedBefore = counter.suppressed;
        counter.started = true;
        counter.intervalStart = now;
        counter.logged = 0;
        counter.suppressed = 0;
      }
      loggable = counter.logged < max;
      if (loggable) {
        counter.logged++;
      }
      else {
        counter.suppressed++;
      }
    }

    if (suppressedBefore > 0) {
      if (counter == sharedCounter) {
        logger.log(level, "{0} more messages about {1} suppressed in {2} ms",
                   suppressedBefore, topic, intervalMillis);
      }
      else {
        logger.log(level, "{0} more messages about {1} ({2}) suppressed in {3} ms",
                   suppressedBefore, topic, key, intervalMillis);
      }
    }
    return loggable;
  }

  /**
   * Gets the topic.
   *
   * @return what the messages are about
   */
  public String getTopic() {
    return topic;
  }

  /**
   * Sets the maximum number of messages logged per interval.
   *
   * @param maxMessages the maximum number, 0 to log all
   */
  public void setMaxMessages(int maxMessages) {
    this.maxMessages = maxMessages;
  }

  /**
   * Gets the maximum number of messages logged per interval.
   *
   * @return the maximum number, 0 if all are logged
   */
  public int getMaxMessages() {
    return maxMessages;
  }

  /**
   * Sets the interval.
   *
   * @param interval the interval in milliseconds, 0 to log all
   */
  public void setInterval(long interval) {
    this.interval = interval;
  }

  /**
   * Gets the interval.
   *
   * @return the interval in milliseconds, 0 if all messages are logged
   */
  public long getInterval() {
    return interval;
  }


  /**
   * Gets the counter for a key.
   *
   * @param key the key, null if none
   * @return the counter, never null
   */
  private Counter getCounter(Object key) {
    if (key == null) {
      return sharedCounter;
    }
    Counter counter = counters.get(key);
    if (counter == null) {
      if (counters.size() >= MAX_KEYS) {    // concurrent threads may slightly exceed the limit, which doesn't matter
        return sharedCounter;
      }
      counter = counters.computeIfAbsent(key, _ -> new Counter());
    }
    return counter;
  }

}
