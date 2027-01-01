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
 * Tests the generated code of components with an abstract class, i.e., the concrete class differs from object to object.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class PolymorphicComponentDbTest extends AbstractPersistenceDbTest {

  private PolyDocument createDocument() {
    PolyDocument document = Pdo.create(PolyDocument.class, getDomainContext());
    document.setText("doc");
    document.setMain(createNestedLine(document, "main"));
    document.getLines().add(createTextLine(document, "a"));
    document.getLines().add(createNestedLine(document, "b"));
    document.save();
    assertRows("doc", "a b main", "a", "b main", "a b main subb submain");
    return document;
  }

  private PolyTextLine createTextLine(PolyDocument document, String text) {
    PolyTextLine line = document.on(PolyTextLine.class);
    line.setText(text);
    line.setNote(text);
    line.getParts().add(createPart(document, text));
    return line;
  }

  private PolyNestedLine createNestedLine(PolyDocument document, String text) {
    PolyNestedLine line = document.on(PolyNestedLine.class);
    line.setText(text);
    line.setTitle(text);
    line.getParts().add(createPart(document, text));
    line.getSubParts().add(createPart(document, "sub" + text));
    return line;
  }

  private PolyPart createPart(PolyDocument document, String text) {
    PolyPart part = document.on(PolyPart.class);
    part.setText(text);
    return part;
  }

  private PolyDocument select(PolyDocument document) {
    return Pdo.create(PolyDocument.class, getDomainContext()).select(document.getId());
  }

  private void assertRows(String documents, String lines, String textLines, String nestedLines, String parts) {
    assertEquals(selectStrings("SELECT dtext FROM polydocument ORDER BY dtext"), documents, "documents");
    assertEquals(selectStrings("SELECT dtext FROM polyline ORDER BY dtext"), lines, "lines");
    assertEquals(selectStrings("SELECT note FROM polytextline ORDER BY note"), textLines, "text lines");
    assertEquals(selectStrings("SELECT title FROM polynestedline ORDER BY title"), nestedLines, "nested lines");
    assertEquals(selectStrings("SELECT dtext FROM polypart ORDER BY dtext"), parts, "parts");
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

  private String texts(List<PolyLine<?>> lines) {
    return String.join(" ", lines.stream().map(PolyLine::getText).sorted().toList());
  }


  @Test
  public void testSelect() {
    PolyDocument document = select(createDocument());
    assertTrue(document.getMain() instanceof PolyNestedLine);
    assertEquals(texts(document.getLines()), "a b");
    assertEquals(document.getLines().stream().filter(line -> line instanceof PolyTextLine).count(), 1);
    assertFalse(document.isModified());
    document.getLines().getFirst().setText("changed");
    assertTrue(document.isModified());
  }

  @Test
  public void testChange() {
    PolyDocument document = select(createDocument());
    document.getLines().removeIf(line -> line instanceof PolyNestedLine);
    document.getLines().getFirst().setText("changed");
    document.getLines().add(createNestedLine(document, "c"));
    document.setMain(createTextLine(document, "new"));
    document.save();
    assertRows("doc", "c changed new", "a new", "c", "a c new subc");
  }

  @Test
  public void testDelete() {
    PolyDocument document = select(createDocument());
    document.getLines().removeFirst();    // still in the database
    document.delete();
    assertRows("", "", "", "", "");
  }

  @Test
  public void testDeleteUnloaded() {
    select(createDocument()).delete();
    assertRows("", "", "", "", "");
  }

  /**
   * The parts of the superclass must be deleted and inserted too.
   */
  @Test
  public void testPlainWithComponents() {
    PolyDocument document = select(createDocument());
    document.loadComponents(false);
    PolyDocumentPersistenceImpl po = (PolyDocumentPersistenceImpl) document.getPersistenceDelegate();
    po.deletePlainWithComponents();
    assertRows("", "", "", "", "");
    po.insertPlainWithComponents();
    assertRows("doc", "a b main", "a", "b main", "a b main subb submain");
  }

  @Test
  public void testRevert() {
    PolyDocument document = select(createDocument());
    PolyLine<?> main = document.getMain();
    PolyLine<?> first = document.getLines().getFirst();
    String firstText = first.getText();
    PolyDocument snapshot = document.createSnapshot();
    main.setText("changed");
    document.setMain(null);
    first.setText("changed");
    document.getLines().removeFirst();
    document.revertToSnapshot(snapshot);
    assertSame(document.getMain(), main);
    assertEquals(main.getText(), "main");
    assertSame(document.getLines().getFirst(), first);
    assertEquals(first.getText(), firstText);
    document.save();
    assertRows("doc", "a b main", "a", "b main", "a b main subb submain");
  }

  @Test
  public void testCopy() {
    PolyDocument document = select(createDocument());
    document.loadComponents(false);
    PolyDocument copy = document.copy();
    assertNotSame(copy.getMain(), document.getMain());
    assertTrue(copy.getMain() instanceof PolyNestedLine);
    copy.save();
    assertRows("doc doc", "a a b b main main", "a a", "b b main main", "a a b b main main subb subb submain submain");
  }

  @Test
  public void testImmutable() {
    PolyDocument document = select(createDocument());
    document.setImmutable(true);
    assertThrows(RuntimeException.class, () -> document.getLines().removeFirst());
    assertThrows(RuntimeException.class, () -> document.getLines().getFirst().setText("changed"));
    assertThrows(RuntimeException.class, () -> document.getMain().setText("changed"));
  }

}
