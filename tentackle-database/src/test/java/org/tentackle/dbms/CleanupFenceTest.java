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

package org.tentackle.dbms;

import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import org.tentackle.session.DefaultSessionInfo;
import org.tentackle.session.PersistenceException;
import org.tentackle.sql.Backend;
import org.tentackle.sql.BackendInfo;
import org.tentackle.sql.BackendVersionInfo;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

/**
 * Tests that a connection cleaned up by a thread other than the session's owner is fenced before it is rolled back.
 * <p>
 * Once the cleanup has started, the session must neither execute further statements on that connection, nor commit
 * or roll back anything on it. Otherwise, the session could persist the second half of its transaction without the
 * first one, or even affect the transaction of another session the connection has been handed over to meanwhile.
 *
 * @author harald
 */
@SuppressWarnings({ "missing-explicit-ctor", "exports" })
public class CleanupFenceTest {

  private static final String TABLE_NAME = "cleanup_fence_test";
  private static final long AWAIT_MILLIS = 10000;


  private DefaultConnectionManager checkerMgr;    // the connection manager of the checking session
  private Db checker;                             // a session to set up and inspect the test table


  @BeforeClass
  public void createTable() {
    checkerMgr = new DefaultConnectionManager("cleanup-fence-checker", 2, 8, 1, 720, 2160);
    checker = new Db(checkerMgr, new DefaultSessionInfo());
    execute(checker, "CREATE TABLE IF NOT EXISTS " + TABLE_NAME + " (id INT)");
  }

  @AfterClass(alwaysRun = true)
  public void dropTable() {
    if (checker != null) {
      try {
        execute(checker, "DROP TABLE IF EXISTS " + TABLE_NAME);
      }
      finally {
        checker.close();
        checkerMgr.shutdown();
      }
    }
  }

  @BeforeMethod
  public void deleteRows() {
    execute(checker, "DELETE FROM " + TABLE_NAME);
  }


  /**
   * Closing a connection from another thread, here by the shutdown of the connection manager,
   * must fence the connection before rolling back the transaction.
   * <p>
   * The connection invokes {@link ManagedConnection#logAndClearWarnings()} while being closed.
   * The test hooks into it to let the session continue its transaction meanwhile.
   */
  @Test
  public void testCloseFencesSession() {
    AtomicReference<Thread> closingThread = new AtomicReference<>();
    AtomicReference<Runnable> hook = new AtomicReference<>();
    DefaultConnectionManager conMgr = new DefaultConnectionManager("cleanup-fence-close", 2, 8, 1, 720, 2160) {
      @Override
      protected ManagedConnection createManagedConnection(Backend backend, BackendVersionInfo versionInfo, Connection connection) {
        return new ManagedConnection(this, backend, versionInfo, connection) {
          @Override
          public void logAndClearWarnings() {
            if (Thread.currentThread() == closingThread.get()) {
              Runnable r = hook.getAndSet(null);
              if (r != null) {
                r.run();
              }
            }
            super.logAndClearWarnings();
          }
        };
      }
    };

    Db db = new Db(conMgr, new DefaultSessionInfo());
    AtomicReference<RuntimeException> executeFailure = new AtomicReference<>();
    AtomicReference<RuntimeException> commitFailure = new AtomicReference<>();
    try {
      long voucher = db.begin("closed concurrently");
      insertRow(db, 1);
      StatementWrapper st = db.createStatement();   // attached and ready to execute

      hook.set(() -> {
        // the session continues its transaction while the connection is being closed
        try {
          st.executeUpdate("INSERT INTO " + TABLE_NAME + " (id) VALUES (2)");
        }
        catch (RuntimeException rx) {
          executeFailure.set(rx);
        }
        try {
          db.commit(voucher);
        }
        catch (RuntimeException rx) {
          commitFailure.set(rx);
        }
      });

      closingThread.set(Thread.currentThread());
      conMgr.shutdown();    // closes the attached connection

      assertNotNull(executeFailure.get(), "statement executed on a connection being closed");
      assertNotNull(commitFailure.get(), "commit on a connection being closed");
      assertEquals(countRows(), 0, "data persisted outside the transaction");
    }
    finally {
      db.close();
      conMgr.shutdown();
    }
  }


  @Test(timeOut = 60000)
  public void testSupervisorFencesSessionDefaultManager() throws Exception {
    DefaultConnectionManager conMgr = new DefaultConnectionManager("cleanup-fence-supervisor", 2, 8, 1, 720, 2160);
    try {
      assertSupervisorFencesSession(conMgr);
    }
    finally {
      conMgr.shutdown();
    }
  }

  @Test(timeOut = 60000)
  public void testSupervisorFencesSessionMpxManager() throws Exception {
    MpxConnectionManager conMgr = new MpxConnectionManager("cleanup-fence-supervisor-mpx",
        new BackendInfo(new DefaultSessionInfo().getProperties()), 4, 1, 1, 1, 1, 1, 720, 2160);
    try {
      assertSupervisorFencesSession(conMgr);
    }
    finally {
      conMgr.shutdown();
    }
  }

  /**
   * The transaction supervisor must fence the connection of a timed out transaction before it is rolled back.
   * A statement already prepared and attached must not be executed anymore.
   *
   * @param conMgr the connection manager
   */
  private void assertSupervisorFencesSession(ConnectionManager conMgr) throws Exception {
    DbTransactionFactory factory = DbTransactionFactory.getInstance();
    long txIdleInterval = factory.getTxIdleInterval();
    int txIdleTimeout = factory.getTxIdleTimeout();
    Db db = new Db(conMgr, new DefaultSessionInfo());
    try {
      long voucher = db.begin("idle");
      insertRow(db, 1);
      StatementWrapper st = db.createStatement();   // attached and ready to execute
      ManagedConnection con = db.connection();

      factory.setTxIdleInterval(50);
      factory.setTxIdleTimeout(2);
      assertTrue(await(() -> con.getSession() != db), "the supervisor did not time out the idle transaction");
      factory.setTxIdleTimeout(txIdleTimeout);
      factory.setTxIdleInterval(txIdleInterval);

      assertThrows(PersistenceException.class, () -> st.executeUpdate("INSERT INTO " + TABLE_NAME + " (id) VALUES (2)"));
      assertThrows(PersistenceException.class, () -> db.commit(voucher));
      db.rollback(voucher);   // the application's exception handling
      assertFalse(db.isTxRunning());

      // the cleanup thread rolls back the transaction or closes the connection
      assertTrue(await(() -> isRolledBackOrClosed(con)), "the timed out transaction was not rolled back");
      assertEquals(countRows(), 0, "data persisted outside the transaction");

      // the session is usable again (on another connection)
      long voucher2 = db.begin("next");
      insertRow(db, 3);
      db.commit(voucher2);
      assertEquals(countRows(), 1);
    }
    finally {
      factory.setTxIdleTimeout(txIdleTimeout);
      factory.setTxIdleInterval(txIdleInterval);
      db.close();
    }
  }


  /**
   * A session holding a stale reference to its force-detached connection must not be able to commit or roll back
   * the transaction of another session the connection has been handed over to.
   */
  @Test
  public void testStaleConnectionCannotControlForeignTransaction() throws Exception {
    MpxConnectionManager conMgr = createSingleConnectionMpxManager("cleanup-fence-stale");
    Db db1 = new Db(conMgr, new DefaultSessionInfo());
    Db db2 = new Db(conMgr, new DefaultSessionInfo());
    try {
      long voucher1 = db1.begin("stale");
      ManagedConnection con = db1.connection();   // the stale reference
      conMgr.forceDetach(db1);

      long voucher2 = db2.begin("innocent");
      assertSame(db2.connection(), con, "the single connection must be handed over");
      insertRow(db2, 1);

      assertThrows(PersistenceException.class, () -> con.commit(db1));
      assertThrows(PersistenceException.class, () -> con.rollback(db1, false));
      assertThrows(PersistenceException.class, () -> con.setAutoCommit(db1, true));
      assertThrows(PersistenceException.class, () -> con.setSavepoint(db1));
      assertThrows(PersistenceException.class, () -> con.executeGuarded(db1, c -> null));

      assertFalse(con.getConnection().getAutoCommit(), "the transaction of the other session was terminated");
      db2.commit(voucher2);
      assertEquals(countRows(), 1, "the other session's transaction was affected");

      db1.rollback(voucher1);
    }
    finally {
      db1.close();
      db2.close();
      conMgr.shutdown();
    }
  }


  /**
   * A forced detach must wait for a guarded action on the low-level connection, such as an SQL script.
   */
  @Test(timeOut = 60000)
  public void testForcedDetachWaitsForGuardedAction() throws Exception {
    MpxConnectionManager conMgr = createSingleConnectionMpxManager("cleanup-fence-guarded");
    Db db = new Db(conMgr, new DefaultSessionInfo());
    try {
      long voucher = db.begin("guarded");
      ManagedConnection con = db.connection();
      CountDownLatch entered = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);

      Thread action = Thread.ofPlatform().start(() -> con.executeGuarded(db, c -> {
        entered.countDown();
        try {
          release.await(AWAIT_MILLIS, TimeUnit.MILLISECONDS);
        }
        catch (InterruptedException ix) {
          Thread.currentThread().interrupt();
        }
        return null;
      }));
      assertTrue(entered.await(AWAIT_MILLIS, TimeUnit.MILLISECONDS), "guarded action not started");

      Thread detacher = Thread.ofPlatform().start(() -> conMgr.forceDetach(db));
      Thread.sleep(300);
      assertTrue(detacher.isAlive(), "the forced detach did not wait for the guarded action");

      release.countDown();
      detacher.join(AWAIT_MILLIS);
      action.join(AWAIT_MILLIS);
      assertFalse(detacher.isAlive(), "the forced detach did not terminate");

      assertThrows(PersistenceException.class, () -> con.executeGuarded(db, c -> null));
      db.rollback(voucher);
    }
    finally {
      db.close();
      conMgr.shutdown();
    }
  }


  private MpxConnectionManager createSingleConnectionMpxManager(String name) {
    return new MpxConnectionManager(name, new BackendInfo(new DefaultSessionInfo().getProperties()),
                                    4, 1, 1, 1, 1, 1, 720, 2160);
  }

  private boolean isRolledBackOrClosed(ManagedConnection con) {
    if (con.isClosed()) {
      return true;
    }
    try {
      return con.getConnection().getAutoCommit();
    }
    catch (SQLException | PersistenceException ex) {
      return true;    // closed meanwhile
    }
  }

  private void insertRow(Db db, int id) {
    try (StatementWrapper st = db.createStatement()) {
      st.executeUpdate("INSERT INTO " + TABLE_NAME + " (id) VALUES (" + id + ")");
    }
  }

  private int countRows() {
    try (StatementWrapper st = checker.createStatement();
         ResultSetWrapper rs = st.executeQuery("SELECT COUNT(*) FROM " + TABLE_NAME)) {
      assertTrue(rs.next());
      return rs.getInt(1);
    }
  }

  private static void execute(Db db, String sql) {
    try (StatementWrapper st = db.createStatement()) {
      st.executeUpdate(sql);
    }
  }

  private static boolean await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.currentTimeMillis() + AWAIT_MILLIS;
    while (!condition.getAsBoolean()) {
      if (System.currentTimeMillis() > deadline) {
        return false;
      }
      Thread.sleep(20);
    }
    return true;
  }

}
