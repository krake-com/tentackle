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

import org.tentackle.common.TentackleRuntimeException;

import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

/**
 * Tests the {@link FeatureProviderFactory}.
 * <p>
 * tentackle-core provides the {@link DefaultFeatureProvider} and the {@link InMemoryFeatureProvider}
 * named "memory".
 *
 * @author harald
 */
@SuppressWarnings("missing-explicit-ctor")
public class FeatureProviderFactoryTest {

  @Test
  public void testSingleton() {
    FeatureProviderFactory factory = FeatureProviderFactory.getInstance();
    assertSame(FeatureProviderFactory.getInstance(), factory);
    assertTrue(factory instanceof DefaultFeatureProviderFactory);
  }

  @Test
  public void testInMemoryProvider() {
    FeatureProvider provider = FeatureProviderFactory.getInstance().get("memory");
    assertTrue(provider instanceof InMemoryFeatureProvider);
    assertSame(FeatureProviderFactory.getInstance().get("memory"), provider);   // provider is a singleton
  }

  @Test
  public void testDefaultProvider() {
    FeatureProvider provider = FeatureProviderFactory.getInstance().get("");
    assertTrue(provider instanceof DefaultFeatureProvider);
    assertSame(FeatureProviderFactory.getInstance().get(""), provider);   // provider is a singleton
  }

  @Test
  public void testUnknownProvider() {
    assertThrows(TentackleRuntimeException.class, () -> FeatureProviderFactory.getInstance().get("nope"));
  }

}
