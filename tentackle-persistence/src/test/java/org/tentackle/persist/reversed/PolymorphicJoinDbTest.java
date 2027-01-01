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

import org.tentackle.dbms.Query;
import org.tentackle.pdo.Pdo;
import org.tentackle.persist.AbstractPersistenceDbTest;
import org.tentackle.persist.AbstractPersistentObject;
import org.tentackle.persist.Join;
import org.tentackle.persist.JoinedSelect;
import org.tentackle.sql.JoinType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.testng.Assert.assertEquals;

/**
 * Tests selects with joins from and to the superclass of a multi-table inheritance hierarchy.
 * <p>
 * A select on the superclass returns the columns of all subclasses, no matter which subclass a row belongs to.
 * The columns of the joins follow after those of the last subclass.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class PolymorphicJoinDbTest extends AbstractPersistenceDbTest {

  @Test
  public void testFirstRowWithHeader() {
    assertJoins("ASC", "[a:sub, b:alt, c:sub, d:alt]");
  }

  @Test
  public void testFirstRowWithoutHeader() {
    assertJoins("DESC", "[d:alt, c:sub, b:alt, a:sub]");
  }

  /**
   * The joined class is the superclass.
   */
  @Test
  public void testJoinSuperclass() {
    assertRelated(BaseDocument.class, "ASC", "{b=a:sub, d=b:alt}");
  }

  /**
   * Same as above, but there is no joined document in the first row.
   */
  @Test
  public void testJoinSuperclassMissingInFirstRow() {
    assertRelated(BaseDocument.class, "DESC", "{b=a:sub, d=b:alt}");
  }

  /**
   * The joined class is a concrete subclass.
   */
  @Test
  public void testJoinSubclass() {
    assertRelated(SubDocument.class, "ASC", "{b=a:sub}");
  }


  @SuppressWarnings({"unchecked", "rawtypes"})
  private void assertRelated(Class<?> relatedClass, String sorting, String expectedRelated) {
    BaseDocument<?> a = createSubDocument("a", "a header");
    BaseDocument<?> b = createAltDocument("b", "b header", a.getId());
    createAltDocument("d", "d header", b.getId());
    createAltDocument("e", null, 0);

    Map<String, String> related = new TreeMap<>();
    Map<String, String> headers = new TreeMap<>();
    // the join of the header verifies that the columns after those of the related document are aligned
    JoinedSelect js = new JoinedSelect().addJoin(
        new Join(JoinType.LEFT, "aldoc.related_id", "rel.id", relatedClass, "rel",
                 (document, other) -> related.put(((BaseDocument<?>) document).getText(), toString((BaseDocument<?>) other)))).
        addJoin(createHeaderJoin("h", headers));

    AbstractPersistentObject po = (AbstractPersistentObject) Pdo.create(AltDocument.class, getDomainContext()).getPersistenceDelegate();
    Query query = po.createQuery(js);
    query.add(" ORDER BY bdoc.dtext " + sorting);
    assertEquals(po.executeQuery(query, js).size(), 3);
    assertEquals(related.toString(), expectedRelated);
    assertEquals(headers.toString(), "{b=b header, d=d header}");
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  private void assertJoins(String sorting, String expectedDocuments) {
    createSubDocument("a", "a header");
    createAltDocument("b", "b header", 0);
    createSubDocument("c", null);
    createAltDocument("d", null, 0);

    // the same component is joined twice to verify that the second join is aligned as well
    Map<String, String> firstJoin = new TreeMap<>();
    Map<String, String> secondJoin = new TreeMap<>();
    JoinedSelect js = new JoinedSelect().addJoin(createHeaderJoin("h1", firstJoin)).addJoin(createHeaderJoin("h2", secondJoin));

    BaseDocument document = (BaseDocument) Pdo.create((Class) BaseDocument.class, getDomainContext());
    AbstractPersistentObject po = (AbstractPersistentObject) document.getPersistenceDelegate();
    Query query = po.createQuery(js);
    query.add(" ORDER BY bdoc.dtext " + sorting);

    List<String> documents = new ArrayList<>();
    for (Object doc : po.executeQuery(query, js)) {
      documents.add(toString((BaseDocument<?>) doc));
    }
    assertEquals(documents.toString(), expectedDocuments);
    assertEquals(firstJoin.toString(), "{a=a header, b=b header}");
    assertEquals(secondJoin, firstJoin);
  }

  private String toString(BaseDocument<?> document) {
    return document.getText() + ":" +
           (document instanceof SubDocument sub ? sub.getSubText() : ((AltDocument) document).getAltText());
  }

  /**
   * Creates a join that collects the texts of the joined headers.
   *
   * @param alias the join alias
   * @param headers the header texts by document text
   * @return the join
   */
  @SuppressWarnings({"unchecked", "rawtypes"})
  private Join createHeaderJoin(String alias, Map<String, String> headers) {
    return new Join(JoinType.LEFT, "bdoc.header_id", alias + ".id", BaseHeader.class, alias,
                    (document, header) -> headers.put(((BaseDocument<?>) document).getText(), ((BaseHeader) header).getText()));
  }

  private SubDocument createSubDocument(String text, String headerText) {
    SubDocument document = Pdo.create(SubDocument.class, getDomainContext());
    document.setSubText("sub");
    save(document, text, headerText);
    return document;
  }

  private AltDocument createAltDocument(String text, String headerText, long relatedId) {
    AltDocument document = Pdo.create(AltDocument.class, getDomainContext());
    document.setAltText("alt");
    document.setRelatedId(relatedId);
    save(document, text, headerText);
    return document;
  }

  private void save(BaseDocument<?> document, String text, String headerText) {
    document.setText(text);
    if (headerText != null) {
      BaseHeader header = Pdo.create(BaseHeader.class, getDomainContext());
      header.setText(headerText);
      document.setHeader(header);
    }
    document.save();
  }

}
