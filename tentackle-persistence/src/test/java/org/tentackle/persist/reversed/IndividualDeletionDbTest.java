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

package org.tentackle.persist.reversed;

import org.testng.annotations.Test;

import org.tentackle.dbms.ResultSetWrapper;
import org.tentackle.pdo.Pdo;
import org.tentackle.pdo.PersistentDomainObject;
import org.tentackle.persist.AbstractPersistenceDbTest;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

/**
 * Tests that each component is deleted individually if the integrity is <code>soft</code> or <code>related</code>.<br>
 * This is the main reason to use these types, because it generates a modification log for each object.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class IndividualDeletionDbTest extends AbstractPersistenceDbTest {

  /**
   * Verifies that the object is deleted and that there is a modification log for it.
   */
  private void assertDeleted(String tableName, PersistentDomainObject<?> pdo) {
    assertEquals(count("SELECT COUNT(*) FROM " + tableName + " WHERE id=" + pdo.getId()), 0, tableName);
    assertEquals(count("SELECT COUNT(*) FROM modlog WHERE objid=" + pdo.getId() + " AND objcid=" + pdo.getClassId()),
                 1, tableName);
  }

  private int count(String sql) {
    try (ResultSetWrapper rs = getSession().createStatement().executeQuery(sql)) {
      assertTrue(rs.next());
      return rs.getInt(1);
    }
  }


  @Test
  public void testSoftLog() {
    SoftLogDocument document = Pdo.create(SoftLogDocument.class, getDomainContext());
    document.setText("doc");
    for (int i = 0; i < 2; i++) {
      SoftLogLine line = document.on(SoftLogLine.class);
      line.setText("line" + i);
      SoftLogHeader header = document.on(SoftLogHeader.class);
      header.setText("header" + i);
      line.setHeader(header);
      document.getLines().add(line);
    }
    document.save();
    SoftLogDocument selected = document.on().select(document.getId());
    assertFalse(selected.isLinesLoaded());
    selected.delete();

    assertDeleted("softlogdocument", document);
    for (SoftLogLine line : document.getLines()) {
      assertDeleted("softlogline", line);
      assertDeleted("softlogheader", line.getHeader());
    }
    assertEquals(count("SELECT COUNT(*) FROM modlog"), 5);
  }

  @Test
  public void testRelatedLog() {
    RelatedLogDocument document = Pdo.create(RelatedLogDocument.class, getDomainContext());
    document.setText("doc");
    for (int i = 0; i < 2; i++) {
      RelatedLogLine line = document.on(RelatedLogLine.class);
      line.setText("line" + i);
      RelatedLogHeader header = document.on(RelatedLogHeader.class);
      header.setText("header" + i);
      line.setHeader(header);
      document.getLines().add(line);
    }
    document.save();
    RelatedLogDocument selected = document.on().select(document.getId());
    assertFalse(selected.isLinesLoaded());
    selected.delete();

    assertDeleted("relatedlogdocument", document);
    for (RelatedLogLine line : document.getLines()) {
      assertDeleted("relatedlogline", line);
      assertDeleted("relatedlogheader", line.getHeader());
    }
    assertEquals(count("SELECT COUNT(*) FROM modlog"), 5);
  }

}
