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

package org.tentackle.trip;

import org.tentackle.trip.remote.RemoteCall;
import org.tentackle.trip.transport.TransportClientInfo;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;

/**
 * The transport layer.
 * <p>
 * Transports are used to send and receive serialized objects. Each transport is uniquely identified
 * by its id (UUID). Multiple transports can point to the same remote endpoint URI. A server accepts connections
 * on its transport from different clients, while each client has its own transport per server endpoint.
 * For outgoing connections, the transport provides a dictionary and a connection pool that is dynamically sized
 * and contains at least one connection.
 * For incoming connections, the transport provides a separate dictionary per client transport ID
 * so that all connections from the same client use the same dictionary.
 * <p>
 * Clients use the method {@link #getConnection()} to get a connection from the pool. When the
 * connection is no longer needed, the method {@link #putConnection(Connection)} must be invoked.
 * This typically happens when the response from a remote call was received.
 * <p>
 * Servers use the method {@link #accept()} to accept connections from clients.
 * For each accepted connection a handler (i.e., the consumer of the connection) is invoked
 * on a separate virtual thread. The virtual threads receive remote calls and dispatch them to
 * threads from a regular thread pool (not virtual threads). Each call is processed
 * by such a thread, which sends the result back to the client and returns to the pool.
 * <p>
 * Creating a transport object does not start any threads, nor does it connect to the remote endpoint.
 * This will happen when the first connection is requested, either by {@link #getConnection()} (client side) or
 * {@link #accept()} (server side).
 * <p>
 * It is not allowed to use the same transport for both server and client at the same time.
 */
public interface Transport {

  /**
   * Gets the URI of this transport.
   *
   * @return the transport URI
   */
  URI getUri();

  /**
   * Gets the transport key.<br>
   * Although transports are created using a URI, they are unique
   * by their TransportKey, i.e., scheme, host, and port, since the URI-path is maintained by the
   * transport's registry and the query parameters configure the transport.
   *
   * @return the transport key
   */
  TransportKey getTransportKey();

  /**
   * Gets the unique ID of this transport.
   *
   * @return the transport ID
   */
  UUID getId();

  /**
   * Gets a free connection from the pool.<br>
   * Puts the transport into client mode.
   *
   * @return the connection
   * @throws TripRuntimeException if the transport is closed or in server mode
   */
  Connection getConnection();

  /**
   * Returns a connection to the pool.
   *
   * @param connection the connection
   */
  void putConnection(Connection connection);

  /**
   * Accepts connections from clients.<br>
   * Puts the transport into server mode.
   *
   * @throws TripRuntimeException if the transport is closed, in client mode or already accepting
   */
  void accept();

  /**
   * Returns true if this transport is accepting connections.
   *
   * @return true if accepting, false otherwise
   */
  boolean isAccepting();

  /**
   * Gets the dictionary for client transport.
   *
   * @return the dictionary, null if not in client mode yet
   */
  Dictionary getClientDictionary();

  /**
   * Gets the dictionary for the server transport per client.
   * <p>
   * A dictionary lives as long as at least one connection of its client transport is open and is
   * garbage collected afterward. Since a client keeps its own dictionary for the lifetime of its
   * transport, a new dictionary may only be created for a client that does not hold any entry yet.
   * A client whose dictionary is populated while this side has none would send ordinals this side
   * never learned, so it is rejected and must establish a new transport. This also covers a client
   * outliving a restart of the server.
   *
   * @param id the client's transport UUID
   * @param clientDictionaryEmpty true if the client's dictionary is still empty, as told by the
   *        connection handshake
   * @return the dictionary; null if the client transport is stale and must be re-established
   */
  Dictionary getServerDictionary(UUID id, boolean clientDictionaryEmpty);

  /**
   * Gets the server's registry.
   *
   * @return the registry
   */
  Registry getRegistry();

  /**
   * Sets the policy restricting clients that are not authenticated yet.<br>
   * Server transports only.
   * <p>
   * Without a policy, a server accepts everything from every client, as before.
   *
   * @param policy the policy, null for none
   * @see org.tentackle.trip.transport.TransportClientInfo#authenticate()
   */
  void setPreAuthenticationPolicy(PreAuthenticationPolicy policy);

  /**
   * Gets the policy restricting clients that are not authenticated yet.
   *
   * @return the policy, null if none
   */
  PreAuthenticationPolicy getPreAuthenticationPolicy();

  /**
   * Gets the client's remote lookup for the remote registry.
   *
   * @return the remote lookup
   */
  RemoteLookup getRemoteLookup();

  /**
   * Looks up a remote object by its name.
   *
   * @param clazz the interface of the remote object
   * @param name the symbolic name of the remote object
   * @return the remote object, never null
   * @param <T> the type of the remote object
   * @throws TripRuntimeException if the class is not a remote interface or there is no such remote object
   */
  <T> T lookup(Class<T> clazz, String name);

  /**
   * Gets the virtual thread pool for reading the calls from incoming connections.
   *
   * @return the thread pool
   */
  ExecutorService getConnectionThreadPool();

  /**
   * Creates a connection handler for the given streams.<br>
   * The connection does not provide any peer certificates.
   *
   * @param connectionName the name of the connection
   * @param inputStream the input stream
   * @param outputStream the output stream
   * @return the connection handler
   */
  default Runnable createConnectionHandler(String connectionName, InputStream inputStream, OutputStream outputStream) {
    return createConnectionHandler(connectionName, inputStream, outputStream, List::of);
  }

  /**
   * Creates a connection handler for the given streams and the certificates the peer presented.
   * <p>
   * The certificates are those the TLS layer of the transport has verified, i.e. the client certificate chain
   * of a mutually authenticated connection. They are provided lazily, since the TLS handshake of a TCP
   * connection takes place on the first read, which is done by the handler. The handler asks for them only
   * after it has received the connection request, when the handshake is complete.
   * See {@link TransportClientInfo#peerCertificates()}.
   *
   * @param connectionName the name of the connection
   * @param inputStream the input stream
   * @param outputStream the output stream
   * @param peerCertificates supplies the verified certificate chain of the peer, leaf first, empty if none
   * @return the connection handler
   */
  Runnable createConnectionHandler(String connectionName, InputStream inputStream, OutputStream outputStream,
                                   Supplier<List<X509Certificate>> peerCertificates);

  /**
   * Gets the server's call handling thread pool.
   *
   * @return the thread pool
   */
  ExecutorService getCallThreadPool();

  /**
   * Creates a call handler for the given remote call.
   *
   * @param stream the trip stream
   * @param clientInfo the client connection info
   * @param remoteCall the remote call
   * @return the call handler
   */
  Runnable createCallHandler(TripStream stream, TransportClientInfo clientInfo, RemoteCall remoteCall);

  /**
   * Closes this transport.
   */
  void close();

  /**
   * Aborts this transport.
   * <p>
   * Closes the transport and {@linkplain Connection#abort() aborts} all its connections, including those
   * currently in use, without waiting for them. A thread blocked in a remote invocation over this transport
   * fails with an exception. This method never blocks, which allows a supervisor to kill a hung thread,
   * for example from {@link org.tentackle.daemon.Killable#kill()}.
   * <p>
   * As with {@link #close()}, the transport cannot be used anymore. The {@link TransportManager} creates
   * a new transport for the same endpoint on the next request.
   * <p>
   * Notice that a remote invocation running at the server side is not affected: it will complete, but its
   * result is lost.
   */
  void abort();

  /**
   * Returns true if this transport is closed.
   *
   * @return true if closed, false otherwise
   */
  boolean isClosed();

}
