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
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;

/**
 * Tests that removed components are deleted, whether their relation is declared in the superclass or in the subclass.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class InheritedComponentDbTest extends AbstractPersistenceDbTest {

  private SubDocument createDocument() {
    SubDocument document = Pdo.create(SubDocument.class, getDomainContext());
    document.setText("doc");
    document.setHeader(createHeader("base"));
    document.setSubHeader(createHeader("sub"));
    document.getLines().add(createLine(document, "base"));
    document.getSubLines().add(createLine(document, "sub"));
    document.save();
    assertComponents("base sub", "base sub");
    return document;
  }

  private BaseHeader createHeader(String text) {
    BaseHeader header = Pdo.create(BaseHeader.class, getDomainContext());
    header.setText(text);
    return header;
  }

  private BaseLine createLine(SubDocument document, String text) {
    BaseLine line = document.on(BaseLine.class);
    line.setText(text);
    return line;
  }

  /**
   * Verifies the persisted components by SQL, because they cannot be selected without their root entity.
   *
   * @param headers the expected texts of the headers
   * @param lines the expected texts of the lines
   */
  private void assertComponents(String headers, String lines) {
    assertEquals(selectTexts("baseheader"), headers, "headers");
    assertEquals(selectTexts("baseline"), lines, "lines");
    assertEquals(selectTexts("basedocument"), "doc", "document");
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
  public void testRemoveObjects() {
    SubDocument document = createDocument();
    document.setHeader(null);
    document.setSubHeader(null);
    document.save();
    assertComponents("", "base sub");
  }

  @Test
  public void testReplaceInheritedObject() {
    SubDocument document = createDocument();
    document.setHeader(createHeader("new"));
    document.save();
    assertComponents("new sub", "base sub");
  }

  /**
   * The headers are deleted by the generated code, the lines by the database.
   */
  @Test
  public void testDelete() {
    SubDocument document = createDocument();
    Pdo.create(SubDocument.class, getDomainContext()).select(document.getId()).delete();
    assertAllDeleted();
  }

  @Test
  public void testDeletePlainWithComponents() {
    SubDocument document = createDocument();
    ((SubDocumentPersistenceImpl) document.getPersistenceDelegate()).deletePlainWithComponents();
    assertAllDeleted();
  }

  @Test
  public void testInsertPlainWithComponents() {
    SubDocument document = createDocument();
    SubDocumentPersistenceImpl po = (SubDocumentPersistenceImpl) document.getPersistenceDelegate();
    po.deletePlainWithComponents();
    assertAllDeleted();
    po.insertPlainWithComponents();
    assertComponents("base sub", "base sub");
  }

  private void assertAllDeleted() {
    for (String tableName : new String[] { "baseheader", "baseline", "basedocument" }) {
      assertEquals(selectTexts(tableName), "", tableName);
    }
  }

  @Test
  public void testRemoveFromLists() {
    SubDocument document = createDocument();
    document.getLines().removeFirst();
    document.getSubLines().removeLast();
    document.save();
    assertComponents("base sub", "");
    assertTrue(document.getLines().isEmpty() && document.getSubLines().isEmpty());
  }

  @Test
  public void testRemoveFromInheritedList() {
    SubDocument document = createDocument();
    document.getLines().remove(0);
    document.save();
    assertComponents("base sub", "sub");
  }

  @Test
  public void testRevert() {
    SubDocument document = createDocument();
    BaseHeader header = document.getHeader();
    BaseHeader subHeader = document.getSubHeader();
    SubDocument snapshot = document.createSnapshot();
    document.setHeader(createHeader("new"));
    document.setSubHeader(null);
    document.getLines().removeFirst();
    document.getSubLines().removeFirst();
    document.revertToSnapshot(snapshot);
    assertSame(document.getHeader(), header);
    assertSame(document.getSubHeader(), subHeader);
    header.setText("base2");
    subHeader.setText("sub2");
    document.save();
    assertComponents("base2 sub2", "base sub");
  }

}
