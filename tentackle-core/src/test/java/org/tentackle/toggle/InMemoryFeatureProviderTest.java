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

import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

/**
 * Tests the {@link InMemoryFeatureProvider} standalone, i.e. without interceptables.
 *
 * @author harald
 */
@SuppressWarnings("missing-explicit-ctor")
public class InMemoryFeatureProviderTest {

  @Test
  public void testUnknownFeature() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    assertNull(provider.evaluate(null, "unknown"));
  }

  @Test
  public void testEnabledAndDisabled() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    provider.setFeature("blah", true);
    assertEquals(provider.evaluate(null, "blah"), "blah");
    provider.setFeature("blah", false);
    assertNull(provider.evaluate(null, "blah"));
  }

  @Test
  public void testEnabledAndDisabledFromString() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    provider.setFeature("blah", "true");
    assertEquals(provider.evaluate(null, "blah"), "blah");
    provider.setFeature("blah", "TRUE");    // case-insensitive
    assertEquals(provider.evaluate(null, "blah"), "blah");
    provider.setFeature("blah", "false");
    assertNull(provider.evaluate(null, "blah"));
    provider.setFeature("blah", "yes");     // anything but "true" is disabled
    assertNull(provider.evaluate(null, "blah"));
    provider.setFeature("a", "false");
    provider.setFeature("b", "true");
    assertEquals(provider.evaluate(null, "a", "b"), "b");
  }

  @Test
  public void testRemoveFeature() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    provider.setFeature("blah", true);
    provider.removeFeature("blah");
    assertNull(provider.evaluate(null, "blah"));
    provider.removeFeature("unknown");    // no exception
  }

  @Test
  public void testFirstEnabledWins() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    provider.setFeature("a", false);
    provider.setFeature("b", true);
    provider.setFeature("c", true);
    assertEquals(provider.evaluate(null, "a", "b", "c"), "b");
    assertEquals(provider.evaluate(null, "c", "b"), "c");
    assertEquals(provider.evaluate(null, "x", "a", "c"), "c");
    assertNull(provider.evaluate(null, "a", "x"));
  }

  @Test
  public void testContextIsIgnored() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    provider.setFeature("blah", true);
    assertEquals(provider.evaluate(new Object(), "blah"), "blah");
  }

  @Test
  public void testNoFeatures() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    provider.setFeature("blah", true);
    assertNull(provider.evaluate(null));
    assertNull(provider.evaluate(null, (String[]) null));
  }

  @Test
  public void testGetString() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    assertEquals(provider.getString(null, "blah.text", "def"), "def");
    assertNull(provider.getString(null, "blah.text", null));
    provider.setFeature("blah.text", "hello");
    assertEquals(provider.getString(null, "blah.text", "def"), "hello");
    assertEquals(provider.getString(new Object(), "blah.text", "def"), "hello");
    provider.setFeature("blah.number", 42);
    assertEquals(provider.getString(null, "blah.number", "def"), "42");    // non-strings are converted
    provider.setFeature("blah", true);
    assertEquals(provider.getString(null, "blah", "def"), "true");
    provider.removeFeature("blah.text");
    assertEquals(provider.getString(null, "blah.text", "def"), "def");
  }

  @Test
  public void testGetBoolean() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    assertTrue(provider.getBoolean(null, "blah", true));
    assertFalse(provider.getBoolean(null, "blah", false));
    provider.setFeature("blah", true);
    assertTrue(provider.getBoolean(null, "blah", false));
    assertTrue(provider.getBoolean(new Object(), "blah", false));
    provider.setFeature("blah", false);
    assertFalse(provider.getBoolean(null, "blah", true));     // explicit value overrides the default
    provider.removeFeature("blah");
    assertTrue(provider.getBoolean(null, "blah", true));
  }

  @Test
  public void testGetBooleanFromString() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    provider.setFeature("blah.flag", "true");
    assertTrue(provider.getBoolean(null, "blah.flag", false));
    provider.setFeature("blah.flag", "TRUE");     // case-insensitive
    assertTrue(provider.getBoolean(null, "blah.flag", false));
    provider.setFeature("blah.flag", "false");
    assertFalse(provider.getBoolean(null, "blah.flag", true));
    provider.setFeature("blah.flag", "yes");      // anything but "true" is false
    assertFalse(provider.getBoolean(null, "blah.flag", true));
  }

  @Test
  public void testGetBooleanMatchesEvaluate() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    provider.setFeature("on", true);
    provider.setFeature("off", false);
    assertEquals(provider.getBoolean(null, "on", false), provider.evaluate(null, "on") != null);
    assertEquals(provider.getBoolean(null, "off", true), provider.evaluate(null, "off") != null);
    provider.setFeature("strOn", "true");
    provider.setFeature("strOff", "false");
    assertEquals(provider.getBoolean(null, "strOn", false), provider.evaluate(null, "strOn") != null);
    assertEquals(provider.getBoolean(null, "strOff", true), provider.evaluate(null, "strOff") != null);
  }

  @Test
  public void testGetInt() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    assertEquals(provider.getInt(null, "blah.count", 7), 7);
    provider.setFeature("blah.count", 42);
    assertEquals(provider.getInt(null, "blah.count", 7), 42);
    assertEquals(provider.getInt(new Object(), "blah.count", 7), 42);
    provider.setFeature("blah.count", "-13");    // parsed from string
    assertEquals(provider.getInt(null, "blah.count", 7), -13);
    provider.setFeature("blah.count", 99L);      // other numbers are converted
    assertEquals(provider.getInt(null, "blah.count", 7), 99);
    provider.removeFeature("blah.count");
    assertEquals(provider.getInt(null, "blah.count", 7), 7);
  }

  @Test
  public void testGetLong() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    assertEquals(provider.getLong(null, "blah.size", 7L), 7L);
    provider.setFeature("blah.size", Long.MAX_VALUE);
    assertEquals(provider.getLong(null, "blah.size", 7L), Long.MAX_VALUE);
    assertEquals(provider.getLong(new Object(), "blah.size", 7L), Long.MAX_VALUE);
    provider.setFeature("blah.size", "-9876543210");
    assertEquals(provider.getLong(null, "blah.size", 7L), -9876543210L);
    provider.setFeature("blah.size", 42);        // integers are converted
    assertEquals(provider.getLong(null, "blah.size", 7L), 42L);
    provider.removeFeature("blah.size");
    assertEquals(provider.getLong(null, "blah.size", 7L), 7L);
  }

  @Test
  public void testGetDouble() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    assertEquals(provider.getDouble(null, "blah.ratio", 0.5), 0.5);
    provider.setFeature("blah.ratio", 3.25);
    assertEquals(provider.getDouble(null, "blah.ratio", 0.5), 3.25);
    assertEquals(provider.getDouble(new Object(), "blah.ratio", 0.5), 3.25);
    provider.setFeature("blah.ratio", "-1.5e3");
    assertEquals(provider.getDouble(null, "blah.ratio", 0.5), -1500.0);
    provider.setFeature("blah.ratio", 42);       // integers are converted
    assertEquals(provider.getDouble(null, "blah.ratio", 0.5), 42.0);
    provider.removeFeature("blah.ratio");
    assertEquals(provider.getDouble(null, "blah.ratio", 0.5), 0.5);
  }

  @Test
  public void testMalformedNumbers() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    provider.setFeature("blah.value", "not a number");
    assertThrows(NumberFormatException.class, () -> provider.getInt(null, "blah.value", 0));
    assertThrows(NumberFormatException.class, () -> provider.getLong(null, "blah.value", 0L));
    assertThrows(NumberFormatException.class, () -> provider.getDouble(null, "blah.value", 0.0));
  }

  @Test
  public void testFeatureAndRelatedValues() {
    InMemoryFeatureProvider provider = new InMemoryFeatureProvider();
    provider.setFeature("billing", true);
    provider.setFeature("billing.currency", "EUR");
    provider.setFeature("billing.maxItems", 100);
    assertEquals(provider.evaluate(null, "billing"), "billing");
    assertEquals(provider.getString(null, "billing.currency", null), "EUR");
    assertEquals(provider.getInt(null, "billing.maxItems", 0), 100);
    assertNull(provider.evaluate(null, "billing.currency"));       // values are not enabled features
    assertNull(provider.evaluate(null, "billing.maxItems"));
  }

}
