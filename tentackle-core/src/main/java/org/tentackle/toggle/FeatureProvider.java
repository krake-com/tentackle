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

package org.tentackle.toggle;

/**
 * The feature provider.
 * <p>
 * Feature providers evaluate feature requests. A request can
 * contain more than one feature name. The evaluation returns the
 * enabled feature, or null if none is enabled.
 * <p>
 * The context object is optional, but usually refers to the PDO
 * or the Operation domain implementation.
 * <p>
 * Feature providers are singletons and must be threadsafe.
 * <p>
 * Feature providers must be annotated with {@link FeatureProviderService}
 * to be discovered by the {@link FeatureProviderFactory}.
 */
public interface FeatureProvider {

  /**
   * Evaluates a feature request.
   *
   * @param context the context object, null if none
   * @param feature the feature name(s)
   * @return the enabled feature, null if disabled
   */
  String evaluate(Object context, String... feature);

}
