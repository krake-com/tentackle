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
import static org.testng.Assert.assertNull;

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

}
