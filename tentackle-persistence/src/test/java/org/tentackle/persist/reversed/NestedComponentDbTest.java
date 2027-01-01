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
import static org.testng.Assert.assertFalse;

/**
 * Tests that the components of an object relation are deleted along with their parent, if the parent itself is a
 * component within a list.<br>
 * Usually, the database deletes the lists, but the components their elements refer to would be left behind.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class NestedComponentDbTest extends AbstractPersistenceDbTest {

  private NestedDocument createDocument() {
    // the component is multi-homed: this one must never be deleted along with the lines
    ObjectDocument other = Pdo.create(ObjectDocument.class, getDomainContext());
    other.setText("other");
    other.setHeader(createHeader("other"));
    other.save();

    NestedDocument document = Pdo.create(NestedDocument.class, getDomainContext());
    document.setText("doc");
    for (String text : new String[] { "a", "b", "c" }) {
      NestedLine line = document.on(NestedLine.class);
      line.setText(text);
      if (!"c".equals(text)) {
        line.setHeader(createHeader(text));
      }
      document.getLines().add(line);
    }
    document.save();
    assertRows("doc", "a b c", "a b other");
    return document;
  }

  private ObjectHeader createHeader(String text) {
    ObjectHeader header = Pdo.create(ObjectHeader.class, getDomainContext());
    header.setText(text);
    return header;
  }

  private NestedDocument select(NestedDocument document) {
    NestedDocument selected = Pdo.create(NestedDocument.class, getDomainContext()).select(document.getId());
    assertFalse(selected.isLinesLoaded());
    return selected;
  }

  private void assertRows(String documents, String lines, String headers) {
    assertEquals(selectTexts("nesteddocument"), documents, "documents");
    assertEquals(selectTexts("nestedline"), lines, "lines");
    assertEquals(selectTexts("objectheader"), headers, "headers");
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
    assertRows("", "", "other");
  }

  @Test
  public void testDeleteUnloaded() {
    select(createDocument()).delete();
    assertRows("", "", "other");
  }

  @Test
  public void testRemoveLine() {
    NestedDocument document = select(createDocument());
    document.getLines().removeFirst();
    document.save();
    assertRows("doc", "b c", "b other");
  }

  /**
   * The removed line is not in the list anymore, but still in the database.
   */
  @Test
  public void testDeleteWithPendingRemoval() {
    NestedDocument document = select(createDocument());
    document.getLines().removeFirst();
    document.delete();
    assertRows("", "", "other");
  }

  @Test
  public void testDeletePlainWithComponents() {
    NestedDocument document = select(createDocument());
    ((NestedDocumentPersistenceImpl) document.getPersistenceDelegate()).deletePlainWithComponents();
    assertRows("", "", "other");
  }

  /**
   * The headers are deleted by the ID of the document, i.e. without loading anything.
   */
  @Test
  public void testDeleteLoadsNothing() {
    NestedDocument document = select(createDocument());
    document.delete();
    assertFalse(document.isLinesLoaded());
    assertRows("", "", "other");
  }

  /**
   * The header is a component of different root entities, which may have the same ID.
   */
  @Test
  public void testDeleteRootsWithSameId() {
    NestedDocument document = createDocument();
    ObjectDocument sameId = Pdo.create(ObjectDocument.class, getDomainContext());
    ((ObjectDocumentPersistenceImpl) sameId.getPersistenceDelegate()).reserveId(document.getId());
    sameId.setText("same");
    sameId.setHeader(createHeader("same"));
    sameId.save();
    assertEquals(sameId.getId(), document.getId());
    assertRows("doc", "a b c", "a b other same");

    document.delete();
    assertRows("", "", "other same");
    sameId.delete();
    assertRows("", "", "other");
  }

  /**
   * The ID of the component was reserved before it became part of the aggregate.
   */
  @Test
  public void testDeleteComponentWithReservedId() {
    NestedDocument document = Pdo.create(NestedDocument.class, getDomainContext());
    document.setText("doc");
    NestedLine line = document.on(NestedLine.class);
    line.setText("a");
    ObjectHeader header = createHeader("a");
    ((ObjectHeaderPersistenceImpl) header.getPersistenceDelegate()).reserveId();
    line.setHeader(header);
    document.getLines().add(line);
    document.save();
    assertEquals(header.getRootId(), document.getId());
    assertEquals(header.getRootClassId(), document.getClassId());
    select(document).delete();
    assertRows("", "", "");
  }

}
