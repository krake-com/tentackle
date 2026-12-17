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
 * A very simple in-memory feature provider.<br>
 * Ignores the context.
 * <p>
 * Not the default provider, usually for testing only.
 */
@FeatureProviderService(InMemoryFeatureProvider.PROVIDER_NAME)
public class InMemoryFeatureProvider implements FeatureProvider {

  /**
   * The provider name.
   */
  public static final String PROVIDER_NAME = "memory";


  private final Map<String, Object> features;

  public InMemoryFeatureProvider() {
    features = new ConcurrentHashMap<>();
  }

  /**
   * Sets a feature value.
   *
   * @param feature the feature name
   * @param value the value
   */
  public void setFeature(String feature, Object value) {
    features.put(feature, value);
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
        Object value = features.get(f);
        if (value != null && toBoolean(value)) {
          return f;
        }
      }
    }
    return null;
  }

  @Override
  public String getString(Object context, String key, String def) {
    Object value = features.getOrDefault(key, def);
    return value != null ? value.toString() : def;
  }

  @Override
  public boolean getBoolean(Object context, String key, boolean def) {
    Object value = features.get(key);
    return value == null ? def : toBoolean(value);
  }

  @Override
  public int getInt(Object context, String key, int def) {
    Object value = features.getOrDefault(key, def);
    if (value instanceof Integer intValue) {
      return intValue;
    }
    return value == null ? def : Integer.parseInt(value.toString());
  }

  @Override
  public long getLong(Object context, String key, long def) {
    Object value = features.getOrDefault(key, def);
    if (value instanceof Long longValue) {
      return longValue;
    }
    return value == null ? def : Long.parseLong(value.toString());
  }

  @Override
  public double getDouble(Object context, String key, double def) {
    Object value = features.getOrDefault(key, def);
    if (value instanceof Double doubleValue) {
      return doubleValue;
    }
    return value == null ? def : Double.parseDouble(value.toString());
  }


  /**
   * Converts a non-null value to a boolean.<br>
   * Strings are parsed via {@link Boolean#parseBoolean(String)}.
   *
   * @param value the value, never null
   * @return the boolean value
   */
  private static boolean toBoolean(Object value) {
    if (value instanceof Boolean booleanValue) {
      return booleanValue;
    }
    return Boolean.parseBoolean(value.toString());
  }

}
