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

package org.tentackle.trip.transport;

import org.tentackle.log.Logger;
import org.tentackle.trip.Dictionary;
import org.tentackle.trip.TripRuntimeException;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.net.Socket;

/**
 * TCP connection.
 */
public class TcpConnection extends AbstractConnection {

  private static final Logger LOGGER = Logger.get(TcpConnection.class);

  private final Socket socket;
  private final Socket plainSocket;

  /**
   * Creates a new TCP connection.
   *
   * @param transport the transport associated with this connection
   * @param dictionary the dictionary associated with this connection
   * @param socket the open socket associated with this connection
   */
  public TcpConnection(TcpTransport transport, Dictionary dictionary, Socket socket) {
    this(transport, dictionary, socket, socket instanceof SSLSocket ? null : socket);
  }

  /**
   * Creates a new TCP connection with access to the plain TCP socket.
   *
   * @param transport the transport associated with this connection
   * @param dictionary the dictionary associated with this connection
   * @param socket the open socket associated with this connection
   * @param plainSocket the plain TCP socket underneath, the same as {@code socket} unless an SSL socket
   *                    was layered over it, null if not accessible
   */
  public TcpConnection(TcpTransport transport, Dictionary dictionary, Socket socket, Socket plainSocket) {
    super(transport, transport.createStream(dictionary, socket));
    this.socket = socket;
    this.plainSocket = plainSocket;
  }

  @Override
  public boolean isOpen() {
    return !socket.isClosed() && (plainSocket == null || !plainSocket.isClosed());
  }

  @Override
  public void close() {
    try {
      socket.close();
    }
    catch (IOException e) {
      throw new TripRuntimeException("closing " + socket + " failed", e);
    }
  }

  /**
   * {@inheritDoc}
   * <p>
   * Closes the plain TCP socket with a linger time of 0, which resets the TCP connection and discards
   * unsent data. For an SSL connection, this skips the TLS shutdown, which sends a {@code close_notify}
   * alert and may block, for example, while a thread is blocked writing to the socket.
   * If the plain socket is not accessible, the socket is closed regularly.
   */
  @Override
  public void abort() {
    Socket socketToClose = plainSocket != null ? plainSocket : socket;
    try {
      socketToClose.setSoLinger(true, 0);
    }
    catch (IOException e) {
      // closed already or reset by the peer: closing below is all that matters
      LOGGER.fine("cannot disable lingering for " + socketToClose + ": " + e.getMessage());
    }
    try {
      socketToClose.close();
    }
    catch (IOException e) {
      throw new TripRuntimeException("aborting " + socket + " failed", e);
    }
  }

  @Override
  public String toString() {
    return socket.toString();
  }

}
