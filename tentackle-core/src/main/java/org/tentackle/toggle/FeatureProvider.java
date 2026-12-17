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
 * Furthermore, feature providers can provide configuration values
 * for keys that are related to their features. This is deliberately
 * a subset of {@code PersistedPreferences} and {@code dev.openfeature.sdk.Features}.
 * <p>
 * Feature names or keys are strings and must not contain a colon.
 * A dot usually indicates a hierarchical structure, for example,
 * a value related to a feature.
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

  /**
   * Gets the string value for a key.<br>
   * This method can also be used to test whether a feature or key exists
   * by checking whether the returned value is null with {@code def == null}.
   *
   * @param context the context object, null if none
   * @param key the key
   * @param def the default value
   * @return the value, or the default value if not found
   */
  String getString(Object context, String key, String def);

  /**
   * Gets the boolean value for a key.
   * <p>
   * If the key is a feature name, the value is true if the enabled feature is enabled.
   *
   * @param context the context object, null if none
   * @param key the key
   * @param def the default value
   * @return the value, or the default value if not found
   */
  boolean getBoolean(Object context, String key, boolean def);

  /**
   * Gets the integer value for a key.
   *
   * @param context the context object, null if none
   * @param key the key
   * @param def the default value
   * @return the value, or the default value if not found
   */
  int getInt(Object context, String key, int def);

  /**
   * Gets the long value for a key.
   *
   * @param context the context object, null if none
   * @param key the key
   * @param def the default value
   * @return the value, or the default value if not found
   */
  long getLong(Object context, String key, long def);

  /**
   * Gets the double value for a key.
   *
   * @param context the context object, null if none
   * @param key the key
   * @param def the default value
   * @return the value, or the default value if not found
   */
  double getDouble(Object context, String key, double def);


  /**
   * Gets the default feature provider.
   *
   * @return the feature provider
   */
  static FeatureProvider get() {
    return FeatureProviderFactory.getInstance().get("");
  }

}
