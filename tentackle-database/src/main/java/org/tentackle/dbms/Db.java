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

import org.tentackle.common.Constants;
import org.tentackle.common.EncryptedProperties;
import org.tentackle.common.ExceptionHelper;
import org.tentackle.common.ServiceFactory;
import org.tentackle.daemon.Scavenger;
import org.tentackle.daemon.ScavengerThreadFactory;
import org.tentackle.dbms.trip.DbRemoteDelegate;
import org.tentackle.dbms.trip.PreloadRemoteDelegate;
import org.tentackle.dbms.trip.RemoteDbConnection;
import org.tentackle.dbms.trip.RemoteDbDelegate;
import org.tentackle.dbms.trip.RemoteDbSession;
import org.tentackle.io.ReconnectionPolicy;
import org.tentackle.io.Reconnector;
import org.tentackle.log.Logger;
import org.tentackle.misc.Holder;
import org.tentackle.misc.Pool;
import org.tentackle.misc.PropertiesUtilities;
import org.tentackle.misc.Provider;
import org.tentackle.reflect.ReflectionHelper;
import org.tentackle.session.BackendConfiguration;
import org.tentackle.session.DefaultSessionTaskDispatcher;
import org.tentackle.session.LoginFailedException;
import org.tentackle.session.PersistenceException;
import org.tentackle.session.RemoteSession;
import org.tentackle.session.SavepointHandle;
import org.tentackle.session.Session;
import org.tentackle.session.SessionCloseHandler;
import org.tentackle.session.SessionClosedException;
import org.tentackle.session.SessionInfo;
import org.tentackle.session.SessionTaskDispatcher;
import org.tentackle.session.SessionUtilities;
import org.tentackle.session.TransactionIsolation;
import org.tentackle.session.TransactionWritability;
import org.tentackle.sql.Backend;
import org.tentackle.sql.BackendException;
import org.tentackle.sql.BackendInfo;
import org.tentackle.sql.BackendInfoFactory;
import org.tentackle.sql.ScriptRunnerResult;
import org.tentackle.trip.Remote;
import org.tentackle.trip.RemoteDelegate;
import org.tentackle.trip.Transport;
import org.tentackle.trip.TransportManager;
import org.tentackle.trip.TripRuntimeException;
import org.tentackle.trip.impl.TripError;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.lang.ref.Cleaner;
import java.lang.ref.Cleaner.Cleanable;
import java.lang.ref.WeakReference;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * A persistence session.
 * <p>
 * Each thread must use its own session. If threads must share the same session, access to the session
 * must be synchronized at the application-level!
 * <p>
 * Sessions are an abstraction for a connection between a client
 * and a server, whereas "server" is not necessarily a database server,
 * because sessions can be either local or remote.<br>
 * A local session talks to a database backend via a {@link ConnectionManager}
 * which is responsible for the physical JDBC connection. However, there
 * is no 1:1 relationship between a session and a physical connection. This is up
 * to the connection manager.
 * Local sessions are used in client applications running in 2-tier mode
 * or in application servers.<br>
 * Remote sessions are connected to a Tentackle application server
 * via TRIP. Client applications running in 3-tier mode (more precise n-tier, with n &ge; 3)
 * use remote connections.<br>
 * With the abstraction of a session, Tentackle applications
 * are able to run both in 2- or n-tier mode without a single modification
 * to the source code. It's just a small change in a config file.
 * <p>
 * The configuration is achieved by a property file, which is located
 * by the {@link SessionInfo} passed to the session.
 * <p>
 * Local sessions use either a direct JDBC connection or a DataSource bound via JNDI.
 * JDBC connections are for standalone 2-tier applications and Tentackle application servers.
 * JNDI is used when the application runs inside a container that provides the DataSource.
 * <br>
 * For local sessions via JDBC, the file contains at least the following properties:
 *
 * <pre>
 * url=jdbc-url[|backend-type]
 *
 * Example:
 * url=jdbc:postgresql://gonzo.krake.local/erp
 * </pre>
 *
 * The backend type is optional and overrides the default resolution via URL.
 * <p>
 * <br>
 * Local sessions via JNDI need only the url. The url starts with
 * "<code>jndi:</code>" and is followed by the JNDI-name. The optional database backend type is
 * only necessary if it cannot be determined from the connection's metadata.
 *
 * <pre>
 * url=jndi:name[|backend-type]
 *
 * Example:
 * url=jndi:jdbc/erpPool
 * </pre>
 *
 * For remote sessions:
 *
 * <pre>
 * url=transport://hostname[:port]/service[?parameters]
 *
 * Example:
 * url=trip://gonzo.krake.site:28004/ErpServer
 * </pre>
 *
 * The currently supported transports are:
 * <ul>
 *   <li>{@code trip}: tentackle remote invocation protocol using TCP</li>
 *   <li>{@code tripc}: compressed</li>
 *   <li>{@code trips}: trip with SSL</li>
 *   <li>{@code tripcs}: compressed + SSL</li>
 *   <li>{@code tripe}: encrypted (pre-shared key, see {@link org.tentackle.common.Cryptor})</li>
 *   <li>{@code tripce}: compressed + encrypted</li>
 *   <li>{@code tripq}: trip over QUIC/RFC9000 (using kwik, the module {@code tentackle-quic} must
 *   be configured as a runtime dependency for the transport to be found)</li>
 *   <li>{@code tripcq}: compressed + QUIC</li>
 *   <li>{@code tripj}: trip over QUIC/RFC9000 (using Cloudflare quiche, the module
 *   {@code tentackle-quiche} must be configured as a runtime dependency for the transport to be found)</li>
 *   <li>{@code tripcj}: compressed + QUIC on quiche</li>
 * </ul>
 * Further transports can easily be provided by implementing the {@link Transport} interface.
 * <p>
 * The hostname can be either an IP address or a DNS name.
 * <p>
 * Optionally, the following properties can be defined:
 * <p>
 * For local connections via JDBC:
 * <ul>
 *  <li>
 *  dynamically loaded JDBC driver
 *  <pre>driver=org.postgresql.Driver:jar:file:/usr/share/java/postgresql.jar!/</pre>
 *  </li>
 *  <li>
 *  A predefined user and password
 *  <pre>
 *  user=fixed-user
 *  password=fixed-password
 *  </pre>
 *  If the password begins with a {@code ~}, the string following the {@code ~} is considered to be encrypted
 *  and is decrypted by the application's {@link org.tentackle.common.Cryptor}.
 *  If an unencrypted password must begin with a {@code ~}, escape it as {@code \\~} in the property file.
 *  See {@link org.tentackle.common.EncryptedProperties}.
 *  </li>
 *  <li>
 *  By default, the credentials used to connect to the backend are the same as the ones in the session info.
 *  However, if a technical user must be used, the configuration for the backend may be defined in another
 *  property file.
 *  <pre>
 *  backendinfo=property-file
 *  </pre>
 *  </li>
 *  <li>
 *  Automatic JDBC batching can be enabled via:
 *  <pre>
 *  batchsize=size
 *  </pre>
 *  If the size is &gt; 1, the persistence layer collects matching statements and executes them within batches.
 *  See {@link DbBatch}.
 *  </li>
 *  <li>
 *  Taking part in global (JTA/XA) transactions:
 *  <pre>
 *  jta=none|join|required
 *  </pre>
 *  See {@link GlobalTransactionMode}. Requires a {@link GlobalTransactionSupport} service, such as provided
 *  by the module {@code tentackle-jta}, and a connection manager providing XA connections.
 *  </li>
 * </ul>
 * <p>
 * For local sessions via JDBC or JNDI:
 * <ul>
 *  <li>
 *  Each object persistable to the database (database object for short)
 *  gets a unique object ID which is generated
 *  by an {@link IdSource}. The default source is an {@link ObjectSequenceId} on the sequence
 *  {@code object_sequence_id} if the backend supports sequences, otherwise an {@link ObjectId}
 *  on the table {@code object_id}.
 *  <pre>
 *  idsource=id-source-descriptor
 *  </pre>
 *  See {@link IdSourceConfigurator} for details.
 *  </li>
 * </ul>
 * <p>
 * For remote sessions, the properties (session info) will be sent to the server.
 * This can be used to set some application-specific options or to tune the session.
 * <p>
 * For servers, see {@link org.tentackle.dbms.trip.TripServer} for the service configurations.
 * There are also the transport-specific parameters that go into the query-part of the URI.
 *
 * @author harald
 */
public class Db implements Session, Cloneable {

  /**
   * property key for IdSource.
   */
  public static final String IDSOURCE = "idsource";

  /**
   * Property key to enable batching for this session.
   */
  public static final String BATCHSIZE = "batchsize";

  /**
   * Property key for the global transaction mode.
   *
   * @see GlobalTransactionMode
   */
  public static final String JTA = "jta";


  private static final Logger LOGGER = Logger.get(Db.class);


  /**
   * Global close handlers.
   */
  private static final Set<SessionCloseHandler> GLOBAL_CLOSE_HANDLERS = ConcurrentHashMap.newKeySet();

  /**
   * Registers a global close handler.
   *
   * @param closeHandler the handler
   * @return true if added, false if already registered
   */
  public static boolean registerGlobalCloseHandler(SessionCloseHandler closeHandler) {
    return GLOBAL_CLOSE_HANDLERS.add(closeHandler);
  }

  /**
   * Unregisters a global close handler.
   *
   * @param closeHandler the handler
   * @return true if removed, false if not registered
   */
  public static boolean unregisterGlobalCloseHandler(SessionCloseHandler closeHandler) {
    return GLOBAL_CLOSE_HANDLERS.remove(closeHandler);
  }

  /**
   * Prepares a {@link RemoteDelegate}.
   * <p>
   * The delegates for the AbstractDbObject-classes "live" in the session, i.e., the remote session.
   * Thus, delegates are unique per class AND session!
   * In order for the AbstractDbObject-derived classes to quickly map to the corresponding delegate,
   * the delegates get a unique handle, i.e., an index to an array of delegates, which in
   * turn is unique among ALL sessions.
   *
   * @param clazz is the AbstractDbObject-class
   * @return the handle
   */
  public static synchronized int prepareRemoteDelegate(Class<?> clazz) {
    Class<?>[] classes = Arrays.copyOf(remoteClasses, remoteClasses.length + 1);
    classes[classes.length - 1] = clazz;
    remoteClasses = classes;    // fully built before the volatile store: safely published to readers
    return classes.length;      // start at 1
  }


  /**
   * We keep an internal set of all open sessions via WeakReferences, so the
   * session still will be finalized when the session isn't used anymore.
   * The set of sessions is used to enhance the diagnostic utilities.
   */
  private static final Set<WeakReference<Db>> SESSIONS = ConcurrentHashMap.newKeySet();


  /**
   * Registers this session.
   */
  private void registerSession() {
    SESSIONS.add(new WeakReference<>(this));
  }


  /**
   * Unregisters this session.
   * <p>
   * Also cleans up the set by removing unreferenced or closed sessions.
   */
  private void unregisterSession() {
    resources.unregisterSession(this);
  }


  /**
   * Gets a list of all currently open sessions.
   *
   * @return the list of open sessions
   */
  public static Collection<Db> getAllOpenSessions() {
    List<Db> dbList = new ArrayList<>();
    for (Iterator<WeakReference<Db>> iter = SESSIONS.iterator(); iter.hasNext(); ) {
      WeakReference<Db> ref = iter.next();
      Db refDb = ref.get();
      if (refDb != null && refDb.isOpen()) {
        dbList.add(refDb);
      }
      else  {
        iter.remove();
      }
    }
    return dbList;
  }

  /**
   * Gets an open session by its ID.
   *
   * @param sessionId the session ID
   * @param url the session URL
   * @return the session, null if no such open session
   * @see Session#getSessionId()
   */
  public static Db getOpenSession(int sessionId, String url) {
    for (Iterator<WeakReference<Db>> iter = SESSIONS.iterator(); iter.hasNext(); ) {
      WeakReference<Db> ref = iter.next();
      Db refDb = ref.get();
      if (refDb != null && refDb.isOpen()) {
        if (refDb.getSessionId() == sessionId && Objects.equals(refDb.getUrl(), url)) {
          return refDb;
        }
      }
      else  {
        iter.remove();
      }
    }
    return null;
  }


  private static final AtomicInteger INSTANCE_COUNTER = new AtomicInteger();  // global session instance counter

  // for remote connections
  // copy-on-write: replaced as a whole under the class lock, never modified in place.
  // Readers take a single snapshot without locking, the delegate id is the index + 1.
  private static volatile Class<?>[] remoteClasses = new Class<?>[0];   // the classes the delegates provide service for

  private static final Cleaner CLEANER = ScavengerThreadFactory.createCleaner("Session Cleaner");   // instead of deprecated finalize()

  private static final Object GLOBAL_TX_SUPPORT_LOCK = new Object();
  private static volatile GlobalTransactionSupport globalTransactionSupport;   // loaded on demand

  // crashed remote sessions are closed from a separate thread to avoid blocking (TCP stack, whatever)
  private static final AtomicInteger REMOTE_CLOSING_COUNTER = new AtomicInteger();
  private static final ExecutorService REMOTE_CLOSING_EXECUTOR = Executors.newCachedThreadPool(runnable -> {
    Thread t = new Thread(runnable, "Remote Session Closer(" + REMOTE_CLOSING_COUNTER.incrementAndGet() + ")");
    t.setDaemon(true); // don't inhibit termination of JVM!
    return t;
  });

  /**
   * Holds the resources to be cleaned up.
   */
  private static class Resources implements Runnable {
    private String name;                                    // the name of the session
    private final ConnectionManager conMgr;                 // connection manager for local connections
    private Transport transport;                            // the transport for remote connections
    private DbRemoteDelegate rdel;                          // remote database delegate
    private RemoteDbConnection rcon;                        // != null if remote connection established to TRIP-server
    private RemoteDbSession rses;                           // remote database session if logged in to TRIP-server
    private volatile int sessionId;                         // the session ID (read by other threads via isOpen)
    private volatile ManagedConnection con;                 // connection if attached, null = detached
    private volatile boolean crashed;                       // true = session is closed because it is treated as crashed
    private final Set<SessionCloseHandler> closeHandlers;   // close handlers
    private Db me;                                          // != null if programmatic cleanup (close)
    private Cleanable cleanable;                            // the cleanable running these resources (published along with them)

    Resources(ConnectionManager conMgr, int sessionId, Transport transport, DbRemoteDelegate rdel, RemoteDbConnection rcon, RemoteDbSession rses) {
      this.conMgr = conMgr;
      this.sessionId = sessionId;
      this.transport = transport;
      this.rdel = rdel;
      this.rcon = rcon;
      this.rses = rses;
      closeHandlers = ConcurrentHashMap.newKeySet();   // may be registered while being closed by another thread
    }

    @Override
    public void run() {
      try {
        if (isOpen()) {
          try {
            if (me != null) {
              for (SessionCloseHandler closeHandler : closeHandlers) {
                try {
                  closeHandler.beforeClose(me);
                }
                catch (RuntimeException ex) {
                  LOGGER.warning("SessionCloseHandler.beforeClose failed for " + me, ex);
                }
              }
              for (SessionCloseHandler closeHandler : GLOBAL_CLOSE_HANDLERS) {
                try {
                  closeHandler.beforeClose(me);
                }
                catch (RuntimeException ex) {
                  LOGGER.warning("global SessionCloseHandler.beforeClose failed for " + me, ex);
                }
              }
            }
            // Else: cleanup unreferenced session. If unref, there cannot be anyone be interested in
            // this event, because nobody has a reference to it.

            if (transport != null && rses != null) {
              if (transport.isClosed()) {
                // aborted, for example by a supervisor killing a hung thread: there is no way to tell the
                // server anymore, which times out the remote session just as for a crashed session
                TransportManager.getInstance().releaseTransport(transport);
              }
              else if (crashed) {
                // don't rses.close() if crashed, because the connection may block!
                // do it from a background thread instead.
                // the remote side must time out anyway. (or has already timed out)
                // this is especially useful if this is a server running against another server.
                REMOTE_CLOSING_EXECUTOR.submit(() -> remoteClose(transport, rses));
              }
              else {
                try {
                  rses.close();
                }
                finally {
                  // the transport is released even if closing failed, since the remote session is gone anyway
                  TransportManager.getInstance().releaseTransport(transport);
                }
              }
              if (me != null) {
                closeGroupsOfSession();
                LOGGER.info("remote session {0} closed", name);
              }
              else {
                LOGGER.warning("unreferenced remote session {0} cleaned up", name);
              }
            }
            else if (sessionId > 0) {
              ManagedConnection c = con;
              if (c != null) {    // if attached
                try {
                  c.closePreparedStatements(true);   // clean up all pending statements
                }
                catch (RuntimeException ex) {
                  LOGGER.warning("closing prepared statements failed for " + name, ex);
                }
              }
              if (me != null) {
                closeGroupsOfSession();   // must not prevent the logout below
                conMgr.logout(me);
                LOGGER.info("session {0} closed", name);
              }
              else {
                conMgr.cleanup(sessionId, c);
                LOGGER.warning("unreferenced session {0} cleaned up", name);
              }
            }

            if (me != null) {
              for (SessionCloseHandler closeHandler : closeHandlers) {
                try {
                  closeHandler.afterClose(me);
                }
                catch (RuntimeException ex) {
                  LOGGER.warning("SessionCloseHandler.afterClose failed for " + me, ex);
                }
              }
              for (SessionCloseHandler closeHandler : GLOBAL_CLOSE_HANDLERS) {
                try {
                  closeHandler.afterClose(me);
                }
                catch (RuntimeException ex) {
                  LOGGER.warning("global SessionCloseHandler.afterClose failed for " + me, ex);
                }
              }
            }
          }
          catch (TripError te) {
            if (te.isNoSuchDelegate()) {
              LOGGER.warning("remote session {0} already closed by server", name);
            }
          }
          catch (PersistenceException pe) {
            throw pe;
          }
          catch (RuntimeException e) {
            IOException ioException = ExceptionHelper.extractException(IOException.class, true, e);
            if (ioException != null) {
              LOGGER.warning("backend {0} I/O error: {1}", name, ioException.getMessage());
            }
            else {
              LOGGER.severe("closing session " + name + " failed", e);
            }
          }
          finally {
            // whatever happened: make it unusable
            clearMembers();   // clear members for re-open
            if (me != null) {
              me.clearMembers();
              unregisterSession(me);    // no harm if me==null, since session refs are weak
            }
          }
        }
      }
      finally {
        me = null;
      }
    }

    /**
     * Closes the session groups if the closing session is a group root.<br>
     * Failures are logged only, since the session must be closed nevertheless.
     */
    private void closeGroupsOfSession() {
      try {
        DbUtilities.getInstance().closeGroupsOfSession(me);
      }
      catch (RuntimeException ex) {
        LOGGER.warning("closing the session groups failed for " + name, ex);
      }
    }

    private void remoteClose(Transport transport, RemoteDbSession remoteDbSession) {
      LOGGER.warning("closing remote session " + remoteDbSession);
      try {
        if (!transport.isClosed()) {    // else: aborted meanwhile, see close()
          remoteDbSession.close();
        }
      }
      catch (TripRuntimeException e) {
        LOGGER.warning("remote closing failed", e);
      }
      finally {
        try {
          TransportManager.getInstance().releaseTransport(transport);
        }
        catch (RuntimeException e) {
          LOGGER.warning("releasing the transport failed", e);
        }
      }
    }

    boolean isOpen() {
      return sessionId > 0 || rdel != null;
    }

    void clearMembers() {
      transport = null;
      rdel = null;
      rses = null;
      rcon = null;
      sessionId = 0;
    }

    void unregisterSession(Db session) {
      for (Iterator<WeakReference<Db>> iter = SESSIONS.iterator(); iter.hasNext();) {
        WeakReference<Db> ref = iter.next();
        Db refDb = ref.get();
        // if closed or unreferenced or the session to remove
        if (refDb == null || !refDb.isOpen() || refDb == session) {   // == is okay here
          iter.remove();
        }
      }
    }
  }


  /**
   * Sorting key for pre- and post-commits.
   *
   * @param txLevel the transaction level
   * @param ordinal the ordinal
   */
  private record CommitKey(int txLevel, int ordinal) implements Comparable<CommitKey> {

    @Override
    public int compareTo(CommitKey o) {
      // higher txLevel comes first, then lower ordinal first
      int rv = o.txLevel - txLevel;
      if (rv == 0) {
        rv = ordinal - o.ordinal;
      }
      return rv;
    }

  }

  private final BackendInfo backendInfo;                      // the backend information
  private final int backendIdentity;                          // identity of the physical backend (0 if remote)
  private volatile Resources resources;                       // resources to be cleaned up (not final due to reopen, which may run in background)
  private Object reOpenLock = new Object();                   // serializes close and reopen (not final: replaced by clone)
  private AtomicBoolean reconnectionPending = new AtomicBoolean();   // true while a background reconnection runs (not final: replaced by clone)
  private volatile Thread reconnectingThread;                 // the thread performing the background reconnection attempt, null if none
  private int instanceNumber;                                 // each session gets a unique instance number
  private String idConfig;                                    // configuration of IdSource
  private volatile int sessionGroupId;                        // ID of the session group, 0 = none (read by other threads)
  private volatile int exportedSessionGroupId;                // session group exported to the remote client, 0 = none (read by the cleanup thread)
  private Pool<Session> dbPool;                               // != null if this Db is managed by a SessionPool
  private int poolId;                                         // the pool id if dbPool != null
  private SessionInfo sessionInfo;                            // session information
  private Db clonedFromDb;                                    // the original session if this session is cloned
  private volatile boolean autoCommit;                        // true if autocommit on, else false
  private boolean countModificationAllowed = true;            // allow modification count
  private boolean logModificationAllowed = true;              // allow modification log
  private boolean readOnly;                                   // true if the database is readonly
  private IdSource defaultIdSource;                           // default ID-Source (if not overridden in derivates)
  private int fetchSize;                                      // default fetch size, 0 = driver's default
  private int maxRows;                                        // maximum rows per resultset, 0 = no limit
  private boolean logModificationTxEnabled;                   // true if log the transaction begin/commit in the modification log
  private long logModificationTxId;                           // transaction id. !=0 if 'commit' is pending in the modification log
  private boolean logModificationDeferred;                    // true if log to memory rather than dbms
  private boolean constraintsDeferred;                        // true if deferrable constraints are deferred for the current tx
  private int statementHistoryLimit = -1;                     // max. statements kept in the history of the current tx, < 0 if unlimited
  private List<ModificationLog> modificationLogList;          // in-memory modification-log for current transaction
  private volatile DbTransaction transaction;                 // the running transaction (only for local sessions, read by the modification tracker)
  private RemoteTransaction remoteTransaction;                // the running transaction (only for remote sessions)
  private Map<Object, Object> transactionProperties;          // application-specific properties
  private Map<CommitKey, Consumer<Session>> postCommits;      // post commits
  private boolean postCommitsRunning;                         // flag to inhibit registering post-commits while running them
  private Map<CommitKey, Consumer<Session>> preCommits;       // pre-commits
  private boolean preCommitsRunning;                          // flag to inhibit registering pre-commits while running them
  private int immediatelyRolledBack;                          // txLevel > 0 if a transaction has been rolled back by rollbackImmediately (only for local Db)
  private volatile boolean alive;                             // true = connection is still in use, false = connection has timed out
  private long keepAliveInterval;                             // the auto keep-alive interval in ms, 0 = no keep alive
  private volatile Thread ownerThread;                        // the exclusive owner thread
  private WeakReference<SessionTaskDispatcher> dispatcherRef; // task dispatcher for asynchronous tasks
  private Map<String, Object> applicationProperties;          // application-specific properties
  private ReconnectionPolicy<Db> reconnectionPolicy;          // reconnection policy, null if none (default)
  private int batchSize;                                      // >1 if JDBC batching should be used for certain prepared statements
  private RemoteDbDelegate[] delegates;                       // the delegates per session (TRIP only)
  private Map<String, RemoteDbDelegate> preloadedDelegates;   // preloaded delegates by classname, null if not preloaded
  private boolean preloadRequested;                           // true if the application requested preloading
  private GlobalTransactionMode globalTransactionMode = GlobalTransactionMode.NONE;   // participation in global transactions


  /**
   * Creates an instance of a logical session and opens it.<br>
   * If the login fails due to wrong passwords
   * or denied access by the application server, a {@link LoginFailedException} is thrown.
   * Other connection errors are reported as a {@link PersistenceException}.
   *
   * @param conMgr the connection manager for the local connection (ignored if remote)
   * @param sessionInfo session information
   */
  public Db(ConnectionManager conMgr, SessionInfo sessionInfo) {

    instanceNumber = INSTANCE_COUNTER.incrementAndGet();

    setSessionInfo(sessionInfo);

    // establish connection to the database server
    try {

      // load configuration settings
      EncryptedProperties sessionProperties = sessionInfo.getProperties();
      EncryptedProperties backendProperties = sessionProperties;   // backend properties defaults to session properties
      String technicalBackendInfoName = sessionInfo.getProperties().getPropertyIgnoreCase(Constants.BACKEND_INFO);
      if (technicalBackendInfoName != null) {
        if (technicalBackendInfoName.startsWith(Constants.BACKEND_INFO_USER) ||
            technicalBackendInfoName.startsWith(Constants.BACKEND_INFO_SYSTEM)) {
          int ndx = technicalBackendInfoName.indexOf(':');
          if (ndx >= 0 && ndx < technicalBackendInfoName.length() - 1) {
            String configName = technicalBackendInfoName.substring(ndx + 1);
            boolean systemPrefs = technicalBackendInfoName.startsWith(Constants.BACKEND_INFO_SYSTEM);
            if (sessionInfo.getApplicationName() != null) {
              BackendConfiguration backendConfiguration = BackendConfiguration.getBackendConfigurations(
                  sessionInfo.getApplicationName(), systemPrefs).get(configName);
              if (backendConfiguration != null) {
                backendProperties = PropertiesUtilities.getInstance().create();
                DbUtilities.getInstance().applyBackendConfiguration(backendConfiguration, backendProperties);
              }
              else {
                LOGGER.warning("no such backend configuration: @{0}:{1} for {2} -> fallback to session properties",
                               systemPrefs ? "system" : "user", configName, sessionInfo.getApplicationName());
              }
            }
            else {
              LOGGER.warning("cannot load backend configuration @{0}:{1} due to missing application name -> fallback to session properties",
                             systemPrefs ? "system" : "user", configName);
            }
          }
          // else: user didn't select a backendConfiguration -> continue with default settings from properties
        }
        else if (!technicalBackendInfoName.equals(sessionProperties.getName())) {
          // programmatically predefined (usually technical) backend info from _another_ property file
          try {
            backendProperties = PropertiesUtilities.getInstance().load(technicalBackendInfoName);
          }
          catch (FileNotFoundException fx) {
            throw new PersistenceException("backend properties '" + technicalBackendInfoName + "' could not be loaded", fx);
          }
        }
      }

      try {
        backendInfo = BackendInfoFactory.getInstance().create(backendProperties);
      }
      catch (BackendException bex) {
        throw new PersistenceException(this, "invalid configuration in " + sessionInfo.getPropertiesName(), bex);
      }

      if (backendInfo.isRemote()) {
        conMgr = null;  // no connection manager for remote connections
        backendIdentity = 0;
      }
      else  {
        if (conMgr == null) {
          throw new PersistenceException("connection manager required for local connections");
        }
        String val = backendProperties.getPropertyIgnoreCase(BATCHSIZE);
        if (val != null) {
          batchSize = Integer.parseInt(val);
        }
        globalTransactionMode = GlobalTransactionMode.parse(backendProperties.getPropertyIgnoreCase(JTA));
        backendIdentity = DbUtilities.getInstance().getBackendIdentity(backendInfo);
      }

      String val = sessionProperties.getPropertyIgnoreCase(IDSOURCE);
      if (val != null) {
        idConfig = val;
      }

      open(conMgr);
    }
    catch (PersistenceException rex) {
      throw rex;
    }
    catch (RuntimeException ex) {
      throw new PersistenceException(this, "database configuration failed", ex);
    }
  }


  /**
   * Opens the session.
   *
   * @param conMgr the connection manager, null if remote
   */
  private void open(ConnectionManager conMgr) {
    Transport transport = null;                 // remote transport
    boolean transportHandedOver = false;        // true once the resources own the transport
    try {
      int sessionId;                            // the local or remote session ID
      DbRemoteDelegate rdel = null;             // remote database delegate
      RemoteDbConnection rcon = null;           // != null if remote connection established to TRIP-server
      RemoteDbSession rses = null;              // remote database session if logged in to TRIP-server

      if (backendInfo.isRemote()) {
        URI uri = URI.create(backendInfo.getUrl());
        transport = TransportManager.getInstance().requestTransport(uri);
        LOGGER.info("connecting to {0}", transport);
        rcon = transport.lookup(RemoteDbConnection.class, uri.getPath());

        // get session
        rses = rcon.login(sessionInfo);    // throws exception if login denied

        /*
         * Check that the server matches the expected version.
         * The server checked the client's version in rcon.login() above, after the credentials were verified.
         * So, we have a double check.
         * The server reveals its version to authenticated clients only.
         */
        try {
          sessionInfo.checkServerVersion(rses.getServerVersion());
        }
        catch (RuntimeException ex) {
          try {
            rses.close();
          }
          catch (RuntimeException cx) {
            LOGGER.warning("could not close the remote session of an incompatible server", cx);
          }
          throw ex;
        }

        // get delegate
        rdel = rses.getRemoteDelegate();

        // get the remote connection id
        sessionId = rdel.getSessionId();
        remoteTransaction = null;
      }
      else {
        // direct connection to the database
        sessionId = conMgr.login(this);
        transaction = null;
        setupIdSource(idConfig);
      }

      // fresh connections are always in autoCommit mode
      autoCommit = true;

      if (!sessionInfo.isImmutable()) {
        sessionInfo.setSince(System.currentTimeMillis());
      }

      alive = true;   // all sessions start alive!

      // the cleanable belongs to the resources: both are published at once by the volatile write below
      Resources res = new Resources(conMgr, sessionId, transport, rdel, rcon, rses);
      res.cleanable = CLEANER.register(this, res);
      transportHandedOver = true;   // from here on the resources release the transport
      resources = res;
      res.name = toString();

      registerSession();

      if (preloadRequested) {
        preloadRemoteDelegates();   // restore the preloaded delegates after re-open
      }

      if (!isCloned()) {
        LOGGER.info("session {0} opened", this);
      }
    }
    catch (Throwable ex) {
      if (transport != null && !transportHandedOver) {
        // the setup failed before the resources took ownership, e.g., because the login was refused.
        // without releasing it here, the transport would stay cached in the TransportManager and
        // poison every later connection to the same URI, so a retried login could never succeed.
        try {
          TransportManager.getInstance().releaseTransport(transport);
        }
        catch (RuntimeException rx) {
          LOGGER.warning("could not release the transport of a failed connection", rx);
        }
      }
      throw handleConnectException(ex);
    }
  }


  /**
   * Gets the unique instance number of this session.
   *
   * @return the instance number
   */
  @Override
  public final int getInstanceNumber() {
    return instanceNumber;
  }


  /**
   * Gets the session name.<br>
   * Consists of the instance number, the connection id, and the connection group id.
   *
   * @return the session name
   */
  @Override
  public String getName() {
    StringBuilder buf = new StringBuilder();
    buf.append("Db");
    buf.append(instanceNumber);
    if (backendIdentity != 0) {
      buf.append('i');
      buf.append(backendIdentity);
    }
    if (resources != null) {
      buf.append('c').append(resources.sessionId);
    }
    if (sessionGroupId > 0) {
      buf.append('g');
      buf.append(sessionGroupId);
    }
    return  buf.toString();
  }


  @Override
  public String toString() {
    StringBuilder buf = new StringBuilder();
    buf.append(getName());
    // according to management order: pool | connection manager | managed connection | physical connection
    Pool<Session> pool = dbPool;
    if (pool != null) {
      buf.append('|').append(pool.getName());
    }
    ManagedConnection mc = null;
    Resources res = resources;
    if (res != null) {
      mc = res.con;
      if (res.conMgr != null) {
        buf.append('|').append(res.conMgr.getName());
      }
    }
    if (backendInfo != null) {
      buf.append('|').append(backendInfo);
    }
    if (mc != null) {
      buf.append('|').append(mc.getName());
    }
    if (isTxRunning()) {   // during open, autoCommit is still false
      DbTransaction tx = transaction;
      if (tx != null) {
        buf.append('|').append(tx);
      }
      else {
        RemoteTransaction rtx = remoteTransaction;
        if (rtx != null) {
          buf.append('|').append(rtx);
        }
      }
    }
    return buf.toString();
  }


  /**
   * Compares two session instances.<br>
   * Since the instance number is unique, it is used for the comparison.
   * <p>
   * Notice that this method, as well as equals and hashCode are marked
   * as final, since they must not be overridden!
   *
   * @param session the session to compare this session with
   * @return the comparison result of the instance numbers
   */
  @Override
  public final int compareTo(Session session) {
    return Integer.compare(instanceNumber, ((Db) session).instanceNumber);
  }

  @Override
  public final boolean equals(Object obj) {   // must not be overridden!
    return super.equals(obj);
  }

  @Override
  public final int hashCode() {   // must not be overridden!
    return super.hashCode();
  }


  /**
   * Gets the connection manager for this session.
   *
   * @return the connection manager
   */
  public ConnectionManager getConnectionManager() {
    return resources.conMgr;
  }

  @Override
  public void setPool(Pool<Session> sessionPool) {
    this.dbPool = sessionPool;
  }

  @Override
  public Pool<Session> getPool() {
    return dbPool;
  }

  /**
   * Checks whether this session is pooled.
   *
   * @return true if pooled, false if not pooled
   */
  @Override
  public boolean isPooled() {
    return dbPool != null;
  }

  @Override
  public void setPoolId(int poolId) {
    this.poolId = poolId;
  }

  @Override
  public int getPoolId() {
    return poolId;
  }

  /**
   * Returns whether the session is readonly.
   *
   * @return true if readonly.
   */
  public boolean isReadOnly() {
    return readOnly;
  }

  /**
   * Sets the session to readonly.
   * <p>
   * If a database is readonly, no updates, deletes, or inserts
   * are possible. Any attempt to do so results in a persistence exception.
   * <p>
   * Notice that this flag is valid for the session, not for the connection,
   * as the physical connection may change over time!
   *
   * @param readOnly true if readonly
   */
  public void setReadOnly(boolean readOnly) {
    assertOpen();
    if (isRemote()) {
      resources.rdel.setReadOnly(readOnly);
    }
    this.readOnly = readOnly;
  }


  /**
   * Gets the batch size if batching is enabled.
   *
   * @return the batch size, &le; 1 if disabled
   * @see DbBatch
   */
  public int getBatchSize() {
    return batchSize;
  }

  /**
   * Sets the batch size for JDBC auto batching.
   *
   * @param batchSize the batch size, &le; 1 to disable
   * @see DbBatch
   */
  public void setBatchSize(int batchSize) {
    this.batchSize = batchSize;
  }

  /**
   * Gets the mode this session takes part in global transactions.
   *
   * @return the mode, never null
   */
  public GlobalTransactionMode getGlobalTransactionMode() {
    return globalTransactionMode;
  }

  /**
   * Sets the mode this session takes part in global transactions.<br>
   * Defaults to the backend property {@value #JTA}.
   *
   * @param globalTransactionMode the mode, null for {@link GlobalTransactionMode#NONE}
   */
  public void setGlobalTransactionMode(GlobalTransactionMode globalTransactionMode) {
    this.globalTransactionMode = globalTransactionMode == null ? GlobalTransactionMode.NONE : globalTransactionMode;
  }

  /**
   * Gets the bridge to the global transaction manager.<br>
   * The implementation is loaded on first use.
   *
   * @return the global transaction support, never null
   * @throws PersistenceException if no {@link GlobalTransactionSupport} service is available
   */
  public static GlobalTransactionSupport getGlobalTransactionSupport() {
    GlobalTransactionSupport support = globalTransactionSupport;
    if (support == null) {
      synchronized (GLOBAL_TX_SUPPORT_LOCK) {
        support = globalTransactionSupport;
        if (support == null) {
          try {
            support = ServiceFactory.createService(GlobalTransactionSupport.class);
          }
          catch (RuntimeException ex) {
            throw new PersistenceException("no " + GlobalTransactionSupport.class.getSimpleName() +
                                           " service found (module tentackle-jta missing?)", ex);
          }
          globalTransactionSupport = support;
        }
      }
    }
    return support;
  }


  /**
   * Gets the remote connection object.
   *
   * @return the connection object, null if local
   */
  public RemoteDbConnection getRemoteConnection() {
    return resources.rcon;
  }


  /**
   * Gets the remote session object.
   * @return the session, null if local
   */
  public RemoteDbSession getRemoteDbSession() {
    return resources.rses;
  }


  /**
   * Runs an SQL script.
   *
   * @param txName the transaction name
   * @param script the SQL script
   * @return the results, never null
   */
  public List<ScriptRunnerResult> runScript(String txName, String script) {
    return transaction(txName, () -> {
      // connection is safely attached only within a transaction
      setAlive(true);
      // The script runner bypasses the statement wrappers: guard the whole script like a statement execution.
      // Otherwise, a forced detach would neither wait for the script nor prevent its remaining statements from
      // being executed after the rollback (in autocommit mode or within another session's transaction).
      return connection().executeGuarded(this, c -> getBackend().createScriptRunner(c).run(script));
    });
  }


  /**
   * Asserts this session is not used by another thread than the owner thread.
   */
  public void assertOwnerThread() {
    Thread ownrThread = getOwnerThread();
    if (ownrThread != null) {
      Thread currentThread = Thread.currentThread();
      if (ownrThread != currentThread && !Scavenger.isScavenger(currentThread)) {
        throw new PersistenceException(this,
                                       "illegal attempt to use session owned by " + ownrThread +
                                       " by " + currentThread.getName());
      }
    }
  }


  /**
   * Asserts that a pooled session is requested from the pool (in use).
   */
  public void assertRequestedIfPooled() {
    if (isPooled() && getPoolId() == 0) {
      throw new PersistenceException(this, "illegal attempt to use a pooled session which was already returned to the pool");
    }
  }


  /**
   * Asserts that the database is open.
   */
  public void assertOpen() {
    try {
      if (!isOpen()) {
        if (getPool() != null) {
          throw new SessionClosedException(this, "database session already closed by pool " + getPool() +
                  "! application still holding a reference to this session after returning it to the pool!");
        }
        throw new SessionClosedException(this, "database session is closed");
      }
    }
    catch (RuntimeException rex) {
      handleExceptionForScavenger(rex);
    }
  }


  /**
   * Asserts that a local transaction is running.
   */
  public void assertTxRunning() {
    try {
      if (transaction == null) {
        throw new PersistenceException(this, "no transaction running");
      }
    }
    catch (RuntimeException rex) {
      handleExceptionForScavenger(rex);
    }
  }


  /**
   * Asserts that no transaction is running.
   */
  public void assertNoTxRunning() {
    try {
      if (transaction != null) {
        throw new PersistenceException(this, transaction + " still pending");
      }
    }
    catch (RuntimeException rex) {
      handleExceptionForScavenger(rex);
    }
  }


  /**
   * Asserts that this is not a remote session.
   */
  public void assertNotRemote() {
    if (isRemote()) {
      throw new PersistenceException(this, "operation not allowed for remote sessions");
    }
  }

  /**
   * Asserts that this is a remote session.
   */
  public void assertRemote() {
    if (!isRemote()) {
      throw new PersistenceException(this, "operation not allowed for local sessions");
    }
  }


  /**
   * Logs exception if this is the scavenger thread, else throws it.
   *
   * @param rex the runtime exception
   */
  private void handleExceptionForScavenger(RuntimeException rex) {
    Thread currentThread = Thread.currentThread();
    if (Scavenger.isScavenger(currentThread)) {
      LOGGER.warning("exception ignored by scavenger " + currentThread, rex);
    }
    else  {
      throw rex;
    }
  }


  /**
   * Checks whether the session is still in use.
   * Whenever a {@link StatementWrapper} or {@link PreparedStatementWrapper} is used
   * (i.e., executeQuery or executeUpdate), the session is set to be alive.
   * Another thread may clear this flag regularly and check whether it has
   * been set in the meantime.
   *
   * @return true if the connection is still in use, false if not used since last setAlive(false).
   */
  @Override
  public boolean isAlive() {
    assertOpen();
    return alive;
  }

  /**
   * Sets the session's alive-state.
   *
   * @param alive is true to signal it's alive, false to clear
   */
  @Override
  public void setAlive(boolean alive) {
    assertOpen();
    this.alive = alive;

    if (alive) {
      if (isRemote()) {    // only for alive=true -> to remote side (remote times out on its own if false)
        resources.rdel.setAlive(true);
      }
      else {
        DbTransaction tx = transaction;
        if (tx != null) {
          tx.setAlive(true);
        }
      }
    }
  }

  @Override
  public long getKeepAliveInterval() {
    return keepAliveInterval;
  }

  @Override
  public void setKeepAliveInterval(long keepAliveInterval) {
    if (this.keepAliveInterval != keepAliveInterval) {
      this.keepAliveInterval = keepAliveInterval;
      SessionUtilities.getInstance().keepAliveIntervalChanged(this);
    }
  }


  /**
   * Sets the ID-Source configuration.
   *
   * @param idConfig the configuration
   */
  public void setIdConfiguration(String idConfig) {
    this.idConfig = idConfig;
  }

  /**
   * Gets the ID-Source configuration.
   *
   * @return the configuration
   */
  public String getIdSourceConfiguration() {
    return idConfig;
  }

  /**
   * Gets the dispatcher for this session.<br>
   * The dispatcher can be used to submit asynchronous tasks serially.
   * The returned dispatcher is configured to shut down if idle for a given timeout.
   *
   * @return the dispatcher
   */
  @Override
  public synchronized SessionTaskDispatcher getDispatcher() {
    SessionTaskDispatcher dispatcher = null;
    if (dispatcherRef != null) {
      dispatcher = dispatcherRef.get();
      if (dispatcher == null) {
        dispatcherRef = null;   // GC'd
      }
    }
    if (dispatcher == null || !dispatcher.isAlive()) {
      dispatcher = new DefaultSessionTaskDispatcher("Task Dispatcher for " + getUrl());
      dispatcher.setShutdownIdleTimeout(300000);   // shutdown if idle for more than 5 minutes
      dispatcherRef = new WeakReference<>(dispatcher);
      dispatcher.start();
    }
    return dispatcher;
  }


  @Override
  @SuppressWarnings("unchecked")
  public <T> T setProperty(String key, T value) {
    assertOpen();
    if (isRemote()) {
      return resources.rdel.setProperty(key, value);
    }
    // else: local session
    synchronized (this) {
      if (value == null) {
        return (T) getApplicationProperties().remove(key);
      }
      return (T) getApplicationProperties().put(key, value);
    }
  }

  @Override
  @SuppressWarnings("unchecked")
  public <T> T getProperty(String key) {
    assertOpen();
    if (isRemote()) {
      return resources.rdel.getProperty(key);
    }
    // else: local session
    synchronized (this) {
      return (T) getApplicationProperties().get(key);
    }
  }

  @Override
  public void clearProperties() {
    if (isRemote()) {
      assertOpen();
      resources.rdel.clearProperties();
    }
    // else: local session
    synchronized (this) {
      applicationProperties = null;
    }
  }

  /**
   * Lazy getter for application properties.
   *
   * @return the properties, never null
   */
  private Map<String, Object> getApplicationProperties() {
    if (applicationProperties == null) {
      applicationProperties = new HashMap<>();
    }
    return applicationProperties;
  }


  /**
   * Configures the ID source if not remote.
   *
   * @param idConfig the ID configuration, null for default by backend
   */
  protected void setupIdSource(String idConfig) {
    setDefaultIdSource(idConfig == null ?
                         IdSourceConfigurator.getInstance().configure(getBackend()) :
                         IdSourceConfigurator.getInstance().configure(idConfig));
  }


  /**
   * Handles a connect-exception (in open or clone).
   * The method returns a PersistenceException.
   */
  private PersistenceException handleConnectException(Throwable e) {
    if (e instanceof LoginFailedException) {
      return (LoginFailedException) e;
    }
    if (e instanceof PersistenceException) {
      return (PersistenceException) e;
    }
    IOException ioException = ExceptionHelper.extractException(IOException.class, true, e);
    if (ioException != null) {
      e = ioException;    // this is the real cause!
    }
    return new PersistenceException(this, "connection error", e);
  }


  /**
   * {@inheritDoc}
   * <p>
   * Serialized with other reopens, which may run in background, see {@link #enableReconnection(boolean, long)}.
   */
  @Override
  public void reOpen() {
    synchronized (reOpenLock) {
      if (isOpen()) {
        try {
          close();
        }
        catch (PersistenceException ex) {
          // nothing to log
        }
      }
      clearMembers();
      unregisterSession();
      open(resources.conMgr);
      if (sessionGroupId > 0) {
        groupWith(sessionGroupId);
      }
    }
  }


  /**
   * Enables the automatic reconnection capability.<br>
   * If the backend is shutdown or not available for some other reason,
   * the application will retry to connect periodically.
   * <p>
   * If non-blocking, the session is reopened in the background, at most once at a time.
   * Meanwhile, the session cannot be used by other threads: attaching it fails with a temporary
   * {@link PersistenceException}, see {@link #isReconnecting()}.
   *
   * @param blocking true if reconnection blocks the current thread
   * @param millis the milliseconds between connection retries
   */
  public void enableReconnection(boolean blocking, long millis) {
    reconnectionPolicy = DbUtilities.getInstance().createReconnectionPolicy(blocking, millis);
  }

  /**
   * Disables the automatic reconnection capability.
   */
  public void disableReconnection() {
    reconnectionPolicy = null;
  }

  /**
   * Reconnects the session if a reconnection policy is defined.
   *
   * @return true if reconnected, false if reconnection is disabled or runs non-blocking (in background)
   */
  public boolean optionallyReconnect() {
    ReconnectionPolicy<Db> policy = reconnectionPolicy;
    if (policy != null) {
      if (policy.isBlocking()) {
        Reconnector.getInstance().submit(policy, this);
        return true;
      }
      // non-blocking: at most one reconnection at a time, no matter how many statements fail meanwhile
      if (reconnectionPending.compareAndSet(false, true)) {
        try {
          Thread.ofPlatform().daemon().name("reconnect " + this).start(() -> reconnectInBackground(policy));
        }
        catch (RuntimeException | Error ex) {
          reconnectionPending.set(false);
          throw ex;
        }
      }
    }
    return false;
  }

  /**
   * Runs the reconnection in the background.<br>
   * The reconnection is performed by the {@link Reconnector} within the current thread, so that the
   * pending reconnection is cleared however it terminates: reconnected, aborted by the policy, interrupted
   * or failed due to an {@link Error}. Otherwise, the session would refuse to attach forever.
   *
   * @param policy the application's non-blocking policy
   */
  private void reconnectInBackground(ReconnectionPolicy<Db> policy) {
    try {
      Reconnector.getInstance().submit(new BackgroundReconnection(policy), this);
    }
    catch (RuntimeException rx) {
      LOGGER.severe("reconnection of " + this + " failed", rx);
    }
    finally {
      reconnectionPending.set(false);   // the session is usable again, or must be reconnected by the next failure
    }
  }

  /**
   * Wraps a non-blocking reconnection policy.<br>
   * Tracks the thread reopening the session in the background, which is the only thread allowed to use the session
   * while it is being reopened.
   * <p>
   * Blocking, because it is submitted from the background thread, see {@link #reconnectInBackground(ReconnectionPolicy)}.
   */
  private final class BackgroundReconnection implements ReconnectionPolicy<Db> {

    private final ReconnectionPolicy<Db> policy;    // the application's policy

    private BackgroundReconnection(ReconnectionPolicy<Db> policy) {
      this.policy = policy;
    }

    @Override
    public boolean isBlocking() {
      return true;
    }

    @Override
    public long timeToReconnect() {
      return policy.timeToReconnect();
    }

    @Override
    public void reconnect(Db resource) {
      reconnectingThread = Thread.currentThread();
      try {
        policy.reconnect(resource);
      }
      finally {
        reconnectingThread = null;
      }
    }

    @Override
    public String toString() {
      return policy.toString();
    }
  }


  @Override
  public boolean registerCloseHandler(SessionCloseHandler closeHandler) {
    return resources.closeHandlers.add(closeHandler);
  }

  @Override
  public boolean unregisterCloseHandler(SessionCloseHandler closeHandler) {
    return resources.closeHandlers.remove(closeHandler);
  }


  @Override
  public void close() {
    /*
     * Not serialized with reOpen: closing a session closes the other sessions of its group as well,
     * which may be reopened concurrently. Hence, the resources are read only once and cleaned up
     * by their own cleanable. Otherwise, a concurrent reopen could replace the cleanable in between,
     * and the reopened session would be cleaned up as if it were unreferenced.
     */
    Resources res = resources;
    if (res.isOpen()) {
      LOGGER.fine("closing session {0}", this);
      res.me = this;    // programmatic close
      res.cleanable.clean();
    }
  }


  /**
   * Sets the crash flag.<br>
   * The session may be marked as crashed to reduce logging of succeeding errors.
   *
   * @param crashed the crash flag
   */
  public void setCrashed(boolean crashed) {
    resources.crashed = crashed;
  }


  /**
   * Gets the crash flag.<br>
   * May be invoked from any thread.
   *
   * @return true if Db is marked as crashed
   */
  public boolean isCrashed() {
    return resources.crashed;
  }

  @Override
  public boolean isOpen() {
    return resources.isOpen();
  }

  @Override
  public long getTxNumber()  {
    if (isRemote()) {
      return remoteTransaction == null ? 0 : remoteTransaction.getTxNumber();
    }
    DbTransaction tx = transaction;   // local copy: may be read by another thread, e.g., the modification tracker
    return tx == null ? 0 : tx.getTxNumber();
  }

  @Override
  public String getTxName() {
    if (isRemote()) {
      return remoteTransaction == null ? null : remoteTransaction.getTxName();
    }
    return transaction == null ? null : transaction.getTxName();
  }

  @Override
  public int getTxLevel() {
    if (isRemote()) {
      return remoteTransaction == null ? 0 : remoteTransaction.getTxLevel();
    }
    return transaction == null ? 0 : transaction.getTxLevel();
  }


  /**
   * Sets an application-specific transaction property.<br>
   * Only for local sessions and only while a transaction is running.
   * The properties are cleared when a new transaction begins but survive
   * a commit or rollback. Thus, they can be queried before or after the transaction
   * has ended, for example, by a post-commit.
   *
   * @param key the key
   * @param value the value
   * @return the old value, null if none
   */
  public synchronized Object setTransactionProperty(Object key, Object value) {
    assertNotRemote();
    assertTxRunning();
    if (transactionProperties == null) {
      transactionProperties = new HashMap<>();
    }
    return transactionProperties.put(key, value);
  }

  /**
   * Gets a transaction property.
   *
   * @param key the key
   * @return the value, null if no such key
   */
  public synchronized Object getTransactionProperty(Object key) {
    return transactionProperties == null ? null : transactionProperties.get(key);
  }

  /**
   * Clears all transaction properties.
   */
  public synchronized void clearTransactionProperties() {
    transactionProperties = null;
  }

  @Override
  public <T, E extends Exception> T transaction(String txName, Provider<T, E> txe) throws E {
    if (txName == null) {
      Holder<String> sh = new Holder<>();   // we cannot modify txName from within the lambda below
      StackWalker.getInstance(Set.of(), 3).forEach(s -> {
        if (sh.get() == null && !Db.class.getName().equals(s.getClassName())) {
          sh.accept(ReflectionHelper.getClassBaseName(s.getClassName()) + "#" + s.getMethodName());
        }
      });
      if (sh.get() == null) {
        // call tree too long? -> use the classname (better than nothing...)
        txName = txe.getClass().getSimpleName();
        int ndx = txName.indexOf('$');    // cut useless info $$Lambda$0/123456789
        if (ndx > 0) {
          txName = txName.substring(0, ndx);
        }
      }
      else {
        txName = sh.get();
      }
    }

    long txVoucher = begin(txName);

    try {
      T rv = txe.get();
      commit(txVoucher);
      return rv;
    }
    catch (Throwable t) {
      try {
        if (txVoucher == 0 || SessionUtilities.getInstance().isSilentRollbackSufficient(t)) {
          rollbackSilently(txVoucher);
        }
        else {
          rollback(txVoucher);
        }
      }
      catch (RuntimeException rex) {
        LOGGER.severe("rollback failed after " + t.getClass().getSimpleName() + " (" + t.getMessage() + ")", rex);
      }
      throw t;
    }
  }

  @Override
  public <T, E extends Exception> T transaction(Provider<T, E> txe) throws E {
    return transaction(null, txe);
  }

  /**
   * Creates a transaction.
   *
   * @param txName the transaction name, null for &lt;unnamed&gt;
   * @param fromRemote true if initiated from the remote client
   * @return the transaction
   */
  protected DbTransaction createTransaction(String txName, boolean fromRemote) {
    return DbTransactionFactory.getInstance().create(this, txName, fromRemote);
  }


  @Override
  public long begin(String txName, TransactionIsolation transactionIsolation, TransactionWritability transactionWritability) {
    return begin(txName, false, transactionIsolation, transactionWritability);
  }

  @Override
  public long begin(String txName)  {
    return begin(txName, false, null, null);
  }

  @Override
  public long begin() {
    return begin(null, false, null, null);
  }


  /**
   * Starts a transaction.<br>
   * Just increments the transaction level if a transaction is already running.
   *
   * @param txName is the optional transaction name, null for none
   * @param fromRemote true if invocation from the remote client via {@link DbRemoteDelegate#begin}
   * @param transactionIsolation the transaction isolation level, null or {@link TransactionIsolation#DEFAULT} if default
   * @param transactionWritability the transaction writability, null or {@link TransactionWritability#DEFAULT} if default
   *
   * @return the transaction voucher (!= 0) if a new transaction was begun, else 0
   */
  private long begin(String txName, boolean fromRemote, TransactionIsolation transactionIsolation, TransactionWritability transactionWritability)  {

    assertOpen();
    assertOwnerThread();

    long txVoucher = 0;

    if (isRemote()) {
      if (autoCommit) {
        // the remote client initiates the outermost transaction
        remoteTransaction = resources.rdel.begin(txName, transactionIsolation, transactionWritability);
        remoteTransaction.setSession(this);   // for diagnostics only
        txVoucher = remoteTransaction.getTxVoucher();
        if (txVoucher != 0) {
          autoCommit = false;           // we are now within a tx
        }
        else {
          throw new PersistenceException(this, "server transaction already running");
        }
      }
      else {
        if (remoteTransaction == null) {
          throw new PersistenceException(this, "no remote transaction running");
        }
        // Increment the txLevel at the client side (no further roundtrip!).
        // Thus, the server's txLevel may be different from the client side's,
        // which is perfectly ok.
        remoteTransaction.incrementTxLevel(txName);
      }
    }
    else {

      alive = true;

      if (autoCommit && !fromRemote && globalTransactionMode != GlobalTransactionMode.NONE) {
        // client-initiated transactions span several remote calls and are always local
        GlobalTransactionSupport support = getGlobalTransactionSupport();
        boolean globalActive = support.isGlobalTransactionActive();
        if (globalActive || globalTransactionMode == GlobalTransactionMode.REQUIRED) {
          return beginGlobal(support, !globalActive, txName, transactionIsolation, transactionWritability);
        }
      }

      if (setAutoCommit(c -> {
        // new transaction
        assertNoTxRunning();
        if (transactionIsolation != null && transactionIsolation != TransactionIsolation.DEFAULT) {
          c.setTransactionIsolation(transactionIsolation.getLevel());
        }
        if (transactionWritability != null && transactionWritability != TransactionWritability.DEFAULT) {
          c.setReadOnly(!transactionWritability.getWritable());
        }
      })) {

        immediatelyRolledBack = 0;  // the first begin() clears all pending immediate rollbacks() ...
        modificationLogList = null;
        transactionProperties = null;
        transaction = createTransaction(txName, fromRemote);
        txVoucher = transaction.getTxVoucher();
        LOGGER.fine("{0}: begin transaction, voucher {1}", this, txVoucher);
      }
      else  {
        // already running transaction
        assertTxRunning();
        if (transactionIsolation != null && transactionIsolation != TransactionIsolation.DEFAULT &&
            connection().getCurrentTransactionIsolation() != transactionIsolation.getLevel()) {
          throw new PersistenceException(this, "cannot change a running transaction's isolation from " +
                                               TransactionIsolation.valueOf(connection().getCurrentTransactionIsolation()) +
                                               " to " + transactionIsolation);
        }
        if (transactionWritability != null && transactionWritability != TransactionWritability.DEFAULT) {
          // notice that the writability is the inverse of the connection's read-only mode (see the tx starter above)
          boolean readOnly = connection().isReadOnly();
          if (transactionWritability != TransactionWritability.valueOf(!readOnly)) {
            throw new PersistenceException(this, readOnly ?
                                                 "cannot change a running read-only transaction to read-write" :
                                                 "cannot change a running read-write transaction to read-only");
          }
        }
        transaction.incrementTxLevel(txName);    // increment the nesting level
        LOGGER.fine("{0}: nested begin", this);
      }
    }

    return txVoucher;
  }


  /**
   * Starts or joins a global transaction.
   * <p>
   * The session is attached until the global transaction completes, see {@link GlobalCompletion}.
   * If the session joins, level 1 of the transaction belongs to the owner of the global transaction,
   * and the session continues at level 2, as if nested. Hence, no voucher is returned, and the session
   * never commits or rolls back the global transaction on its own.
   *
   * @param support the global transaction support
   * @param start true to start a new global transaction, false to join the global transaction of the current thread
   * @param txName is the optional transaction name, null for none
   * @param transactionIsolation the transaction isolation level, null or {@link TransactionIsolation#DEFAULT} if default
   * @param transactionWritability the transaction writability, null or {@link TransactionWritability#DEFAULT} if default
   * @return the transaction voucher if started, 0 if joined
   */
  private long beginGlobal(GlobalTransactionSupport support, boolean start, String txName,
                           TransactionIsolation transactionIsolation, TransactionWritability transactionWritability) {

    if (transactionIsolation != null && transactionIsolation != TransactionIsolation.DEFAULT ||
        transactionWritability != null && transactionWritability != TransactionWritability.DEFAULT) {
      throw new PersistenceException(this, "isolation and writability of global transactions cannot be changed");
    }

    if (start) {
      support.begin(this, txName);
    }

    boolean attached = false;
    DbTransaction tx = null;
    try {
      attach();
      attached = true;
      tx = createTransaction(txName, false);
      tx.setGlobal(start);
      support.enlist(this, new GlobalCompletion(tx));
    }
    catch (RuntimeException rex) {
      if (tx != null) {
        tx.rollback();    // finish the orphaned transaction
      }
      if (attached) {
        detachSafely();
      }
      if (start) {
        try {
          support.rollback(this);
        }
        catch (RuntimeException rx) {
          LOGGER.warning("rolling back the global transaction failed", rx);
        }
      }
      throw rex;
    }

    immediatelyRolledBack = 0;
    modificationLogList = null;
    transactionProperties = null;
    transaction = tx;
    autoCommit = false;

    if (start) {
      LOGGER.fine("{0}: begin global transaction, voucher {1}", this, tx.getTxVoucher());
      return tx.getTxVoucher();
    }

    tx.incrementTxLevel(txName);
    LOGGER.fine("{0}: joined global transaction", this);
    return 0;
  }


  /**
   * Commits the global transaction started by this session.<br>
   * The work of all enlisted sessions is done by their {@link GlobalCompletion}s.
   *
   * @param txVoucher the transaction voucher
   */
  private void commitGlobal(long txVoucher) {
    LOGGER.fine("{0}: commit global transaction, voucher {1}", this, txVoucher);
    transaction.assertValidTxVoucher(txVoucher);
    if (transaction.isTxLevelValid() && transaction.getTxLevel() != 1) {
      LOGGER.warning(this + ": txLevel=" + transaction.getTxLevel() + ", should be 1");
    }
    getGlobalTransactionSupport().commit(this);
  }


  /**
   * Rolls back a global transaction.<br>
   * The global transaction is rolled back if this session started it.
   * Otherwise, it is marked rollback-only when the outermost joined level is rolled back.
   *
   * @param txVoucher the transaction voucher, 0 if nested or joined
   * @return true if rolled back
   */
  private boolean rollbackGlobal(long txVoucher) {
    GlobalTransactionSupport support = getGlobalTransactionSupport();
    if (txVoucher != 0) {
      LOGGER.fine("{0}: rollback global transaction, voucher {1}", this, txVoucher);
      transaction.assertValidTxVoucher(txVoucher);
      DbTransaction tx = transaction;
      try {
        support.rollback(this);
      }
      finally {
        if (transaction == tx) {
          // the transaction manager did not complete it, e.g., because the global transaction was already gone
          new GlobalCompletion(tx).afterCompletion(false);
        }
      }
      return true;
    }
    LOGGER.fine("{0}: nested rollback", this);
    transaction.decrementTxLevel();
    if (!transaction.isGlobalOwner() && transaction.getTxLevel() == 1) {
      // the unit of work of this session failed: the global transaction must not commit
      support.setRollbackOnly(this);
    }
    return false;
  }


  /**
   * Completes the session's part of a global transaction.<br>
   * Replaces the commit and rollback logic of local transactions.
   */
  private class GlobalCompletion implements GlobalTransactionListener {

    private final DbTransaction tx;   // the transaction to complete

    private GlobalCompletion(DbTransaction tx) {
      this.tx = tx;
    }

    @Override
    public void beforeCompletion() {
      if (transaction == tx) {
        if (tx.isTimedOut()) {
          // vetoes the commit: the global transaction is rolled back by the transaction manager
          throw new PersistenceException(Db.this, tx + " timed out and must not be committed");
        }
        runPreCommits();
        tx.executeBatch();
        logCommitTx();
      }
      // else: already completed
    }

    @Override
    public void afterCompletion(boolean committed) {
      if (transaction != tx) {
        return;   // already completed
      }
      long txNo = tx.getTxNumber();
      ManagedConnection c = resources.con;
      RuntimeException notifyFailure = committed ? null : notifyRollback(txNo);   // while the transaction is still running!
      transaction = null;
      autoCommit = true;
      logModificationDeferred = false;
      constraintsDeferred = false;
      statementHistoryLimit = -1;
      modificationLogList = null;
      if (committed) {
        if (tx.isTimedOut()) {
          // should not happen, since beforeCompletion vetoes the commit of a timed out transaction
          LOGGER.severe("{0} timed out, but has been committed by the transaction manager", tx);
        }
        tx.finishCommit();
      }
      else {
        tx.rollback();
        logModificationTxId = 0;
        postCommits = null;
        preCommits = null;
        if (c != null) {
          c.rolledBackExternally();
        }
      }
      if (c != null) {
        // the branch is completed: back to local mode, as expected from a detached connection.
        // Most drivers restore the autocommit mode by themselves, but the JDBC spec does not require it.
        try {
          if (!c.getAutoCommit()) {
            c.setAutoCommit(Db.this, true);   // rejected if force-detached meanwhile
          }
        }
        catch (RuntimeException rx) {
          LOGGER.warning("restoring autocommit of " + c + " after global transaction failed", rx);
          c.setDead(true);    // don't use this connection anymore
        }
      }
      if (c != null && resources.sessionId > 0) {
        // not detach(), since this may be invoked from a thread other than the owner, e.g., a timeout
        try {
          resources.conMgr.detach(Db.this);
        }
        catch (RuntimeException rx) {
          LOGGER.warning("detaching " + Db.this + " after global transaction failed", rx);
        }
      }
      LOGGER.fine("{0}: global transaction {1}", Db.this, committed ? "committed" : "rolled back");
      if (committed) {
        DbUtilities.getInstance().notifyCommit(Db.this, txNo);
        runPostCommits();
      }
      else if (notifyFailure != null) {
        throw notifyFailure;
      }
    }
  }


  @Override
  public SavepointHandle setSavepoint() {
    assertOpen();
    if (isRemote()) {
      return resources.rdel.setSavepoint();
    }
    else {
      assertTxRunning();
      executeBatch();
      ManagedConnection mc = connection();
      Savepoint savepoint = mc.setSavepoint(this);
      try {
        SavepointHandle handle = new SavepointHandle(savepoint.getSavepointId());
        transaction.addSavepoint(handle, savepoint);
        return handle;
      }
      catch (SQLException sqx) {
        throw mc.createFromSqlException("setting unnamed savepoint failed", sqx);
      }
    }
  }

  @Override
  public SavepointHandle setSavepoint(String name) {
    assertOpen();
    if (isRemote()) {
      return resources.rdel.setSavepoint(name);
    }
    else {
      assertTxRunning();
      executeBatch();
      ManagedConnection mc = connection();
      Savepoint savepoint = mc.setSavepoint(this, name);
      try {
        SavepointHandle handle = new SavepointHandle(savepoint.getSavepointName());
        transaction.addSavepoint(handle, savepoint);
        return handle;
      }
      catch (SQLException sqx) {
        throw mc.createFromSqlException("setting named savepoint '" + name + "' failed", sqx);
      }
    }
  }

  /**
   * Undoes all changes made after the given <code>Savepoint</code> object was set.
   *
   * @param handle the savepoint handle
   */
  @Override
  public void rollback(SavepointHandle handle) {
    assertOpen();
    if (isRemote()) {
      resources.rdel.rollback(handle);
    }
    else {
      assertTxRunning();
      Savepoint savepoint = transaction.removeSavepoint(handle);
      if (savepoint == null) {
        throw new PersistenceException(this, "no such savepoint to rollback: " + handle);
      }
      connection().rollback(this, savepoint);
      transaction.countSavepointRollback();
      DbUtilities.getInstance().notifySavepointRollback(this);
    }
  }

  /**
   * Gets the number of rollbacks to savepoints within the current transaction.<br>
   * Allows detecting whether a savepoint has been rolled back since a given point in time.
   * Notice that some backends, such as PostgreSQL, release the locks acquired after a savepoint
   * when the savepoint is rolled back.
   *
   * @return the number of savepoint rollbacks, 0 if no transaction running or not a local session
   */
  public int getSavepointRollbackCount() {
    return transaction == null ? 0 : transaction.getSavepointRollbackCount();
  }

  /**
   * Removes the specified <code>Savepoint</code> and subsequent <code>Savepoint</code> objects from the current
   * transaction.
   *
   * @param handle the savepoint handle
   */
  @Override
  public void releaseSavepoint(SavepointHandle handle) {
    assertOpen();
    if (isRemote()) {
      resources.rdel.releaseSavepoint(handle);
    }
    else {
      assertTxRunning();
      Savepoint savepoint = transaction.removeSavepoint(handle);
      if (savepoint == null) {
        throw new PersistenceException(this, "no such savepoint to release: " + handle);
      }
      connection().releaseSavepoint(this, savepoint);
    }
  }

  /**
   * Returns whether a transaction with savepoints is currently running.
   *
   * @return true if savepoints present
   */
  public boolean isTxWithSavepoints() {
    return transaction != null && transaction.isWithSavepoints();
  }

  /**
   * Checks whether the current transaction was initiated by a remote client.
   *
   * @return true if tx is a remote client transaction
   */
  public boolean isClientTx() {
    assertTxRunning();
    return transaction.getTxVoucher() < 0;
  }



  /**
   * Creates a {@link  DbModificationType#BEGIN} modification log, if necessary.
   */
  public void logBeginTx() {
    if (logModificationTxEnabled && logModificationTxId == 0 && isTxRunning()) {
      ModificationLog log = ModificationLogFactory.getInstance().createModificationLog(this, DbModificationType.BEGIN);
      log.reserveId();
      log.setTxId(log.getId());
      log.saveObject();
      logModificationTxId = log.getTxId();
    }
  }


  /**
   * Creates a commit modification log if necessary.
   */
  public void logCommitTx() {
    if (logModificationTxId != 0) {
      // only if BEGIN already created
      if (logModificationTxEnabled) {
        ModificationLogFactory.getInstance().createModificationLog(this, DbModificationType.COMMIT).saveObject();
      }
      logModificationTxId = 0;
    }
  }


  /**
   * Registers a {@link PersistenceVisitor} to be invoked just before
   * performing a persistence operation.<br>
   * Notice that the visitor must be registered within the transaction, i.e. <em>after</em> {@link #begin()}.
   * The visitors are automatically unregistered at the end of a transaction
   * (commit or rollback).
   *
   * @param visitor the visitor to register
   * @return a handle uniquely referring to the visitor
   * @see #isPersistenceOperationAllowed(AbstractDbObject, ModificationType)
   */
  public DbTransactionHandle registerPersistenceVisitor(PersistenceVisitor visitor) {
    assertOpen();
    if (isRemote()) {
      return resources.rdel.registerPersistenceVisitor(visitor);
    }
    else {
      assertTxRunning();
      return transaction.registerPersistenceVisitor(visitor);
    }
  }


  /**
   * Unregisters a {@link PersistenceVisitor}.
   *
   * @param handle the visitor's handle to unregister
   * @return the visitor if removed, null if not registered
   */
  public PersistenceVisitor unregisterPersistenceVisitor(DbTransactionHandle handle) {
    if (isRemote()) {
      assertOpen();
      return resources.rdel.unregisterPersistenceVisitor(handle);
    }
    else {
      return transaction != null ? transaction.unregisterPersistenceVisitor(handle) : null;
    }
  }


  /**
   * Gets the currently registered persistence visitors.
   *
   * @return the visitors, null or empty if none
   */
  public Collection<PersistenceVisitor> getPersistenceVisitors() {
    if (isRemote()) {
      assertOpen();
      return resources.rdel.getPersistenceVisitors();
    }
    else {
      return transaction != null ? transaction.getPersistenceVisitors() : null;
    }
  }


  /**
   * Checks whether a persistence operation is allowed.<br>
   * This is determined by consulting the {@link PersistenceVisitor}s.<br>
   *
   * @param object the persistence object
   * @param modType the modification type
   * @return true if allowed
   * @see #registerPersistenceVisitor(PersistenceVisitor)
   */
  public boolean isPersistenceOperationAllowed(AbstractDbObject<?> object, ModificationType modType) {
    return transaction == null || transaction.isPersistenceOperationAllowed(object, modType);
  }


  @Override
  public void postCommit(Consumer<Session> postCommit) {
    if (isTxRunning()) {
      if (postCommitsRunning) {
        throw new PersistenceException(this, "post-commits cannot be registered from within another post-commit");
      }
      if (postCommits == null) {
        postCommits = new TreeMap<>();
      }
      postCommits.put(new CommitKey(getTxLevel(), postCommits.size()), postCommit);
    }
    else {
      throw new PersistenceException(this, "post-commits can only be registered from within a running transaction");
    }
  }


  /**
   * Runs the post-commits.<br>
   * Post-commits registered at a deeper transaction level run first.
   * Within the same level, they run in the order of their registration.
   */
  public void runPostCommits() {
    if (postCommits != null) {
      postCommitsRunning = true;
      try {
        Collection<Consumer<Session>> pcs = postCommits.values();
        postCommits = null; // in case a post-commit runs another transaction: clear now!
        for (Consumer<Session> postCommit : pcs) {
          postCommit.accept(this);
        }
      }
      finally{
        postCommitsRunning = false;
      }
    }
  }


  @Override
  public void preCommit(Consumer<Session> preCommit) {
    if (isTxRunning()) {
      if (preCommitsRunning) {
        throw new PersistenceException(this, "pre-commits cannot be registered from within another pre-commit");
      }
      if (preCommits == null) {
        preCommits = new TreeMap<>();
      }
      preCommits.put(new CommitKey(getTxLevel(),preCommits.size()),preCommit);
    }
    else {
      throw new PersistenceException(this, "pre-commits can only be registered from within a running transaction");
    }
  }

  /**
   * Returns whether the pre-commits are currently being executed.<br>
   * While running, no more pre-commits can be registered, and those already executed won't run again.
   *
   * @return true if invoked from within a pre-commit
   */
  public boolean isPreCommitsRunning() {
    return preCommitsRunning;
  }

  /**
   * Runs the pre-commits.<br>
   * Pre-commits registered at a deeper transaction level run first.
   * Within the same level, they run in the order of their registration.
   */
  public void runPreCommits() {
    if (preCommits != null) {
      try {
        preCommitsRunning = true;
        Collection<Consumer<Session>> pcs = preCommits.values();
        preCommits = null;
        for (Consumer<Session> preCommit : pcs) {
          preCommit.accept(this);
        }
      }
      finally{
        preCommitsRunning = false;
      }
    }
  }

  /**
   * Commits a transaction if the corresponding "begin()" has started it.
   * The corresponding "begin()" is determined by the txVoucher parameter.
   * If it fits to the issued voucher, the tx will be committed.
   * If it is 0, nothing will happen.
   * In all other cases an exception will be thrown.
   *
   * @param txVoucher the transaction voucher, 0 to do nothing (nested tx)
   *
   * @return true if committed, false if nested tx
   */
  @Override
  public boolean commit(long txVoucher)  {

    assertOpen();
    assertOwnerThread();

    boolean committed = false;

    if (isRemote()) {
      if (txVoucher != 0) {   // if outermost
        if (autoCommit) {
          throw new PersistenceException(this, "no client transaction running");
        }
        runPreCommits();
        committed = resources.rdel.commit(txVoucher);
        if (committed) {
          autoCommit = true;   // now outside tx again
          remoteTransaction = null;
          runPostCommits();
        }
        else {
          throw new PersistenceException(this, "no server transaction running");
        }
      }
      else if (remoteTransaction != null) {
        remoteTransaction.decrementTxLevel();
      }
    }
    else {
      alive = true;
      assertTxRunning();

      if (txVoucher != 0 && transaction != null && transaction.isGlobal()) {
        commitGlobal(txVoucher);
        committed = true;
      }
      else if (txVoucher != 0) {

        if (!autoCommit) {
          // within a transaction: commit!
          LOGGER.fine("{0}: commit transaction, voucher {1}", this, txVoucher);
          transaction.assertValidTxVoucher(txVoucher);
          if (transaction.isTxLevelValid() && transaction.getTxLevel() != 1) {
            LOGGER.warning(this + ": txLevel=" + transaction.getTxLevel() + ", should be 1");
          }
          runPreCommits();
          transaction.commit();
          logCommitTx();
          setAutoCommit(null);    // according to the specs: this will commit!
          logModificationDeferred = false;
          constraintsDeferred = false;
          statementHistoryLimit = -1;
          long txNo = getTxNumber();
          transaction = null;
          modificationLogList = null;
          committed = true;
          DbUtilities.getInstance().notifyCommit(this, txNo);
          runPostCommits();
        }
        else  {
          throw new PersistenceException(this, "transaction ended unexpectedly before commit, valid voucher " + txVoucher);
        }
      }
      else {
        // no voucher, no change (this is ok)
        LOGGER.fine("{0}: nested commit", this);
        transaction.decrementTxLevel();   // decrement the tx level
      }
    }

    return committed;
  }

  @Override
  public boolean rollback(long txVoucher) {
    return rollback(txVoucher, true);
  }

  @Override
  public boolean rollbackSilently(long txVoucher) {
    return rollback(txVoucher, false);
  }

  /**
   * Rolls back a transaction if the corresponding "begin()" has started it.
   *
   * @param txVoucher the transaction voucher, 0 if ignore (nested tx)
   * @param withLog true if log via INFO
   * @return true if tx was really rolled back, false if not.
   */
  public boolean rollback(long txVoucher, boolean withLog)  {

    assertOpen();
    assertOwnerThread();

    boolean rolledBack = false;

    if (isRemote()) {
      if (txVoucher != 0) {   // if outermost
        if (autoCommit) {
          throw new PersistenceException(this, "no client transaction running");
        }
        rolledBack = resources.rdel.rollback(txVoucher, withLog);
        if (rolledBack) {
          autoCommit = true;   // now outside tx again
          remoteTransaction = null;
          postCommits = null;
          preCommits = null;
        }
        else {
          throw new PersistenceException(this, "no server transaction running");
        }
      }
      else if (remoteTransaction != null) {
        // decrement only at the client side (no further roundtrip!)
        remoteTransaction.decrementTxLevel();
      }
    }
    else {
      alive = true;

      if (transaction == null) {
        // allow pending rollbacks after rollbackImmediately
        if (immediatelyRolledBack > 0) {
          immediatelyRolledBack--;
          LOGGER.fine("pending immediate rollback counter decremented -> no physical rollback");
        }
        else {
          LOGGER.fine("{0}: no transaction running -> no physical rollback", this);
        }
        rolledBack = txVoucher != 0;
      }

      else if (transaction.isGlobal()) {
        rolledBack = rollbackGlobal(txVoucher);
      }

      else {
        if (txVoucher != 0) {
          // matching begin() started a new tx
          if (!autoCommit) {
            // within a transaction
            LOGGER.fine("{0}: rollback transaction, voucher {1}", this, txVoucher);
            transaction.assertValidTxVoucher(txVoucher);
            if (transaction.isTxLevelValid() && transaction.getTxLevel() != 1) {
              LOGGER.warning(this + ": txLevel=" + transaction.getTxLevel() + ", should be 1");
            }
            transaction.rollback();
            ManagedConnection c = resources.con;
            if (c != null) {
              try {
                c.rollback(this, withLog);  // avoid a commit in setAutoCommit below
              }
              catch (PersistenceException px) {
                if (resources.con == c) {
                  throw px;   // still attached: the rollback really failed
                }
                // force-detached meanwhile: rolled back by the forced detach
                c = null;
              }
            }
            long txNo = getTxNumber();
            RuntimeException notifyFailure = notifyRollback(txNo);   // while the transaction is still running!
            if (c != null) {
              try {
                setAutoCommit(null);
              }
              catch (PersistenceException px) {
                if (resources.con == c) {
                  throw px;
                }
                c = null;     // force-detached meanwhile
              }
            }
            if (c == null) {
              LOGGER.warning("rollback too late: connection already detached");
              autoCommit = true;
            }
            logModificationDeferred = false;
            constraintsDeferred = false;
            statementHistoryLimit = -1;
            modificationLogList = null;
            logModificationTxId = 0;
            transaction = null;
            postCommits = null;
            preCommits = null;
            rolledBack = true;
            if (notifyFailure != null) {
              throw notifyFailure;
            }
          }
          else {
            throw new PersistenceException(this, "transaction ended unexpectedly before rollback (valid voucher)");
          }
        }
        else {
          // no voucher, no change (this is ok)
          LOGGER.fine("{0}: nested rollback", this);
          transaction.decrementTxLevel();
        }
      }
    }

    return rolledBack;
  }


  /**
   * Notifies the rollback of the current transaction.<br>
   * Must be invoked while the session is still running the transaction, i.e., before the autocommit mode is
   * restored and the transaction is cleared. Otherwise, the modification tracker could take the
   * pending modification counts as committed (see {@link ModificationTally#performPendingCount()})
   * before they are rolled back.
   *
   * @param txNo the transaction number
   * @return the failure to be thrown once the transaction is cleared, null if none
   */
  private RuntimeException notifyRollback(long txNo) {
    try {
      DbUtilities.getInstance().notifyRollback(this, txNo);
      return null;
    }
    catch (RuntimeException rx) {
      return rx;
    }
  }

  /**
   * Rolls back the current transaction, if pending.<br>
   * Used to clean up in case of an exception or alike.
   * <p>
   * Only applicable to local sessions.
   * <p>
   * Applications should use {@link #rollback(long)}.<br>
   * Invocations of this method will be logged as a warning.
   *
   * @param cause the cause of the rollback, null for none
   */
  public void rollbackImmediately(Throwable cause) {

    assertNotRemote();

    try {
      // cancel all pending statements (usually max. 1)
      ManagedConnection c = resources.con;
      if (c != null) {
        c.cancelRunningStatements();
      }

      if (transaction != null && transaction.isGlobal()) {
        // the connection remains enlisted until the transaction manager completes the global transaction
        LOGGER.warning("*** immediate rollback for {0} ***", this);
        DbTransaction tx = transaction;
        int currentTxLevel = tx.getTxLevel();
        tx.invalidateTxLevel();    // avoid misleading warnings
        GlobalTransactionSupport support = getGlobalTransactionSupport();
        if (tx.isGlobalOwner()) {
          rollbackGlobal(tx.getTxVoucher());
          immediatelyRolledBack = currentTxLevel;
        }
        else if (support.isGlobalTransactionActive()) {
          support.setRollbackOnly(this);    // completed by the transaction manager
        }
        else {
          new GlobalCompletion(tx).afterCompletion(false);    // orphaned: the global transaction is gone
        }
        return;
      }

      if (transaction != null) {
        LOGGER.warning("*** immediate rollback for {0} ***", this);
        int currentTxLevel = transaction.getTxLevel();
        immediatelyRolledBack = 0;
        transaction.invalidateTxLevel();    // avoid misleading warnings
        if (!rollback(transaction.getTxVoucher(), !SessionUtilities.getInstance().isSilentRollbackSufficient(cause))) {
          throw new PersistenceException(this, transaction + " not rolled back despite valid voucher");
        }
        transaction = null;
        postCommits = null;
        preCommits = null;
        // remember the txLevel for pending rollback()s if any will arrive from the application
        immediatelyRolledBack = currentTxLevel;
      }
      // else: not within a transaction: cleanup forced
      forceDetached();
    }
    catch (RuntimeException rex) {
      try {
        ManagedConnection c = resources.con;
        if (c != null && !c.isClosed()) {
          // check low-level transaction state
          boolean connectionInTransaction = false;
          try {
            connectionInTransaction = !c.getConnection().getAutoCommit();
          }
          catch (SQLException ex) {
            c.checkForDeadLink(ex);
            if (!c.isDead()) {
              LOGGER.warning("cannot determine transaction state of " + c + ": assume transaction still running", ex);
              connectionInTransaction = true;
            }
          }

          if (connectionInTransaction) {
            /*
             * If the physical connection is still running a transaction,
             * we need a low-level rollback and mark the connection dead
             * to avoid further use by the application.
             */
            LOGGER.warning(c + " still in transaction: performing low-level rollback");
            try {
              c.rollbackLowLevel(this);   // rejected if force-detached meanwhile
              long txNo = getTxNumber();
              if (txNo != 0) {
                DbUtilities.getInstance().notifyRollback(this, txNo);
              }
            }
            catch (SQLException | PersistenceException ex) {
              LOGGER.warning("low-level connection rollback failed for " + c, ex);
            }
            try {
              // this may yield some additional information
              c.logAndClearWarnings();
            }
            catch (PersistenceException ex) {
              LOGGER.warning("clear warnings failed for " + c, ex);
            }
          }
          Db attachedDb = c.getSession();
          if (attachedDb == null || attachedDb == this) {
            c.setDead(true);    // don't use this connection anymore!
          }
          // else: force-detached and handed over to another session meanwhile, which must not be affected
        }
      }
      finally {
        handleExceptionForScavenger(rex);
      }
    }
  }

  /**
   * Sets the current connection.
   * This method is package scope and invoked whenever a connection
   * is attached or detached to/from a Db by the ConnectionManager.
   */
  void setConnection(ManagedConnection con) {
    resources.con = con;
  }


  /**
   * Gets the current connection.
   *
   * @return the connection, null = not attached
   */
  ManagedConnection getConnection() {
    return resources.con;
  }


  /**
   * Gets the currently attached connection.
   * <p>
   * Throws {@link PersistenceException} if no connection attached.
   * <p>
   * WARNING: this method is provided for internal use only and should not be used by applications!
   *
   * @return the attached connection, never null
   */
  public ManagedConnection connection() {
    ManagedConnection c = resources.con;
    if (c == null) {
      throw new PersistenceException(this, "not attached");
    }
    return c;
  }


  /**
   * Detach the session.<br>
   * Used in exception handling to clean up all pending statements and result sets.
   */
  void forceDetached() {
    resources.conMgr.forceDetach(this);
  }


  /**
   * Gets the session id.
   * This is a unique number assigned to this session by the ConnectionManager.
   *
   * @return the session id, 0 = session is new and not connected so far
   */
  @Override
  public int getSessionId() {
    return resources.sessionId;
  }

  /**
   * Clears the session ID.<br>
   * Used by connection managers only.
   * Package scope!
   */
  void clearSessionId() {
    resources.sessionId = 0;
  }


  /**
   * Sets the group number for this session.<br>
   *
   * This is an optional number describing groups of sessions,
   * which is particularly useful in TRIP-servers: if one connection
   * fails, all others should be closed as well.
   * Groups are only meaningful for local sessions, i.e.,
   * for remote sessions the group instance refers to that of the TRIP-server.
   *
   * @param groupId is the group number, 0 = no group
   */
  public void setSessionGroupId(int groupId) {
    assertOpen();

    if (groupId != sessionGroupId) {
      if (groupId != 0) {
        if (sessionGroupId != 0) {
          throw new PersistenceException(this, "session already belongs to group " + sessionGroupId +
                                               ", cannot change to group " + groupId);
        }
        LOGGER.info("{0} joined group {1}", this, groupId);
      }
      else  {
        LOGGER.info("{0} removed from group {1}", this, sessionGroupId);
      }
      sessionGroupId = groupId;
    }
  }

  @Override
  public int getSessionGroupId() {
    return sessionGroupId;
  }


  /**
   * Gets the session group exported to remote clients.
   *
   * @return the exported group, 0 if not a client group
   */
  public int getExportedSessionGroupId() {
    return exportedSessionGroupId;
  }

  /**
   * Sets the session group exported to remote clients.
   *
   * @param groupId the exported group
   */
  public void setExportedSessionGroupId(int groupId) {
    assertOpen();
    if (groupId != exportedSessionGroupId) {
      if (groupId != 0) {
        if (exportedSessionGroupId != 0) {
          throw new PersistenceException(this, "session already belongs to exported group " + exportedSessionGroupId +
                                               ", cannot change to exported group " + groupId);
        }
        LOGGER.info("{0} joined exported group {1}", this, groupId);
      }
      else  {
        LOGGER.info("{0} removed from exported group {1}", this, exportedSessionGroupId);
      }
      exportedSessionGroupId = groupId;
    }
  }


  @Override
  public void groupWith(int sessionId) {
    assertOpen();
    if (isRemote()) {
      Db session2 = getOpenSession(sessionId, getUrl());
      if (session2 == null) {
        throw new PersistenceException(this, "no such local session with ID " + sessionId);
      }
      resources.rdel.groupWith(sessionId);
      setSessionGroupId(sessionId);
      session2.setSessionGroupId(sessionId);
    }
    else {
      DbUtilities.getInstance().addToSessionGroup(this, sessionId, false);
    }
  }


  /**
   * Attaches the session.
   * <p>
   * Notice: package scope!
   */
  void attach() {
    assertOpen();
    assertOwnerThread();
    assertRequestedIfPooled();
    if (resources.conMgr == null) {
      throw new PersistenceException(this, "no connection manager");
    }
    if (reconnectionPending.get() && reconnectingThread != Thread.currentThread()) {
      throw new PersistenceException(this, "reconnection in progress").temporary();
    }
    if (!autoCommit && resources.con == null) {
      throw createConnectionLostException();    // fast path: checked by the connection manager as well
    }
    resources.conMgr.attach(this);
  }

  /**
   * Creates the exception thrown if the connection was lost within a transaction.<br>
   * The connection was force-detached or is dead, and the transaction has been rolled back.
   * The application must roll back the transaction as well.
   * <p>
   * Used by the connection managers.
   *
   * @return the exception
   */
  PersistenceException createConnectionLostException() {
    DbTransaction tx = transaction;
    return new PersistenceException(this, tx != null && tx.isTimedOut() ?
        tx + " timed out and has been rolled back by the transaction supervisor" :
        "connection lost within transaction (force-detached and rolled back)");
  }

  /**
   * Returns whether a reconnection is running in the background.
   *
   * @return true if a non-blocking reconnection was submitted and has not succeeded yet
   * @see #enableReconnection(boolean, long)
   */
  public boolean isReconnecting() {
    return reconnectionPending.get();
  }

  /**
   * Detaches the session.
   * <p>
   * Notice: package scope!
   */
  void detach() {
    if (resources.sessionId > 0) {
      assertOwnerThread();
      resources.conMgr.detach(this);
    }
    // else: session is already closed (may happen during cleanup)
  }

  /**
   * Detaches the session after the exception.
   */
  void detachSafely() {
    try {
      detach();
    }
    catch (RuntimeException rx) {
      LOGGER.warning("ignored exception: " + rx.getMessage());    // just log the reason w/o stacktrace
    }
  }


  /**
   * Sets the exclusive owner thread.
   * <p>
   * Allows detecting other threads accidentally using this session.<br>
   * Caution: remember to clear!
   *
   * @param ownerThread the owner thread, null to clear
   */
  @Override
  public void setOwnerThread(Thread ownerThread) {
    this.ownerThread = ownerThread;
  }


  /**
   * Gets the owner thread.
   *
   * @return the exclusive thread, null if none
   */
  @Override
  public Thread getOwnerThread() {
    return ownerThread;
  }



  /**
   * Creates a non-prepared statement.
   * <p>
   * Non-prepared statements attach the session as soon as they
   * are instantiated! The session is detached after executeUpdate or after
   * executeQuery when its result set is closed.
   *
   * @param resultSetType a result set type; one of
   *        <code>ResultSet.TYPE_FORWARD_ONLY</code>,
   *        <code>ResultSet.TYPE_SCROLL_INSENSITIVE</code>, or
   *        <code>ResultSet.TYPE_SCROLL_SENSITIVE</code>
   * @param resultSetConcurrency a concurrency type; one of
   *        <code>ResultSet.CONCUR_READ_ONLY</code> or
   *        <code>ResultSet.CONCUR_UPDATABLE</code>
   * @return the statement wrapper
   */
  public StatementWrapper createStatement (int resultSetType, int resultSetConcurrency) {
    assertNotRemote();
    attach();
    try {
      StatementWrapper stmt = connection().createStatement(resultSetType, resultSetConcurrency);
      stmt.markReady();
      return stmt;
    }
    catch (RuntimeException rex) {
      detachSafely();
      throw rex;
    }
  }


  /**
   * Creates a non-prepared statement.
   *
   * @param resultSetType a result set type; one of
   *        <code>ResultSet.TYPE_FORWARD_ONLY</code>,
   *        <code>ResultSet.TYPE_SCROLL_INSENSITIVE</code>, or
   *        <code>ResultSet.TYPE_SCROLL_SENSITIVE</code>
   * @return a new <code>Statement</code> object that will generate
   *         <code>ResultSet</code> objects with the given type and
   *         concurrency CONCUR_READ_ONLY
   */
  public StatementWrapper createStatement (int resultSetType) {
    return createStatement(resultSetType, ResultSet.CONCUR_READ_ONLY);
  }


  /**
   * Creates a non-prepared statement.
   *
   * @return a new <code>Statement</code> object that will generate
   *         <code>ResultSet</code> objects with type TYPE_FORWARD_ONLY and
   *         concurrency CONCUR_READ_ONLY
   */
  public StatementWrapper createStatement () {
    return createStatement(ResultSet.TYPE_FORWARD_ONLY);
  }


  /**
   * Gets the prepared statement.
   * <p>
   * Getting the prepared statement will attach the session to a connection.
   * The session will be detached after executeUpdate() or executeQuery when its
   * result set is closed.
   *
   * @param stmtKey the statement key
   * @param alwaysPrepare true if always do a physical preparing
   * @param resultSetType one of ResultSet.TYPE_...
   * @param resultSetConcurrency one of ResultSet.CONCUR_...
   * @param sqlSupplier the SQL supplier
   *
   * @return the prepared statement for this session
   */
  public PreparedStatementWrapper getPreparedStatement(StatementKey stmtKey, boolean alwaysPrepare, int resultSetType,
                                                       int resultSetConcurrency, SqlSupplier sqlSupplier) {
    assertNotRemote();
    attach();
    try {
      PreparedStatementWrapper stmt = connection().getPreparedStatement(
              stmtKey, alwaysPrepare, resultSetType, resultSetConcurrency, sqlSupplier);
      stmt.markReady(); // mark ready for being used once
      return stmt;
    }
    catch (RuntimeException rex) {
      detachSafely();
      throw rex;
    }
  }


  /**
   * Gets the prepared statement.<br>
   * Uses {@link ResultSet#TYPE_FORWARD_ONLY} and {@link ResultSet#CONCUR_READ_ONLY}.
   *
   * @param stmtKey the statement key
   * @param alwaysPrepare true if always do a physical preparing
   * @param sqlSupplier the SQL supplier
   *
   * @return the prepared statement for this session
   */
  public PreparedStatementWrapper getPreparedStatement(StatementKey stmtKey, boolean alwaysPrepare,
                                                       SqlSupplier sqlSupplier) {
    return getPreparedStatement(stmtKey, alwaysPrepare, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY, sqlSupplier);
  }


  /**
   * Creates a one-shot prepared statement.
   * <p>
   * Getting the prepared statement will attach the session to a connection.
   * The session will be detached after executeUpdate() or executeQuery() when its
   * result set is closed.
   *
   * @param sqlSupplier the SQL code supplier
   * @param resultSetType one of ResultSet.TYPE_...
   * @param resultSetConcurrency one of ResultSet.CONCUR_...
   *
   * @return the prepared statement for this session
   */
  public PreparedStatementWrapper createPreparedStatement(SqlSupplier sqlSupplier, int resultSetType, int resultSetConcurrency) {
    assertNotRemote();
    attach();
    try {
      ManagedConnection c = connection();
      PreparedStatementWrapper stmt = c.createPreparedStatement(null, sqlSupplier.get(c.getBackend()).toString(), resultSetType, resultSetConcurrency);
      stmt.markReady(); // mark ready for being used once
      return stmt;
    }
    catch (RuntimeException rex) {
      detachSafely();
      throw rex;
    }
  }

  /**
   * Creates a one-shot prepared statement.<br>
   * Uses {@link ResultSet#TYPE_FORWARD_ONLY} and {@link ResultSet#CONCUR_READ_ONLY}.
   *
   * @param sqlSupplier the SQL code supplier
   *
   * @return the prepared statement for this session
   */
  public PreparedStatementWrapper createPreparedStatement(SqlSupplier sqlSupplier) {
    return createPreparedStatement(sqlSupplier, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
  }


  /**
   * Adds a statement with its related PDO to the current batch.<br>
   * Does nothing if there is no batched transaction running.<br>
   * <p>
   * IMPORTANT: only statements that insert/update/delete a <em>single</em> row are allowed for auto batching!
   *
   * @param modType the statement type
   * @param statement the statement to batch
   * @param object the object
   * @param rootClassId the root class ID
   */
  @SuppressWarnings("rawtypes")
  public void addToBatch(ModificationType modType, PreparedStatementWrapper statement, AbstractDbObject object, int rootClassId) {
    DbBatch batch = getBatch();
    if (batch != null) {
      batch.add(modType, statement, object, rootClassId);
    }
  }

  /**
   * Executes all pending batched statements.<br>
   * Does nothing if there is no batched transaction running.
   */
  public void executeBatch() {
    DbBatch batch = getBatch();
    if (batch != null) {
      batch.execute(false);
    }
  }

  /**
   * Gets the current batch.
   *
   * @return the batch, null if no batched transaction or no transaction at all
   */
  private DbBatch getBatch() {
    return transaction != null ? transaction.getBatch() : null;
  }


  /**
   * Sets autoCommit feature.
   * <p>
   * The method is provided for local sessions only.
   * Applications must use begin/commit instead.
   * Furthermore, the database will be attached and detached.
   * <p>
   * The method differs from the JDBC method: a commit is *NOT* issued
   * if the autoCommit boolean value doesn't change.
   * This allows nested setAutoCommit(false) in large transactions.
   *
   * @param txStarter connection consumer invoked immediately when a transaction is begun (sets autocommit to false), null for autocommit = true
   * @return the old(!) value of autoCommit
   */
  private boolean setAutoCommit (Consumer<ManagedConnection> txStarter) {
    boolean autoCommit = txStarter == null;
    if (this.autoCommit != autoCommit) {
      if (autoCommit) {
        if (getBackend().isExtraCommitRequired()) {
          // some dbms need a commit before setAutoCommit(true);
          connection().commit(this);
        }
      }
      else {
        // starting a tx
        attach();
        txStarter.accept(connection());
      }
      // rejected if the connection was force-detached meanwhile: a commit must never hit the connection
      // after it has been rolled back and possibly handed over to another session
      connection().setAutoCommit(this, autoCommit);
      if (autoCommit) {
        // ending a tx
        detach();
      }
      this.autoCommit = autoCommit;
      LOGGER.finer("physically setAutoCommit({0})", autoCommit);
      return !autoCommit;     // was toggled
    }
    else {
      return autoCommit;    // not changed
    }
  }


  /**
   * Gets the current transaction state.<br>
   * Technically, a transaction is running if the autocommit is turned off.
   *
   * @return true if a transaction is running
   */
  @Override
  public boolean isTxRunning() {
    return !autoCommit;
  }


  /**
   * Gets the current session info.
   *
   * @return the session info
   */
  @Override
  public SessionInfo getSessionInfo() {
    return sessionInfo;
  }


  /**
   * Sets the session info.<br>
   * This will *NOT* send the session to the remote server
   * if this is a remote session.
   *
   * @param sessionInfo the session info
   */
  public void setSessionInfo (SessionInfo sessionInfo) {
    this.sessionInfo = sessionInfo;
  }


  /**
   * Gets the backend info.
   *
   * @return the backend info
   */
  public BackendInfo getBackendInfo() {
    return backendInfo;
  }

  /**
   * Gets the backend identity.
   * <p>
   * This is an integer denoting the physical backend and unique within the current JVM.
   * For remote sessions, the identity is 0.<br>
   * It is primarily used to make sure that the object sequences and modification log dictionaries
   * can be distinguished from each other if an application connects to more than
   * one database simultaneously.
   *
   * @return the backend identity
   * @see DbUtilities#getBackendIdentity(BackendInfo)
   */
  public int getBackendIdentity() {
    return backendIdentity;
  }

  @Override
  public String getUrl() {
    return backendInfo.getUrl();
  }


  /**
   * Clears the session's local data for close/clone.
   */
  private void clearMembers() {
    if (isRemote()) {
      // cloning a remote session involves creating an entire new session via open()!
      // notice that a remote session is always open (otherwise it wouldn't be remote ;-))
      delegates = null;
      preloadedDelegates = null;    // but keep preloadRequested for re-open
      remoteTransaction = null;
    }
    else  {
      defaultIdSource = null;
      transaction = null;
      logModificationTxId = 0;
      logModificationDeferred = false;
      constraintsDeferred = false;
      statementHistoryLimit = -1;
      modificationLogList = null;
      immediatelyRolledBack = 0;
      applicationProperties = null;
      transactionProperties = null;
    }

    postCommits = null;
    postCommitsRunning = false;
    preCommits = null;
    preCommitsRunning = false;
    ownerThread = null;
    autoCommit = true;

    if (sessionInfo != null && !sessionInfo.isImmutable()) {
      sessionInfo.setSince(0);    // not logged in anymore
    }

    if (resources != null) {
      resources.clearMembers();
    }
  }

  @Override
  public Db clone() {
    return clone(null);   // super.clone() is invoked in clone(String) below
  }

  @Override
  public Db clone(String sessionName) {
    assertOpen();
    if (isPooled()) {
      throw new PersistenceException(this, "pooled sessions must not be cloned");
    }

    try {

      Db newDb = (Db) super.clone();

      if (sessionInfo != null) { // we need a new session-info cause some things may be stored here!
        SessionInfo clonedInfo = sessionInfo.clone();
        if (sessionName != null) {
          clonedInfo.setSessionName(sessionName);
        }
        newDb.setSessionInfo(clonedInfo);
      }

      newDb.resources = null;
      newDb.reOpenLock = new Object();
      newDb.reconnectionPending = new AtomicBoolean();
      newDb.reconnectingThread = null;
      newDb.clearMembers();
      newDb.sessionGroupId = 0;
      newDb.exportedSessionGroupId = 0;

      newDb.instanceNumber = INSTANCE_COUNTER.incrementAndGet();
      newDb.clonedFromDb = this;
      newDb.dispatcherRef = null;
      newDb.preloadRequested = false;   // a clone is another session and must request preloading explicitly

      newDb.open(resources.conMgr);

      LOGGER.info("session {0} cloned from {1}", newDb, this);

      newDb.registerSession();
      return newDb;
    }
    catch (CloneNotSupportedException | RuntimeException e)  {
      throw handleConnectException(e);
    }
  }


  /**
   * Gets the original session if this session is cloned.
   *
   * @return the original session, null if this session is not cloned.
   */
  public Db getClonedFromDb() {
    return clonedFromDb;
  }


  /**
   * Clears the cloned state.
   * Useful if the information is no longer needed.
   */
  public void clearCloned() {
    this.clonedFromDb = null;
  }


  /**
   * Gets the cloned state.
   *
   * @return true if this session is cloned
   */
  public boolean isCloned() {
    return clonedFromDb != null;
  }


  /**
   * Gets the default fetch size.
   *
   * @return the default fetch size, 0 = driver's default
   */
  public int getFetchSize() {
    return fetchSize;
  }

  /**
   * Sets the default fetch size for all "wrapped" statements
   * (PreparedStatementWrapper and StatementWrapper).
   *
   * @param fetchSize the new default fetch size, 0 = driver's default
   */
  public void setFetchSize(int fetchSize) {
    this.fetchSize = fetchSize;
  }


  /**
   * Gets the maximum number of rows in result sets.
   *
   * @return the max rows, 0 = no limit
   */
  public int getMaxRows() {
    return maxRows;
  }

  /**
   * Sets the maximum number of rows in result sets.
   *
   * @param maxRows the max rows, 0 = no limit (default)
   */
  public void setMaxRows(int maxRows) {
    this.maxRows = maxRows;
  }


  /**
   * Gets the type of the logical session.
   *
   * @return true if remote, false if local
   */
  @Override
  public boolean isRemote() {
    return backendInfo.isRemote();
  }

  @Override
  public RemoteSession getRemoteSession() {
    assertRemote();
    return RemoteSessionFactory.getInstance().create(resources.rses);
  }

  /**
   * Gets the remote delegate by its id.
   *
   * @param delegateId the handle for the delegate
   * @return the delegate for this session
   */
  public RemoteDbDelegate getRemoteDelegate(int delegateId) {

    assertRemote();               // only allowed on remote connections!
    assertRequestedIfPooled();    // same as in attach(), but for remote session pools

    delegateId--; // starting from 0

    Class<?>[] classes = remoteClasses;    // single snapshot: consistent for all accesses below

    if (delegateId < 0 || delegateId >= classes.length) {
      throw new PersistenceException(this, "delegate handle out of range");
    }

    // enlarge if necessary
    if (delegates == null) {
      delegates = new RemoteDbDelegate[classes.length];
    }
    else if (delegateId >= delegates.length) {
      delegates = Arrays.copyOf(delegates, classes.length);
    }

    // check if delegate already fetched from TRIP-server
    if (delegates[delegateId] == null) {
      String className = classes[delegateId].getName();
      // check if preloaded, else fetch it from the TRIP-server
      RemoteDbDelegate delegate = preloadedDelegates == null ? null : preloadedDelegates.remove(className);
      if (delegate == null) {
        assertOpen();
        delegate = resources.rses.getRemoteDelegate(className);
      }
      delegates[delegateId] = delegate;
      return delegate;
    }
    return delegates[delegateId];
  }


  /**
   * Preloads the remote delegates of all classes annotated with {@link PreloadRemoteDelegate}.
   * <p>
   * Remote delegates are created lazily, one roundtrip per class. For applications with a large
   * entity model running on links with high latency, this may slow down the application startup
   * substantially. This method fetches the delegates of all preload candidates in a single roundtrip.
   * <p>
   * Since not all sessions benefit from preloading, it is up to the application to decide
   * per session whether to invoke this method. It is usually invoked right after the session
   * has been created. Preloading is remembered for this session, i.e., it is repeated
   * whenever the session is re-opened (see {@link #reOpen()}). Cloned sessions, however,
   * are sessions of their own and must request preloading explicitly.
   * <p>
   * Does nothing for local sessions or if the delegates are preloaded already.
   *
   * @see DbUtilities#getPreloadDelegateClassNames()
   */
  @Override
  public void preloadRemoteDelegates() {
    preloadRequested = true;
    if (isRemote() && preloadedDelegates == null) {
      assertOpen();
      String[] classNames = DbUtilities.getInstance().getPreloadDelegateClassNames();
      preloadedDelegates = new HashMap<>();
      if (classNames.length > 0) {
        Remote[] remoteDelegates = resources.rses.getRemoteDelegates(classNames);
        for (int i = 0; i < classNames.length; i++) {
          if (remoteDelegates[i] != null) {
            preloadedDelegates.put(classNames[i], (RemoteDbDelegate) remoteDelegates[i]);
          }
          // else: no delegate on server side (already logged there)
        }
      }
      LOGGER.info("{0} of {1} remote delegates preloaded for session {2}",
                  preloadedDelegates.size(), classNames.length, this);
    }
  }


  /**
   * Gets the number of preloaded remote delegates not requested so far.<br>
   * Once a preloaded delegate is requested via {@link #getRemoteDelegate(int)}, it is moved
   * to the delegate array and no longer counted.
   *
   * @return the number of pending preloaded delegates, 0 if not preloaded at all
   * @see #preloadRemoteDelegates()
   */
  public int getPreloadedDelegateCount() {
    return preloadedDelegates == null ? 0 : preloadedDelegates.size();
  }


  /**
   * Creates the remote delegate.
   *
   * @param className the classname
   * @return the delegate
   */
  public RemoteDbDelegate createRemoteDelegate(String className) {
    assertOpen();
    return resources.rses.getRemoteDelegate(className);
  }


  /**
   * Checks whether objects are allowed to count modifications.
   * The default is true.
   *
   * @return true if objects are allowed to count modifications
   */
  public boolean isCountModificationAllowed() {
    return countModificationAllowed;
  }


  /**
   * Defines whether objects are allowed to count modifications.
   * Useful to turn off modification counting for a special (temporary) session doing
   * certain tasks that should not be counted.
   *
   * @param countModificationAllowed true if allowed, false if turned off
   *
   */
  public void setCountModificationAllowed(boolean countModificationAllowed) {
    assertOpen();
    if (isRemote()) {
      resources.rdel.setCountModificationAllowed(countModificationAllowed);
    }
    this.countModificationAllowed = countModificationAllowed;
  }


  /**
   * Sets the modification-allowed state.<br>
   * Useful to turn off modlog for a special (temporary) session doing
   * certain tasks that should not be logged.
   * The state will be handed over to the remote session as well.
   *
   * @param logModificationAllowed true to allow, false to deny
   */
  public void setLogModificationAllowed(boolean logModificationAllowed) {
    assertOpen();
    if (isRemote()) {
      resources.rdel.setLogModificationAllowed(logModificationAllowed);
    }
    this.logModificationAllowed = logModificationAllowed;
  }


  /**
   * Gets the state of logModificationAllowed.
   *
   * @return true if modification logging is allowed (default).
   */
  public boolean isLogModificationAllowed() {
    return logModificationAllowed;
  }




  /**
   * Sets the modification logging deferred state for the current transaction.<br>
   * In deferred mode the {@link ModificationLog}s are not written to the database.
   * Instead, they are kept in memory and can be processed later via
   * {@link #popModificationLogsOfTransaction()}.
   * The state will be handed over to the remote session as well.
   * <p>
   * Note: the deferred state is reset to false after each commit or rollback.
   * <p>
   * Important: if the deferred state is changed within a transaction after modlogs have
   * already been created, switching to deferred removes the modlogs written so far from the
   * database (but keeps them in memory), whereas switching back to non-deferred is ignored
   * until the end of the transaction.
   * As a consequence, the in-memory modlogs always contain the whole transaction
   * or nothing. Only {@link #popModificationLogsOfTransaction()} or the end of the transaction
   * removes the logs collected so far.
   *
   * @param logModificationDeferred true to defer logs for the rest of the current transaction, false to "un-defer"
   */
  public void setLogModificationDeferred(boolean logModificationDeferred) {
    assertOpen();
    if (isRemote()) {
      this.logModificationDeferred = resources.rdel.setLogModificationDeferred(logModificationDeferred);
    }
    else {
      if (this.logModificationDeferred != logModificationDeferred &&
          isTxRunning() && modificationLogList != null && !modificationLogList.isEmpty()) {
        // deferred changed within transaction and modlogs already created
        if (logModificationDeferred) {
          // remove already persisted modlogs from database
          for (ModificationLog log: modificationLogList) {
            log.deleteObject();
            log.unmarkDeleted();
          }
        }
        else  {
          // don't turn off until the end of the transaction!
          return;
        }
      }
      this.logModificationDeferred = logModificationDeferred;
    }
  }


  /**
   * Gets the state for logModificationDeferred.
   *
   * @return true if modification logging is deferred. Default is not deferred.
   */
  public boolean isLogModificationDeferred() {
    return logModificationDeferred;
  }


  @Override
  public void setConstraintsDeferred(boolean deferred) {
    assertOpen();
    assertTxRunning();
    if (isRemote()) {
      constraintsDeferred = resources.rdel.setConstraintsDeferred(deferred);
    }
    else {
      Backend backend = getBackend();
      if (!backend.isSetConstraintsDeferredSupported()) {
        throw new PersistenceException(this, backend + " does not support deferred constraints");
      }
      if (constraintsDeferred != deferred) {
        try (StatementWrapper stmt = createStatement()) {
          stmt.executeUpdate(backend.sqlSetConstraintsDeferred(deferred));
        }
        constraintsDeferred = deferred;
      }
    }
  }

  @Override
  public boolean isConstraintsDeferred() {
    return constraintsDeferred;
  }

  @Override
  public void setStatementHistoryLimit(int limit) {
    assertOpen();
    assertTxRunning();
    if (isRemote()) {
      resources.rdel.setStatementHistoryLimit(limit);
    }
    statementHistoryLimit = limit;
  }

  @Override
  public int getStatementHistoryLimit() {
    return statementHistoryLimit;
  }


  /**
   * Pushes a {@link ModificationLog} to the list of modlogs for the current transaction.
   * <p>
   * Notice: only allowed for local databases!
   *
   * @param log the modlog
   * @see #popModificationLogsOfTransaction()
   */
  public void pushModificationLogOfTransaction(ModificationLog log) {
    if (modificationLogList == null) {
      modificationLogList = new ArrayList<>();
    }
    modificationLogList.add(log);
  }


  /**
   * Returns the {@link ModificationLog}s of the current transaction.<br>
   * Upon return, the list of logs is cleared.
   * <p>
   * Works for local and remote databases.
   *
   * @return the logs, null = no logs
   * @see #pushModificationLogOfTransaction(ModificationLog)
   */
  public List<ModificationLog> popModificationLogsOfTransaction() {
    assertOpen();
    List<ModificationLog> list = modificationLogList;
    if (isRemote()) {
      list = resources.rdel.popModificationLogsOfTransaction();
      applyTo(list);
    }
    else {
      modificationLogList = null;
    }
    return list;
  }


  /**
   * Gets the default {@link IdSource}.
   *
   * @return the idSource
   */
  public IdSource getDefaultIdSource() {
    return defaultIdSource;
  }


  /**
   * Sets the default {@link IdSource}.<br>
   * This is the source used to generate unique object IDs
   * if classes did not configure their own source.
   *
   * @param idSource the id source
   */
  public void setDefaultIdSource(IdSource idSource) {
    this.defaultIdSource = idSource;
  }


  /**
   * Returns the current transaction id from the last BEGIN modification log.
   * The tx-ID is only available if transaction logging is enabled, see {@link #setLogModificationTxEnabled(boolean)}.
   *
   * @return the tx ID, 0 if no transaction is pending.
   */
  public long getLogModificationTxId() {
    assertOpen();
    if (isRemote()) {
      return resources.rdel.getLogModificationTxId();
    }
    else {
      return logModificationTxId;
    }
  }


  /**
   * Sets the transaction id.
   * Normally the tx-ID is derived from the id of the BEGIN-modlog,
   * so it's not necessary to invoke this method from an application.
   *
   * @param logModificationTxId the transaction ID
   */
  public void setLogModificationTxId(long logModificationTxId) {
    assertOpen();
    if (isRemote()) {
      resources.rdel.setLogModificationTxId(logModificationTxId);
    }
    else {
      this.logModificationTxId = logModificationTxId;
    }
  }


  /**
   * Gets the value of logModificationTx.
   *
   * @return true if transaction begin/end is logged in the modification log, false if not (default)
   */
  public boolean isLogModificationTxEnabled() {
    return logModificationTxEnabled;
  }


  /**
   * Turn transaction-logging on or off. Default is off.<br>
   * With enabled logging the transactions are logged in the {@link ModificationLog}
   * as well.
   *
   * @param logModificationTxEnabled true to turn on transaction logging.
   */
  public void setLogModificationTxEnabled(boolean logModificationTxEnabled) {
    assertOpen();
    if (isRemote()) {
      resources.rdel.setLogModificationTxEnabled(logModificationTxEnabled);
    }
    this.logModificationTxEnabled = logModificationTxEnabled;
  }


  /**
   * Gets the database backend.
   *
   * @return the backend
   */
  public Backend getBackend() {
    return backendInfo.getBackend();
  }

}
