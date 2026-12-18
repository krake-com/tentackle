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

import org.tentackle.reflect.Interceptable;

/**
 * Interceptable with a feature toggle.
 */
public interface Greeter extends Interceptable {

  /**
   * Sets the tenant.
   *
   * @param tenant the tenant name
   */
  void setTenant(String tenant);

  /**
   * The toggled method.
   *
   * @param name the name
   * @return the greeting
   */
  String greet(String name);

}
