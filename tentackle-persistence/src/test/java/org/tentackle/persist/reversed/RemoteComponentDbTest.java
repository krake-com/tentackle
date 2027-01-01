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

import org.testng.annotations.AfterClass;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import org.tentackle.common.Constants;
import org.tentackle.dbms.Db;
import org.tentackle.dbms.ResultSetWrapper;
import org.tentackle.dbms.trip.RemoteDbConnectionImpl;
import org.tentackle.dbms.trip.RemoteDbSession;
import org.tentackle.dbms.trip.RemoteDbSessionImpl;
import org.tentackle.dbms.trip.TripServer;
import org.tentackle.pdo.DomainContext;
import org.tentackle.pdo.Pdo;
import org.tentackle.persist.AbstractPersistenceDbTest;
import org.tentackle.session.Session;
import org.tentackle.session.SessionInfo;
import org.tentackle.trip.Transport;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

/**
 * Tests 1:1 components and embedded objects via a remote session.
 * <p>
 * Verifies that the server gets to know what has been changed by the client: the modified state of components and
 * embedded objects, and the components that were replaced or removed.
 * <p>
 * The server runs in this JVM, but the PDOs are really sent via TRIP. It uses a database of its own, because it
 * commits its transactions, whereas the other tests roll them back. The rows are verified by SQL.
 */
@SuppressWarnings({"exports", "missing-explicit-ctor"})
public class RemoteComponentDbTest extends AbstractPersistenceDbTest {

  private static final String DATABASE_URL = "jdbc:h2:mem:remotecomponents;DB_CLOSE_DELAY=-1";

  /**
   * The remote connection.
   */
  public static class ConnectionImpl extends RemoteDbConnectionImpl {

    /**
     * Creates the connection.
     *
     * @param server the server
     * @param transport the transport
     */
    public ConnectionImpl(TripServer server, Transport transport) {
      super(server, transport);
    }

    @Override
    public RemoteDbSession createSession(SessionInfo clientInfo) {
      return new SessionImpl(this, clientInfo, getServer().getSessionInfo().clone());
    }
  }

  /**
   * The remote session.
   */
  private static class SessionImpl extends RemoteDbSessionImpl {

    private SessionImpl(RemoteDbConnectionImpl con, SessionInfo clientInfo, SessionInfo serverInfo) {
      super(con, clientInfo, serverInfo);
    }

    @Override
    public void verifySessionInfo(SessionInfo sessionInfo) {
      // everybody is welcome
    }
  }


  private Db database;              // local session to the database of the server
  private TripServer server;        // the server
  private Session remoteSession;    // the client's session
  private DomainContext context;    // the client's domain context


  /**
   * Creates a test without automatic transactions.
   */
  public RemoteComponentDbTest() {
    super(TransactionType.NONE);
  }

  @BeforeClass(alwaysRun = true)
  public void startServer() throws IOException {
    int port;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      port = socket.getLocalPort();
    }
    String path = ":" + port + "/RemoteComponents";

    SessionInfo serverInfo = createSessionInfo(DATABASE_URL);
    serverInfo.getProperties().setProperty(TripServer.SINGLE_SERVICE, "trip://localhost" + path);
    database = (Db) Pdo.createSession(serverInfo.clone());
    createDatabaseTables(database);
    server = new TripServer(serverInfo, ConnectionImpl.class);
    server.start();

    // transports are shared within the JVM by their URI: another host name yields a transport for the client
    remoteSession = Pdo.createSession(createSessionInfo("trip://127.0.0.1" + path));
    assertTrue(remoteSession.isRemote());
    context = Pdo.createDomainContext(remoteSession);
  }

  @AfterClass(alwaysRun = true)
  public void stopServer() {
    if (remoteSession != null) {
      remoteSession.close();
    }
    if (server != null) {
      server.stop();
    }
    if (database != null) {
      database.close();
    }
  }

  @AfterMethod(alwaysRun = true)
  public void deleteRows() {
    for (String tableName : new String[] {
           "fullheader", "fullfooter", "fulldocument", "objectdocument", "objectheader", "embeddingdocument",
           "plainlistpart", "plainlistline", "plainlistitem", "plainlistdocument",
           "polypart", "polytextline", "polynestedline", "polyline", "polydocument" }) {
      database.createStatement().executeUpdate("DELETE FROM " + tableName);
    }
  }

  private SessionInfo createSessionInfo(String url) {
    SessionInfo sessionInfo = Pdo.createSessionInfo();
    sessionInfo.getProperties().setProperty(Constants.BACKEND_URL, url);
    sessionInfo.setUserId(USER_ID);
    return sessionInfo;
  }

  /**
   * Verifies the texts stored in the database.
   *
   * @param tableName the table name
   * @param expected the expected texts in alphabetical order, separated by a space, empty if there must be no rows
   */
  private void assertTexts(String tableName, String expected) {
    assertEquals(selectStrings("SELECT dtext FROM " + tableName + " ORDER BY dtext"), expected, tableName);
  }

  private String selectStrings(String sql) {
    StringBuilder buf = new StringBuilder();
    try (ResultSetWrapper rs = database.createStatement().executeQuery(sql)) {
      while (rs.next()) {
        buf.append(rs.getString(1)).append(' ');
      }
    }
    return buf.toString().trim();
  }


  // ------------------------------ component reversed --------------------------------------

  private FullDocument createFullDocument() {
    FullDocument document = Pdo.create(FullDocument.class, context);
    document.setText("doc");
    document.setHeader(createFullHeader("header"));
    FullFooter footer = Pdo.create(FullFooter.class, context);
    footer.setText("footer");
    document.setFooter(footer);
    document = document.persist();
    assertFalse(document.isModified());
    assertTexts("fullheader", "header");
    assertTexts("fullfooter", "footer");
    return document;
  }

  private FullHeader createFullHeader(String text) {
    FullHeader header = Pdo.create(FullHeader.class, context);
    header.setText(text);
    return header;
  }

  private FullDocument selectFullDocument() {
    return Pdo.create(FullDocument.class, context).selectByText("doc");
  }

  @Test
  public void testReversedSelect() {
    long id = createFullDocument().getId();
    FullDocument document = Pdo.create(FullDocument.class, context).select(id);   // joins the eager relations
    assertFalse(document.isHeaderLoaded(), "lazy");
    assertTrue(document.isFooterLoaded(), "eager");
    assertEquals(document.getHeader().getText(), "header");
    assertEquals(document.getFooter().getText(), "footer");
    assertSame(document.getHeader().getDocument(), document);
    assertSame(document.getFooter().getDocument(), document);
    assertFalse(document.isModified());
  }

  @Test
  public void testReversedChange() {
    createFullDocument();
    FullDocument document = selectFullDocument();
    document.getHeader().setText("changed");
    document = document.persist();
    assertFalse(document.isModified());
    assertEquals(document.getHeader().getText(), "changed");
    assertTexts("fullheader", "changed");
    assertTexts("fullfooter", "footer");
  }

  @Test
  public void testReversedReplaceAndRemove() {
    FullDocument document = createFullDocument();
    document.setHeader(createFullHeader("new"));
    document.setFooter(null);
    document = document.persist();
    assertEquals(document.getHeader().getText(), "new");
    assertNull(document.getFooter());
    assertTexts("fullheader", "new");
    assertTexts("fullfooter", "");

    document = selectFullDocument();    // header not loaded
    document.setHeader(createFullHeader("newer"));
    document.persist();
    assertTexts("fullheader", "newer");
  }

  @Test
  public void testReversedDelete() {
    createFullDocument();
    selectFullDocument().delete();
    assertNull(selectFullDocument());
    assertTexts("fullheader", "");
    assertTexts("fullfooter", "");
  }


  // ------------------------------ component object ----------------------------------------

  private ObjectDocument createObjectDocument() {
    ObjectDocument document = Pdo.create(ObjectDocument.class, context);
    document.setText("doc");
    document.setHeader(createObjectHeader("header"));
    document = document.persist();
    assertFalse(document.isModified());
    assertTexts("objectheader", "header");
    return document;
  }

  private ObjectHeader createObjectHeader(String text) {
    ObjectHeader header = Pdo.create(ObjectHeader.class, context);
    header.setText(text);
    return header;
  }

  private ObjectDocument selectObjectDocument() {
    return Pdo.create(ObjectDocument.class, context).selectByText("doc");
  }

  @Test
  public void testObjectChange() {
    createObjectDocument();
    ObjectDocument document = selectObjectDocument();
    assertFalse(document.isHeaderLoaded());
    document.getHeader().setText("changed");
    document = document.persist();
    assertFalse(document.isModified());
    assertTexts("objectheader", "changed");
  }

  @Test
  public void testObjectReplace() {
    ObjectDocument document = createObjectDocument();
    document.setHeader(createObjectHeader("new"));
    document = document.persist();
    assertEquals(document.getHeader().getText(), "new");
    assertTexts("objectheader", "new");
    assertNotNull(selectObjectDocument(), "the parent must not be deleted along with its old component");

    document = selectObjectDocument();    // header not loaded
    document.setHeader(createObjectHeader("newer"));
    document.save();
    assertEquals(selectObjectDocument().getHeader().getText(), "newer");
    assertTexts("objectheader", "newer");
  }

  @Test
  public void testObjectRemove() {
    createObjectDocument();
    ObjectDocument document = selectObjectDocument();
    document.setHeader(null);
    document = document.persist();
    assertNull(document.getHeader());
    assertTexts("objectdocument", "doc");
    assertTexts("objectheader", "");
  }

  /**
   * The ID of the new root entity is not known before it is saved by the server.
   */
  @Test
  public void testObjectRootColumns() {
    ObjectDocument document = createObjectDocument();
    assertEquals(selectStrings("SELECT CONCAT(rootclassid, ':', rootid) FROM objectheader"),
                 document.getClassId() + ":" + document.getId());
  }

  @Test
  public void testObjectDelete() {
    createObjectDocument().delete();
    assertTexts("objectdocument", "");
    assertTexts("objectheader", "");
  }

  @Test
  public void testObjectDeleteUnloaded() {
    createObjectDocument();
    ObjectDocument document = selectObjectDocument();
    assertFalse(document.isHeaderLoaded());
    document.delete();
    assertTexts("objectdocument", "");
    assertTexts("objectheader", "");
  }

  @Test
  public void testObjectRemoveAndSetBack() {
    ObjectDocument document = createObjectDocument();
    ObjectHeader header = document.getHeader();
    document.setHeader(null);
    document.setHeader(header);
    document = document.persist();
    assertEquals(document.getHeader(), header);
    assertTexts("objectheader", "header");
  }

  @Test
  public void testObjectRevert() {
    ObjectDocument document = createObjectDocument();
    ObjectDocument snapshot = document.createSnapshot();
    document.setHeader(createObjectHeader("new"));
    document.revertToSnapshot(snapshot);
    document.getHeader().setText("reverted");
    document.persist();
    assertTexts("objectheader", "reverted");
  }


  // ------------------------------ untracked lists -----------------------------------------

  private PlainListDocument createListDocument() {
    PlainListDocument document = Pdo.create(PlainListDocument.class, context);
    document.setText("doc");
    for (String text : new String[] { "a", "b" }) {
      PlainListLine line = document.on(PlainListLine.class);
      line.setText(text);
      PlainListPart part = document.on(PlainListPart.class);
      part.setText(text);
      line.getParts().add(part);
      document.getLines().add(line);
      PlainListItem item = document.on(PlainListItem.class);
      item.setText(text);
      document.getItems().add(item);
    }
    document = document.persist();
    assertListTexts("doc", "a b", "a b", "a b");
    return document;
  }

  private void assertListTexts(String documents, String lines, String parts, String items) {
    assertTexts("plainlistdocument", documents);
    assertTexts("plainlistline", lines);
    assertTexts("plainlistpart", parts);
    assertTexts("plainlistitem", items);
  }

  @Test
  public void testListRemove() {
    PlainListDocument document = createListDocument();
    document = Pdo.create(PlainListDocument.class, context).select(document.getId());
    document.getLines().removeFirst();
    document.getItems().removeLast();
    document = document.persist();
    assertListTexts("doc", "b", "b", "a");
    document.persist();
    assertListTexts("doc", "b", "b", "a");
  }

  @Test
  public void testListDelete() {
    PlainListDocument document = createListDocument();
    document.getLines().removeFirst();
    document.delete();
    assertListTexts("", "", "", "");
  }

  @Test
  public void testListImmutable() {
    PlainListDocument document = createListDocument();
    PlainListDocument immutable = Pdo.create(PlainListDocument.class, context).select(document.getId());
    immutable.setImmutable(true);
    assertThrows(RuntimeException.class, () -> immutable.getLines().clear());
    assertThrows(RuntimeException.class, () -> immutable.getItems().clear());
  }


  // ------------------------------ components of an abstract class -------------------------

  private PolyNestedLine createNestedLine(String text) {
    PolyNestedLine line = Pdo.create(PolyNestedLine.class, context);
    line.setText(text);
    for (String partText : new String[] { text, "sub" + text }) {
      PolyPart part = Pdo.create(PolyPart.class, context);
      part.setText(partText);
      (partText.equals(text) ? line.getParts() : line.getSubParts()).add(part);
    }
    return line;
  }

  @Test
  public void testPolymorphicComponents() {
    PolyDocument document = Pdo.create(PolyDocument.class, context);
    document.setText("doc");
    document.setMain(createNestedLine("main"));
    document.getLines().add(createNestedLine("a"));
    PolyTextLine textLine = Pdo.create(PolyTextLine.class, context);
    textLine.setText("b");
    document.getLines().add(textLine);
    document = document.persist();
    assertTexts("polyline", "a b main");
    assertTexts("polypart", "a main suba submain");

    document = Pdo.create(PolyDocument.class, context).select(document.getId());
    assertTrue(document.getMain() instanceof PolyNestedLine);
    document.getLines().removeIf(line -> line instanceof PolyNestedLine);
    document.getLines().getFirst().setText("changed");
    document = document.persist();
    assertTexts("polyline", "changed main");
    assertTexts("polypart", "main submain");

    document.delete();
    for (String tableName : new String[] { "polydocument", "polyline", "polypart" }) {
      assertTexts(tableName, "");
    }
  }


  // ------------------------------ embedded objects ----------------------------------------

  private EmbeddingDocument createEmbeddingDocument() {
    EmbeddingDocument document = Pdo.create(EmbeddingDocument.class, context);
    document.setText("doc");
    document.getDetail().setText("detail");
    document.getDetail().getRemark().setText("remark");
    document = document.persist();
    assertFalse(document.isModified());
    assertEmbedded("detail", "remark");
    return document;
  }

  private EmbeddingDocument selectEmbeddingDocument() {
    return Pdo.create(EmbeddingDocument.class, context).selectByText("doc");
  }

  private void assertEmbedded(String detail, String remark) {
    assertTexts("embeddingdocument", "doc");
    assertEquals(selectStrings("SELECT detail_dtext FROM embeddingdocument"), detail);
    assertEquals(selectStrings("SELECT detail_remark_dtext FROM embeddingdocument"), remark);
  }

  @Test
  public void testEmbeddedSelect() {
    createEmbeddingDocument();
    EmbeddingDocument document = selectEmbeddingDocument();
    assertFalse(document.isModified());
    assertEquals(document.getDetail().getText(), "detail");
    assertEquals(document.getDetail().getRemark().getText(), "remark");
    assertSame(document.getDetail().getEmbeddingParent(), document);
    assertSame(document.getDetail().getRemark().getEmbeddingParent(), document.getDetail());
  }

  /**
   * If nothing but the embedded object is changed, the server must still update the row.
   */
  @Test
  public void testEmbeddedChangeOnly() {
    createEmbeddingDocument();
    EmbeddingDocument document = selectEmbeddingDocument();
    document.getDetail().setText("changed");
    document = document.persist();
    assertFalse(document.isModified());
    assertEquals(document.getDetail().getText(), "changed");
    assertEmbedded("changed", "remark");

    // the state returned by the server is the base for the next change
    document.getDetail().getRemark().setText("changed too");
    document.save();
    assertEmbedded("changed", "changed too");
  }

  @Test
  public void testEmbeddedReplace() {
    EmbeddingDocument document = createEmbeddingDocument();
    EmbeddedDetail detail = document.on(EmbeddedDetail.class);
    detail.setText("new");
    detail.getRemark().setText("new remark");
    document.setDetail(detail);
    document.persist();
    assertEmbedded("new", "new remark");
  }

}
