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

package org.tentackle.dbms;

import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

/**
 * Tests the skip mode of the {@link ResultSetWrapper}.
 */
@SuppressWarnings({ "missing-explicit-ctor", "exports" })
public class ResultSetSkipModeTest extends AbstractDbTest {

  private static final String SQL = "SELECT 1 AS a, 2 AS b, 3 AS a, 4 AS b UNION ALL SELECT 5, 6, 7, 8";

  @Test
  public void testSkip() {
    try (ResultSetWrapper rs = getSession().createStatement().executeQuery(SQL)) {
      while (rs.next()) {
        assertSkipped(rs);
      }
    }
  }

  /**
   * The skip mode can be started again after it was ended, even if the cursor was moved in between.
   */
  @Test
  public void testRestartAfterEnd() {
    try (ResultSetWrapper rs = getSession().createStatement().executeQuery(SQL)) {
      assertTrue(rs.next());
      assertSkipped(rs);
      assertTrue(rs.next());
      rs.endSkip();
      assertFalse(rs.isInSkipMode());
      assertEquals(rs.findColumn("a"), 1);
      assertSkipped(rs);
    }
  }

  /**
   * The first row can be read more than once by section, even if the number of columns to skip is not given.
   */
  @Test
  public void testReadSectionsTwice() {
    try (ResultSetWrapper rs = getSession().createStatement().executeQuery(SQL)) {
      assertTrue(rs.next());
      assertSections(rs, 1);
      assertSections(rs, 1);
      assertTrue(rs.next());
      assertSections(rs, 5);
      assertSections(rs, 5);
    }
  }

  /**
   * Same as above, but the skip mode was ended in between.
   */
  @Test
  public void testReadSectionsAfterEnd() {
    try (ResultSetWrapper rs = getSession().createStatement().executeQuery(SQL)) {
      assertTrue(rs.next());
      assertSections(rs, 1);
      rs.endSkip();
      assertSections(rs, 1);
      assertTrue(rs.next());
      rs.endSkip();
      assertSections(rs, 5);
    }
  }

  private void assertSections(ResultSetWrapper rs, int firstValue) {
    rs.startSkip();
    assertSection(rs, "first", firstValue);
    rs.skip();
    assertSection(rs, "second", firstValue + 2);
  }

  private void assertSection(ResultSetWrapper rs, String key, int firstValue) {
    if (rs.configureSection(key)) {
      // not in the order of the columns
      rs.configureColumn("b");
      rs.configureColumn("a");
    }
    assertEquals(rs.getInt(), firstValue + 1);
    assertEquals(rs.getInt(), firstValue);
  }

  private void assertSkipped(ResultSetWrapper rs) {
    rs.startSkip();
    assertTrue(rs.isInSkipMode());
    assertEquals(rs.findColumn("a"), 1);
    assertEquals(rs.findColumn("b"), 2);
    rs.skip();
    assertEquals(rs.findColumn("a"), 3);
    assertEquals(rs.findColumn("b"), 4);
  }

}
