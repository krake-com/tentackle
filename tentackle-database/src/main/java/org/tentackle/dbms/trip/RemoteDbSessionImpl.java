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

package org.tentackle.dbms.trip;

import org.tentackle.daemon.ScavengerThreadFactory;
import org.tentackle.dbms.Db;
import org.tentackle.dbms.DbModification;
import org.tentackle.dbms.DbUtilities;
import org.tentackle.dbms.ModificationLog;
import org.tentackle.dbms.MultiUserDbPool;
import org.tentackle.dbms.prefs.DbPreferencesKey;
import org.tentackle.dbms.prefs.DbPreferencesNode;
import org.tentackle.log.Logger;
import org.tentackle.log.Logger.Level;
import org.tentackle.log.LoggerFactory;
import org.tentackle.log.MethodStatistics;
import org.tentackle.misc.DiagnosticUtilities;
import org.tentackle.misc.TimeKeeper;
import org.tentackle.session.LoginFailedException;
import org.tentackle.session.MasterSerialEvent;
import org.tentackle.session.MultiUserSessionPool;
import org.tentackle.session.PersistenceException;
import org.tentackle.session.Session;
import org.tentackle.session.SessionFactory;
import org.tentackle.session.SessionInfo;
import org.tentackle.session.SessionPool;
import org.tentackle.session.SessionPoolProvider;
import org.tentackle.session.auth.Authentication;
import org.tentackle.session.auth.AuthenticationContext;
import org.tentackle.session.auth.AuthenticationManager;
import org.tentackle.session.auth.AuthenticationProvider;
import org.tentackle.session.auth.DefaultAuthenticationContext;
import org.tentackle.trip.Dictionary;
import org.tentackle.trip.Registry;
import org.tentackle.trip.RejectionDelay;
import org.tentackle.trip.Remote;
import org.tentackle.trip.RemoteRoot;
import org.tentackle.trip.TripRuntimeException;
import org.tentackle.trip.transport.TransportClientInfo;

import java.lang.ref.Cleaner;
import java.lang.ref.Cleaner.Cleanable;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * User session within the application server.
 *
 * @author  harald
 */
public abstract class RemoteDbSessionImpl implements RemoteDbSession, RemoteRoot {

  private static final Logger LOGGER = Logger.get(RemoteDbSessionImpl.class);


  /**
   * We keep an internal set of all sessions via WeakReferences, so the
   * sessions still will be finalized when the session isn't used anymore.
   * The set of sessions is used to determine stale sessions, i.e., ones
   * with timed-out sessions. These are typically caused by clients
   * not properly closing the TRIP-session.
   */
  private static final Set<WeakReference<RemoteDbSessionImpl>> SESSIONS = ConcurrentHashMap.newKeySet();


  /**
   * Serializes the verification of the session info and the registration of the new session.<br>
   * The credentials themselves are verified without holding it (see {@link #verifySessionInfo(SessionInfo)}).
   */
  private static final ReentrantLock LOGIN_LOCK = new ReentrantLock();

  /** Default maximum number of logins processed concurrently. */
  public static final int DEFAULT_MAX_CONCURRENT_LOGINS = 64;

  /** Default milliseconds a login waits for its turn if the maximum number of concurrent logins is reached. */
  public static final long DEFAULT_LOGIN_WAIT_TIME = 10000;

  /** Milliseconds a login waits for its turn if the maximum number of concurrent logins is reached. */
  private static volatile long loginWaitTime = DEFAULT_LOGIN_WAIT_TIME;

  /**
   * Limits the number of logins processed concurrently, null if unlimited.<br>
   * Each login holds a session from the pool while it is verified.
   */
  private static volatile Semaphore loginPermits = new Semaphore(DEFAULT_MAX_CONCURRENT_LOGINS);

  /**
   * Sets the maximum number of logins processed concurrently.<br>
   * Each login holds a database session while the credentials are verified. Without a limit,
   * clients that cannot log in could exhaust the session pool (or the database's connections)
   * just by trying.
   *
   * @param maxConcurrentLogins the maximum number, 0 if unlimited
   */
  public static void setMaxConcurrentLogins(int maxConcurrentLogins) {
    loginPermits = maxConcurrentLogins > 0 ? new Semaphore(maxConcurrentLogins) : null;
  }

  /**
   * Sets the time a login waits for its turn if the maximum number of concurrent logins is reached.
   *
   * @param loginWaitTime the wait time in milliseconds
   * @see #setMaxConcurrentLogins(int)
   */
  public static void setLoginWaitTime(long loginWaitTime) {
    RemoteDbSessionImpl.loginWaitTime = loginWaitTime;
  }

  /**
   * The session cleanup thread.
   */
  private static RemoteDbSessionCleanupThread cleanupThread;


  /**
   * Starts the optional cleanup thread that will
   * monitor the sessions for database activity.
   *
   * @param checkInterval is the interval in ms
   */
  public static synchronized void startCleanupThread(long checkInterval) {
    stopCleanupThread();    // don't leak a running thread if started twice
    cleanupThread = new RemoteDbSessionCleanupThread(checkInterval, SESSIONS, 3);
    cleanupThread.start();
  }


  /**
   * Stops the cleanup thread.
   */
  public static synchronized void stopCleanupThread() {
    if (cleanupThread != null && cleanupThread.isAlive()) {
      cleanupThread.requestTermination();
      cleanupThread = null;
    }
  }


  // each session gets a unique number (only for identification in log files)
  private static final AtomicLong LAST_SESSION_NUMBER = new AtomicLong();


  /**
   * Returns a list of all open sessions.
   *
   * @return the sessions, never null
   */
  public static Collection<RemoteDbSessionImpl> getOpenSessions() {
    Collection<RemoteDbSessionImpl> openSessions = new ArrayList<>();
    for (WeakReference<RemoteDbSessionImpl> ref : SESSIONS) {
      RemoteDbSessionImpl session = ref.get();
      if (session != null && session.isOpen()) {
        openSessions.add(session);
      }
    }
    return openSessions;
  }


  /**
   * Checks if the user is already logged in.
   *
   * @param sessionInfo the user's session info
   * @return the session info if already logged in, null if not logged in
   */
  public static SessionInfo isUserLoggedIn(SessionInfo sessionInfo) {
    for (RemoteDbSessionImpl session: getOpenSessions()) {
      SessionInfo sessionSessionInfo = session.getClientSessionInfo();
      if (sessionInfo != sessionSessionInfo && sessionSessionInfo.equals(sessionInfo)) {
        return sessionSessionInfo;
      }
    }
    return null;
  }


  /**
   * relation between a class and their delegates.
   */
  private static class DelegateClasses {

    private final Class<?> clazz;                                   // client side class
    private final Class<?> effectiveClass;                          // the effective class, null if same as clazz
    private final Class<RemoteDbDelegate> delegateClass;              // its delegate interface
    private final Class<RemoteDbDelegateImpl<?>> delegateImplClass;   // delegate implementation class

    private DelegateClasses(Class<?> effectiveClass, Class<?> clazz,
                            Class<RemoteDbDelegate> delegateClass, Class<RemoteDbDelegateImpl<?>> delegateImplClass) {
      this.effectiveClass = effectiveClass == clazz ? null : effectiveClass;
      this.clazz = clazz;
      this.delegateClass = delegateClass;
      this.delegateImplClass = delegateImplClass;
    }

    private DelegateClasses(Class<?> effectiveClass, Class<?> clazz, RemoteDbDelegateLocator.Result delegates) {
      this(clazz,
           effectiveClass == null ? delegates.effectiveClass() : effectiveClass,
           delegates.remoteDelegate(), delegates.remoteDelegateImpl());
    }

    @Override
    public String toString() {
      return clazz.getName() + " -> " + delegateClass.getName() + " / " + delegateImplClass.getName();
    }
  }

  // maps classnames to delegate classes
  private static final ConcurrentHashMap<String,DelegateClasses> DELEGATE_CLASSES_MAP = new ConcurrentHashMap<>();


  private static final Cleaner CLEANER = ScavengerThreadFactory.createCleaner("Remote Session Cleaner");   // instead of deprecated finalize()

  /**
   * Holds the resources and state to be cleaned up.
   */
  private static class Resources implements Runnable {

    private final RemoteDbConnectionImpl con;   // the connection object
    private final SessionInfo serverInfo;       // the server info (to restore after close)
    private final MethodStatistics methodStats; // method statistics (managed by invocation handler, null if no stats)
    private RemoteDbSessionImpl me;             // != null if programmatic close
    private String name;                        // the session name
    private volatile Db db;                     // the local session (read by the cleanup thread)
    private String mdcInfo;                     // the cached MDC info

    Resources(Db db, RemoteDbConnectionImpl con, SessionInfo serverInfo) {
      this.db = db;
      this.con = con;
      this.serverInfo = serverInfo;
      methodStats = new MethodStatistics();
    }

    @Override
    public void run() {
      try {
        if (db != null) {
          if (me == null) {
            LOGGER.warning("cleaning up unreferenced remote session {0}", name);
          }
          cleanup(false);
          closeDb(false);
        }
        if (me != null) {
          UUID uuid = con.getTransport().getRegistry().lookup(me);
          if (uuid != null) {
            con.getTransport().getRegistry().unregister(uuid);
          }
          // else: already unregistered -> not an error
        }
      }
      catch (RuntimeException ex) {
        LOGGER.severe("closing session failed", ex);
      }
      finally {
        db = null;
        me = null;
      }
    }

    void cleanup(boolean crashed) {
      if (crashed) {
        DiagnosticUtilities.getInstance().logStackDump(Level.WARNING, "cleaning up crashed " + name);
      }
      if (db != null) {
        db.setCrashed(crashed);
        if (!db.isRemote()) {
          db.rollbackImmediately(null);   // roll back if anything pending
        }
      }
      doLogStatistics(Level.INFO, true);
    }

    void closeDb(boolean cleanup) {
      if (db != null) {
        if (db.isPooled()) {
          if (!db.isRemote()) {
            db.rollbackImmediately(null); // roll back if anything pending
          }

          if (cleanup) {
            db.close(); // closed db will be removed from the pool in putDb
            LOGGER.warning("pooled {0} closed due to session cleanup", db);
          }
          else {
            // only return the db to the pool, don't close it
            LOGGER.info("returning {0} to pool", db);
          }

          if (db.isRemote()) {
            // remote sessions are closed and will be removed from the pool.
            // this closes the remote session in the remote server as well
            db.close();
          }
          else if (db.isOpen()) {
            // reset the session info for this Db for sure (the application usually changed it to clientInfo)
            db.setSessionInfo(serverInfo);
            db.setExportedSessionGroupId(0);      // remove from the session group
          }

          db.getPool().put(db);    // this will work for MultiUserDbPool as well!
        }
        else {
          db.close();
        }
        db = null;    // closed -> to GC
      }
    }

    void doLogStatistics(Level level, boolean clear) {
      methodStats.logStatistics(mdcInfo, level, "    >TRP-Stats: ", clear);
    }
  }


  private final Resources resources;                          // resources to be cleaned up
  private final Cleanable cleanable;                          // to clean up the connection
  private final SessionInfo clientInfo;                       // saved client info
  private final SessionInfo serverInfo;                       // the server info for creating a new session
  private final long sessionNumber;                           // unique session number
  private final String clientHost;                            // the client host string
  private final String clientProtocol;                        // the TRIP protocol of the client's transport
  private final List<X509Certificate> clientCertificates;     // the verified certificate chain of the client, empty if none
  private final Dictionary dictionary;                        // to prevent GC as long as this session is open
  private final Map<String, Logger> loggers;                  // logger-name :: logger
  private volatile int timeout;                               // timeout in polling intervals of the RemoteDbSessionCleanupThread (read by that thread)
  private int timeoutCount;                                   // consecutive timeouts
  private volatile long closedSince;                          // session closed since, 0 if still open
  private final Object closeLock = new Object();              // serializes closing by the client and the cleanup thread
  private Registry registry;                                  // the registry where the delegate is registered
  private UUID remoteId;                                      // the remote delegate ID of this session
  private RemoteDbSessionInvocationFilter invocationFilter;   // optional invocation filter
  private Authentication authentication;                      // the proven identity, null if not authenticated yet
  private AuthenticationContext authenticationContext;        // the context of the authentication, null if not authenticated yet
  private final AtomicBoolean modificationTrackerSession;     // true if this the remote ModificationTracker's session
  private volatile boolean privilegedSession;                 // true if access to internal tables is allowed
  private volatile boolean serverSession;                     // true if this a remote server session
  private final Queue<MasterSerialEvent> masterSerialEvents;  // master serial event queue
  private final AtomicReference<Thread> invokingThread;       // the thread invoking a delegate method, null if none
  private int invocationDepth;                                // nested invocations (accessed by the invoking thread only)


  /**
   * Creates a session on a given connection.
   *
   * @param con the connection
   * @param clientInfo the SessionInfo from the client
   * @param serverInfo the SessionInfo to establish the connection to the database server
   *
   * @throws PersistenceException if the session could not be initiated.
   */
  public RemoteDbSessionImpl(RemoteDbConnectionImpl con, SessionInfo clientInfo, SessionInfo serverInfo) {

    // use copies of the session infos to avoid side effects due to further modifications
    this.clientInfo = clientInfo.clone();
    this.clientInfo.setSessionName(clientInfo.getSessionName());  // sessionName was cleared in clone()
    if (!clientInfo.isCloned()) {
      this.clientInfo.clearCloned();    // un-clone, if the original session wasn't
    }

    this.serverInfo = serverInfo.clone();
    this.serverInfo.setSessionName(serverInfo.getSessionName());
    if (!serverInfo.isCloned()) {
      this.serverInfo.clearCloned();
    }

    sessionNumber = LAST_SESSION_NUMBER.incrementAndGet();
    loggers = new ConcurrentHashMap<>();
    modificationTrackerSession = new AtomicBoolean();
    masterSerialEvents = new ConcurrentLinkedQueue<>();
    invokingThread = new AtomicReference<>();

    long loginStarted = System.nanoTime();
    Semaphore permits = acquireLoginPermit();
    Db db = null;
    try {
      TransportClientInfo transportInfo = TransportClientInfo.get();
      if (transportInfo != null) {
        // use only the host address since the port-number is the one at this moment
        // and is not fixed for further invocations for this session
        clientHost = transportInfo.getHost();
        clientProtocol = transportInfo.transport() == null ? null : transportInfo.transport().getUri().getScheme();
        clientCertificates = transportInfo.peerCertificates();
        // Since the dictionary is shared among all TRIP connections of the same client,
        // it must not be GC'd as long as a single session for this client is still open.
        // TCP connections remain open until explicitly closed.
        // QUIC streams, however, are only virtual connections, and they can be closed
        // and opened by the protocol at any time. So it could well be that there
        // is no stream at all temporarily.
        dictionary = transportInfo.dictionary();
      }
      else {
        clientHost = "?";
        clientProtocol = null;
        clientCertificates = List.of();
        dictionary = null;
      }
      db = openDb();
      resources = new Resources(db, con, this.serverInfo);
      // before SESSIONS.add: from then on, the cleanup thread checks this session for timeouts
      timeout = determineTimeout(db, clientInfo, serverInfo);
      resources.name = toString();    // chicken egg...
      LOGIN_LOCK.lock();    // prevents race condition between verifySessionInfo and SESSIONS.add
      try {
        this.clientInfo.setSince(System.currentTimeMillis());
        db.makeCurrent();   // authentication providers may need the persistence layer to look up the user
        verifySessionInfo(this.clientInfo);
        // only an authenticated client may learn that its version is incompatible (and the server's version)
        con.checkClientVersion(this.clientInfo.getClientVersion());
        db.setSessionInfo(this.clientInfo);  // switch to client info for the lifetime of this remote session
        SESSIONS.add(new WeakReference<>(this));
      }
      finally {
        LOGIN_LOCK.unlock();
      }
      if (transportInfo != null && dictionary != null) {
        // logged in: the transport's pre-authentication policy no longer applies to this client
        transportInfo.authenticate();
      }
      if (dictionary == null) {
        LOGGER.warning("no dictionary assigned to {0}", this);
      }
    }
    catch (RuntimeException ex) {
      if (db != null) {
        try {
          cleanup(false);
          closeDb(false);
        }
        catch (RuntimeException rx) {
          // maybe some overridden stuff failed in application
          LOGGER.warning("could not close session after failed login -> ignored", rx);
        }
      }
      if (ex instanceof LoginFailedException) {
        // the delay must not hold a permit, or failing logins could keep the real users out
        if (permits != null) {
          permits.release();
          permits = null;
        }
        // Within a TRIP call, the response is delayed, not the call: the connection's virtual thread
        // waits before it sends the response, and this regular thread of the call pool is free at once.
        RejectionDelay.defer(loginStarted);
        throw ex;
      }
      throw new PersistenceException("could not setup remote session", ex);
    }
    finally {
      if (permits != null) {
        permits.release();
      }
    }

    cleanable = CLEANER.register(this, resources);
  }


  @Override
  public String toString() {
    return getClass().getSimpleName() + '#' + sessionNumber +
           ", timeout=" + timeout +
           ", client=" + clientInfo +
           ", host=" + clientHost;
  }

  /**
   * @inheritDoc
   * <p>
   * RemoteDbSessions, which are created by a {@link RemoteDbConnection} instance,
   * are the root of all remote delegates related to this session. When the session
   * is closed, the session should be unregistered, which in turn unregisters
   * all related delegates recursively.
   *
   * @param registry the registry
   * @param id the delegate ID
   */
  @Override
  public void setRegistryCoordinates(Registry registry, UUID id) {
    this.registry = registry;
    this.remoteId = id;
  }

  @Override
  public void unregisterFromRegistry() {
    if (registry != null && remoteId != null) {
      registry.unregister(remoteId);
    }
    registry = null;
    remoteId = null;
  }

  /**
   * Sets the invocation filter.
   *
   * @param invocationFilter the invocation filter, null for none (default)
   */
  public void setInvocationFilter(RemoteDbSessionInvocationFilter invocationFilter) {
    this.invocationFilter = invocationFilter;
  }

  /**
   * Gets the invocation filter.
   *
   * @return the invocation filter, null for none (default)
   */
  public RemoteDbSessionInvocationFilter getInvocationFilter() {
    return invocationFilter;
  }

  /**
   * Adds a master serial event.
   *
   * @param masterSerialEvent the event
   */
  public void addMasterSerialEvent(MasterSerialEvent masterSerialEvent) {
    if (isModificationTrackerSession()) {
      masterSerialEvents.add(masterSerialEvent);
    }
    else {
      throw new PersistenceException("not a modification tracker session");
    }
  }

  /**
   * Gets the next master serial event.<br>
   * The method is invoked by the {@link org.tentackle.session.ModificationTracker}.
   *
   * @return the next master serial event, null if none
   */
  public MasterSerialEvent pollMasterSerialEvent() {
    return masterSerialEvents.poll();
  }


  /**
   * Verifies and updates the client's session info.<br>
   * Checks the login credentials and sets the user id.
   * <p>
   * The default implementation hands the credentials to the {@link AuthenticationManager}, which
   * drives the chain of configured {@link AuthenticationProvider}s and applies the application's
   * {@link org.tentackle.session.auth.UserResolver}, and then transfers the proven identity onto
   * the session info via {@link #applyAuthentication(SessionInfo, Authentication)}.
   * <p>
   * Applications override this method to add concerns that belong to the <em>session</em> rather
   * than to the verification of the credentials, such as refusing a second login of the same user
   * or writing an audit record. They should invoke {@code super.verifySessionInfo(sessionInfo)}
   * first, so the credentials are still verified by the provider chain.
   * <p>
   * This method is invoked while holding a lock that makes it atomic with the registration of the
   * new session. The default implementation, however, releases the lock while it verifies the
   * credentials (see {@link #authenticate(SessionInfo)}), so that a slow verification doesn't
   * serialize the logins of all clients. Session concerns must therefore be checked <em>after</em>
   * invoking {@code super.verifySessionInfo}.
   * <p>
   * Throws LoginFailedException if login is not allowed for whatever reason.
   *
   * @param sessionInfo the session info
   */
  public void verifySessionInfo(SessionInfo sessionInfo) {
    // Invoked while holding a lock that serializes all logins, so that a session concern, such as
    // refusing a second login of the same user, and the registration of the session are atomic.
    // Verifying the credentials, however, takes time: hashing a password, asking a directory or an
    // identity provider. It must not serialize the logins of all clients, or anybody able to reach
    // the server could keep the real users from logging in just by trying.
    // The lock is therefore released while the credentials are verified.
    int holdCount = LOGIN_LOCK.getHoldCount();
    for (int i = 0; i < holdCount; i++) {
      LOGIN_LOCK.unlock();
    }
    try {
      authentication = authenticate(sessionInfo);
    }
    finally {
      for (int i = 0; i < holdCount; i++) {
        LOGIN_LOCK.lock();
      }
    }
    applyAuthentication(sessionInfo, authentication);
  }

  /**
   * Verifies the credentials of the session info.<br>
   * Invoked by {@link #verifySessionInfo(SessionInfo)} without holding the lock that serializes the logins.
   * <p>
   * The default implementation hands the credentials to the {@link AuthenticationManager}, along with the
   * {@link AuthenticationContext} created by {@link #createAuthenticationContext()}.
   *
   * @param sessionInfo the session info
   * @return the proven identity
   * @throws LoginFailedException if the credentials are not valid
   */
  protected Authentication authenticate(SessionInfo sessionInfo) {
    authenticationContext = createAuthenticationContext();
    return AuthenticationManager.getInstance().authenticate(sessionInfo.getCredentials(), authenticationContext);
  }

  /**
   * Creates the context of the client's connection for the authentication.
   * <p>
   * The context carries what the server itself knows about the client: the host, the protocol and,
   * if the transport requested client certificates, the certificate chain verified by the TLS handshake.
   *
   * @return the context, never null
   */
  protected AuthenticationContext createAuthenticationContext() {
    return new DefaultAuthenticationContext(clientHost, clientProtocol, clientCertificates);
  }

  /**
   * Acquires a permit to log in.
   *
   * @return the permits to release, null if unlimited
   * @throws LoginFailedException if the server is too busy
   */
  private static Semaphore acquireLoginPermit() {
    Semaphore permits = loginPermits;
    if (permits != null) {
      boolean acquired;
      try {
        acquired = permits.tryAcquire(loginWaitTime, TimeUnit.MILLISECONDS);
      }
      catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        acquired = false;
      }
      if (!acquired) {
        LOGGER.warning("login refused: too many concurrent logins");
        throw new LoginFailedException((Session) null, "server busy, please try again later");
      }
    }
    return permits;
  }

  /**
   * Transfers a proven identity onto the client's session info.
   * <p>
   * The username is taken over as well, since with single sign-on the client does not
   * necessarily know it before the login.
   *
   * @param sessionInfo the session info
   * @param authentication the proven identity
   */
  protected void applyAuthentication(SessionInfo sessionInfo, Authentication authentication) {
    sessionInfo.setUserId(authentication.getUserId());
    sessionInfo.setUserClassId(authentication.getUserClassId());
    if (authentication.getName() != null) {
      sessionInfo.setUserName(authentication.getName());
    }
  }

  /**
   * Gets the proven identity of this session.
   * <p>
   * Provides the application with everything the authentication established beyond the user id,
   * such as the verified claims and the roles asserted by an identity provider.
   *
   * @return the authentication, null if the application authenticated without the provider chain
   */
  public Authentication getAuthentication() {
    return authentication;
  }

  /**
   * Gets the context the client was authenticated in.
   * <p>
   * Provides the application with what the server knew about the client at login, such as the
   * verified client certificate.
   *
   * @return the context, null if the application authenticated without the provider chain
   */
  public AuthenticationContext getAuthenticationContext() {
    return authenticationContext;
  }

  /**
   * Gets the verified certificate chain the client presented.
   *
   * @return the certificates, leaf first, empty if the client presented none
   */
  public List<X509Certificate> getClientCertificates() {
    return clientCertificates;
  }

  /**
   * Gets the unique session number.
   *
   * @return the number of this session
   */
  public long getSessionNumber() {
    return sessionNumber;
  }

  /**
   * Gets the session timeout.
   *
   * @return the timeout in timeout intervals
   */
  public int getTimeout() {
    return timeout;
  }

  /**
   * Sets the session timeout.
   *
   * @param timeout the timeout in timeout intervals
   */
  public void setTimeout(int timeout) {
    this.timeout = timeout;
  }

  /**
   * Gets the session.
   *
   * @return the session
   */
  public Db getSession() {
    return resources.db;
  }

  /**
   * Gets the server connection.
   *
   * @return the connection
   */
  public RemoteDbConnectionImpl getConnection() {
    return resources.con;
  }

  /**
   * Gets the client session info.
   *
   * @return the client session info
   */
  @Override
  public SessionInfo getClientSessionInfo() {
    return clientInfo;
  }

  /**
   * {@inheritDoc}
   * <p>
   * The default implementation returns null.
   */
  @Override
  public String getServerVersion() {
    return null;
  }

  /**
   * Gets the server session info.
   *
   * @return the server session info
   */
  public SessionInfo getServerSessionInfo() {
    return serverInfo;
  }

  /**
   * Gets the epochal time when the session was closed.
   *
   * @return the time when closed, 0 if still open
   */
  public long getClosedSince() {
    return closedSince;
  }

  /**
   * Enters the invocation of a delegate method by the current thread.<br>
   * The local session is not thread-safe, hence only one thread at a time may invoke methods
   * of this session's delegates. Nested invocations by the same thread are allowed.
   *
   * @return true if entered, false if another thread is invoking a delegate method of this session
   * @see #exitInvocation()
   */
  boolean enterInvocation() {
    Thread currentThread = Thread.currentThread();
    if (invokingThread.get() != currentThread && !invokingThread.compareAndSet(null, currentThread)) {
      return false;
    }
    invocationDepth++;
    return true;
  }

  /**
   * Exits the invocation of a delegate method entered by {@link #enterInvocation()}.
   */
  void exitInvocation() {
    if (--invocationDepth == 0) {
      invokingThread.set(null);
    }
  }

  /**
   * Gets the thread invoking a delegate method of this session.
   *
   * @return the thread, null if none
   */
  public Thread getInvokingThread() {
    return invokingThread.get();
  }

  /**
   * Returns whether this is the remote session of the modification tracker.
   *
   * @return true if tracker's session
   */
  public boolean isModificationTrackerSession() {
    return modificationTrackerSession.get();
  }

  /**
   * Sets the modification tracker session flag.
   *
   * @param modificationTrackerSession true if tracker's session
   */
  public void setModificationTrackerSession(boolean modificationTrackerSession) {
    this.modificationTrackerSession.set(modificationTrackerSession);
  }

  /**
   * Returns whether this is a privileged session.
   *
   * @return true if privileged
   * @see #setPrivilegedSession(boolean)
   */
  public boolean isPrivilegedSession() {
    return privilegedSession;
  }

  /**
   * Sets whether this is a privileged session.
   * <p>
   * Only privileged sessions may access the framework's internal tables directly, such as the
   * modification log or the persisted preferences (see {@link #isRemoteAccessAllowed(Class)}).
   * This is necessary, for example, for replication tools processing the modification log remotely.
   * <p>
   * Sessions are not privileged by default. The flag is set by the server, usually in
   * {@link #verifySessionInfo(SessionInfo)} according to the authenticated user.
   * It cannot be set by the client.
   *
   * @param privilegedSession true if privileged
   */
  public void setPrivilegedSession(boolean privilegedSession) {
    this.privilegedSession = privilegedSession;
  }

  /**
   * Returns whether this is a remote server session.<br>
   * Server sessions must be able to be grouped with other remote client sessions.
   * How a server session is identified is application specific.
   *
   * @return true if this is a server session
   */
  public boolean isServerSession() {
    return serverSession;
  }

  /**
   * Sets whether this is a remote server session.<br>
   * How a server session is identified is application specific
   * and usually determined in {@link #verifySessionInfo(SessionInfo)}.
   *
   * @param serverSession true if this is a server session
   */
  public void setServerSession(boolean serverSession) {
    this.serverSession = serverSession;
  }

  /**
   * Determines whether the client may access the persisted preferences of a user.
   * <p>
   * Invoked by the remote delegate of the {@link org.tentackle.dbms.prefs.DbPreferencesOperation}.
   * The default implementation allows:
   * <ul>
   *   <li>reading the system preferences,</li>
   *   <li>reading and writing the preferences of the session's user,</li>
   *   <li>everything, if the session is privileged (see {@link #setPrivilegedSession(boolean)}).</li>
   * </ul>
   * Applications may override this method, for example, to let administrators write the system preferences
   * or clients running in system-only mode (see {@link org.tentackle.prefs.PersistedPreferencesFactory#isSystemOnly()}).
   *
   * @param user the username, null or empty for the system preferences
   * @param write true for write access, false for read access
   * @return true if allowed
   */
  public boolean isPreferencesAccessAllowed(String user, boolean write) {
    if (isPrivilegedSession()) {
      return true;
    }
    if (user == null || user.isEmpty()) {
      return !write;
    }
    return user.equals(clientInfo.getUserName());
  }

  /**
   * Gets the remote session a local session is used by.
   *
   * @param session the local session
   * @return the remote session, null if the session is not used by an open remote session
   */
  public static RemoteDbSessionImpl getRemoteSession(Db session) {
    if (session != null) {
      for (RemoteDbSessionImpl remoteSession : getOpenSessions()) {
        if (remoteSession.getSession() == session) {
          return remoteSession;
        }
      }
    }
    return null;
  }

  /**
   * Counts the invocation of a delegate method.
   *
   * @param method the method invoked
   * @param servicedClass the serviced class
   * @param timeKeeper execution duration
   */
  public void countMethodInvocation(Method method, Class<?> servicedClass, TimeKeeper timeKeeper) {
    resources.methodStats.countMethodInvocation(method, servicedClass, timeKeeper);
  }

  /**
   * Gets the string representation of the client host connected to this session.
   *
   * @return the client host string
   */
  public String getClientHostString() {
    return clientHost;
  }

  /**
   * Gets the TRIP protocol the client is connected through.<br>
   * This is the URI scheme of the server transport, such as {@code trip} or {@code tripcq}.
   *
   * @return the protocol, null if unknown
   */
  public String getClientProtocol() {
    return clientProtocol;
  }

  /**
   * Returns an application-specific option string.<br>
   * For diagnostic purposes only.
   *
   * @return null if no options
   */
  public String getOptions() {
    return null;
  }

  /**
   * Gets a string useful for mapped diagnostic context info.
   *
   * @return the MDC info
   */
  public String getMdcInfo() {
    if (resources.mdcInfo == null) {
      StringBuilder buf = new StringBuilder();
      buf.append(sessionNumber).append(':');
      String userName = clientInfo.getUserName();
      if (userName != null && !userName.isEmpty()) {
        buf.append(userName);
      }
      String applicationName = clientInfo.getApplicationName();
      if (applicationName != null && !applicationName.isEmpty()) {
        buf.append('@').append(applicationName);
      }
      if (clientInfo.getApplicationId() != 0) {
        buf.append('#').append(clientInfo.getApplicationId());
      }
      if (clientInfo.isCloned()) {
        buf.append('*');
      }
      resources.mdcInfo = buf.toString();
    }
    return resources.mdcInfo;
  }

  /**
   * Determines whether the session is open.
   *
   * @return true if the session is open
   */
  public boolean isOpen() {
    return resources.db != null;
  }

  /**
   * {@inheritDoc}
   * <p>
   * The local session is not thread-safe, hence the session is not closed while an invocation
   * of one of its delegates is in progress. Otherwise, the pending transaction would be rolled back
   * from another thread, and a pooled local session would be returned to the pool while still in use.
   *
   * @throws PersistenceException if another thread is invoking a delegate method of this session
   */
  @Override
  public void close() {
    if (!enterInvocation()) {
      throw new PersistenceException(getSession(), "close rejected: " + this + " is in use by " +
                                     getInvokingThread() + " -> client misbehaving?");
    }
    try {
      cleanup(false);
      closeDb(false);
    }
    finally {
      exitInvocation();
    }
  }

  @Override
  public void log(String name, Level level, String message) {
    try {
      Logger logger = name == null ? LOGGER : loggers.computeIfAbsent(name, LoggerFactory::getLogger);
      logger.log(level, message);
    }
    catch (RuntimeException ex)  {
      throw new TripRuntimeException("log() failed", ex);
    }
  }

  @Override
  public void logStatistics(Level level, boolean clear) {
    try {
      doLogStatistics(level, clear);
    }
    catch (RuntimeException ex) {
      throw new TripRuntimeException("logStatistics failed", ex);
    }
  }

  @SuppressWarnings("unchecked")
  @Override
  public <T extends Remote> T getRemoteDelegate(String classname) {
    try {
      DelegateClasses delegateClasses = DELEGATE_CLASSES_MAP.get(classname);

      if (delegateClasses == null) {
        // try to find the remote class.
        // Use superclass if no direct implementation was found
        ClassNotFoundException nfe = null;    // first exception thrown
        Class<?> clazz = Class.forName(classname);
        Class<?> servicedClass = null;
        Class<?> currentClazz = clazz;
        while (currentClazz != null) {
          if (servicedClass == null) {
            Class<?> nextServicedClass = DbUtilities.getInstance().getServicedClass(currentClazz);
            if (nextServicedClass != null) {
              servicedClass = nextServicedClass;
            }
          }
          try {
            delegateClasses = new DelegateClasses(servicedClass, clazz,
                    RemoteDbDelegateLocator.getInstance().findRemoteDelegate(currentClazz));
            LOGGER.info("created remote delegate class mapping {0}", delegateClasses);
            DELEGATE_CLASSES_MAP.put(classname, delegateClasses);
            break;
          }
          catch (ClassNotFoundException e) {
            if (currentClazz == Object.class && nfe != null) {
              // abort with the first exception thrown
              throw nfe;
            }
            if (nfe == null) {
              nfe = e;    // remember
            }
            // try superclass
            currentClazz = currentClazz.getSuperclass();
          }
        }
        if (delegateClasses == null) {
          throw new TripRuntimeException("no delegate class found for " + clazz, nfe);
        }
      }

      // checked for each request, since the mapping is shared by all sessions
      if (!isRemoteAccessAllowed(delegateClasses.clazz) ||
          delegateClasses.effectiveClass != null && !isRemoteAccessAllowed(delegateClasses.effectiveClass)) {
        LOGGER.warning("remote access to {0} denied for {1}", classname, this);
        throw new PersistenceException(getSession(), "remote access to " + classname + " denied");
      }

      T delegate = (T) createRemoteDelegate(delegateClasses.delegateClass, delegateClasses.delegateImplClass,
                                            delegateClasses.clazz, delegateClasses.effectiveClass);

      LOGGER.fine("Delegate created for session={0}, class={1}",
                  this, delegateClasses.clazz);

      return delegate;
    }
    catch (ClassNotFoundException | IllegalAccessException | IllegalArgumentException | InstantiationException |
           NoSuchMethodException | InvocationTargetException ex)  {
      throw new TripRuntimeException("couldn't create delegate for " + classname, ex);
    }
  }

  @Override
  public Remote[] getRemoteDelegates(String[] classnames) {
    Remote[] delegates = new Remote[classnames.length];
    for (int i = 0; i < classnames.length; i++) {
      try {
        delegates[i] = getRemoteDelegate(classnames[i]);
      }
      catch (RuntimeException rex) {
        // leave null: preloading must never break the session
        LOGGER.warning("cannot preload remote delegate for " + classnames[i], rex);
      }
    }
    LOGGER.fine("{0} delegates preloaded for session={1}", delegates.length, this);
    return delegates;
  }

  @Override
  public DbRemoteDelegate getRemoteDelegate() {
    try {
      return createRemoteDelegate(DbRemoteDelegate.class, DbRemoteDelegateImpl.class, Db.class, null);
    }
    catch (IllegalAccessException | IllegalArgumentException | InstantiationException | NoSuchMethodException |
           InvocationTargetException ex)  {
      throw new TripRuntimeException("couldn't create delegate for " + resources.db, ex);
    }
  }

  /**
   * Creates a remote delegate for the given class.
   * <p>
   * If the optional configuration arguments are given, the delegate must provide
   * a method with the following signature:
   * <pre>
   *  public void configureDelegate(Object... args) {
   *    // whatever args stands for
   *  }
   * </pre>
   * The optional configuration parameters allow passing additional objects
   * to the delegate without having to declare the setters in the remote interface.
   *
   * @param <T> the delegate class
   * @param <I> the delegate implementation class
   * @param delegateClass the interface class
   * @param delegateImplClass the implementing class
   * @param clazz the serviced class
   * @param effectiveClass the optional effective serviced class, null if clazz
   * @param configArgs optional arguments to configure the delegate
   * @return the created delegate
   * @throws InstantiationException if delegate could not be instantiated
   * @throws NoSuchMethodException if the delegate does not provide the necessary constructor
   * @throws IllegalAccessException if access denied
   * @throws IllegalArgumentException if wrong arguments
   * @throws InvocationTargetException if invocation failed
   */
  @SuppressWarnings("unchecked")
  public <T extends RemoteDbDelegate, I extends RemoteDbDelegateImpl<?>> T  createRemoteDelegateInstance(

          Class<T> delegateClass,
          Class<I> delegateImplClass,
          Class<?> clazz,
          Class<?> effectiveClass,
          Object... configArgs)

            throws InstantiationException, NoSuchMethodException, IllegalAccessException, InvocationTargetException {

    // get the constructor with args (RemoteDbSessionImpl session, Class clazz)
    Constructor<I> constructor =
            effectiveClass == null ? delegateImplClass.getConstructor(RemoteDbSessionImpl.class, Class.class) :
                                     delegateImplClass.getConstructor(RemoteDbSessionImpl.class, Class.class, Class.class);
    // create the instance of delegate for the session db
    T delegate = (T) (effectiveClass == null ? constructor.newInstance(this, clazz) :
                                               constructor.newInstance(this, effectiveClass, clazz));

    ((RemoteDbDelegateImpl<?>) delegate).initialize();

    // optionally configure the created delegate
    if (configArgs != null && configArgs.length > 0) {
      Method configureMethod = delegateImplClass.getMethod("configureDelegate", Object[].class);
      configureMethod.invoke(delegate, new Object[] { configArgs });
    }
    return delegate;
  }

  /**
   * Creates a remote delegate for the given class.<br>
   * Same as {@link #createRemoteDelegateInstance} but with dynamic proxy to allow intercepting.
   *
   * @param <T> the remote delegate class
   * @param <I> the delegate implementation class
   * @param delegateClass the interface class
   * @param delegateImplClass the implementing class
   * @param clazz the serviced class
   * @param effectiveClass the effectively serviced class, null if clazz
   * @param configArgs optional configuration arguments passed to {@link #createRemoteDelegateInstance}
   * @return the created
   * @throws InstantiationException if delegate could not be instantiated
   * @throws NoSuchMethodException if the delegate does not provide the necessary constructor
   * @throws IllegalAccessException if access denied
   * @throws IllegalArgumentException if wrong arguments
   * @throws InvocationTargetException if invocation failed
   */
  @SuppressWarnings({ "rawtypes", "unchecked" })
  public <T extends RemoteDbDelegate, I extends RemoteDbDelegateImpl<?>> T createRemoteDelegate(

          Class<T> delegateClass,
          Class<I> delegateImplClass,
          Class<?> clazz,
          Class<?> effectiveClass,
          Object... configArgs)

            throws InstantiationException, NoSuchMethodException, IllegalAccessException, InvocationTargetException {

    return (T) Proxy.newProxyInstance(
            delegateImplClass.getClassLoader(),
            new Class<?>[] { delegateClass, Remote.class },
            new RemoteDbDelegateInvocationHandler((RemoteDbDelegateImpl)
                    createRemoteDelegateInstance(delegateClass, delegateImplClass, clazz, effectiveClass, configArgs)));
  }


  /**
   * Determines whether the client may access the given class remotely.
   * <p>
   * Invoked whenever the client requests a remote delegate.
   * The default implementation denies access to the framework's internal tables, unless the session
   * is privileged (see {@link #setPrivilegedSession(boolean)}): the generic remote delegates of those
   * classes provide plain inserts, updates, and deletes, which would allow tampering with the modification
   * log and other users' preferences. Regular clients don't need them: the preferences are accessed via
   * the {@link org.tentackle.dbms.prefs.DbPreferencesOperation}, and modification logs are written by the server.
   * <p>
   * Applications may override this method to restrict the remote access further.
   *
   * @param clazz the class the client requested the remote delegate for
   * @return true if allowed
   */
  protected boolean isRemoteAccessAllowed(Class<?> clazz) {
    return isPrivilegedSession() || !isInternalClass(clazz);
  }

  /**
   * Returns whether this is the main remote middle tier server session
   * and the incoming client session belongs to that remote server.<br>
   * The default implementation only checks {@link #isServerSession()}.
   * Should be overridden by subclasses to restrict remote access further.
   *
   * @param clientSession the incoming new client session
   * @return true if belongs to this remote server
   */
  protected boolean isServerSessionFor(RemoteDbSessionImpl clientSession) {
    return isServerSession();
  }

  /**
   * Determines whether the client may group this session with another remote session.
   * <p>
   * When a session of a group dies within a transaction, all sessions of the group are closed.
   * Hence, a client must not be able to join the sessions of other clients.
   * The default implementation allows grouping only with sessions of the same user, opened by the same
   * client JVM. The latter is determined by the TRIP dictionary shared by all connections of a client,
   * or, if there is no dictionary, by the client's host.
   *
   * @param other the other remote session
   * @return true if allowed
   */
  protected boolean isGroupingAllowed(RemoteDbSessionImpl other) {
    if (other == this || other.isServerSessionFor(this)) {
      return true;
    }
    SessionInfo otherInfo = other.getClientSessionInfo();
    if (clientInfo.getUserId() != otherInfo.getUserId() ||
        clientInfo.getUserClassId() != otherInfo.getUserClassId() ||
        !Objects.equals(clientInfo.getUserName(), otherInfo.getUserName())) {
      return false;
    }
    if (dictionary != null || other.dictionary != null) {
      return dictionary == other.dictionary;
    }
    return Objects.equals(clientHost, other.clientHost);
  }

  /**
   * Returns whether the given class is one of the framework's internal persistent classes.
   *
   * @param clazz the class
   * @return true if internal
   */
  protected boolean isInternalClass(Class<?> clazz) {
    return ModificationLog.class.isAssignableFrom(clazz) ||
           DbModification.class.isAssignableFrom(clazz) ||
           DbPreferencesNode.class.isAssignableFrom(clazz) ||
           DbPreferencesKey.class.isAssignableFrom(clazz);
  }

  /**
   * Determines the session timeout count.<br>
   * The default implementation returns {@link TripServer#getSessionTimeout()}.
   *
   * @param session the session attached to the {@link RemoteDbSession}
   * @param clientInfo the session info from the client
   * @param serverInfo the session info to establish the connection to the database rmiServer
   * @return the timeout
   */
  protected int determineTimeout(Session session, SessionInfo clientInfo, SessionInfo serverInfo) {
    return resources.con.getServer().getSessionTimeout();
  }

  /**
   * Gets an open db session for this remote client session.
   *
   * @return the db session
   * @throws LoginFailedException if opening the session failed
   */
  protected Db openDb() {
    try {
      Db pooledDb = null;
      SessionPoolProvider sessionPoolProvider = DbUtilities.getInstance().getSessionPoolProvider();
      if (sessionPoolProvider != null) {
        SessionPool sessionPool = sessionPoolProvider.getSessionPool();
        if (sessionPool != null) {
          pooledDb = (Db) sessionPool.get();
        }
        else {
          MultiUserSessionPool remoteSessionPool = sessionPoolProvider.getRemoteSessionPool();
          if (remoteSessionPool != null) {
            // The client's credentials with the server's backend properties.
            // A copy, since the client info is sent back to the client (see getClientSessionInfo),
            // which must never learn the server's properties.
            SessionInfo poolInfo = clientInfo.clone();
            poolInfo.setSessionName(clientInfo.getSessionName());   // sessionName was cleared in clone()
            if (!clientInfo.isCloned()) {
              poolInfo.clearCloned();
            }
            poolInfo.setProperties(serverInfo.getProperties());
            if (remoteSessionPool instanceof MultiUserDbPool multiUserDbPool &&
                !multiUserDbPool.isMatchingCredentials(poolInfo)) {
              // the pooled sessions of this user were opened with other credentials:
              // open a session of its own, which is authenticated with the presented credentials
              LOGGER.info("credentials differ from the pooled sessions of {0} -> not pooled", poolInfo.getUserName());
              return (Db) SessionFactory.getInstance().create(poolInfo);
            }
            pooledDb = (Db) remoteSessionPool.get(poolInfo);
          }
        }
      }
      if (pooledDb == null) {
        pooledDb = (Db) SessionFactory.getInstance().create(serverInfo);
      }
      LOGGER.info("using {0}", pooledDb);
      return pooledDb;
    }
    catch (LoginFailedException lx) {
      throw lx;
    }
    catch (RuntimeException ex) {
      throw new LoginFailedException("obtaining session failed", ex);
    }
  }

  /**
   * Clean up the session.
   * <p>
   * The method is invoked whenever the session is closed
   * due to an ordinary logout or client crash.
   * The default implementation rolls back any pending transaction.
   *
   * @param crashed true if the client crashed, else regular logout
   */
  protected void cleanup(boolean crashed) {
    synchronized (closeLock) {
      DbUtilities.getInstance().cleanupRemoteSession(this);
      unregisterFromRegistry();
      if (resources != null) {
        resources.cleanup(crashed);
      }
    }
  }

  /**
   * Logs the TRIP-statistics.
   *
   * @param level the logging level
   * @param clear true if clear statistics after dump
   */
  protected void doLogStatistics(Level level, boolean clear) {
    resources.doLogStatistics(level, clear);
  }

  /**
   * Closes the database connection (and thus rolls back any pending transaction).
   * If the db is pooled, it will be returned to the pool instead of being closed.
   *
   * @param cleanup true if db must be physically closed even if pooled, due to session cleanup
   */
  protected void closeDb(boolean cleanup) {
    synchronized (closeLock) {    // the client's logout may race with the cleanup thread
      if (closedSince == 0) {
        if (resources != null) {
          resources.me = this;    // programmatic cleanup
          resources.closeDb(cleanup);
        }
        closedSince = System.currentTimeMillis();
      }
      if (cleanable != null) {
        cleanable.clean();
      }
    }
  }

  /**
   * Forces a cleanup if the regular cleanup and closing failed.
   * <p>
   * Simply marks the session closed and moves all references to GC.
   */
  protected void forceCleanup() {
    synchronized (closeLock) {
      closedSince = System.currentTimeMillis();
      Db zombieDb = resources.db;
      if (zombieDb != null) {
        resources.db = null;  // block any further TRIP requests (isOpen() == false)
        try {
          zombieDb.close();   // should work
          if (zombieDb.isPooled()) {
            zombieDb.getPool().put(zombieDb);
          }
        }
        catch (RuntimeException ex) {
          LOGGER.warning("forced cleanup may be incomplete", ex);
        }
      }
    }
  }

  /**
   * Checks for timeout.
   * Will internally increment a counter until timeout has reached.
   *
   * @return true if timed out
   */
  protected boolean hasTimedOut() {
    Db ldb = resources.db;    // local copy in case of race cond avoids NPE
    if (ldb == null || ldb.isAlive() || invokingThread.get() != null) {   // an invocation in progress is alive as well
      timeoutCount = 0;
    }
    else  {
      timeoutCount++;
    }
    return timeoutCount > timeout;
  }

  /**
   * Gets the current timeout counter.
   *
   * @return the timeout counter
   */
  protected int getTimeoutCount() {
    return timeoutCount;
  }

  /**
   * Sets this session as being polled for timeout.
   */
  protected void polled() {
    Db ldb = resources.db;    // local copy in case of race cond avoids NPE
    if (ldb != null) {
      ldb.setAlive(false);
    }
  }

}
