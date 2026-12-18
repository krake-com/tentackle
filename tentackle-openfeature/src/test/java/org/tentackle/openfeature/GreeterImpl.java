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

import org.tentackle.reflect.InterceptionService;
import org.tentackle.toggle.Feature;
import org.tentackle.toggle.FeatureToggle;

/**
 * Implementation with a feature toggle evaluated by OpenFeature.
 */
@InterceptionService(Greeter.class)
public class GreeterImpl implements Greeter {

  private String tenant;

  /**
   * Creates the implementation.
   *
   * @param greeter the interceptable proxy
   */
  public GreeterImpl(Greeter greeter) {
    // the proxy is not needed
  }

  @Override
  public void setTenant(String tenant) {
    this.tenant = tenant;
  }

  /**
   * Gets the tenant.
   *
   * @return the tenant name
   */
  public String getTenant() {
    return tenant;
  }

  @Override
  @FeatureToggle(value = "greetingV2", provider = OpenFeatureProvider.PROVIDER_NAME)
  public String greet(String name) {
    return "Hello " + name;
  }

  @Feature("greetingV2")
  private String greetV2(String name) {
    return "Hi " + name;
  }

}
