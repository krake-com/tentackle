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
 *
 */

package org.tentackle.fx.table.type;

import org.tentackle.fx.table.TableCellTypeService;
import org.tentackle.misc.FormatHelper;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * {@link Instant} cell type.<br>
 * Shows the local date and time in the system's default time zone, unless the formatter provides a zone.
 *
 * @author harald
 */
@TableCellTypeService(Instant.class)
public class InstantTableCellType extends AbstractDateTimeTableCellType<Instant> {

  /**
   * Creates the cell type for {@link Instant}.
   */
  public InstantTableCellType() {
    // see -Xlint:missing-explicit-ctor since Java 16
  }

  @Override
  protected String formatItem(DateTimeFormatter fmt, Instant item) {
    if (fmt == null) {
      fmt = FormatHelper.getLocalDateTimeFormatter();
    }
    if (fmt.getZone() == null) {
      fmt = fmt.withZone(ZoneId.systemDefault());   // an instant has no date or time fields without a zone
    }
    return fmt.format(item);
  }

}
