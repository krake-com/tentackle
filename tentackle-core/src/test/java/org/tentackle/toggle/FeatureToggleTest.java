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

package org.tentackle.toggle;

import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import org.tentackle.common.TentackleRuntimeException;
import org.tentackle.reflect.InterceptableFactory;
import org.tentackle.reflect.interceptable.LogItInterceptor;
import org.tentackle.toggle.billing.Billing;
import org.tentackle.toggle.billing.BillingImpl;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;
import static org.testng.Assert.fail;

/**
 * Tests the {@link FeatureToggle} interception.
 * <p>
 * The {@link DefaultFeatureProvider} of tentackle-core needs preferences.
 * Hence, all toggles of {@link BillingImpl} explicitly use the {@link InMemoryFeatureProvider}.
 *
 * @author harald
 */
@SuppressWarnings({ "missing-explicit-ctor", "exports" })
public class FeatureToggleTest {

  private static final String[] FEATURES = {
      "billingV2", "billingV3", "privateFeature", "inherited", "failing", "chained", "notLast", "missing"
  };

  private InMemoryFeatureProvider provider;
  private Billing billing;


  @BeforeMethod
  public void setUp() {
    provider = (InMemoryFeatureProvider) FeatureProviderFactory.getInstance().get(BillingImpl.PROVIDER);
    resetFeatures();
    billing = InterceptableFactory.getInstance().createInterceptable(Billing.class);
  }

  @AfterMethod(alwaysRun = true)
  public void tearDown() {
    // the provider is a singleton: don't leak state to other tests
    resetFeatures();
  }

  private void resetFeatures() {
    for (String feature : FEATURES) {
      provider.removeFeature(feature);
    }
  }


  @Test
  public void testToggleOnAndOff() {
    assertEquals(billing.createInvoices("Smith"), "default:Smith");
    provider.setFeature("billingV2", true);
    assertEquals(billing.createInvoices("Smith"), "v2:Smith");
    assertEquals(billing.createInvoices("Miller"), "v2:Miller");   // second invocation uses the method cache
    provider.setFeature("billingV2", false);
    assertEquals(billing.createInvoices("Smith"), "default:Smith");
    provider.setFeature("billingV2", true);
    provider.removeFeature("billingV2");
    assertEquals(billing.createInvoices("Smith"), "default:Smith");
  }

  @Test
  public void testToggleAppliesToAllInstances() {
    Billing other = InterceptableFactory.getInstance().createInterceptable(Billing.class);
    provider.setFeature("billingV2", true);
    assertEquals(billing.createInvoices("Smith"), "v2:Smith");
    assertEquals(other.createInvoices("Miller"), "v2:Miller");
  }

  @Test
  public void testMappedFeatureName() {
    assertEquals(billing.sendInvoices(), "default");
    provider.setFeature("billingV2", true);
    // same feature as createInvoices, but different implementation method
    assertEquals(billing.sendInvoices(), "send-v2");
    assertEquals(billing.createInvoices("Smith"), "v2:Smith");
  }

  @Test
  public void testMultipleFeatures() {
    assertEquals(billing.multi(), "default");
    provider.setFeature("billingV3", true);
    assertEquals(billing.multi(), "multi-v3");
    provider.setFeature("billingV2", true);
    assertEquals(billing.multi(), "multi-v2");    // the in-memory provider picks the first enabled feature
    provider.setFeature("billingV3", false);
    assertEquals(billing.multi(), "multi-v2");
    provider.setFeature("billingV2", false);
    assertEquals(billing.multi(), "default");
  }

  @Test
  public void testUnrelatedFeatureDoesNotToggle() {
    provider.setFeature("billingV3", true);
    assertEquals(billing.createInvoices("Smith"), "default:Smith");
    assertEquals(billing.sendInvoices(), "default");
  }

  @Test
  public void testPrivateFeatureMethod() {
    assertEquals(billing.privateFeature(), "default");
    provider.setFeature("privateFeature", true);
    assertEquals(billing.privateFeature(), "private");
  }

  @Test
  public void testInheritedFeatureMethod() {
    assertEquals(billing.inherited(), "default");
    provider.setFeature("inherited", true);
    assertEquals(billing.inherited(), "inherited");
  }

  @Test
  public void testFeatureThrowsException() {
    assertEquals(billing.failing(), "default");
    provider.setFeature("failing", true);
    IllegalStateException ex = expectThrows(IllegalStateException.class, () -> billing.failing());
    assertEquals(ex.getMessage(), "boom");
  }

  @Test
  public void testChainedAfterPublicInterceptor() {
    LogItInterceptor.lastResult = null;
    assertEquals(billing.chained(), "default");
    assertEquals(LogItInterceptor.lastResult, "default");
    provider.setFeature("chained", true);
    assertEquals(billing.chained(), "chained");
    assertEquals(LogItInterceptor.lastResult, "chained");
  }

  @Test
  public void testNotLastInterceptor() {
    TentackleRuntimeException ex = expectThrows(TentackleRuntimeException.class, () -> billing.notLast());
    assertTrue(ex.getMessage().contains("must be the last interceptor"), ex.getMessage());
  }

  @Test
  public void testMissingFeatureImplementation() {
    assertEquals(billing.missing(), "default");
    provider.setFeature("missing", true);
    // checked exception not declared by the interface method: may be wrapped by the proxy
    Throwable t = expectThrows(Throwable.class, () -> billing.missing());
    Throwable cause = t;
    while (cause != null && !(cause instanceof NoSuchMethodException)) {
      cause = cause.getCause();
    }
    if (cause == null) {
      fail("NoSuchMethodException expected, got " + t, t);
    }
    assertTrue(cause.getMessage().contains("@Feature(\"missing\")"), cause.getMessage());
  }

}
