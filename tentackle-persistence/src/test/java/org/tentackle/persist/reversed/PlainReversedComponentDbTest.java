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

import java.util.List;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;

/**
 * Tests the reversed components of an untracked aggregate.<br>
 * Both components are of the same type and distinguished by an additional attribute, see {@code args} in the model.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class PlainReversedComponentDbTest extends AbstractPersistenceDbTest {

  private PlainDocument createDocument() {
    PlainDocument document = Pdo.create(PlainDocument.class, getDomainContext());
    document.setText("doc");
    document.setHeader(createHeader("header"));
    document.save();
    return document;
  }

  private PlainHeader createHeader(String text) {
    PlainHeader header = Pdo.create(PlainHeader.class, getDomainContext());
    header.setText(text);
    return header;
  }

  private PlainDocument find() {
    return Pdo.create(PlainDocument.class, getDomainContext()).selectByText("doc");
  }

  private int countHeaders() {
    return Pdo.create(PlainHeader.class, getDomainContext()).selectAll().size();
  }


  @Test
  public void testInsertAndSelect() {
    createDocument();
    PlainDocument document = find();
    assertEquals(document.getHeader().getText(), "header");
    assertSame(document.getHeader().getDocument(), document);
    document = Pdo.create(PlainDocument.class, getDomainContext()).selectJoined("doc");
    assertEquals(document.getHeader().getText(), "header");
  }

  @Test
  public void testUpdate() {
    PlainDocument document = createDocument();
    document.getHeader().setText("changed");
    document.save();
    assertEquals(find().getHeader().getText(), "changed");
    assertEquals(countHeaders(), 1);
  }

  @Test
  public void testReplace() {
    createDocument();
    PlainDocument document = find();
    document.setHeader(createHeader("new"));
    document.save();
    assertEquals(find().getHeader().getText(), "new");
    assertEquals(countHeaders(), 1);
  }

  @Test
  public void testRemove() {
    PlainDocument document = createDocument();
    document.setHeader(null);
    document.save();
    assertNotNull(find());
    assertNull(find().getHeader());
    assertEquals(countHeaders(), 0);
  }

  @Test
  public void testDelete() {
    createDocument();
    find().delete();
    assertNull(find());
    assertEquals(countHeaders(), 0);
  }

  @Test
  public void testComponentsOfTheSameType() {
    PlainDocument document = createDocument();
    document.setSubHeader(createHeader("sub"));
    document.save();
    assertEquals(countHeaders(), 2);
    for (PlainDocument loaded : List.of(find(),
                                        Pdo.create(PlainDocument.class, getDomainContext()).selectJoined("doc"))) {
      assertEquals(loaded.getHeader().getText(), "header");
      assertTrue(loaded.getHeader().isMain());
      assertEquals(loaded.getSubHeader().getText(), "sub");
      assertFalse(loaded.getSubHeader().isMain());
    }

    document = find();
    document.setHeader(null);
    document.save();
    assertNull(find().getHeader());
    assertEquals(find().getSubHeader().getText(), "sub");

    find().delete();
    assertEquals(countHeaders(), 0);
  }

}
