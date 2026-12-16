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

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A very simple in-memory feature provider.
 * <p>
 * Not the default provider, usually for testing only.
 */
@FeatureProviderService("memory")
public class InMemoryFeatureProvider implements FeatureProvider {

  private final Map<String, Boolean> features;

  public InMemoryFeatureProvider() {
    features = new ConcurrentHashMap<>();
  }

  /**
   * Sets a feature.
   *
   * @param feature the feature name
   * @param enabled true if enabled, false if disabled
   */
  public void setFeature(String feature, boolean enabled) {
    features.put(feature, enabled);
  }

  /**
   * Removes a feature.
   *
   * @param feature the feature name
   */
  public void removeFeature(String feature) {
    features.remove(feature);
  }

  @Override
  public String evaluate(Object context, String... feature) {
    if (feature != null) {
      for (String f : feature) {
        if (Boolean.TRUE.equals(features.get(f))) {
          return f;
        }
      }
    }
    return null;
  }

}
