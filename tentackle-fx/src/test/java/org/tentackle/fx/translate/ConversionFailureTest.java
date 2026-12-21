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

import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import org.tentackle.common.BMoney;
import org.tentackle.common.DMoney;
import org.tentackle.fx.FxRuntimeException;
import org.tentackle.fx.FxTextComponent;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Date;
import java.util.function.Function;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

/**
 * Tests that input which cannot be converted is never translated to null, since null is valid input
 * and would be written to the model.<p>
 * The component is a stand-in, so that the tests run without a JavaFX toolkit.
 */
@SuppressWarnings({ "missing-explicit-ctor", "exports" })
public class ConversionFailureTest {

  /**
   * The error state of the component stand-in.
   */
  private static class ErrorState {

    private String error;
    private boolean temporary;

    /**
     * Creates the component stand-in.
     *
     * @param type the model type
     * @return the component
     */
    private FxTextComponent createComponent(Class<?> type) {
      return (FxTextComponent) Proxy.newProxyInstance(FxTextComponent.class.getClassLoader(),
                                                      new Class<?>[] { FxTextComponent.class },
                                                      (_, method, args) -> switch (method.getName()) {
        case "getType" -> type;
        case "getScale" -> 2;
        case "getFiller" -> ' ';
        case "getError" -> error;
        case "isErrorTemporary" -> temporary;
        case "setError" -> {
          error = (String) args[0];
          if (error == null) {
            temporary = false;
          }
          yield null;
        }
        case "setErrorTemporary" -> {
          temporary = (Boolean) args[0];
          yield null;
        }
        default -> method.getReturnType() == boolean.class ? false : null;
      });
    }
  }


  /**
   * Provides the translators, input that cannot be converted and a valid model value.
   *
   * @return the test parameters
   */
  @DataProvider
  public Object[][] translators() {
    LocalDateTime dateTime = LocalDateTime.of(2026, 3, 4, 10, 11, 12);
    return new Object[][] {
        row(LocalDate.class, LocalDateStringTranslator::new, "99/99/2026", dateTime.toLocalDate()),
        row(LocalTime.class, LocalTimeStringTranslator::new, "99:99:99", dateTime.toLocalTime()),
        row(LocalDateTime.class, LocalDateTimeStringTranslator::new, "99/99/2026 10:11:12", dateTime),
        row(OffsetTime.class, OffsetTimeStringTranslator::new, "99:99:99", null),
        row(OffsetDateTime.class, OffsetDateTimeStringTranslator::new, "99/99/2026 10:11:12", null),
        row(ZonedDateTime.class, ZonedDateTimeStringTranslator::new, "99/99/2026 10:11:12", null),
        row(Instant.class, InstantStringTranslator::new, "99/99/2026 10:11:12",
            dateTime.atZone(ZoneId.systemDefault()).toInstant()),
        row(Date.class, DateStringTranslator::new, "99/99/2026", java.sql.Date.valueOf(dateTime.toLocalDate())),
        row(Time.class, TimeStringTranslator::new, "99:99:99", Time.valueOf(dateTime.toLocalTime())),
        row(Timestamp.class, TimestampStringTranslator::new, "99/99/2026 10:11:12", Timestamp.valueOf(dateTime)),
        row(BMoney.class, BMoneyStringTranslator::new, "-", new BMoney(new BigDecimal("12.34"))),
        row(BMoney.class, BMoneyStringTranslator::new, "9".repeat(40), new BMoney(new BigDecimal("-0.05"))),
        row(DMoney.class, BMoneyStringTranslator::new, "-", new DMoney(new BigDecimal("12.34"))),
        row(DMoney.class, BMoneyStringTranslator::new, "9".repeat(40), new DMoney(new BigDecimal("-0.05"))),
        row(Integer.class, IntegerStringTranslator::new, "-", 42)     // as a reference
    };
  }

  private Object[] row(Class<?> type, Function<FxTextComponent, ValueStringTranslator<?>> factory, String badInput, Object value) {
    return new Object[] { type, factory, badInput, value };
  }


  @Test(dataProvider = "translators")
  public void testFailureThrows(Class<?> type, Function<FxTextComponent, ValueStringTranslator<?>> factory,
                                String badInput, Object value) {
    ErrorState state = new ErrorState();
    ValueStringTranslator<?> translator = factory.apply(state.createComponent(type));
    assertThrows(FxRuntimeException.class, () -> translator.toModel(badInput));
    assertNotNull(state.error);
    assertTrue(state.temporary);
  }

  @Test(dataProvider = "translators")
  @SuppressWarnings("unchecked")
  public void testValidInput(Class<?> type, Function<FxTextComponent, ValueStringTranslator<?>> factory,
                             String badInput, Object value) {
    ErrorState state = new ErrorState();
    ValueStringTranslator<Object> translator = (ValueStringTranslator<Object>) factory.apply(state.createComponent(type));

    // a failure must not affect the conversions that follow
    try {
      translator.toModel(badInput);
    }
    catch (FxRuntimeException _) {
      // see testFailureThrows
    }

    assertNull(translator.toModel(null));
    assertNull(translator.toModel("  "));
    if (value != null) {    // null if only the failure is tested
      assertEquals(translator.toModel(translator.toView(value)), value);
    }
    assertNull(state.error);
    assertFalse(state.temporary);
  }

}
