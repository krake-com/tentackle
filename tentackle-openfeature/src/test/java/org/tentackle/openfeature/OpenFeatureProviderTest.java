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

import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import dev.openfeature.sdk.Client;
import dev.openfeature.sdk.OpenFeatureAPI;
import dev.openfeature.sdk.ProviderEventDetails;
import dev.openfeature.sdk.providers.memory.Flag;
import dev.openfeature.sdk.providers.memory.InMemoryProvider;

import org.tentackle.log.LogThrottle;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/**
 * Tests the {@link OpenFeatureProvider} with an isolated OpenFeature API.
 */
@SuppressWarnings({ "missing-explicit-ctor", "exports" })
public class OpenFeatureProviderTest {

  private static final long INTERVAL = 1000;

  /** Uses the isolated API and a fake clock. */
  private class TestProvider extends OpenFeatureProvider {

    private TestProvider() {
      super(new LogThrottle("OpenFeature", 1, INTERVAL, now::get));
    }

    @Override
    protected Client createClient() {
      clientCount.incrementAndGet();
      return api.getClient();
    }
  }


  private final AtomicLong now = new AtomicLong();
  private final AtomicInteger clientCount = new AtomicInteger();
  private OpenFeatureAPI api;
  private InMemoryProvider memory;
  private OpenFeatureProvider provider;
  private LogRecorder log;


  @BeforeMethod
  public void setUp() {
    Map<String, Flag<?>> flags = new HashMap<>();
    flags.put("on", flag(true));
    flags.put("on2", flag(true));
    flags.put("off", flag(false));
    flags.put("string", flag("blue"));
    flags.put("int", flag(42));
    flags.put("long", flag(1L << 60));
    flags.put("double", flag(1.5));
    flags.put("acmeOnly", Flag.<Boolean>builder()
        .variant("on", true).variant("off", false).defaultVariant("off")
        .contextEvaluator((flag, ctx) -> "acme".equals(ctx.getTargetingKey())).build());
    memory = new InMemoryProvider(flags);
    clientCount.set(0);
    api = OpenFeatureAPI.createIsolated();
    provider = new TestProvider();
    log = new LogRecorder(Level.INFO);
  }

  @AfterMethod(alwaysRun = true)
  public void tearDown() {
    log.close();
    api.shutdown();
  }

  private static <T> Flag<T> flag(T value) {
    return Flag.<T>builder().variant("v", value).defaultVariant("v").build();
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    for (int i = 0; i < 500 && !condition.getAsBoolean(); i++) {
      Thread.sleep(10);
    }
    assertTrue(condition.getAsBoolean());
  }


  @Test
  public void evaluate() {
    api.setProviderAndWait(memory);
    assertEquals(provider.evaluate(null, "on"), "on");
    assertNull(provider.evaluate(null, "off"));
    assertEquals(provider.evaluate(null, "off", null, "on2", "on"), "on2");   // first enabled wins
    assertNull(provider.evaluate(null));
    assertNull(provider.evaluate(null, (String[]) null));
    assertEquals(log.messages(), List.of());
    assertEquals(clientCount.get(), 1);
  }

  @Test
  public void values() {
    api.setProviderAndWait(memory);
    assertTrue(provider.getBoolean(null, "on", false));
    assertFalse(provider.getBoolean(null, "off", true));
    assertEquals(provider.getString(null, "string", "red"), "blue");
    assertEquals(provider.getInt(null, "int", 1), 42);
    assertEquals(provider.getLong(null, "long", 1), 1L << 60);
    assertEquals(provider.getLong(null, "int", 1), 42);
    assertEquals(provider.getDouble(null, "double", 0.0), 1.5);
    assertEquals(log.messages(), List.of());
  }

  @Test
  public void defaults() {
    api.setProviderAndWait(memory);
    assertTrue(provider.getBoolean(null, "nope", true));
    assertEquals(provider.getString(null, "nope", "red"), "red");
    assertEquals(provider.getInt(null, "nope", 1), 1);
    assertEquals(provider.getLong(null, "nope", 2), 2);
    assertEquals(provider.getDouble(null, "nope", 3.5), 3.5);
    assertEquals(log.messages(), List.of("INFO OpenFeature flag 'nope' not found -> using default true"));
  }

  @Test
  public void existenceTestIsNotLogged() {
    api.setProviderAndWait(memory);
    assertEquals(provider.getString(null, "string", null), "blue");
    assertNull(provider.getString(null, "nope", null));
    assertEquals(log.messages(), List.of());
  }

  @Test
  public void typeMismatch() {
    api.setProviderAndWait(memory);
    assertEquals(provider.getInt(null, "string", 7), 7);
    assertNull(provider.evaluate(null, "string"));
    assertEquals(log.messages().size(), 1);
    assertTrue(log.messages().getFirst().startsWith("WARNING cannot evaluate OpenFeature flag 'string' (TYPE_MISMATCH"),
               log.messages().toString());
  }

  @Test
  public void noProviderConfigured() {
    assertNull(provider.evaluate(null, "on", "on2"));
    assertEquals(provider.getInt(null, "int", 7), 7);
    assertEquals(log.messages().size(), 1, log.messages().toString());    // once, not for each flag
    assertTrue(log.messages().getFirst().startsWith("WARNING OpenFeature provider missing or not ready"),
               log.messages().toString());
    // works as soon as configured
    api.setProviderAndWait(memory);
    assertEquals(provider.evaluate(null, "on", "on2"), "on");
  }

  @Test
  public void targeting() {
    api.setProviderAndWait(memory);
    assertEquals(provider.evaluate("acme", "acmeOnly"), "acmeOnly");
    assertNull(provider.evaluate("other", "acmeOnly"));
    assertNull(provider.evaluate(null, "acmeOnly"));
  }

  @Test
  public void brokenContext() {
    api.setProviderAndWait(memory);
    for (int i = 0; i < 10; i++) {
      // not evaluated without the context, although the flag is on
      assertNull(provider.evaluate(TestEvaluationContextFactory.BROKEN, "on"));
      assertFalse(provider.getBoolean(TestEvaluationContextFactory.BROKEN, "on", false));
    }
    assertEquals(log.messages(), List.of(
        "WARNING cannot create the OpenFeature evaluation context for java.lang.Object -> using defaults"));
    assertTrue(log.throwables().getFirst() instanceof IllegalStateException);
  }

  @Test
  public void brokenClient() {
    OpenFeatureProvider broken = new OpenFeatureProvider() {
      @Override
      protected Client createClient() {
        throw new IllegalStateException("no client");
      }
    };
    assertNull(broken.evaluate(null, "on"));
    assertEquals(broken.getInt(null, "int", 7), 7);
    assertEquals(log.messages(), List.of("WARNING cannot evaluate OpenFeature flag 'on' -> using defaults"));
  }

  @Test
  public void loggingIsThrottled() {
    api.setProviderAndWait(memory);
    for (int i = 0; i < 1000; i++) {
      provider.evaluate(null, "string");
    }
    assertEquals(log.messages().size(), 1);

    now.addAndGet(INTERVAL);
    provider.evaluate(null, "string");
    assertEquals(log.messages().size(), 3);
    assertEquals(log.messages().get(1),
                 "WARNING 999 more messages about OpenFeature (string: TYPE_MISMATCH) suppressed in 1,000 ms");
  }

  @Test
  public void evaluationsAreLoggedIfFine() {
    log.close();
    log = new LogRecorder(Level.FINE);
    api.setProviderAndWait(memory);
    for (int i = 0; i < 10; i++) {
      provider.evaluate("acme", "acmeOnly");
      provider.evaluate("other", "acmeOnly");
    }
    assertEquals(log.messages().size(), 2, log.messages().toString());    // once per value
    assertTrue(log.messages().get(0).startsWith("FINE OpenFeature flag 'acmeOnly' = true"));
    assertTrue(log.messages().get(1).startsWith("FINE OpenFeature flag 'acmeOnly' = false"));
    assertFalse(log.messages().toString().contains("acme,"));             // the context is not logged
  }

  @Test
  public void providerEventsAreLogged() throws InterruptedException {
    api.setProviderAndWait(memory);
    provider.evaluate(null, "on");
    await(() -> log.events().contains("INFO OpenFeature provider: ready"));
    await(() -> {     // the handlers are added asynchronously
      memory.emitProviderStale(ProviderEventDetails.builder().message("connection lost").build());
      return log.events().contains("WARNING OpenFeature provider 'InMemoryProvider': stale (connection lost)");
    });
    assertEquals(log.events().stream().filter(m -> m.contains("stale")).count(), 1);
  }

  @Test
  public void requestsDontWaitForInitialization() throws InterruptedException {
    CountDownLatch initializing = new CountDownLatch(1);
    CountDownLatch proceed = new CountDownLatch(1);
    InMemoryProvider slow = new InMemoryProvider(Map.of("on", flag(true))) {
      @Override
      public void initialize(dev.openfeature.sdk.EvaluationContext evaluationContext) throws Exception {
        initializing.countDown();
        proceed.await();
        super.initialize(evaluationContext);
      }
    };
    Thread setup = Thread.ofPlatform().start(() -> api.setProviderAndWait(slow));
    Thread request = null;
    try {
      assertTrue(initializing.await(10, TimeUnit.SECONDS));
      request = Thread.ofPlatform().daemon().start(() -> provider.evaluate(null, "on"));
      request.join(5000);
      assertFalse(request.isAlive());
    }
    finally {
      proceed.countDown();
      setup.join();
    }
    assertEquals(provider.evaluate(null, "on"), "on");
  }

}
