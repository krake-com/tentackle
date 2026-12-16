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

import org.tentackle.common.Service;
import org.tentackle.common.ServiceFactory;
import org.tentackle.common.ServiceFinder;
import org.tentackle.common.StringHelper;
import org.tentackle.common.TentackleRuntimeException;
import org.tentackle.log.Logger;

import java.lang.reflect.InvocationTargetException;
import java.util.HashMap;
import java.util.Map;

/**
 * The default feature provider factory.
 */
@Service(FeatureProviderFactory.class)
public class DefaultFeatureProviderFactory implements FeatureProviderFactory {

  private static final Logger LOGGER = Logger.get(DefaultFeatureProviderFactory.class);

  /**
   * Maps the provider names to the providers.
   */
  private final HashMap<String, FeatureProvider> providerMap = new HashMap<>();

  /**
   * Creates the factory.
   */
  public DefaultFeatureProviderFactory() {
    ServiceFinder finder = ServiceFactory.getServiceFinder();

    for (Map.Entry<String,String> entry: finder.createNameMap(FeatureProvider.class.getName()).entrySet()) {
      String providerName = StringHelper.stripEnclosingDoubleQuotes(entry.getKey());
      try {
        Class<?> providerClass = Class.forName(entry.getValue());
        Object object = providerClass.getConstructor().newInstance();
        if (object instanceof FeatureProvider featureProvider) {
          providerMap.putIfAbsent(providerName, featureProvider);
        }
        else {
          LOGGER.severe(providerClass + " is not a FeatureProvider");
        }
      }
      catch (ClassNotFoundException | NoSuchMethodException | InstantiationException | IllegalAccessException | InvocationTargetException e) {
        LOGGER.severe("cannot instantiate feature provider", e);
      }
    }
  }


  @Override
  public FeatureProvider get(String name) {
    FeatureProvider provider = providerMap.get(name);
    if (provider == null) {
      throw new TentackleRuntimeException("no feature provider found for '" + name + "'");
    }
    return provider;
  }

}
