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

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;

/**
 * Tests reversed components with database integrity: the database cascades from the parent to its components.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class FullReversedComponentDbTest extends AbstractReversedComponentDbTest<FullDocument, FullHeader, FullFooter> {

  /**
   * The footer is selected eagerly.
   */
  @Test
  public void testEagerSelect() {
    FullDocument document = Pdo.create(FullDocument.class, getDomainContext());
    document.setText(DOC);
    document.setFooter(Pdo.create(FullFooter.class, getDomainContext()));
    document.save();
    FullDocument loaded = Pdo.create(FullDocument.class, getDomainContext()).select(document.getId());
    assertFalse(loaded.isHeaderLoaded());
    assertTrue(loaded.isFooterLoaded());
    assertEquals(loaded.getFooter(), document.getFooter());
    assertSame(loaded.getFooter().getDocument(), loaded);
    assertFalse(loaded.isModified());
  }


  @Override
  protected Class<FullDocument> documentClass() {
    return FullDocument.class;
  }

  @Override
  protected Class<FullHeader> headerClass() {
    return FullHeader.class;
  }

  @Override
  protected Class<FullFooter> footerClass() {
    return FullFooter.class;
  }

  @Override
  protected void setText(FullDocument document, String text) {
    document.setText(text);
  }

  @Override
  protected FullHeader getHeader(FullDocument document) {
    return document.getHeader();
  }

  @Override
  protected void setHeader(FullDocument document, FullHeader header) {
    document.setHeader(header);
  }

  @Override
  protected boolean isHeaderLoaded(FullDocument document) {
    return document.isHeaderLoaded();
  }

  @Override
  protected FullFooter getFooter(FullDocument document) {
    return document.getFooter();
  }

  @Override
  protected void setFooter(FullDocument document, FullFooter footer) {
    document.setFooter(footer);
  }

  @Override
  protected boolean isFooterLoaded(FullDocument document) {
    return document.isFooterLoaded();
  }

  @Override
  protected FullDocument selectByText(String text) {
    return Pdo.create(FullDocument.class, getDomainContext()).selectByText(text);
  }

  @Override
  protected FullDocument selectJoined(String text) {
    return Pdo.create(FullDocument.class, getDomainContext()).selectJoined(text);
  }

  @Override
  protected String getHeaderText(FullHeader header) {
    return header.getText();
  }

  @Override
  protected void setHeaderText(FullHeader header, String text) {
    header.setText(text);
  }

  @Override
  protected FullDocument getHeaderDocument(FullHeader header) {
    return header.getDocument();
  }

  @Override
  protected long getHeaderDocumentId(FullHeader header) {
    return header.getDocumentId();
  }

  @Override
  protected FullDocument getFooterDocument(FullFooter footer) {
    return footer.getDocument();
  }

}
