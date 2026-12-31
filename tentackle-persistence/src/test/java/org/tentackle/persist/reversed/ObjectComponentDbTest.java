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
import org.tentackle.session.PersistenceException;
import org.tentackle.session.SavepointHandle;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNotSame;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

/**
 * Tests the generated code of a component object relation that is not reversed, with database integrity.
 * <p>
 * The parent refers to its component. Hence, the database refuses to delete the component as long as the parent
 * refers to it, and a removed component must be deleted after the parent has been updated.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class ObjectComponentDbTest extends AbstractPersistenceDbTest {

  private static final String DOC = "doc";

  private ObjectDocument createDocument() {
    ObjectDocument document = Pdo.create(ObjectDocument.class, getDomainContext());
    document.setText(DOC);
    document.setHeader(createHeader("old"));
    document.save();
    return document;
  }

  private ObjectHeader createHeader(String text) {
    ObjectHeader header = Pdo.create(ObjectHeader.class, getDomainContext());
    header.setText(text);
    return header;
  }

  private ObjectDocument selectDocument() {
    return Pdo.create(ObjectDocument.class, getDomainContext()).selectByText(DOC);
  }

  /**
   * Counts the headers by SQL, because components cannot be selected without their root entity.
   *
   * @return the number of rows
   */
  private int countHeaders() {
    return count("SELECT COUNT(*) FROM objectheader");
  }

  private boolean isHeaderPersisted(long id) {
    return count("SELECT COUNT(*) FROM objectheader WHERE id=" + id) == 1;
  }

  private int count(String sql) {
    try (ResultSetWrapper rs = getSession().createStatement().executeQuery(sql)) {
      assertTrue(rs.next());
      return rs.getInt(1);
    }
  }

  /**
   * Verifies that the document survived and the old header is gone.
   *
   * @param oldHeaderId the id of the replaced or removed header
   * @param text the text of the new header, null if there must be none
   */
  private void assertHeaderReplaced(long oldHeaderId, String text) {
    assertFalse(isHeaderPersisted(oldHeaderId));
    ObjectDocument document = selectDocument();
    assertNotNull(document, "the parent must not be deleted along with its old component");
    if (text == null) {
      assertNull(document.getHeader());
      assertNull(document.getHeaderId());
      assertEquals(countHeaders(), 0);
    }
    else {
      assertEquals(document.getHeader().getText(), text);
      assertEquals(countHeaders(), 1);
    }
  }


  @Test
  public void testReplace() {
    ObjectDocument document = createDocument();
    long oldId = document.getHeaderId();
    document.setHeader(createHeader("new"));
    document.save();
    assertFalse(document.isModified());
    assertHeaderReplaced(oldId, "new");
    // must not be deleted twice
    document.setText(DOC);
    document.getHeader().setText("newer");
    document.save();
    assertHeaderReplaced(oldId, "newer");
  }

  @Test
  public void testReplaceUnloaded() {
    createDocument();
    ObjectDocument document = selectDocument();
    long oldId = document.getHeaderId();
    assertFalse(document.isHeaderLoaded());
    document.setHeader(createHeader("new"));
    document.save();
    assertHeaderReplaced(oldId, "new");
  }

  @Test
  public void testRemove() {
    ObjectDocument document = createDocument();
    long oldId = document.getHeaderId();
    document.setHeader(null);
    document.save();
    assertHeaderReplaced(oldId, null);
  }

  @Test
  public void testRemoveUnloaded() {
    createDocument();
    ObjectDocument document = selectDocument();
    long oldId = document.getHeaderId();
    assertFalse(document.isHeaderLoaded());
    document.setHeader(null);
    document.save();
    assertHeaderReplaced(oldId, null);
  }

  /**
   * A component that is set again must not be deleted.
   */
  @Test
  public void testRemoveAndSetBack() {
    ObjectDocument document = createDocument();
    ObjectHeader header = document.getHeader();
    document.setHeader(null);
    document.setHeader(header);
    document.save();
    assertEquals(selectDocument().getHeader(), header);
    assertEquals(countHeaders(), 1);
    // must be remembered again
    document.setHeader(null);
    document.save();
    assertHeaderReplaced(header.getId(), null);
  }

  @Test
  public void testReplaceAndSetBack() {
    ObjectDocument document = createDocument();
    ObjectHeader header = document.getHeader();
    document.setHeader(createHeader("new"));
    document.setHeader(header);
    document.save();
    assertEquals(selectDocument().getHeader(), header);
    assertEquals(countHeaders(), 1);
  }

  /**
   * Pre-commits must not register further pre-commits, hence the generated code must not depend on them.
   */
  @Test
  public void testReplaceWithinPreCommit() {
    ObjectDocument document = createDocument();
    long oldId = document.getHeaderId();
    getSession().preCommit(_ -> {
      document.setHeader(createHeader("new"));
      document.save();
    });
    getSession().runPreCommits();
    assertHeaderReplaced(oldId, "new");
  }

  @Test
  public void testRollback() {
    ObjectDocument document = createDocument();
    long oldId = document.getHeaderId();
    SavepointHandle savepoint = getSession().setSavepoint();
    document.setHeader(createHeader("new"));
    document.save();
    getSession().rollback(savepoint);
    assertEquals(selectDocument().getHeaderId(), Long.valueOf(oldId));
    assertEquals(selectDocument().getHeader().getText(), "old");
    assertEquals(countHeaders(), 1);
  }

  /**
   * Deleting the component's row by accident must not delete the aggregate.
   */
  @Test
  public void testDatabaseRefusesToDeleteReferencedComponent() {
    ObjectDocument document = createDocument();
    // some databases, such as PostgreSQL, refuse any further statement after an error until rolled back
    SavepointHandle savepoint = getSession().setSavepoint();
    assertThrows(PersistenceException.class,
                 () -> getSession().createStatement().executeUpdate("DELETE FROM objectheader"));
    getSession().rollback(savepoint);
    assertNotNull(selectDocument());
    assertTrue(isHeaderPersisted(document.getHeaderId()));
  }

  /**
   * The database cannot delete the component along with its parent. Hence, the generated code must do it.
   */
  @Test
  public void testDelete() {
    createDocument().delete();
    assertAllDeleted();
  }

  @Test
  public void testDeleteUnloaded() {
    createDocument();
    ObjectDocument document = selectDocument();
    assertFalse(document.isHeaderLoaded());
    document.delete();
    assertAllDeleted();
  }

  @Test
  public void testDeleteWithoutComponent() {
    ObjectDocument document = createDocument();
    document.setHeader(null);
    document.save();
    document.delete();
    assertAllDeleted();
  }

  /**
   * The replacement was not saved, i.e., the old component is still in the database.
   */
  @Test
  public void testDeleteWithPendingReplacement() {
    ObjectDocument document = createDocument();
    document.setHeader(createHeader("new"));
    document.delete();
    assertAllDeleted();
  }

  @Test
  public void testDeleteWithPendingRemoval() {
    createDocument();
    ObjectDocument document = selectDocument();
    document.setHeader(null);
    document.delete();
    assertAllDeleted();
  }

  @Test
  public void testDeleteAndRollback() {
    ObjectDocument document = createDocument();
    SavepointHandle savepoint = getSession().setSavepoint();
    document.delete();
    assertAllDeleted();
    getSession().rollback(savepoint);
    assertEquals(selectDocument().getHeader().getText(), "old");
  }

  @Test
  public void testDeletePlainWithComponents() {
    createDocument();
    ((ObjectDocumentPersistenceImpl) selectDocument().getPersistenceDelegate()).deletePlainWithComponents();
    assertAllDeleted();
  }

  private void assertAllDeleted() {
    assertNull(selectDocument());
    assertEquals(countHeaders(), 0);
  }

  @Test
  public void testRevertAfterReplace() {
    ObjectDocument document = createDocument();
    ObjectHeader header = document.getHeader();
    ObjectDocument snapshot = document.createSnapshot();
    document.setHeader(createHeader("new"));
    header.setText("changed");
    document.revertToSnapshot(snapshot);
    assertHeaderReverted(document, header);
  }

  @Test
  public void testRevertAfterRemove() {
    ObjectDocument document = createDocument();
    ObjectHeader header = document.getHeader();
    ObjectDocument snapshot = document.createSnapshot();
    document.setHeader(null);
    document.revertToSnapshot(snapshot);
    assertHeaderReverted(document, header);
  }

  /**
   * Verifies that the original header is back and not deleted when the document is saved.
   *
   * @param document the reverted document
   * @param header the original header
   */
  private void assertHeaderReverted(ObjectDocument document, ObjectHeader header) {
    assertSame(document.getHeader(), header);
    assertEquals(header.getText(), "old");
    assertEquals(document.getHeaderId(), Long.valueOf(header.getId()));
    assertFalse(document.isModified());
    header.setText("reverted");
    document.save();
    assertEquals(selectDocument().getHeader(), header);
    assertEquals(selectDocument().getHeader().getText(), "reverted");
    assertEquals(countHeaders(), 1);
  }

  @Test
  public void testRevertToPendingReplacement() {
    ObjectDocument document = createDocument();
    long oldId = document.getHeaderId();
    ObjectHeader header = createHeader("new");
    document.setHeader(header);
    ObjectDocument snapshot = document.createSnapshot();
    document.setHeader(null);
    document.revertToSnapshot(snapshot);
    assertSame(document.getHeader(), header);
    document.save();
    assertHeaderReplaced(oldId, "new");
  }

  @Test
  public void testRevertToNotLoaded() {
    createDocument();
    ObjectDocument document = selectDocument();
    ObjectDocument snapshot = document.createSnapshot();
    document.setHeader(null);
    document.revertToSnapshot(snapshot);
    assertFalse(document.isHeaderLoaded());
    assertFalse(document.isModified());
    document.setText(DOC);
    assertEquals(document.getHeader().getText(), "old");
    document.getHeader().setText("reverted");
    document.save();
    assertEquals(selectDocument().getHeader().getText(), "reverted");
    assertEquals(countHeaders(), 1);
  }

  @Test
  public void testRevertToNone() {
    ObjectDocument document = createDocument();
    long oldId = document.getHeaderId();
    document.setHeader(null);
    document.save();
    ObjectDocument snapshot = document.createSnapshot();
    document.setHeader(createHeader("new"));
    document.revertToSnapshot(snapshot);
    assertNull(document.getHeader());
    assertFalse(document.isModified());
    document.setText(DOC);
    document.save();
    assertHeaderReplaced(oldId, null);
  }

  @Test
  public void testCopy() {
    ObjectDocument document = createDocument();
    ObjectDocument copy = document.copy();
    assertTrue(copy.isNew());
    assertNotSame(copy.getHeader(), document.getHeader());
    assertTrue(copy.getHeader().isNew());
    copy.setText("copy");
    copy.save();
    assertNotEquals(copy.getHeaderId(), document.getHeaderId());
    assertEquals(selectDocument().getHeader(), document.getHeader());
    assertEquals(countHeaders(), 2);
  }

  /**
   * The removed component belongs to the original and must not be deleted by the copy.
   */
  @Test
  public void testCopyWithPendingReplacement() {
    ObjectDocument document = createDocument();
    long oldId = document.getHeaderId();
    document.setHeader(createHeader("new"));
    ObjectDocument copy = document.copy();
    copy.setText("copy");
    copy.save();
    copy.getHeader().setText("newer");
    copy.save();
    assertTrue(isHeaderPersisted(oldId));
    document.save();
    assertFalse(isHeaderPersisted(oldId));
    assertEquals(countHeaders(), 2);
  }

}
