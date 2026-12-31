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
import org.tentackle.persist.AbstractPersistenceDbTest;

import static org.testng.Assert.assertEquals;

/**
 * Tests the generated code of component lists, if the components are deleted by the application.<br>
 * The lines are deleted one by one ({@code delete = cascade}), the items by a single statement.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class SoftListComponentDbTest extends AbstractPersistenceDbTest {

  private SoftListDocument createDocument() {
    SoftListDocument document = Pdo.create(SoftListDocument.class, getDomainContext());
    document.setText("doc");
    for (String text : new String[] { "a", "b", "c" }) {
      SoftListLine line = document.on(SoftListLine.class);
      line.setText(text);
      document.getLines().add(line);
      SoftListItem item = document.on(SoftListItem.class);
      item.setText(text);
      document.getItems().add(item);
    }
    document.save();
    assertRows("doc", "a b c", "a b c");
    return document;
  }

  private SoftListDocument select(SoftListDocument document) {
    return Pdo.create(SoftListDocument.class, getDomainContext()).select(document.getId());
  }

  private void assertRows(String documents, String lines, String items) {
    assertEquals(selectTexts("softlistdocument"), documents, "documents");
    assertEquals(selectTexts("softlistline"), lines, "lines");
    assertEquals(selectTexts("softlistitem"), items, "items");
  }

  private String selectTexts(String tableName) {
    StringBuilder buf = new StringBuilder();
    try (ResultSetWrapper rs = getSession().createStatement().executeQuery(
            "SELECT dtext FROM " + tableName + " ORDER BY dtext")) {
      while (rs.next()) {
        buf.append(rs.getString(1)).append(' ');
      }
    }
    return buf.toString().trim();
  }


  @Test
  public void testDelete() {
    createDocument().delete();
    assertRows("", "", "");
  }

  @Test
  public void testDeleteUnloaded() {
    select(createDocument()).delete();
    assertRows("", "", "");
  }

  @Test
  public void testRemove() {
    SoftListDocument document = select(createDocument());
    document.getLines().removeFirst();
    document.getItems().removeLast();
    document.save();
    assertRows("doc", "b c", "a b");
  }

  /**
   * The removed line is not in the list anymore, but still in the database.
   */
  @Test
  public void testDeleteWithRemovedLine() {
    SoftListDocument document = select(createDocument());
    document.getLines().removeFirst();
    document.delete();
    assertRows("", "", "");
  }

  /**
   * The removed item must not be deleted twice.
   */
  @Test
  public void testDeleteWithRemovedItem() {
    SoftListDocument document = select(createDocument());
    document.getItems().removeFirst();
    document.delete();
    assertRows("", "", "");
  }

}
