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

import org.tentackle.common.ServiceFactory;


interface FeatureProviderFactoryHolder {
  FeatureProviderFactory INSTANCE = ServiceFactory.createService(FeatureProviderFactory.class, DefaultFeatureProviderFactory.class);
}


/**
 * Feature provider factory.
 */
public interface FeatureProviderFactory {

  /**
   * The singleton.
   *
   * @return the singleton
   */
  static FeatureProviderFactory getInstance() {
    return FeatureProviderFactoryHolder.INSTANCE;
  }


  /**
   * Gets the feature provider singleton for the given name.
   * <p>
   * Throws {@link org.tentackle.common.TentackleRuntimeException} if no provider is found.
   *
   * @param name the name, empty string for the default provider
   * @return the feature provider, never null
   */
  FeatureProvider get(String name);

}
