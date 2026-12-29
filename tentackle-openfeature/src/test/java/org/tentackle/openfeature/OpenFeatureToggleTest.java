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

import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import dev.openfeature.sdk.OpenFeatureAPI;
import dev.openfeature.sdk.providers.memory.Flag;
import dev.openfeature.sdk.providers.memory.InMemoryProvider;

import org.tentackle.reflect.InterceptableFactory;
import org.tentackle.toggle.FeatureProviderFactory;

import java.util.Map;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;

/**
 * Tests the discovery of the services and a feature toggle evaluated by OpenFeature.<br>
 * Uses the global OpenFeature API as applications do.
 */
@SuppressWarnings({ "missing-explicit-ctor", "exports" })
public class OpenFeatureToggleTest {

  @BeforeClass
  public void setUp() {
    Flag<?> flag = Flag.<Boolean>builder()
        .variant("on", true).variant("off", false).defaultVariant("off")
        .contextEvaluator((f, ctx) -> "acme".equals(ctx.getTargetingKey())).build();
    OpenFeatureAPI.getInstance().setProviderAndWait(new InMemoryProvider(Map.of("greetingV2", flag)));
  }

  @AfterClass(alwaysRun = true)
  public void tearDown() {
    OpenFeatureAPI.getInstance().shutdown();
  }


  @Test
  public void discovery() {
    assertSame(FeatureProviderFactory.getInstance().get("openfeature").getClass(), OpenFeatureProvider.class);
    assertSame(EvaluationContextFactory.getInstance().getClass(), TestEvaluationContextFactory.class);
  }

  @Test
  public void defaultFactoryProvidesNoContext() {
    assertNull(new DefaultEvaluationContextFactory().create("acme"));
  }

  @Test
  public void toggle() {
    Greeter greeter = InterceptableFactory.getInstance().createInterceptable(Greeter.class);
    assertEquals(greeter.greet("Joe"), "Hello Joe");
    greeter.setTenant("acme");
    assertEquals(greeter.greet("Joe"), "Hi Joe");
    greeter.setTenant("other");
    assertEquals(greeter.greet("Joe"), "Hello Joe");
  }

}
