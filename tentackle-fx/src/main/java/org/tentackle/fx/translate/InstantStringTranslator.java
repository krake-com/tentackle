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

import org.tentackle.fx.FxTextComponent;
import org.tentackle.fx.ValueTranslatorService;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.function.Function;

/**
 * Translator for {@link Instant}.<br>
 * The instant is shown and entered as a local date and time in the system's default time zone.
 * <p>
 * The text does not always identify the instant: it lacks the fraction of the second, and at the end of daylight
 * saving time the same local time occurs twice. If the text was not changed, the original instant is returned.
 */
@ValueTranslatorService(modelClass = Instant.class, viewClass = String.class)
public class InstantStringTranslator extends ValueStringTranslator<Instant> {

  private final LocalDateTimeStringTranslator translator;
  private Instant lastInstant;      // the last instant shown in the view
  private String lastText;          // the corresponding text

  /**
   * Creates a translator.
   *
   * @param component the text component
   */
  public InstantStringTranslator(FxTextComponent component) {
    super(component);
    translator = new LocalDateTimeStringTranslator(component);
  }

  @Override
  public Function<Instant, String> toViewFunction() {
    return v -> {
      lastInstant = v;
      lastText = translator.format(v == null ? null : LocalDateTime.ofInstant(v, ZoneId.systemDefault()));
      return lastText;
    };
  }

  @Override
  public Function<String, Instant> toModelFunction() {
    return s -> {
      if (s != null && s.equals(lastText)) {
        return lastInstant;
      }
      LocalDateTime localDateTime = translator.parse(s);
      return localDateTime == null ? null : localDateTime.atZone(ZoneId.systemDefault()).toInstant();
    };
  }

}
