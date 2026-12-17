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

import org.tentackle.reflect.InterceptionService;
import org.tentackle.toggle.Feature;
import org.tentackle.toggle.FeatureToggle;

/**
 * Billing implementation with feature toggles.
 * <p>
 * Since the {@link org.tentackle.toggle.DefaultFeatureProvider} is backed by the preferences,
 * all toggles explicitly refer to the {@link org.tentackle.toggle.InMemoryFeatureProvider}.
 *
 * @author harald
 */
@InterceptionService(Billing.class)
public class BillingImpl extends AbstractBillingImpl implements Billing {

  /**
   * The name of the feature provider used by all toggles.
   */
  public static final String PROVIDER = "memory";


  /**
   * Creates the implementation.
   *
   * @param billing the interceptable proxy
   */
  public BillingImpl(Billing billing) {
    // the proxy is not needed
  }


  @Override
  @FeatureToggle(value = "billingV2", provider = PROVIDER)
  public String createInvoices(String customer) {
    return "default:" + customer;
  }

  @Feature("billingV2")
  public String createInvoicesV2(String customer) {
    return "v2:" + customer;
  }


  @Override
  @FeatureToggle(value = "billingV2:sendV2", provider = PROVIDER)
  public String sendInvoices() {
    return "default";
  }

  @Feature("sendV2")
  public String sendInvoicesV2() {
    return "send-v2";
  }


  @Override
  @FeatureToggle(value = { "billingV2:multiV2", "billingV3:multiV3" }, provider = PROVIDER)
  public String multi() {
    return "default";
  }

  @Feature("multiV2")
  public String multiV2() {
    return "multi-v2";
  }

  @Feature("multiV3")
  public String multiV3() {
    return "multi-v3";
  }


  @Override
  @FeatureToggle(value = "privateFeature", provider = PROVIDER)
  public String privateFeature() {
    return "default";
  }

  @Feature("privateFeature")
  private String privateFeatureImpl() {
    return "private";
  }


  @Override
  @FeatureToggle(value = "inherited", provider = PROVIDER)
  public String inherited() {
    return "default";
  }


  @Override
  @FeatureToggle(value = "failing", provider = PROVIDER)
  public String failing() {
    return "default";
  }

  @Feature("failing")
  public String failingFeature() {
    throw new IllegalStateException("boom");
  }


  @Override
  @FeatureToggle(value = "chained", provider = PROVIDER)
  public String chained() {
    return "default";
  }

  @Feature("chained")
  public String chainedFeature() {
    return "chained";
  }


  @Override
  @FeatureToggle(value = "notLast", provider = PROVIDER)
  @Trace
  public String notLast() {
    return "default";
  }


  @Override
  @FeatureToggle(value = "missing", provider = PROVIDER)
  public String missing() {
    return "default";
  }

}
