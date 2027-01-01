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

import java.util.List;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotSame;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

/**
 * Tests the generated code of untracked component lists.<br>
 * The lines are deleted one by one ({@code delete = cascade}) and have components of their own.
 * The items are deleted by a single statement and loaded eagerly.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class PlainListComponentDbTest extends AbstractPersistenceDbTest {

  private PlainListDocument createDocument() {
    PlainListDocument document = Pdo.create(PlainListDocument.class, getDomainContext());
    document.setText("doc");
    for (String text : new String[] { "a", "b", "c" }) {
      addLine(document, text);
      addItem(document, text);
    }
    document.save();
    assertRows("doc", "a b c", "a b c", "a b c");
    return document;
  }

  private void addLine(PlainListDocument document, String text) {
    PlainListLine line = document.on(PlainListLine.class);
    line.setText(text);
    PlainListPart part = document.on(PlainListPart.class);
    part.setText(text);
    line.getParts().add(part);
    document.getLines().add(line);
  }

  private void addItem(PlainListDocument document, String text) {
    PlainListItem item = document.on(PlainListItem.class);
    item.setText(text);
    document.getItems().add(item);
  }

  private PlainListDocument select(PlainListDocument document) {
    return Pdo.create(PlainListDocument.class, getDomainContext()).select(document.getId());
  }

  private void assertRows(String documents, String lines, String parts, String items) {
    assertEquals(selectStrings("SELECT dtext FROM plainlistdocument ORDER BY dtext"), documents, "documents");
    assertEquals(selectStrings("SELECT dtext FROM plainlistline ORDER BY dtext"), lines, "lines");
    assertEquals(selectStrings("SELECT dtext FROM plainlistpart ORDER BY dtext"), parts, "parts");
    assertEquals(selectStrings("SELECT dtext FROM plainlistitem ORDER BY dtext"), items, "items");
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

  private String texts(List<PlainListLine> lines) {
    return String.join(" ", lines.stream().map(PlainListLine::getText).toList());
  }


  @Test
  public void testSelect() {
    PlainListDocument document = select(createDocument());
    assertTrue(document.isItemsLoaded());    // eager
    assertEquals(document.getItems().size(), 3);
    assertFalse(document.isLinesLoaded());   // lazy
    assertEquals(texts(document.getLines()), "a b c");
    assertEquals(document.getLines().getFirst().getParts().size(), 1);
  }

  @Test
  public void testDelete() {
    createDocument().delete();
    assertRows("", "", "", "");
  }

  @Test
  public void testDeleteUnloaded() {
    select(createDocument()).delete();
    assertRows("", "", "", "");
  }

  @Test
  public void testDeleteLoaded() {
    PlainListDocument document = select(createDocument());
    document.getLines().forEach(PlainListLine::getParts);
    document.delete();
    assertRows("", "", "", "");
  }

  /**
   * The removed components are not in the lists anymore, but still in the database.
   */
  @Test
  public void testDeleteWithRemovedComponents() {
    PlainListDocument document = select(createDocument());
    document.getLines().removeFirst();
    document.getItems().removeFirst();
    document.delete();
    assertRows("", "", "", "");
  }

  @Test
  public void testAddChangeAndRemove() {
    PlainListDocument document = select(createDocument());
    document.getLines().removeFirst();
    document.getLines().getFirst().setText("changed");
    addLine(document, "d");
    document.getItems().removeFirst();
    document.getItems().getFirst().setText("changed");
    addItem(document, "d");
    document.save();
    assertRows("doc", "c changed d", "b c d", "c changed d");
    document.save();    // nothing changed
    assertRows("doc", "c changed d", "b c d", "c changed d");
  }

  /**
   * The parts are not loaded: saving the lines must not delete them.
   */
  @Test
  public void testSaveKeepsUnloadedComponents() {
    PlainListDocument document = select(createDocument());
    assertFalse(document.getLines().getFirst().isPartsLoaded());
    document.setText("changed");
    document.save();
    assertRows("changed", "a b c", "a b c", "a b c");
  }

  /**
   * Existing lines are updated, not deleted and inserted again.
   */
  @Test
  public void testSaveUpdatesLines() {
    PlainListDocument document = select(createDocument());
    PlainListLine line = document.getLines().getFirst();
    long id = line.getId();
    long serial = line.getSerial();
    line.setText("changed");
    document.save();
    assertEquals(line.getId(), id);
    assertEquals(line.getSerial(), serial + 1);
    assertRows("doc", "b c changed", "a b c", "a b c");
  }

  @Test
  public void testRevert() {
    PlainListDocument document = select(createDocument());
    List<PlainListLine> lines = document.getLines();
    PlainListLine first = lines.getFirst();
    PlainListDocument snapshot = document.createSnapshot();
    first.setText("changed");
    lines.removeFirst();
    addLine(document, "d");
    document.getItems().clear();
    assertEquals(texts(snapshot.getLines()).split(" ").length, 3);

    document.revertToSnapshot(snapshot);
    assertSame(document.getLines(), lines);
    assertSame(lines.getFirst(), first);
    assertEquals(texts(lines), "a b c");
    assertEquals(document.getItems().size(), 3);
    document.save();
    assertRows("doc", "a b c", "a b c", "a b c");
  }

  @Test
  public void testRevertToUnloaded() {
    PlainListDocument document = select(createDocument());
    PlainListDocument snapshot = document.createSnapshot();
    document.getLines().clear();
    document.revertToSnapshot(snapshot);
    assertFalse(document.isLinesLoaded());
    assertEquals(texts(document.getLines()), "a b c");
  }

  @Test
  public void testCopy() {
    PlainListDocument document = select(createDocument());
    document.loadComponents(false);
    PlainListDocument copy = document.copy();
    assertEquals(texts(copy.getLines()), "a b c");
    assertEquals(copy.getItems().size(), 3);
    assertNotSame(copy.getLines().getFirst(), document.getLines().getFirst());
    assertTrue(copy.getLines().getFirst().isNew());
    copy.save();
    assertRows("doc doc", "a a b b c c", "a a b b c c", "a a b b c c");
  }

  @Test
  public void testImmutable() {
    PlainListDocument document = select(createDocument());
    document.setImmutable(true);
    assertImmutable(document);    // the items were loaded before, the lines are loaded now
    document.setImmutable(false);
    document.getLines().removeFirst();
    document.getItems().getFirst().setText("changed");
    document.save();
    assertRows("doc", "b c", "b c", "b c changed");
  }

  @Test
  public void testRevertImmutable() {
    PlainListDocument document = select(createDocument());
    document.getLines();
    PlainListDocument snapshot = document.createSnapshot();
    document.setImmutable(true);
    document.revertToSnapshot(snapshot);
    document.getLines().removeFirst();
    assertEquals(texts(document.getLines()), "b c");

    document = select(document);
    document.getLines();
    document.setImmutable(true);
    snapshot = document.createSnapshot();
    document.setImmutable(false);
    document.getLines().removeFirst();
    document.revertToSnapshot(snapshot);
    assertEquals(texts(document.getLines()), "a b c");
    assertImmutable(document);
  }

  private void assertImmutable(PlainListDocument document) {
    assertThrows(RuntimeException.class, () -> document.getLines().removeFirst());
    assertThrows(RuntimeException.class, () -> document.getItems().clear());
    assertThrows(RuntimeException.class, () -> document.getLines().getFirst().setText("changed"));
    assertThrows(RuntimeException.class, () -> document.getLines().getFirst().getParts().clear());
    assertThrows(RuntimeException.class, () -> document.getItems().getFirst().setText("changed"));
  }

}
