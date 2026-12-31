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
import org.tentackle.pdo.PersistentDomainObject;
import org.tentackle.persist.AbstractPersistenceDbTest;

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
 * Tests the generated code of reversed component relations.
 * <p>
 * The generated code depends on the integrity, hence there is one subclass for an aggregate with database integrity
 * and another one without. The columns holding the parent id are backed by a unique index.
 *
 * @param <D> the document type, i.e., the root entity
 * @param <H> the header type, a lazy component
 * @param <F> the footer type, another component
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public abstract class AbstractReversedComponentDbTest<D extends PersistentDomainObject<D>,
                                                      H extends PersistentDomainObject<H>,
                                                      F extends PersistentDomainObject<F>>
       extends AbstractPersistenceDbTest {

  /** the document's text. */
  protected static final String DOC = "doc";

  protected abstract Class<D> documentClass();
  protected abstract Class<H> headerClass();
  protected abstract Class<F> footerClass();

  protected abstract void setText(D document, String text);
  protected abstract H getHeader(D document);
  protected abstract void setHeader(D document, H header);
  protected abstract boolean isHeaderLoaded(D document);
  protected abstract F getFooter(D document);
  protected abstract void setFooter(D document, F footer);
  protected abstract boolean isFooterLoaded(D document);
  protected abstract D selectByText(String text);
  protected abstract D selectJoined(String text);

  protected abstract String getHeaderText(H header);
  protected abstract void setHeaderText(H header, String text);
  protected abstract D getHeaderDocument(H header);
  protected abstract long getHeaderDocumentId(H header);
  protected abstract D getFooterDocument(F footer);


  /**
   * Creates a persisted document with a header and a footer.
   *
   * @return the document
   */
  private D createDocument() {
    D document = Pdo.create(documentClass(), getDomainContext());
    setText(document, DOC);
    setHeader(document, createHeader("header"));
    setFooter(document, Pdo.create(footerClass(), getDomainContext()));
    document.save();
    return document;
  }

  private H createHeader(String text) {
    H header = Pdo.create(headerClass(), getDomainContext());
    setHeaderText(header, text);
    return header;
  }

  private H findHeader(long id) {
    return Pdo.create(headerClass(), getDomainContext()).select(id);
  }

  private F findFooter(long id) {
    return Pdo.create(footerClass(), getDomainContext()).select(id);
  }

  private int countHeaders() {
    return Pdo.create(headerClass(), getDomainContext()).selectAll().size();
  }


  @Test
  public void testInsertAndLazySelect() {
    D document = createDocument();
    assertFalse(document.isModified());
    assertEquals(getHeaderDocumentId(getHeader(document)), document.getId());

    D loaded = selectByText(DOC);
    assertNotSame(loaded, document);
    assertFalse(isHeaderLoaded(loaded));
    H header = getHeader(loaded);
    assertTrue(isHeaderLoaded(loaded));
    assertEquals(header, getHeader(document));
    assertEquals(getHeaderText(header), "header");
    assertSame(getHeaderDocument(header), loaded, "component must refer to its parent instance");
    assertEquals(getFooter(loaded), getFooter(document));
    assertSame(getFooterDocument(getFooter(loaded)), loaded);
    assertFalse(loaded.isModified());
  }

  @Test
  public void testNoComponent() {
    D document = Pdo.create(documentClass(), getDomainContext());
    setText(document, DOC);
    assertNull(getHeader(document));
    document.save();
    D loaded = selectByText(DOC);
    assertNull(getHeader(loaded));
    assertNull(getFooter(loaded));
    // null-safe?
    assertEquals(loaded.loadComponents(false).getAll().size(), 1);
    assertFalse(loaded.isModified());
    loaded.setImmutable(true);
    loaded.setImmutable(false);
    D joined = selectJoined(DOC);
    assertNull(getHeader(joined));
    loaded.delete();
    assertNull(selectByText(DOC));
  }

  @Test
  public void testJoinedSelect() {
    createDocument();
    D loaded = selectJoined(DOC);
    assertTrue(isHeaderLoaded(loaded));
    assertTrue(isFooterLoaded(loaded));
    assertEquals(getHeaderText(getHeader(loaded)), "header");
    assertSame(getHeaderDocument(getHeader(loaded)), loaded);
    assertSame(getFooterDocument(getFooter(loaded)), loaded);
    assertFalse(loaded.isModified(), "loading via joins must not modify anything");
    assertEquals(loaded.loadComponents(true).getAll().size(), 3);
  }

  @Test
  public void testUpdateComponent() {
    createDocument();
    D loaded = selectByText(DOC);
    H header = getHeader(loaded);
    setHeaderText(header, "changed");
    assertTrue(loaded.isModified());
    loaded.save();
    H updated = getHeader(selectByText(DOC));
    assertEquals(getHeaderText(updated), "changed");
    assertEquals(updated.getId(), header.getId());
    assertEquals(updated.getSerial(), 2L);
  }

  @Test
  public void testAddComponent() {
    D document = Pdo.create(documentClass(), getDomainContext());
    setText(document, DOC);
    document.save();
    D loaded = selectByText(DOC);
    setHeader(loaded, createHeader("added"));
    assertTrue(loaded.isModified());
    loaded.save();
    assertEquals(getHeaderText(getHeader(selectByText(DOC))), "added");
  }

  @Test
  public void testReplace() {
    D document = createDocument();
    long oldId = getHeader(document).getId();
    setHeader(document, createHeader("new"));
    assertTrue(document.isModified());
    document.save();
    assertNull(findHeader(oldId));
    assertEquals(getHeaderText(getHeader(selectByText(DOC))), "new");
    assertEquals(countHeaders(), 1);
    assertFalse(document.isModified());

    // replace once again to verify that the first replacement is not remembered anymore
    setHeader(document, createHeader("newer"));
    document.save();
    assertEquals(getHeaderText(getHeader(selectByText(DOC))), "newer");
    assertEquals(countHeaders(), 1);
  }

  @Test
  public void testReplaceTwiceBeforeSave() {
    D document = createDocument();
    setHeader(document, createHeader("skipped"));
    setHeader(document, createHeader("new"));
    document.save();
    assertEquals(getHeaderText(getHeader(selectByText(DOC))), "new");
    assertEquals(countHeaders(), 1);
  }

  @Test
  public void testReplaceNotLoaded() {
    long oldId = getHeader(createDocument()).getId();
    D loaded = selectByText(DOC);
    assertFalse(isHeaderLoaded(loaded));
    setHeader(loaded, createHeader("new"));
    loaded.save();
    assertNull(findHeader(oldId));
    assertEquals(getHeaderText(getHeader(selectByText(DOC))), "new");
  }

  @Test
  public void testRemove() {
    createDocument();
    D loaded = selectByText(DOC);
    long headerId = getHeader(loaded).getId();
    long footerId = getFooter(loaded).getId();
    setHeader(loaded, null);
    setFooter(loaded, null);
    assertTrue(loaded.isModified());
    loaded.save();
    assertNull(findHeader(headerId));
    assertNull(findFooter(footerId));
    D reloaded = selectByText(DOC);
    assertNotNull(reloaded, "removing the component must not delete the parent");
    assertNull(getHeader(reloaded));
    assertNull(getFooter(reloaded));
  }

  @Test
  public void testRemoveAndSetAgain() {
    D document = createDocument();
    H header = getHeader(document);
    setHeader(document, null);
    setHeader(document, header);
    document.save();
    assertEquals(getHeader(selectByText(DOC)), header);

    // same with another one in between
    setHeader(document, createHeader("other"));
    setHeader(document, header);
    document.save();
    assertEquals(getHeader(selectByText(DOC)), header);
    assertEquals(countHeaders(), 1);
  }

  @Test
  public void testDelete() {
    createDocument();
    D loaded = selectByText(DOC);     // components not loaded
    long headerId = getHeader(selectByText(DOC)).getId();
    long footerId = getFooter(selectByText(DOC)).getId();
    loaded.delete();
    assertNull(selectByText(DOC));
    assertNull(findHeader(headerId));
    assertNull(findFooter(footerId));
  }

  @Test
  public void testDeleteAfterReplace() {
    D document = createDocument();
    long headerId = getHeader(document).getId();
    long footerId = getFooter(document).getId();
    setHeader(document, createHeader("unsaved"));
    setFooter(document, null);
    document.delete();
    assertNull(selectByText(DOC));
    assertNull(findHeader(headerId));
    assertNull(findFooter(footerId));
  }

  @Test
  public void testRevertAfterReplace() {
    D document = createDocument();
    H header = getHeader(document);
    D snapshot = document.createSnapshot();
    setHeader(document, createHeader("new"));
    setHeaderText(header, "changed");
    document.revertToSnapshot(snapshot);
    assertSame(getHeader(document), header);
    assertEquals(getHeaderText(header), "header");
    assertFalse(document.isModified());
    setText(document, "reverted");
    document.save();
    assertEquals(getHeader(selectByText("reverted")), header, "header must not be deleted after revert");
  }

  @Test
  public void testRevertAfterRemove() {
    D document = createDocument();
    H header = getHeader(document);
    D snapshot = document.createSnapshot();
    setHeader(document, null);
    document.revertToSnapshot(snapshot);
    assertSame(getHeader(document), header);
    assertEquals(getHeader(document).getId(), header.getId());
    setText(document, "reverted");
    document.save();
    assertEquals(getHeader(selectByText("reverted")), header);
  }

  @Test
  public void testRevertToPendingReplacement() {
    D document = createDocument();
    long oldId = getHeader(document).getId();
    setHeader(document, createHeader("new"));
    D snapshot = document.createSnapshot();
    setHeader(document, null);
    document.revertToSnapshot(snapshot);
    assertEquals(getHeaderText(getHeader(document)), "new");
    document.save();
    assertNull(findHeader(oldId), "the removed component must still be known after revert");
    assertEquals(getHeaderText(getHeader(selectByText(DOC))), "new");
  }

  @Test
  public void testRevertToNotLoaded() {
    createDocument();
    D loaded = selectByText(DOC);
    D snapshot = loaded.createSnapshot();
    setHeader(loaded, null);
    loaded.revertToSnapshot(snapshot);
    assertFalse(isHeaderLoaded(loaded));
    assertNotNull(getHeader(loaded));
    assertFalse(loaded.isModified());
  }

  @Test
  public void testCopy() {
    D document = createDocument();
    D copy = document.copy();
    assertTrue(copy.isNew());
    H header = getHeader(copy);
    assertNotSame(header, getHeader(document));
    assertTrue(header.isNew());
    assertEquals(getHeaderText(header), "header");
    setText(copy, "copy");
    copy.save();
    assertNotEquals(getHeader(selectByText("copy")).getId(), getHeader(document).getId());
    assertEquals(getHeader(selectByText(DOC)), getHeader(document));
    assertEquals(countHeaders(), 2);
  }

  @Test
  public void testImmutable() {
    D document = createDocument();
    document.setImmutable(true);
    assertTrue(getHeader(document).isImmutable());
    H header = createHeader("new");
    assertThrows(RuntimeException.class, () -> setHeader(document, header));
  }

}
