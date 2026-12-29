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

import org.tentackle.prefs.PersistedPreferences;
import org.tentackle.prefs.TestPreferencesFactory;

import java.util.prefs.BackingStoreException;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/**
 * Tests the {@link DefaultFeatureProvider}.
 * <p>
 * Runs against the in-memory {@link TestPreferencesFactory} registered as the
 * {@link org.tentackle.prefs.PersistedPreferencesFactory}.
 *
 * @author harald
 */
@SuppressWarnings({ "missing-explicit-ctor", "exports" })
public class DefaultFeatureProviderTest {

  private DefaultFeatureProvider provider;
  private PersistedPreferences base;

  @BeforeMethod
  public void setUp() {
    TestPreferencesFactory.resetBackingStore();
    provider = (DefaultFeatureProvider) FeatureProviderFactory.getInstance().get("");
    base = PersistedPreferences.systemNodeForPackage(DefaultFeatureProvider.class);
  }

  @AfterMethod
  public void tearDown() {
    TestPreferencesFactory.resetBackingStore();
  }

  @Test
  public void testBaseNode() {
    assertEquals(base.absolutePath(), "/org/tentackle/toggle");
    assertFalse(base.isUserNode());
  }

  @Test
  public void testEvaluate() {
    assertNull(provider.evaluate(null, "billingV2"));
    base.putBoolean("billingV2", true);
    assertEquals(provider.evaluate(null, "billingV2"), "billingV2");
    base.putBoolean("billingV2", false);
    assertNull(provider.evaluate(null, "billingV2"));
    base.put("billingV2", "nonsense");
    assertNull(provider.evaluate(null, "billingV2"));
  }

  @Test
  public void testEvaluateFirstEnabled() {
    base.putBoolean("billingV3", true);
    assertEquals(provider.evaluate(null, "billingV2", "billingV3"), "billingV3");
    base.putBoolean("billingV2", true);
    assertEquals(provider.evaluate(null, "billingV2", "billingV3"), "billingV2");
    assertNull(provider.evaluate(null));
    assertNull(provider.evaluate(null, (String[]) null));
    assertNull(provider.evaluate(null, (String) null));
  }

  @Test
  public void testEvaluateSubNode() {
    base.node("billing").putBoolean("v2", true);
    assertEquals(provider.evaluate(null, "billing.v2"), "billing.v2");
    assertNull(provider.evaluate(null, "v2"));
  }

  @Test
  public void testSubNodes() {
    base.node("billing").putInt("maxItems", 10);
    base.node("billing/v2").put("label", "Billing V2");
    base.putInt("maxItems", 5);

    assertEquals(provider.getInt(null, "billing.maxItems", 0), 10);
    assertEquals(provider.getInt(null, "maxItems", 0), 5);
    assertEquals(provider.getString(null, "billing.v2.label", null), "Billing V2");
    assertNull(provider.getString(null, "billing.label", null));
    assertNull(provider.getString(null, "billing.v2", null));   // a node, not a key
  }

  @Test
  public void testTypedValues() {
    PersistedPreferences billing = base.node("billing");
    billing.put("name", "invoice");
    billing.putBoolean("enabled", true);
    billing.putInt("count", 42);
    billing.putLong("big", 1234567890123L);
    billing.putDouble("rate", 1.5);

    assertEquals(provider.getString(null, "billing.name", "x"), "invoice");
    assertTrue(provider.getBoolean(null, "billing.enabled", false));
    assertEquals(provider.getInt(null, "billing.count", 0), 42);
    assertEquals(provider.getLong(null, "billing.big", 0L), 1234567890123L);
    assertEquals(provider.getDouble(null, "billing.rate", 0.0), 1.5);
  }

  @Test
  public void testDefaults() {
    base.node("billing").put("bad", "nonsense");

    // missing keys in an existing node
    assertEquals(provider.getString(null, "billing.missing", "def"), "def");
    assertTrue(provider.getBoolean(null, "billing.missing", true));
    assertEquals(provider.getInt(null, "billing.missing", 7), 7);
    assertEquals(provider.getLong(null, "billing.missing", 7L), 7L);
    assertEquals(provider.getDouble(null, "billing.missing", 7.0), 7.0);

    // missing node
    assertEquals(provider.getString(null, "nope.missing", "def"), "def");
    assertFalse(provider.getBoolean(null, "nope.missing", false));
    assertEquals(provider.getInt(null, "nope.missing", 8), 8);
    assertEquals(provider.getLong(null, "nope.missing", 8L), 8L);
    assertEquals(provider.getDouble(null, "nope.missing", 8.0), 8.0);

    // unparsable values
    assertTrue(provider.getBoolean(null, "billing.bad", true));
    assertEquals(provider.getInt(null, "billing.bad", 9), 9);
    assertEquals(provider.getLong(null, "billing.bad", 9L), 9L);
    assertEquals(provider.getDouble(null, "billing.bad", 9.0), 9.0);
  }

  @Test
  public void testReadDoesNotCreateNodes() throws BackingStoreException {
    assertEquals(provider.getString(null, "x.y.z", "def"), "def");
    assertNull(provider.evaluate(null, "x.y"));
    assertFalse(base.nodeExists("x"));
  }

}
