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
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

/**
 * Tests that changes of embedded objects are detected and saved.<br>
 * Embedded objects are stored in the row of their parent. Hence, changing them modifies the parent.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class EmbeddedModificationDbTest extends AbstractPersistenceDbTest {

  private static final String DOC = "doc";

  private EmbeddingDocument createDocument() {
    EmbeddingDocument document = Pdo.create(EmbeddingDocument.class, getDomainContext());
    document.setText(DOC);
    document.getDetail().setText("detail");
    document.getDetail().getRemark().setText("remark");
    document.save();
    assertUnmodified(document);
    return document;
  }

  private EmbeddingDocument selectDocument() {
    return Pdo.create(EmbeddingDocument.class, getDomainContext()).selectByText(DOC);
  }

  private void assertUnmodified(EmbeddingDocument document) {
    assertFalse(document.isModified());
    assertFalse(document.attributesModified());
    assertTrue(document.isValidated());
    assertFalse(document.getDetail().isModified());
    assertFalse(document.getDetail().getRemark().isModified());
  }

  private void saveAndVerify(EmbeddingDocument document, String detail, String remark) {
    assertTrue(document.isModified());
    assertTrue(document.attributesModified(), "embedded attributes belong to the row of the document");
    assertFalse(document.isValidated(), "embedded objects must be validated along with the document");
    long serial = document.getSerial();
    document.save();
    assertEquals(document.getSerial(), serial + 1);
    assertUnmodified(document);
    EmbeddingDocument persisted = selectDocument();
    assertUnmodified(persisted);
    assertEquals(persisted.getSerial(), document.getSerial());
    assertEquals(persisted.getDetail().getText(), detail);
    assertEquals(persisted.getDetail().getRemark().getText(), remark);
  }


  @Test
  public void testChangeEmbeddedOnly() {
    EmbeddingDocument document = createDocument();
    document.getDetail().setText("changed");
    saveAndVerify(document, "changed", "remark");
  }

  @Test
  public void testChangeNestedOnly() {
    EmbeddingDocument document = createDocument();
    document.getDetail().getRemark().setText("changed");
    saveAndVerify(document, "detail", "changed");
  }

  @Test
  public void testChangeLoaded() {
    createDocument();
    EmbeddingDocument document = selectDocument();
    assertUnmodified(document);
    document.getDetail().getRemark().setText("changed");
    saveAndVerify(document, "detail", "changed");
    // again, after the state was cleared by saving
    document.getDetail().setText("changed too");
    saveAndVerify(document, "changed too", "changed");
  }

  @Test
  public void testSameValueIsNoChange() {
    EmbeddingDocument document = createDocument();
    document.getDetail().setText("detail");
    document.getDetail().getRemark().setText("remark");
    assertUnmodified(document);
  }

  @Test
  public void testReplaceEmbedded() {
    EmbeddingDocument document = createDocument();
    EmbeddedDetail detail = document.on(EmbeddedDetail.class);
    detail.setText("new");
    detail.getRemark().setText("new remark");
    document.setDetail(detail);
    saveAndVerify(document, "new", "new remark");
    document.getDetail().setRemark(document.on(EmbeddedRemark.class));
    assertTrue(document.isModified(), "an empty object differs from the persisted one");
    document.getDetail().getRemark().setText("newer remark");
    saveAndVerify(document, "new", "newer remark");
  }

  @Test
  public void testRemoveEmbedded() {
    EmbeddingDocument document = createDocument();
    String empty = document.on(EmbeddedDetail.class).getText();
    document.setDetail(null);
    saveAndVerify(document, empty, empty);
  }

  /**
   * Creating the embedded object on demand must not change the state of its parent.
   */
  @Test
  public void testGetterHasNoSideEffect() {
    EmbeddingDocument document = Pdo.create(EmbeddingDocument.class, getDomainContext());
    assertFalse(document.isValidated());
    document.getDetail().getRemark();
    assertFalse(document.isValidated(), "new documents must be validated");
    assertTrue(document.isModified(), "new documents are modified by definition");
  }

  @Test
  public void testImmutable() {
    EmbeddingDocument document = createDocument();
    document.getDetail().setText("changed");
    assertThrows(RuntimeException.class, () -> document.setImmutable(true));
    EmbeddingDocument loaded = selectDocument();
    loaded.setImmutable(true);
    assertThrows(RuntimeException.class, () -> loaded.getDetail().setText("changed"));
    assertThrows(RuntimeException.class, () -> loaded.setDetail(null));
  }

  @Test
  public void testValidateIncludesEmbedded() {
    EmbeddingDocument document = createDocument();
    document.getDetail().getRemark().setText("changed");
    assertFalse(document.isValidated());
    document.validate();
    assertTrue(document.isValidated(), "must not be validated again when saved");
    document.getDetail().setText("changed");
    assertFalse(document.isValidated());
  }

}
