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

package org.tentackle.openfeature;

import org.tentackle.log.Logger;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

/**
 * Records the log messages of the {@link OpenFeatureProvider}.
 */
class LogRecorder extends Handler {

  private final java.util.logging.Logger logger =
      (java.util.logging.Logger) Logger.get(OpenFeatureProvider.class).getLoggerImpl();
  private final List<LogRecord> records = new CopyOnWriteArrayList<>();

  LogRecorder(Level level) {
    logger.setLevel(level);
    logger.setUseParentHandlers(false);
    logger.addHandler(this);
  }

  @Override
  public void publish(LogRecord record) {
    records.add(record);
  }

  @Override
  public void flush() {
    // nothing to flush
  }

  @Override
  public void close() {
    logger.removeHandler(this);
    logger.setUseParentHandlers(true);
    logger.setLevel(null);
  }

  /**
   * Gets the recorded messages except those about the events of the OpenFeature provider,
   * which are logged asynchronously.
   *
   * @return level and message
   */
  List<String> messages() {
    return records.stream().filter(r -> !isEvent(r)).map(r -> r.getLevel() + " " + r.getMessage()).toList();
  }

  /**
   * Gets the messages about the events of the OpenFeature provider.
   *
   * @return level and message
   */
  List<String> events() {
    return records.stream().filter(LogRecorder::isEvent).map(r -> r.getLevel() + " " + r.getMessage()).toList();
  }

  /**
   * Gets the recorded throwables.
   *
   * @return the throwables
   */
  List<Throwable> throwables() {
    return records.stream().map(LogRecord::getThrown).filter(t -> t != null).toList();
  }

  private static boolean isEvent(LogRecord logRecord) {
    return logRecord.getMessage().matches("OpenFeature provider( '.*')?: .*");
  }

}
