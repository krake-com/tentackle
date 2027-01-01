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
import static org.testng.Assert.assertTrue;

/**
 * Tests the deletion of component object relations on several levels of the aggregate.
 * <p>
 * The components must be deleted in the right order, because the database refuses to delete a component as long as
 * another one refers to it. Components without root ID must be deleted individually.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class DeepComponentDbTest extends AbstractPersistenceDbTest {

  private DeepDocument createDocument(String prefix) {
    DeepDocument document = Pdo.create(DeepDocument.class, getDomainContext());
    document.setText(prefix + "doc");
    document.setNote(createNote(prefix + "docnote"));
    DeepRemark remark = Pdo.create(DeepRemark.class, getDomainContext());
    remark.setText(prefix + "remark");
    document.setRemark(remark);
    DeepHeader header = Pdo.create(DeepHeader.class, getDomainContext());
    header.setText(prefix + "header");
    header.setNote(createNote(prefix + "headernote"));
    document.setHeader(header);
    for (int i = 1; i <= 2; i++) {
      DeepEntry entry = Pdo.create(DeepEntry.class, getDomainContext());
      entry.setText(prefix + "entry" + i);
      entry.setNote(createNote(prefix + "entrynote" + i));
      header.getEntries().add(entry);
    }
    document.save();
    return document;
  }

  private DeepNote createNote(String text) {
    DeepNote note = Pdo.create(DeepNote.class, getDomainContext());
    note.setText(text);
    return note;
  }

  private DeepDocument select(DeepDocument document) {
    return Pdo.create(DeepDocument.class, getDomainContext()).select(document.getId());
  }

  /**
   * Verifies that only the other document is left.
   */
  private void assertOtherLeft() {
    assertEquals(selectTexts("deepdocument"), "x-doc");
    assertEquals(selectTexts("deepheader"), "x-header");
    assertEquals(selectTexts("deepentry"), "x-entry1 x-entry2");
    assertEquals(selectTexts("deepnote"), "x-docnote x-entrynote1 x-entrynote2 x-headernote");
    assertEquals(selectTexts("deepremark"), "x-remark");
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
    createDocument("x-");
    DeepDocument document = createDocument("");
    DeepHeader header = document.getHeader();
    document.delete();
    assertOtherLeft();
    // the components in memory are deleted as well
    assertTrue(header.isNew());
    assertTrue(header.getNote().isNew());
    assertTrue(header.getEntries().getFirst().isNew());
    assertTrue(header.getEntries().getFirst().getNote().isNew());
  }

  @Test
  public void testDeleteUnloaded() {
    createDocument("x-");
    DeepDocument document = select(createDocument(""));
    document.delete();
    assertOtherLeft();
    assertFalse(document.isHeaderLoaded());
    assertFalse(document.isNoteLoaded());
    assertTrue(document.isRemarkLoaded(), "component without root id must be deleted individually");
  }

  @Test
  public void testDeletePlainWithComponents() {
    createDocument("x-");
    DeepDocument document = select(createDocument(""));
    ((DeepDocumentPersistenceImpl) document.getPersistenceDelegate()).deletePlainWithComponents();
    assertOtherLeft();
  }

  /**
   * The rest of the aggregate must survive if only a part of it is removed.
   */
  @Test
  public void testRemoveHeader() {
    createDocument("x-");
    DeepDocument document = select(createDocument(""));
    document.setHeader(null);
    document.save();
    assertEquals(selectTexts("deepdocument"), "doc x-doc");
    assertEquals(selectTexts("deepheader"), "x-header");
    assertEquals(selectTexts("deepentry"), "x-entry1 x-entry2");
    assertEquals(selectTexts("deepnote"), "docnote x-docnote x-entrynote1 x-entrynote2 x-headernote");
    select(document).delete();
    assertOtherLeft();
  }

  /**
   * Pending changes don't matter, because the persisted components are still in the database.
   */
  @Test
  public void testDeleteWithPendingChanges() {
    createDocument("x-");
    DeepDocument document = select(createDocument(""));
    document.getHeader().getEntries().removeFirst();
    document.getHeader().setNote(createNote("unsaved"));
    document.setNote(null);
    document.delete();
    assertOtherLeft();
  }

  /**
   * With JDBC batching, the root entity must be deleted before its components as well.
   */
  @Test
  public void testDeleteBatched() {
    createDocument("x-");
    DeepDocument document = select(createDocument(""));
    int batchSize = getSession().getBatchSize();
    getSession().setBatchSize(10);
    try {
      getSession().transaction(() -> {
        document.delete();
        return null;
      });
    }
    finally {
      getSession().setBatchSize(batchSize);
    }
    assertOtherLeft();
  }

}
