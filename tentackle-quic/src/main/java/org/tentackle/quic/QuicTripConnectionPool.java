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

package org.tentackle.quic;

import tech.kwik.agent15.TlsConstants.NamedGroup;
import tech.kwik.core.QuicClientConnection;
import tech.kwik.core.QuicStream;

import org.tentackle.io.SslParameters;
import org.tentackle.io.UriHelper;
import org.tentackle.log.Logger;
import org.tentackle.misc.PoolSlot;
import org.tentackle.trip.Connection;
import org.tentackle.trip.Dictionary;
import org.tentackle.trip.TripRuntimeException;
import org.tentackle.trip.transport.AbstractConnectionPool;
import org.tentackle.trip.transport.ConnectionPoolSlot;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The QUIC client connection pool.
 * <p>
 * All pooled connections are streams multiplexed over a single QUIC connection. Since that
 * connection is discarded silently by both peers as soon as it stays idle for longer than the QUIC
 * max idle timeout (see {@link QuicTripTransport#getMaxIdleSeconds()}), which is much shorter than
 * the pool's idle timeout, it is kept alive by sending PING frames. Otherwise, the pool would hand
 * out connections belonging to a QUIC connection that is long gone. Should it be lost nevertheless,
 * it is re-established when the next connection is requested from the pool, see
 * {@link #restoreMinimumSize(int)}.
 * <p>
 * Before it comes to that, a connection whose path stalls migrates to a new source port, see
 * {@link QuicTripTransport#getMigrationProbeTimeouts()}.
 * <p>
 * Because each pooled connection holds one of the streams the peer allows for the whole time it is
 * in the pool, the pool's maximum size defaults to {@link QuicTripTransport#getMaxStreams()} instead
 * of being unlimited. Should the peer nevertheless grant fewer streams, opening another one is bounded
 * by {@code streamtimeout} and fails with a <em>temporary</em> {@link TripRuntimeException}, see
 * {@link #createQuicStream(QuicClientConnection)}.
 * <p>
 * The QUIC connection is established right away when the pool is created, which in turn happens
 * when the transport hands out its first client connection.
 */
public class QuicTripConnectionPool extends AbstractConnectionPool {

  /**
   * The default connect timeout in seconds, applied if the URI does not specify {@code connecttimeout}.
   * <p>
   * This is the timeout for establishing the QUIC connection, i.e., the handshake with the server,
   * not for the individual streams created per pool slot.
   */
  public static final int DEFAULT_CONNECT_TIMEOUT = 10;

  /**
   * The default stream timeout in seconds, applied if the URI does not specify {@code streamtimeout}.
   * <p>
   * This is the timeout for opening a stream on an established QUIC connection, i.e., for waiting until
   * the peer grants the credits to do so.
   */
  public static final int DEFAULT_STREAM_TIMEOUT = 10;

  /**
   * The seconds waited for the handshake beyond {@code connecttimeout}.
   * <p>
   * KWIK applies that timeout itself, so this is only the margin that keeps {@link #connect()} from
   * waiting forever should its wait not return at all.
   */
  public static final int CONNECT_TIMEOUT_GRACE = 5;

  private static final Logger LOGGER = Logger.get(QuicTripConnectionPool.class);


  private final QuicTripTransport transport;
  private final String alpnId;
  private final int maxIdleSeconds;
  private final int streamWindow;
  private final int keepAliveSeconds;
  private final int connectTimeoutSeconds;
  private final int migrationProbeTimeouts;         // 0 to never migrate
  private final int streamTimeoutSeconds;
  private final X509TrustManager trustManager;      // checks the server certificate, null if certcheck is disabled
  private final List<NamedGroup> namedGroups;       // the key-exchange groups to offer, null for the KWIK default
  private final boolean hostCheck;                  // true if the server's host name is verified (if certcheck)
  private final X509Certificate clientCertificate;  // the certificate presented to the server, null if none
  private final PrivateKey clientKey;               // the private key of the client certificate, null if none
  private QuicClientConnection connection;
  private volatile QuicMigrator migrator;           // migrates the current connection, null if none
  private final AtomicInteger previousMigrations = new AtomicInteger();  // migrations of the connections replaced

  /**
   * Creates a QUIC connection pool and establishes the QUIC connection.
   *
   * @param transport     the transport associated with this pool
   * @param dictionary    the dictionary associated with this pool
   * @throws IllegalArgumentException if the URI has no port &gt; 0, or {@code connecttimeout} or
   *         {@code streamtimeout} is not &gt; 0, or {@code namedgroups} names an unknown group
   * @throws TripRuntimeException if the QUIC connection cannot be established
   */
  public QuicTripConnectionPool(QuicTripTransport transport, Dictionary dictionary) {
    super(transport, dictionary);
    this.transport = transport;
    URI uri = transport.getUri();
    if (uri.getPort() <= 0) {
      throw new IllegalArgumentException("QUIC port number must be > 0, got " + uri.getPort() + " from URI " + uri);
    }
    connectTimeoutSeconds = transport.getUriPars().getOrDefault("connecttimeout", DEFAULT_CONNECT_TIMEOUT);
    if (connectTimeoutSeconds <= 0) {
      throw new IllegalArgumentException(
        "QUIC connect timeout must be > 0 seconds, got " + connectTimeoutSeconds + " from URI " + uri);
    }
    streamTimeoutSeconds = transport.getUriPars().getOrDefault("streamtimeout", DEFAULT_STREAM_TIMEOUT);
    if (streamTimeoutSeconds <= 0) {
      throw new IllegalArgumentException(
        "QUIC stream timeout must be > 0 seconds, got " + streamTimeoutSeconds + " from URI " + uri);
    }
    /*
     * The peer grants at most maxstreams concurrent streams per QUIC connection, and every pooled
     * connection holds one of them for as long as it sits in the pool. An unlimited pool would
     * therefore keep enlarging itself until it runs into that limit, where KWIK's createStream()
     * waits for credits that can only become available when a pooled connection is closed - which
     * the pool cannot do while a thread is stuck in createStream() holding its monitor.
     */
    if (getMaximumSize() == 0) {    // not configured in the URI: unlimited
      setMaximumSize(transport.getMaxStreams());
    }
    Map<String, String> queryParameters = UriHelper.getQueryParameters(uri.getQuery(), String::valueOf);
    String scheme = uri.getScheme();    // default alpnId is the same as the scheme
    alpnId = queryParameters.getOrDefault("alpnid", scheme);
    keepAliveSeconds = transport.getUriPars().getOrDefault("keepalive", -1);
    migrationProbeTimeouts = transport.getMigrationProbeTimeouts();
    maxIdleSeconds = transport.getMaxIdleSeconds();
    streamWindow = transport.getStreamWindow();   // validated here rather than by every connect attempt
    trustManager = Boolean.parseBoolean(queryParameters.getOrDefault("certcheck", "true")) ?
                   createTrustManager(uri) : null;
    SslParameters sslParameters = new SslParameters(uri);
    namedGroups = toNamedGroups(sslParameters.getNamedGroups(), uri);
    hostCheck = sslParameters.isHostCheck();
    KeyStore keyStore = sslParameters.getKeyStore();
    if (keyStore != null) {
      // like the TCP transports, the client presents its certificate if the server asks for one
      String alias = sslParameters.getCertificateAlias();
      if (alias == null) {
        throw new TripRuntimeException(
          "the client keystore holds more than one key: the certificate-alias (ksalias) must be specified");
      }
      char[] password = sslParameters.getKeyPassword();
      try {
        clientCertificate = (X509Certificate) keyStore.getCertificate(alias);
        clientKey = (PrivateKey) keyStore.getKey(alias, password);
      }
      catch (GeneralSecurityException | ClassCastException e) {
        throw new TripRuntimeException("cannot load the client certificate '" + alias + "' for " +
                                       UriHelper.uriToSafeString(uri), e);
      }
      finally {
        if (password != null) {
          Arrays.fill(password, ' ');
        }
      }
    }
    else {
      clientCertificate = null;
      clientKey = null;
    }

    connect();
  }

  /**
   * {@inheritDoc}
   * <p>
   * Deliberately not synchronized: {@link org.tentackle.misc.AbstractPool#shutdown()} closes the pooled
   * connections without holding the pool's monitor, on purpose, since it waits for each of them. Only
   * accessing the QUIC connection needs the monitor.
   */
  @Override
  public void shutdown() {
    try {
      super.shutdown();
    }
    finally {
      synchronized (this) {
        // the QUIC connection must be released even if closing the pooled streams failed
        closeConnection();
      }
    }
  }

  /**
   * {@inheritDoc}
   * <p>
   * Overridden to close the QUIC connection as well, which releases all threads blocked on one of its streams.
   * Like {@link #shutdown()}, deliberately not synchronized.
   */
  @Override
  public void abort() {
    try {
      super.abort();
    }
    finally {
      synchronized (this) {
        closeConnection();
      }
    }
  }


  /**
   * {@inheritDoc}
   * <p>
   * Overridden to do nothing while the QUIC connection is gone. Creating a slot would re-establish it
   * first, which waits for the handshake for as long as {@code connecttimeout} allows if the server is
   * not reachable &mdash; with the pool's monitor held, on the thread that monitors all pools, and again
   * with every round. The connection is re-established by the next {@link #get()} instead, i.e., when it
   * is needed.
   */
  @Override
  protected void restoreMinimumSize(int num) {
    QuicClientConnection quicConnection = connection;
    if (quicConnection != null && quicConnection.isConnected()) {
      super.restoreMinimumSize(num);
    }
  }

  @Override
  protected PoolSlot<Connection> createSlot(int slotNumber) {
    QuicStream quicStream = createQuicStream();   // may re-establish the QUIC connection
    QuicClientConnection quicConnection = connection;
    try {
      return new ConnectionPoolSlot(this, slotNumber,
                                    new QuicTripConnection(transport, getDictionary(),
                                                           quicConnection::isConnected, quicStream));
    }
    catch (RuntimeException e) {
      // The connection did not take ownership of the stream because sending the TRIP preamble failed.
      // Dropping the stream would keep one of the peer's stream slots occupied until the whole QUIC
      // connection is gone, so repeated failures would run the pool out of streams for good.
      closeQuietly(quicStream);
      throw e;
    }
  }

  /**
   * Creates a new client QUIC stream.<br>
   * Re-establishes the QUIC connection if it has been terminated meanwhile.
   *
   * @return the QUIC stream
   */
  protected QuicStream createQuicStream() {
    QuicClientConnection quicConnection = connection;
    if (quicConnection == null || !quicConnection.isConnected()) {
      // idle timeout, peer restarted, network loss, ... (or a previous connect attempt failed)
      LOGGER.info("QUIC connection to {0} is gone -> reconnecting", UriHelper.uriToSafeString(getTransport().getUri()));
      connect();
      quicConnection = connection;
    }
    return createQuicStream(quicConnection);
  }

  /**
   * Opens a bidirectional stream on the given QUIC connection, bounded by {@code streamtimeout}.
   * <p>
   * KWIK's {@code createStream} blocks until the peer grants the credits to open another stream, and the
   * only way to get them is closing one of the streams already open. Since all of them belong to pooled
   * connections and this method runs with the pool's monitor held, no other thread
   * could return one: the wait must be bounded, or the whole client transport deadlocks.
   * <p>
   * Under normal circumstances the limit is never reached because the pool's maximum size is capped to
   * the number of streams the peer allows. It can only happen if the peer grants fewer streams than this
   * client's {@code maxstreams} says, so the timeout is a safety net for a configuration mismatch.
   * <p>
   * Waiting for the stream is <em>interrupt-agnostic</em>, just like a read or a write on a blocking
   * socket: an interrupt of the calling thread neither aborts it nor gets lost. Tentackle's task
   * dispatchers interrupt their own thread whenever work is queued, in order to cut a pending sleep
   * short, and such an interrupt regularly lands while that thread is inside a remote invocation
   * ({@code DbModificationTracker} polls from its dispatcher thread). Failing here would turn that into
   * a broken TRIP connection, so the interrupt is only remembered and re-asserted before returning. The
   * deadline is absolute, so no number of interrupts can stretch the wait beyond {@code streamtimeout}.
   *
   * @param quicConnection the established QUIC connection
   * @return the QUIC stream
   */
  protected QuicStream createQuicStream(QuicClientConnection quicConnection) {
    CompletableFuture<QuicStream> future = new CompletableFuture<>();
    Thread creator = Thread.ofVirtual().name("QUIC stream creator " + getTransport().getUri()).start(() -> {
      try {
        QuicStream quicStream = quicConnection.createStream(true);
        if (!future.complete(quicStream)) {
          // we were too late: close the stream instead of leaking it (and one of the peer's stream slots)
          closeQuietly(quicStream);
        }
      }
      catch (Throwable t) {
        future.completeExceptionally(t);
      }
    });
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(streamTimeoutSeconds);
    try {
      return await(future, deadline);
    }
    catch (TimeoutException e) {
      creator.interrupt();                // KWIK aborts a blocked createStream when interrupted
      // may well succeed again once a pooled connection is returned and closed
      throw new TripRuntimeException(
        "no QUIC stream available on " + getTransport().getUri() + " within " + streamTimeoutSeconds +
        " seconds: the peer grants fewer than the configured " + transport.getMaxStreams() + " streams", e).temporary();
    }
    catch (ExecutionException e) {
      throw new TripRuntimeException("creating QUIC stream failed", e.getCause());
    }
  }

  /**
   * Establishes the QUIC connection all pooled connections are multiplexed over.<br>
   * A previously established connection is closed first.
   * <p>
   * KWIK waits for the handshake on the calling thread and gives up as soon as that thread is
   * interrupted: it aborts the handshake and throws a bare {@code RuntimeException}. An interrupt of the
   * calling thread is nothing this transport may fail on, though &mdash; see
   * {@link #createQuicStream(QuicClientConnection)} &mdash; so the handshake runs on a thread of its own
   * and is waited for the same interrupt-agnostic way, bounded by {@code connecttimeout}.
   */
  protected void connect() {
    /*
     * KWIK shuts a connection's keep-alive thread down when the connection is closed explicitly, but not
     * when it is terminated silently (idle timeout, peer close, network loss). Simply dropping the old
     * connection here would leak that thread - a non-daemon one - for every connection ever lost, and
     * keep the JVM from terminating.
     */
    closeConnection();
    URI uri = getTransport().getUri();
    /*
     * What the trust manager rejected the server certificate for, if it did. Deliberately local to this
     * attempt: the connector of an attempt given up on may still be at work when the next one is started,
     * and its certificate failure must not be taken for the reason the next one failed for.
     */
    AtomicReference<CertificateException> certificateFailure = new AtomicReference<>();
    X509TrustManager attemptTrustManager =
      trustManager == null ? null : createRecordingTrustManager(trustManager, certificateFailure);

    CompletableFuture<QuicClientConnection> future = new CompletableFuture<>();
    Thread connector = Thread.ofVirtual().name("QUIC connector " + uri).start(() -> {
      try {
        QuicClientConnection quicConnection = establishConnection(attemptTrustManager);
        if (!future.complete(quicConnection)) {
          // we were too late: close it instead of leaking the connection and its threads
          closeQuietly(quicConnection);
        }
      }
      catch (Throwable t) {
        future.completeExceptionally(t);
      }
    });

    // KWIK bounds the handshake itself, this is the outer bound in case its wait does not return at all
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(connectTimeoutSeconds + CONNECT_TIMEOUT_GRACE);
    try {
      QuicClientConnection quicConnection = await(future, deadline);
      if (keepAliveSeconds != 0) {
        // negative means: as long as this pool lives
        quicConnection.keepAlive(keepAliveSeconds < 0 ? Integer.MAX_VALUE : keepAliveSeconds);
      }
      connection = quicConnection;
      if (migrationProbeTimeouts > 0) {
        // installed only once the connection is ours: the listener of one given up on must not count
        QuicMigrator quicMigrator = new QuicMigrator(quicConnection, migrationProbeTimeouts,
                                                     Duration.ofSeconds(connectTimeoutSeconds),
                                                     UriHelper.uriToSafeString(uri));
        quicConnection.setConnectionListener(quicMigrator);
        migrator = quicMigrator;
      }
    }
    catch (TimeoutException e) {
      connector.interrupt();
      throw new TripRuntimeException("creating QUIC connection to " + uri + " failed", e);
    }
    catch (ExecutionException e) {
      throw new TripRuntimeException("creating QUIC connection to " + uri + " failed",
                                      wrapCertificateFailure(e.getCause(), certificateFailure.get()));
    }
  }

  /**
   * Waits for a result provided by another thread, up to an absolute deadline.
   * <p>
   * Waiting is interrupt-agnostic, see {@link #createQuicStream(QuicClientConnection)}: an interrupt of the
   * calling thread is only remembered and re-asserted before returning.
   * <p>
   * Giving up <em>abandons</em> the future by completing it exceptionally, which tells the providing thread
   * that its result is not wanted anymore and must be released. That thread may well complete the future
   * just after the wait timed out, though, in which case it rightly assumes the result was taken. Hence
   * the timeout is only reported if abandoning succeeded. Otherwise, the result is returned as if it had
   * arrived in time, or it would be owned by nobody and leak.
   *
   * @param future the future the other thread completes
   * @param deadline the deadline in terms of {@link System#nanoTime()}
   * @param <T> the result type
   * @return the result
   * @throws TimeoutException if there was no result until the deadline; the future is abandoned
   * @throws ExecutionException if the other thread failed
   */
  static <T> T await(CompletableFuture<T> future, long deadline) throws TimeoutException, ExecutionException {
    boolean interrupted = false;
    try {
      for (;;) {
        try {
          return future.get(Math.max(deadline - System.nanoTime(), 0), TimeUnit.NANOSECONDS);
        }
        catch (InterruptedException e) {
          interrupted = true;   // keep waiting, see above
        }
        catch (TimeoutException e) {
          if (future.completeExceptionally(e)) {
            throw e;
          }
          // completed meanwhile: the next turn gets the result without waiting
        }
      }
    }
    finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  /**
   * Builds a QUIC connection and performs the handshake with the server.
   * <p>
   * Invoked by {@link #connect()} on a thread of its own, once per connect attempt.
   *
   * @param attemptTrustManager the trust manager checking the server certificate for this attempt,
   *        null if {@code certcheck} is disabled
   * @return the established connection
   * @throws IOException if the connection could not be established
   */
  protected QuicClientConnection establishConnection(X509TrustManager attemptTrustManager) throws IOException {
    QuicClientConnection.Builder builder =
      QuicClientConnection.newBuilder()
                          .uri(getTransport().getUri())  // only host and port are used
                          .applicationProtocol(alpnId)
                          .connectTimeout(Duration.ofSeconds(connectTimeoutSeconds))
                          .maxIdleTimeout(Duration.ofSeconds(maxIdleSeconds))
                          // the window the server may use for its responses, configured
                          // explicitly so that both directions are symmetric
                          .defaultStreamReceiveBufferSize((long) streamWindow);
    if (attemptTrustManager == null) {
      builder.noServerCertificateCheck();
    }
    else {
      builder.customTrustManager(attemptTrustManager);
      if (!hostCheck) {
        // the certificate chain is still validated against the truststore, but not the host name
        builder.noServerHostnameVerification();
      }
    }
    if (namedGroups != null) {
      // KWIK sends a key share for the first group and falls back to a HelloRetryRequest for the others
      builder.supportedGroups(namedGroups);
    }
    if (clientCertificate != null && clientKey != null) {
      builder.clientCertificate(clientCertificate)
             .clientCertificateKey(clientKey);
    }
    QuicClientConnection quicConnection = builder.build();
    try {
      quicConnection.connect();
      return quicConnection;
    }
    catch (IOException | RuntimeException e) {
      closeQuietly(quicConnection);
      throw e;
    }
  }

  /**
   * Converts the configured key-exchange group names to KWIK's named groups.<br>
   * The names are the standard TLS names, as used by the JDK as well (e.g. {@code X25519MLKEM768}).
   * Whether a known group is also supported is checked by KWIK: by the client when connecting, by the
   * server when the connector is built. The post-quantum hybrid groups, for example, are provided by
   * {@code agent15-pqc}.
   * <p>
   * Used by the client (the groups to offer) and by the server (the groups to accept), see
   * {@link QuicTripTransport#accept()}.
   *
   * @param names the group names, null if not configured
   * @param uri the transport URI (for diagnostics, its query is not included since it may hold passwords)
   * @return the named groups, null if not configured
   * @throws IllegalArgumentException if a name is unknown
   */
  static List<NamedGroup> toNamedGroups(String[] names, URI uri) {
    if (names == null) {
      return null;
    }
    List<NamedGroup> groups = new ArrayList<>(names.length);
    for (String name : names) {
      try {
        groups.add(NamedGroup.valueOf(name));
      }
      catch (IllegalArgumentException ix) {
        throw new IllegalArgumentException(
          "unknown named group '" + name + "' in " + UriHelper.uriToSafeString(uri), ix);
      }
    }
    return groups;
  }

  /**
   * Creates the {@link X509TrustManager} checking the server certificate when {@code certcheck} is enabled.
   * <p>
   * It is built exactly the way KWIK's own default trust manager is: a {@code PKIX}
   * {@link TrustManagerFactory} initialized with the truststore configured via {@code tsfile}/{@code tspass}
   * ({@link SslParameters#getTrustStore()}), or the JVM's default cacerts if none is configured - so
   * behavior is unchanged for callers that do not set a truststore.
   *
   * @param uri the transport URI
   * @return the trust manager
   */
  private static X509TrustManager createTrustManager(URI uri) {
    try {
      TrustManagerFactory factory = TrustManagerFactory.getInstance("PKIX");
      factory.init(new SslParameters(uri).getTrustStore());
      return (X509TrustManager) factory.getTrustManagers()[0];
    }
    catch (GeneralSecurityException e) {
      throw new TripRuntimeException("cannot create the trust manager for " + uri, e);
    }
  }

  /**
   * Creates the {@link X509TrustManager} installed for a single connect attempt.<br>
   * KWIK converts any {@link CertificateException} thrown by the trust manager into its own
   * {@code BadCertificateAlert}, which is in turn downgraded to a plain, causeless {@link java.net.ConnectException}
   * by the time {@link #connect()} sees it (see {@link #wrapCertificateFailure}). Delegating to a trust
   * manager of our own, rather than leaving KWIK to build its default one internally, is the only way to
   * recover the original exception describing <em>why</em> the certificate was rejected.
   *
   * @param delegate the trust manager deciding whether the certificate is trusted
   * @param certificateFailure where to record the exception the delegate rejected the server certificate with
   * @return the trust manager
   */
  private static X509TrustManager createRecordingTrustManager(
      X509TrustManager delegate, AtomicReference<CertificateException> certificateFailure) {

    return new X509TrustManager() {
      @Override
      public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        delegate.checkClientTrusted(chain, authType);
      }

      @Override
      public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        try {
          delegate.checkServerTrusted(chain, authType);
        }
        catch (CertificateException e) {
          certificateFailure.set(e);
          throw e;
        }
      }

      @Override
      public X509Certificate[] getAcceptedIssuers() {
        return delegate.getAcceptedIssuers();
      }
    };
  }

  /**
   * Wraps a QUIC connect failure caused by a rejected server certificate as an {@link SSLHandshakeException},
   * matching what the TCP/SSL transport throws for the same failure, so code reacting to a certificate
   * failure (such as {@code LoginFailedWithUpdateHandler}) does not need to know which transport is in use.
   *
   * @param cause the exception KWIK threw, typically a causeless {@code ConnectException}
   * @param certEx the certificate failure seen by the trust manager of the same connect attempt, null if none
   * @return an {@code SSLHandshakeException} wrapping the certificate failure, or {@code cause} unchanged if
   *         there was none
   */
  private static Throwable wrapCertificateFailure(Throwable cause, CertificateException certEx) {
    if (certEx == null) {
      return cause;
    }
    SSLHandshakeException sslEx = new SSLHandshakeException(certEx.getMessage());
    sslEx.initCause(certEx);
    return sslEx;
  }

  /**
   * Gets how often the QUIC connections of this pool migrated to a new source port.<br>
   * Counts the migrations of all QUIC connections the pool ever established, see
   * {@link QuicTripTransport#getMigrationProbeTimeouts()}.
   *
   * @return the number of migrations
   */
  public int getMigrationCount() {
    QuicMigrator quicMigrator = migrator;
    return previousMigrations.get() + (quicMigrator == null ? 0 : quicMigrator.getMigrationCount());
  }

  /**
   * Gets the local address the QUIC connection currently sends from.<br>
   * Changes whenever the connection migrates.
   *
   * @return the local address, null if not connected
   */
  public InetSocketAddress getLocalAddress() {
    QuicClientConnection quicConnection = connection;
    return quicConnection == null ? null : quicConnection.getLocalAddress();
  }

  /**
   * Closes the QUIC connection if there is one.<br>
   * Closing is best effort: the connection may be gone already.
   */
  protected void closeConnection() {
    QuicClientConnection quicConnection = connection;
    connection = null;
    QuicMigrator quicMigrator = migrator;
    migrator = null;
    if (quicMigrator != null) {
      previousMigrations.addAndGet(quicMigrator.getMigrationCount());
    }
    if (quicConnection != null) {
      try {
        quicConnection.close();
      }
      catch (RuntimeException e) {
        LOGGER.warning("closing the QUIC connection to " + UriHelper.uriToSafeString(getTransport().getUri()) + " failed", e);
      }
    }
  }

  /**
   * Closes a QUIC connection, logging instead of propagating a failure.
   *
   * @param quicConnection the connection to close
   */
  private void closeQuietly(QuicClientConnection quicConnection) {
    try {
      quicConnection.close();
    }
    catch (RuntimeException e) {
      LOGGER.warning("closing the QUIC connection to " + UriHelper.uriToSafeString(getTransport().getUri()) + " failed", e);
    }
  }

  /**
   * Closes a QUIC stream, logging instead of propagating a failure.
   *
   * @param quicStream the stream to close
   */
  private void closeQuietly(QuicStream quicStream) {
    try {
      QuicTripTransport.closeStream(quicStream);
    }
    catch (IOException e) {
      LOGGER.warning("closing " + quicStream + " failed", e);
    }
  }

}
