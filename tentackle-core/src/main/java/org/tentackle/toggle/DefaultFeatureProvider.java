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

import org.tentackle.common.TentackleRuntimeException;
import org.tentackle.prefs.PersistedPreferences;

import java.util.prefs.BackingStoreException;

/**
 * The default feature provider.<br>
 * Backed by the {@link PersistedPreferences}.
 * <p>
 * The features and their values are read from the system preferences node of this package,
 * i.e. {@code /org/tentackle/toggle} (see {@link PersistedPreferences#systemNodeForPackage(Class)}).
 * Feature names and keys containing dots refer to sub nodes, similar to packages for classes:
 * the part after the last dot is the key, the dots before are path separators.
 * <pre>
 *   billingV2          &rarr; node /org/tentackle/toggle,           key billingV2
 *   billing.maxItems   &rarr; node /org/tentackle/toggle/billing,   key maxItems
 *   billing.v2.limit   &rarr; node /org/tentackle/toggle/billing/v2, key limit
 * </pre>
 * The provider is read-only: reading a key whose node does not exist yields the default value
 * without creating the node.
 * <p>
 * The context object is ignored. Applications that need context-aware evaluation
 * or a different location may extend this class and register it via {@link FeatureProviderService}.
 * Since the base node is determined for each request, changes to the preferences become effective
 * immediately, as far as supported by the {@link org.tentackle.prefs.PersistedPreferencesFactory}.
 */
@FeatureProviderService
public class DefaultFeatureProvider implements FeatureProvider {

  /**
   * A preferences node and the key within that node.
   *
   * @param node the node, null if the node does not exist
   * @param key the key within the node
   */
  protected record NodeKey(PersistedPreferences node, String key) {}


  /**
   * Creates the default feature provider.
   * <p>
   * Does not access the preferences, since providers are created when the
   * {@link FeatureProviderFactory} is initialized.
   */
  public DefaultFeatureProvider() {
    // see -Xlint:missing-explicit-ctor since Java 16
  }

  @Override
  public String evaluate(Object context, String... feature) {
    if (feature != null) {
      for (String f : feature) {
        if (f != null && getBoolean(context, f, false)) {
          return f;
        }
      }
    }
    return null;
  }

  @Override
  public String getString(Object context, String key, String def) {
    NodeKey nodeKey = resolve(context, key);
    return nodeKey.node() == null ? def : nodeKey.node().get(nodeKey.key(), def);
  }

  @Override
  public boolean getBoolean(Object context, String key, boolean def) {
    NodeKey nodeKey = resolve(context, key);
    return nodeKey.node() == null ? def : nodeKey.node().getBoolean(nodeKey.key(), def);
  }

  @Override
  public int getInt(Object context, String key, int def) {
    NodeKey nodeKey = resolve(context, key);
    return nodeKey.node() == null ? def : nodeKey.node().getInt(nodeKey.key(), def);
  }

  @Override
  public long getLong(Object context, String key, long def) {
    NodeKey nodeKey = resolve(context, key);
    return nodeKey.node() == null ? def : nodeKey.node().getLong(nodeKey.key(), def);
  }

  @Override
  public double getDouble(Object context, String key, double def) {
    NodeKey nodeKey = resolve(context, key);
    return nodeKey.node() == null ? def : nodeKey.node().getDouble(nodeKey.key(), def);
  }


  /**
   * Gets the base node holding the features.
   * <p>
   * The default implementation returns the system node of this package.
   *
   * @param context the context object, null if none
   * @return the base node, never null
   */
  protected PersistedPreferences getBaseNode(Object context) {
    return PersistedPreferences.systemNodeForPackage(DefaultFeatureProvider.class);
  }

  /**
   * Resolves a feature name or key to its preferences node and the key within that node.
   * <p>
   * Does not create missing nodes.
   *
   * @param context the context object, null if none
   * @param key the feature name or key
   * @return the node and key, the node is null if it does not exist
   * @throws TentackleRuntimeException if the backing store could not be accessed
   */
  protected NodeKey resolve(Object context, String key) {
    PersistedPreferences node = getBaseNode(context);
    int ndx = key.lastIndexOf('.');
    if (ndx >= 0) {
      String path = key.substring(0, ndx).replace('.', '/');
      key = key.substring(ndx + 1);
      try {
        node = node.nodeExists(path) ? node.node(path) : null;
      }
      catch (BackingStoreException bx) {
        throw new TentackleRuntimeException("cannot access feature node '" + path + "'", bx);
      }
    }
    return new NodeKey(node, key);
  }

}
