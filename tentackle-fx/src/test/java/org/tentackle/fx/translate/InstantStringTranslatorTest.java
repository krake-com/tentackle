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

package org.tentackle.fx.translate;

import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import org.tentackle.fx.FxTextComponent;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.TimeZone;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;

/**
 * Tests the {@link InstantStringTranslator}.<p>
 * The component is a stand-in, so that the tests run without a JavaFX toolkit.
 */
@SuppressWarnings({ "missing-explicit-ctor", "exports" })
public class InstantStringTranslatorTest {

  private TimeZone defaultTimeZone;

  @BeforeClass
  public void setTimeZone() {
    defaultTimeZone = TimeZone.getDefault();
    TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"));
  }

  @AfterClass(alwaysRun = true)
  public void restoreTimeZone() {
    TimeZone.setDefault(defaultTimeZone);
  }

  private InstantStringTranslator createTranslator() {
    return new InstantStringTranslator((FxTextComponent) Proxy.newProxyInstance(
        FxTextComponent.class.getClassLoader(), new Class<?>[] { FxTextComponent.class },
        (_, method, _) -> {
          Class<?> type = method.getReturnType();
          return type == boolean.class ? false : type == char.class ? ' ' : null;
        }));
  }


  @Test
  public void testDefaultTimeZone() {
    InstantStringTranslator translator = createTranslator();
    assertEquals(translator.toView(Instant.parse("2026-01-02T12:00:00Z")), "01/02/2026 13:00:00");
    assertEquals(translator.toView(Instant.parse("2026-07-02T12:00:00Z")), "07/02/2026 14:00:00");
    assertEquals(translator.toModel("01/02/2026 13:00:01"), Instant.parse("2026-01-02T12:00:01Z"));
    assertEquals(translator.toModel("07/02/2026 14:00:01"), Instant.parse("2026-07-02T12:00:01Z"));
    assertNull(translator.toView(null));
    assertNull(translator.toModel(null));
  }

  /**
   * The text lacks the fraction of the second.
   */
  @Test
  public void testUnchangedTextKeepsFraction() {
    InstantStringTranslator translator = createTranslator();
    Instant instant = Instant.parse("2026-01-02T12:00:00.123456789Z");
    String text = translator.toView(instant);
    assertEquals(translator.toModel(text), instant);
    assertEquals(translator.toModel("01/02/2026 13:00:01"), Instant.parse("2026-01-02T12:00:01Z"));
  }

  /**
   * 02:30 occurs twice when the daylight saving time ends.
   */
  @Test
  public void testUnchangedTextKeepsOffset() {
    InstantStringTranslator translator = createTranslator();
    for (String text : new String[] { "2026-10-25T00:30:00Z", "2026-10-25T01:30:00Z" }) {
      Instant instant = Instant.parse(text);
      assertEquals(translator.toView(instant), "10/25/2026 02:30:00");
      assertEquals(translator.toModel("10/25/2026 02:30:00"), instant);
    }
  }

  /**
   * The shortcuts are based on the calendar, which an instant does not support itself.
   */
  @Test
  public void testShortcuts() {
    InstantStringTranslator translator = createTranslator();
    translator.toView(Instant.parse("2026-01-02T12:00:00Z"));
    assertEquals(translator.toModel("+1d"), Instant.parse("2026-01-03T12:00:00Z"));
    assertEquals(translator.toModel("+6M"), Instant.parse("2026-07-02T11:00:00Z"));   // still 13:00 local time
  }

}
