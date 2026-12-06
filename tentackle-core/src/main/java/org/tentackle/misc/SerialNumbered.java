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

package org.tentackle.misc;

import org.tentackle.reflect.NotInterceptable;

/**
 * Identifiable providing a serial number.
 * <p>
 * The serial may express a unique serial number or
 * a version or a sequence or whatever takes a long integer.
 *
 * @author harald
 */
public interface SerialNumbered extends Identifiable {

  /**
   * Gets the serial.
   *
   * @return the serial
   */
  @NotInterceptable
  long getSerial();

  /**
   * Returns whether this object is virgin, i.e. has no valid serial yet.
   *
   * @return true if virgin object without a valid serial
   */
  @NotInterceptable
  boolean isVirgin();

}
