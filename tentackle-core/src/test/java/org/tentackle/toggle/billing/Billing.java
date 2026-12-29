/*
 * Tentackle - https://tentackle.org.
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

package org.tentackle.toggle.billing;

import org.tentackle.reflect.Interceptable;
import org.tentackle.reflect.interceptable.LogIt;

/**
 * Interceptable to test feature toggles.
 * <p>
 * The feature toggles are applied to the implementation {@link BillingImpl}.
 *
 * @author harald
 */
public interface Billing extends Interceptable {

  /**
   * Toggle with a single feature and an argument.
   *
   * @param customer the customer
   * @return "default:" or "v2:" followed by the customer
   */
  String createInvoices(String customer);

  /**
   * Toggle with a mapped feature implementation name.
   *
   * @return "default" or "send-v2"
   */
  String sendInvoices();

  /**
   * Toggle with more than one feature.
   *
   * @return "default", "multi-v2" or "multi-v3"
   */
  String multi();

  /**
   * Toggle redirecting to a private feature method.
   *
   * @return "default" or "private"
   */
  String privateFeature();

  /**
   * Toggle redirecting to a feature method declared in the superclass.
   *
   * @return "default" or "inherited"
   */
  String inherited();

  /**
   * Toggle redirecting to a feature method throwing an exception.
   *
   * @return "default"
   */
  String failing();

  /**
   * Toggle chained after a public interceptor.
   *
   * @return "default" or "chained"
   */
  @LogIt
  String chained();

  /**
   * Toggle that is not the last interceptor in the chain.
   *
   * @return never returns
   */
  String notLast();

  /**
   * Toggle without a feature implementation.
   *
   * @return "default"
   */
  String missing();

}
