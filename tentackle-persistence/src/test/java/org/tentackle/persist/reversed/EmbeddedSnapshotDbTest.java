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

import org.tentackle.pdo.Pdo;
import org.tentackle.persist.AbstractPersistenceDbTest;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotSame;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;

/**
 * Tests snapshots and copies of PDOs with embedded objects.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class EmbeddedSnapshotDbTest extends AbstractPersistenceDbTest {

  private static final String DOC = "doc";

  private EmbeddingDocument createDocument() {
    EmbeddingDocument document = Pdo.create(EmbeddingDocument.class, getDomainContext());
    document.setText(DOC);
    document.getDetail().setText("detail");
    document.getDetail().getRemark().setText("remark");
    document.save();
    assertPersisted(DOC, "detail", "remark");
    return document;
  }

  private void assertPersisted(String text, String detail, String remark) {
    EmbeddingDocument document = Pdo.create(EmbeddingDocument.class, getDomainContext()).selectByText(text);
    assertEquals(document.getDetail().getText(), detail);
    assertEquals(document.getDetail().getRemark().getText(), remark);
  }

  private void assertEmbedded(EmbeddingDocument document) {
    assertSame(document.getDetail().getEmbeddingParent(), document);
    assertSame(document.getDetail().getRemark().getEmbeddingParent(), document.getDetail());
  }

  /**
   * Verifies that the original objects are back, unmodified, and still belong to the document.
   *
   * @param document the reverted document
   * @param detail the original embedded object
   * @param remark the original object embedded in the embedded object
   */
  private void assertReverted(EmbeddingDocument document, EmbeddedDetail detail, EmbeddedRemark remark) {
    assertSame(document.getDetail(), detail);
    assertSame(detail.getRemark(), remark);
    assertEquals(detail.getText(), "detail");
    assertEquals(remark.getText(), "remark");
    assertEmbedded(document);
    assertFalse(document.isModified());
    remark.setText("remark2");
    assertTrue(document.isModified());
    detail.setText("detail2");
    document.save();
    assertPersisted(DOC, "detail2", "remark2");
  }


  @Test
  public void testRevertChanges() {
    EmbeddingDocument document = createDocument();
    EmbeddedDetail detail = document.getDetail();
    EmbeddedRemark remark = detail.getRemark();
    EmbeddingDocument snapshot = document.createSnapshot();
    detail.setText("changed");
    remark.setText("changed");
    document.revertToSnapshot(snapshot);
    assertReverted(document, detail, remark);
  }

  @Test
  public void testRevertAfterReplace() {
    EmbeddingDocument document = createDocument();
    EmbeddedDetail detail = document.getDetail();
    EmbeddedRemark remark = detail.getRemark();
    EmbeddingDocument snapshot = document.createSnapshot();
    detail.setRemark(document.on(EmbeddedRemark.class));
    detail.getRemark().setText("new");
    document.setDetail(document.on(EmbeddedDetail.class));
    document.getDetail().setText("new");
    document.revertToSnapshot(snapshot);
    assertReverted(document, detail, remark);
  }

  @Test
  public void testRevertAfterRemove() {
    EmbeddingDocument document = createDocument();
    EmbeddedDetail detail = document.getDetail();
    EmbeddedRemark remark = detail.getRemark();
    EmbeddingDocument snapshot = document.createSnapshot();
    detail.setRemark(null);
    document.setDetail(null);
    document.revertToSnapshot(snapshot);
    assertReverted(document, detail, remark);
  }

  /**
   * Embedded objects are created on demand.
   */
  @Test
  public void testRevertToNotCreated() {
    EmbeddingDocument document = Pdo.create(EmbeddingDocument.class, getDomainContext());
    EmbeddingDocument snapshot = document.createSnapshot();
    document.setText(DOC);
    document.getDetail().setText("detail");
    document.revertToSnapshot(snapshot);
    assertEquals(document.getText(), snapshot.getText());
    assertTrue(document.getDetail().getText() == null || document.getDetail().getText().isEmpty());
  }

  @Test
  public void testCopy() {
    EmbeddingDocument document = createDocument();
    EmbeddingDocument copy = document.copy();
    assertTrue(copy.isNew());
    assertNotSame(copy.getDetail(), document.getDetail());
    assertNotSame(copy.getDetail().getRemark(), document.getDetail().getRemark());
    assertEmbedded(copy);
    assertEmbedded(document);
    copy.setText("copy");
    copy.getDetail().getRemark().setText("remark of copy");
    copy.save();
    assertPersisted("copy", "detail", "remark of copy");
    assertPersisted(DOC, "detail", "remark");
    assertEquals(document.getDetail().getRemark().getText(), "remark");
  }

}
