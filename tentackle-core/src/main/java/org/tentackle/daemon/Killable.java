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

package org.tentackle.daemon;

/**
 * A thread that may be killed.
 *
 * @author harald
 */
public interface Killable {

  /**
   * Kills this thread.<br>
   * Involves cleaning up any resources.
   * <p>
   * A {@link DaemonSupervisor} invokes this method from its own thread, which must not be blocked for long.
   * Hence, the method should not wait indefinitely for the thread to terminate. A thread blocked in I/O
   * should rather be released by closing its resources hard, for example via
   * {@link org.tentackle.trip.Transport#abort()}, and may terminate later.
   */
  void kill();

  /**
   * Returns whether thread has been killed.<br>
   * This doesn't necessarily mean that it's not alive anymore.
   * It just means that the {@link #kill()} method has been invoked.
   *
   * @return true if killed
   */
  boolean isKilled();

}
