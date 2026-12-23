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
import tech.kwik.core.QuicStream;
import tech.kwik.core.log.Logger;
import tech.kwik.core.server.ServerConnectionConfig;
import tech.kwik.core.server.ServerConnector;

import org.tentackle.io.SslParameters;
import org.tentackle.io.UriHelper;
import org.tentackle.trip.Dictionary;
import org.tentackle.trip.TransportService;
import org.tentackle.trip.TripFactory;
import org.tentackle.trip.TripRuntimeException;
import org.tentackle.trip.TripStream;
import org.tentackle.trip.transport.AbstractConnectionPool;
import org.tentackle.trip.transport.AbstractTransport;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.URI;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.util.List;
import java.util.Map;

/**
 * Transport implementation for QUIC, scheme {@value #PROTOCOL}, on the pure-Java KWIK stack.
 * <p>
 * On the server, {@link #accept()} starts a KWIK {@link ServerConnector} that dispatches every stream a
 * client opens to a TRIP connection handler (see {@link QuicProtocolConnection}). On the client,
 * {@link QuicTripConnectionPool} multiplexes all pooled TRIP connections as streams over a single QUIC
 * connection. The URI parameters are described in the module's documentation ({@code quic.md}).
 */
@TransportService(QuicTripTransport.PROTOCOL)
public class QuicTripTransport extends AbstractTransport {

  // not imported: KWIK's logger is
  private static final org.tentackle.log.Logger LOGGER = org.tentackle.log.Logger.get(QuicTripTransport.class);

  /**
   * The protocol name for QUIC.
   */
  public static final String PROTOCOL = "tripq";

  /**
   * The default QUIC max idle timeout in seconds, applied if the URI does not specify {@code quicidle}.
   */
  public static final int DEFAULT_MAX_IDLE_SECONDS = 30;

  /**
   * The default maximum number of concurrent peer-initiated bidirectional streams, applied if the URI
   * does not specify {@code maxstreams}.
   */
  public static final int DEFAULT_MAX_STREAMS = 128;

  /**
   * The default flow control window per stream in bytes, applied if the URI does not specify {@code streamwindow}.
   * <p>
   * This is the same value KWIK's client uses by default, so that both directions are configured symmetrically.
   */
  public static final int DEFAULT_STREAM_WINDOW = 250_000;

  /**
   * The factor by which the connection's flow control window exceeds the window of a single stream.
   * <p>
   * The connection window must be larger than the stream window, or both limits would be exhausted at the very
   * same offset. KWIK does not retransmit a lost {@code MAX_DATA} frame and ignores an incoming
   * {@code DATA_BLOCKED} frame, so a connection-level limit that is reached in lockstep with the stream-level
   * limit cannot be recovered from once the datagram carrying the update is lost: the peer would wait for data
   * the sender is not allowed to send. Keeping the connection window a multiple of the stream window makes the
   * stream limit the binding one, and that one <em>is</em> retransmitted.
   * <p>
   * Note that the connection window is shared by <em>all</em> streams of the connection, so the stream limit is
   * the binding one only as long as fewer than this many streams transfer at full window at the same time.
   * Beyond that, the connection limit can become binding again. The factor cannot simply be raised to cover all
   * {@link #getMaxStreams()} streams, because it must match on both ends and KWIK's client hardcodes exactly
   * this factor in {@code defaultStreamReceiveBufferSize()}, without offering a way to configure it. Sizing
   * {@code streamwindow} so that ordinary calls fit into it keeps the number of streams that are blocked on
   * flow control &mdash; and thus the exposure &mdash; small.
   */
  public static final int CONNECTION_WINDOW_FACTOR = 10;

  /**
   * The smallest flow control window accepted for {@code streamwindow}.
   * <p>
   * A window must hold at least one maximum-sized QUIC packet. This is KWIK's {@code MIN_RECEIVER_BUFFER_SIZE},
   * which is not accessible from here because its package is not exported.
   */
  public static final int MIN_STREAM_WINDOW = 1500;

  /**
   * The default number of consecutive probe timeouts without any acknowledgment after which a client
   * migrates its QUIC connection to a new source port, applied if the URI does not specify {@code migrate}.
   * <p>
   * Two is the smallest number that tells a stalled path from a single burst of losses: the first probe
   * timeout alone fires on an ordinary lost tail, the second one means that not even the probe got through.
   * Since the probe timeout backs off exponentially, two of them take about three times the first one,
   * i.e., a few round trip times.
   */
  public static final int DEFAULT_MIGRATION_PROBE_TIMEOUTS = 2;

  /**
   * The system property KWIK's server reads to decide whether it lets clients migrate.
   * <p>
   * Without it, the server advertises {@code disable_active_migration} and a client cannot migrate at all.
   * KWIK reads it when a {@link ServerConnector} is created and again for every incoming connection, so it is
   * JVM-global. Unless set explicitly on the command line, {@link #accept()} sets it according to
   * {@code migrate}.
   */
  public static final String KWIK_SERVER_MIGRATION_PROPERTY = "tech.kwik.server.connection-migration.enabled";

  /**
   * True once {@link #accept()} set {@link #KWIK_SERVER_MIGRATION_PROPERTY} itself.<br>
   * Tells a value of our own, which a later {@code accept()} may change, from one set explicitly, which is
   * left alone. Guarded by the class monitor.
   */
  private static boolean migrationPropertySetByTransport;


  private ServerConnector serverConnector;      // the running KWIK server connector, null if not accepting
  private volatile boolean accepting;           // volatile: isAccepting() is not synchronized
  private boolean closing;                      // true once close() was invoked

  /**
   * Creates a new QUIC transport.
   *
   * @param uri the URI of the transport
   */
  public QuicTripTransport(URI uri) {
    super(uri);
  }


  @Override
  public synchronized void accept() {
    if (closing) {
      // close() released the monitor to shut down the connector, but did not mark the transport closed yet
      throw new TripRuntimeException("transport " + this + " is closed");
    }
    super.accept();

    Logger log = new QuicLogger();
    log.timeFormat(Logger.TimeFormat.Long);
    log.logWarning(true);
    log.logInfo(true);

    URI uri = getUri();

    Map<String, String> queryParameters = UriHelper.getQueryParameters(uri.getQuery(), String::valueOf);
    String alpnId = queryParameters.getOrDefault("alpnid", uri.getScheme());

    // the keystore, certificate alias and password are resolved consistently with the TCP transports
    SslParameters sslParameters = new SslParameters(uri);
    KeyStore keyStore = sslParameters.getKeyStore();
    String certificateAlias = sslParameters.getCertificateAlias();
    if (keyStore == null || certificateAlias == null) {
      throw new TripRuntimeException(
        "keystore-file (ksfile) and certificate-alias (ksalias, or a single-entry keystore) must be specified");
    }

    /*
     * KWIK cannot ask a client for its certificate. Silently accepting clients without one would turn
     * a security setting into a no-op, so "need" is refused. "want" is a mere offer and is ignored.
     */
    switch (sslParameters.getClientAuth()) {
      case NEED -> throw new TripRuntimeException(
        "client certificates (clientauth=need) are not supported by KWIK, use the quiche transport instead: " +
        UriHelper.uriToSafeString(uri));
      case WANT -> LOGGER.warning("client certificates (clientauth=want) are not supported by KWIK -> ignored: {0}",
                                  UriHelper.uriToSafeString(uri));
      case NONE -> { }
    }

    // the key-exchange groups the server accepts, null for all groups KWIK supports
    List<NamedGroup> namedGroups;
    try {
      namedGroups = QuicTripConnectionPool.toNamedGroups(sslParameters.getNamedGroups(), uri);
    }
    catch (IllegalArgumentException e) {
      // not the query: it may hold passwords
      throw new TripRuntimeException("invalid namedgroups in URI " + UriHelper.uriToSafeString(uri), e);
    }

    int streamWindow = getStreamWindow();
    ServerConnectionConfig serverConnectionConfig =
      ServerConnectionConfig.builder()
                            .maxOpenPeerInitiatedBidirectionalStreams(getMaxStreams())
                            // validate the client's address before any connection state is kept
                            .retryRequired(isRetryRequired())
                            // configured explicitly so that both ends agree instead of relying on
                            // the differing KWIK client- and server defaults
                            .maxIdleTimeoutInSeconds(getMaxIdleSeconds())
                            // Without an explicit window, KWIK falls back to the minimum of 5kB advertised by
                            // ApplicationProtocolSettings, while its client advertises 250kB. Every call larger
                            // than 5kB would then have to squeeze through the window in stop-and-go fashion,
                            // driven by the server reading and granting credits in small increments.
                            .maxBidirectionalStreamBufferSize(streamWindow)
                            .maxConnectionBufferSize((long) streamWindow * CONNECTION_WINDOW_FACTOR)
                            .build();

    DatagramSocket socket = null;       // the UDP socket bound here, owned by the connector once it is built
    ServerConnector connector = null;   // the connector, owned by this transport once it is accepting
    boolean started = false;            // true once this transport owns the connector

    try {
      ServerConnector.Builder builder =
        ServerConnector.builder()
                       .withConfiguration(serverConnectionConfig)
                       .withKeyStore(keyStore, certificateAlias, sslParameters.getKeyPassword())
                       .withLogger(log);
      if (namedGroups != null) {
        /*
         * A set of acceptable groups, not a preference order: KWIK picks the first key share of the
         * client that is in the set, and fails the handshake if there is none. So a server restricted to
         * post-quantum groups enforces a post-quantum key exchange.
         * build() verifies that a key exchange is available for every group (agent15-pqc for the hybrids).
         */
        builder.withSupportedGroups(namedGroups);
      }
      String host = uri.getHost();
      int port = uri.getPort();
      if (port < 0 || port > 0xffff) {
        throw new TripRuntimeException("invalid port number " + port + " in URI " + uri);
      }
      if ("0".equals(host)) { // use 0.0.0.0 to bind on all IPv4 interfaces, 0 binds IPv6 as well
        builder.withPort(port);
      }
      else if (host != null) {
        socket = new DatagramSocket(port, InetAddress.getByName(host));
        builder.withSocket(socket);
      }
      else {
        throw new TripRuntimeException("missing host in URI " + uri);
      }
      configureServerMigration(getMigrationProbeTimeouts() > 0);
      connector = builder.build();
      connector.registerApplicationProtocol(alpnId, new QuicProtocolConnectionFactory(this));
      connector.start();
      serverConnector = connector;
      accepting = true;
      started = true;
    }
    catch (CertificateException | IOException | IllegalArgumentException e) {
      // IllegalArgumentException: duplicate named groups or one without a key exchange at runtime
      throw new TripRuntimeException("starting QUIC service failed", e);
    }
    finally {
      // a local flag, not the instance field: the cleanup must apply to what this invocation built
      if (!started) {
        // building or starting the connector failed: give the UDP port back instead of leaking it
        if (connector != null) {
          connector.close();    // closes the socket as well, whoever created it
        }
        else if (socket != null) {
          socket.close();
        }
      }
    }
  }

  @Override
  public boolean isAccepting() {
    return accepting;
  }

  /**
   * Gets the QUIC max idle timeout in seconds.<br>
   * A QUIC connection is discarded silently by both peers when it stays idle for longer than the
   * minimum of the timeouts of both peers (see RFC-9000, 10.1). The same value is configured on the
   * server and on the client, so that the effective timeout is well-defined.
   * <p>
   * Note that this has nothing to do with the {@code idle} parameter, which is the timeout in
   * <em>minutes</em> after which the connection pool closes unused connections.
   *
   * @return the timeout in seconds
   */
  public int getMaxIdleSeconds() {
    return getUriPars().getOrDefault("quicidle", DEFAULT_MAX_IDLE_SECONDS);
  }

  /**
   * Returns whether the server validates the address of a client before it accepts the connection.<br>
   * The server answers the first Initial packet with a Retry carrying a token, which the client must
   * echo (see RFC-9000, 8.1). Only then does the server keep any state for the connection and run the
   * TLS handshake. Without it, Initial packets with spoofed source addresses make the server allocate
   * connections and spend CPU on handshakes for addresses that never answer. It costs one round trip
   * per connection.
   * <p>
   * Configured with the URI parameter {@code retry}: {@code 0} turns it off. Server only.
   *
   * @return true if required (default)
   */
  public boolean isRetryRequired() {
    return getUriPars().getOrDefault("retry", 1) != 0;
  }

  /**
   * Gets the maximum number of concurrent peer-initiated bidirectional streams per QUIC connection.<br>
   * On the server this is the limit advertised to the clients. On the client it bounds the size of the
   * connection pool, since every pooled connection holds one stream for as long as it is in the pool
   * (see {@link QuicTripConnectionPool}).
   *
   * @return the maximum number of streams, always &ge; 1
   * @throws TripRuntimeException if the configured value is &lt; 1
   */
  public int getMaxStreams() {
    int maxStreams = getUriPars().getOrDefault("maxstreams", DEFAULT_MAX_STREAMS);
    if (maxStreams < 1) {
      throw new TripRuntimeException(
        "QUIC maxstreams must be >= 1, got " + maxStreams + " from URI " + getUri());
    }
    return maxStreams;
  }

  /**
   * Gets the flow control window per stream in bytes.<br>
   * A peer may send at most that many bytes on a stream before the receiving side has to grant further credits
   * (see RFC-9000, 4). It is configured on both ends: on the server it applies to the data a client sends,
   * i.e., to the size of the remote calls, and on the client to the size of the responses. It should be at
   * least as large as the largest call to be transferred without intermediate credit updates. The connection
   * window is a multiple of it, see {@link #CONNECTION_WINDOW_FACTOR}.
   *
   * @return the window in bytes
   * @throws TripRuntimeException if the configured window is smaller than {@link #MIN_STREAM_WINDOW}
   */
  public int getStreamWindow() {
    int streamWindow = getUriPars().getOrDefault("streamwindow", DEFAULT_STREAM_WINDOW);
    if (streamWindow < MIN_STREAM_WINDOW) {
      throw new TripRuntimeException(
        "QUIC stream window must be >= " + MIN_STREAM_WINDOW + " bytes, got " + streamWindow +
        " from URI " + getUri());
    }
    return streamWindow;
  }

  /**
   * Gets after how many consecutive probe timeouts without any acknowledgment a client migrates its QUIC
   * connection to a new source port.<br>
   * Some networks hash each flow onto one of several paths by its addresses and ports, and a flow that
   * lands on a path that stopped delivering stays stuck there, whereas a new source port puts it onto
   * another one. QUIC can move a connection without disturbing its streams (RFC-9000, 9).
   * <p>
   * On the server, only zero or not matters: {@code 0} refuses migrating clients, anything else (the
   * default) lets them migrate, see {@link #KWIK_SERVER_MIGRATION_PROPERTY}.
   *
   * @return the number of probe timeouts, 0 if the client never migrates or the server refuses migrations
   * @throws TripRuntimeException if the configured value is &lt; 0
   */
  public int getMigrationProbeTimeouts() {
    int probeTimeouts = getUriPars().getOrDefault("migrate", DEFAULT_MIGRATION_PROBE_TIMEOUTS);
    if (probeTimeouts < 0) {
      throw new TripRuntimeException(
        "QUIC migrate must be >= 0, got " + probeTimeouts + " from URI " + getUri());
    }
    return probeTimeouts;
  }

  /**
   * Tells KWIK's server whether it lets clients migrate.<br>
   * Sets {@link #KWIK_SERVER_MIGRATION_PROPERTY}, unless it was set explicitly, e.g. on the command line,
   * which always wins.
   *
   * @param enabled true to let clients migrate
   */
  private static synchronized void configureServerMigration(boolean enabled) {
    String explicit = System.getProperty(KWIK_SERVER_MIGRATION_PROPERTY);
    if (explicit != null && !migrationPropertySetByTransport) {
      if (Boolean.parseBoolean(explicit) != enabled) {
        LOGGER.info("{0}={1} set explicitly: overrides migrate", KWIK_SERVER_MIGRATION_PROPERTY, explicit);
      }
      return;
    }
    System.setProperty(KWIK_SERVER_MIGRATION_PROPERTY, Boolean.toString(enabled));
    migrationPropertySetByTransport = true;
  }

  /**
   * {@inheritDoc}
   * <p>
   * Overridden to shut down the KWIK server connector, which releases the UDP socket and
   * terminates the QUIC connections of all clients.
   * <p>
   * The connector is closed <em>before</em> the transport's thread pools are shut down, so that
   * no incoming stream is dispatched to a pool that is already gone. Closing it waits for the
   * client connections to terminate, which is why it happens outside the transport's monitor:
   * connection handlers still running must be able to invoke synchronized transport methods.
   */
  @Override
  public void close() {
    ServerConnector connector = stopAccepting();
    if (connector != null) {
      connector.close();
    }
    super.close();
  }

  /**
   * {@inheritDoc}
   * <p>
   * Overridden to close the KWIK server connector in a separate thread, if accepting.
   */
  @Override
  public void abort() {
    ServerConnector connector = stopAccepting();
    if (connector != null) {
      startAbortThread(connector::close);
    }
    super.abort();
  }

  /**
   * Detaches the KWIK server connector from this transport, the first step of {@link #close()}.
   * <p>
   * From then on {@link #accept()} fails. Since the connector is closed outside the transport's monitor and
   * the transport is marked closed only afterward, an {@code accept()} getting in between would otherwise
   * start a connector that nobody closes anymore.
   *
   * @return the connector to close, null if the transport was not accepting
   */
  protected synchronized ServerConnector stopAccepting() {
    closing = true;
    ServerConnector connector = serverConnector;
    serverConnector = null;
    accepting = false;
    return connector;
  }

  /**
   * Closes both halves of a QUIC stream.
   * <p>
   * Both are closed even if closing one of them fails, because a half-closed stream is never released
   * by the peer: it keeps one of the peer's stream slots occupied until the whole QUIC connection is gone.
   * The failures are reported combined, the first one carrying the others as suppressed exceptions.
   *
   * @param quicStream the stream to close
   * @throws IOException if closing one or both halves failed
   */
  public static void closeStream(QuicStream quicStream) throws IOException {
    IOException failure = null;
    try {
      quicStream.getOutputStream().close();
    }
    catch (IOException e) {
      failure = e;
    }
    try {
      quicStream.getInputStream().close();
    }
    catch (IOException e) {
      if (failure == null) {
        failure = e;
      }
      else if (e != failure) {    // addSuppressed rejects self-suppression
        failure.addSuppressed(e);
      }
    }
    if (failure != null) {
      throw failure;
    }
  }

  /**
   * Creates a TRIP stream for the given QUIC stream.
   *
   * @param dictionary the dictionary to use for serialization/deserialization
   * @param quicStream the QUIC stream
   * @return the TRIP stream
   */
  public TripStream createStream(Dictionary dictionary, QuicStream quicStream) {
    TripFactory factory = TripFactory.getInstance();
    return factory.createStream(dictionary,
                                factory.createSerializer(outputStream(quicStream)),
                                factory.createDeserializer(inputStream(quicStream)));
  }

  /**
   * Gets the stream to read a QUIC stream's data from.
   * <p>
   * Wrapped so that the interrupt status of the reading thread does not reach KWIK, which would otherwise
   * consume it &mdash; see {@link InterruptAgnosticStreams}.
   *
   * @param quicStream the QUIC stream
   * @return the input stream
   */
  protected InputStream inputStream(QuicStream quicStream) {
    return InterruptAgnosticStreams.wrap(quicStream.getInputStream());
  }

  /**
   * Gets the stream to write a QUIC stream's data to.
   * <p>
   * Wrapped so that the interrupt status of the writing thread does not reach KWIK, which would otherwise
   * fail a write that has to wait for room in the send buffer &mdash; see {@link InterruptAgnosticStreams}.
   *
   * @param quicStream the QUIC stream
   * @return the output stream
   */
  protected OutputStream outputStream(QuicStream quicStream) {
    return InterruptAgnosticStreams.wrap(quicStream.getOutputStream());
  }


  @Override
  protected AbstractConnectionPool createClientConnectionPool() {
    return new QuicTripConnectionPool(this, getClientDictionary());
  }

}
