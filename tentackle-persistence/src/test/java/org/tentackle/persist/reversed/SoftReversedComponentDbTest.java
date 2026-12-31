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

import org.tentackle.pdo.Pdo;

/**
 * Tests reversed components without database integrity: the components are deleted by the application.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class SoftReversedComponentDbTest extends AbstractReversedComponentDbTest<SoftDocument, SoftHeader, SoftFooter> {


  @Override
  protected Class<SoftDocument> documentClass() {
    return SoftDocument.class;
  }

  @Override
  protected Class<SoftHeader> headerClass() {
    return SoftHeader.class;
  }

  @Override
  protected Class<SoftFooter> footerClass() {
    return SoftFooter.class;
  }

  @Override
  protected void setText(SoftDocument document, String text) {
    document.setText(text);
  }

  @Override
  protected SoftHeader getHeader(SoftDocument document) {
    return document.getHeader();
  }

  @Override
  protected void setHeader(SoftDocument document, SoftHeader header) {
    document.setHeader(header);
  }

  @Override
  protected boolean isHeaderLoaded(SoftDocument document) {
    return document.isHeaderLoaded();
  }

  @Override
  protected SoftFooter getFooter(SoftDocument document) {
    return document.getFooter();
  }

  @Override
  protected void setFooter(SoftDocument document, SoftFooter footer) {
    document.setFooter(footer);
  }

  @Override
  protected boolean isFooterLoaded(SoftDocument document) {
    return document.isFooterLoaded();
  }

  @Override
  protected SoftDocument selectByText(String text) {
    return Pdo.create(SoftDocument.class, getDomainContext()).selectByText(text);
  }

  @Override
  protected SoftDocument selectJoined(String text) {
    return Pdo.create(SoftDocument.class, getDomainContext()).selectJoined(text);
  }

  @Override
  protected String getHeaderText(SoftHeader header) {
    return header.getText();
  }

  @Override
  protected void setHeaderText(SoftHeader header, String text) {
    header.setText(text);
  }

  @Override
  protected SoftDocument getHeaderDocument(SoftHeader header) {
    return header.getDocument();
  }

  @Override
  protected long getHeaderDocumentId(SoftHeader header) {
    return header.getDocumentId();
  }

  @Override
  protected SoftDocument getFooterDocument(SoftFooter footer) {
    return footer.getDocument();
  }

}
