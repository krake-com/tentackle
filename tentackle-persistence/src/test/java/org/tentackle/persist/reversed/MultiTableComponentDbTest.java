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
 * Tests that components mapped to more than one table are deleted completely, if the integrity is checked by the
 * database.<br>
 * Only one of the tables refers to the document. Hence, the database cannot delete such components along with it.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class MultiTableComponentDbTest extends AbstractPersistenceDbTest {

  private MultiDocument createDocument() {
    MultiDocument document = Pdo.create(MultiDocument.class, getDomainContext());
    document.setText("doc");
    document.getLines().add(createLine(document, "a"));
    document.getLines().add(createLine(document, "b"));
    document.setLast(createLine(document, "last"));
    document.getTextLines().add(createLine(document, "text"));
    document.getNoteLines().add(createLine(document, "note"));
    document.save();
    assertRows("doc", "a b last note text");
    return document;
  }

  private MultiTextLine createLine(MultiDocument document, String text) {
    MultiTextLine line = document.on(MultiTextLine.class);
    line.setText(text);
    line.setNote(text);
    return line;
  }

  private MultiDocument select(MultiDocument document) {
    return Pdo.create(MultiDocument.class, getDomainContext()).select(document.getId());
  }

  private void assertRows(String documents, String lines) {
    assertEquals(selectStrings("SELECT dtext FROM multidocument"), documents, "documents");
    assertEquals(selectStrings("SELECT dtext FROM multiline ORDER BY dtext"), lines, "table of the superclass");
    assertEquals(selectStrings("SELECT note FROM multitextline ORDER BY note"), lines, "table of the subclass");
  }

  private String selectStrings(String sql) {
    StringBuilder buf = new StringBuilder();
    try (ResultSetWrapper rs = getSession().createStatement().executeQuery(sql)) {
      while (rs.next()) {
        buf.append(rs.getString(1)).append(' ');
      }
    }
    return buf.toString().trim();
  }


  @Test
  public void testDelete() {
    createDocument().delete();
    assertRows("", "");
  }

  @Test
  public void testDeleteUnloaded() {
    select(createDocument()).delete();
    assertRows("", "");
  }

  /**
   * The removed components are still in the database.
   */
  @Test
  public void testDeleteWithRemovedComponents() {
    MultiDocument document = select(createDocument());
    document.getLines().removeFirst();
    document.setLast(null);
    document.getTextLines().clear();
    document.getNoteLines().clear();
    document.delete();
    assertRows("", "");
  }

  @Test
  public void testRemove() {
    MultiDocument document = select(createDocument());
    document.getLines().removeIf(line -> "a".equals(line.getText()));
    document.setLast(null);
    document.getTextLines().clear();
    document.getNoteLines().clear();
    document.save();
    assertRows("doc", "b");
  }

  @Test
  public void testPlainWithComponents() {
    MultiDocument document = select(createDocument());
    document.loadComponents(false);
    MultiDocumentPersistenceImpl po = (MultiDocumentPersistenceImpl) document.getPersistenceDelegate();
    po.deletePlainWithComponents();
    assertRows("", "");
    po.insertPlainWithComponents();
    assertRows("doc", "a b last note text");
  }

}
