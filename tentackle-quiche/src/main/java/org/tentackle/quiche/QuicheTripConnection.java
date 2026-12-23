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

package org.tentackle.quiche;

import org.tentackle.log.Logger;
import org.tentackle.quiche.engine.QuicheConnection;
import org.tentackle.quiche.engine.QuicheStream;
import org.tentackle.trip.Dictionary;
import org.tentackle.trip.TripRuntimeException;
import org.tentackle.trip.transport.AbstractConnection;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A pooled TRIP connection on a single bidirectional QUIC stream.
 * <p>
 * While it is lent from the pool, i.e., while a call is in flight on it, the connection holds a lease on
 * the QUIC connection, see {@link QuicheConnection#acquire()}.
 */
public class QuicheTripConnection extends AbstractConnection {

  private static final Logger LOGGER = Logger.get(QuicheTripConnection.class);

  /**
   * The application error code sent to the peer when the stream is aborted.
   */
  private static final long ABORT_ERROR_CODE = 0;

  private final QuicheConnection quicConnection;
  private final QuicheStream quicStream;
  private final AtomicBoolean leased;
  private volatile boolean closed;    // volatile: closed by the pool's closing thread, read by the pool

  /**
   * Creates a TRIP connection on a QUIC stream.
   * <p>
   * Notice: the constructor sends the TRIP preamble, so it may well fail. The stream is only owned by the
   * connection once the constructor returned; until then, closing it is up to the caller.
   *
   * @param transport the transport associated with this connection
   * @param dictionary the dictionary associated with this connection
   * @param quicStream the QUIC stream associated with this connection
   */
  QuicheTripConnection(QuicheTripTransport transport, Dictionary dictionary, QuicheStream quicStream) {
    super(transport, transport.createStream(dictionary, quicStream));
    this.quicConnection = quicStream.getConnection();
    this.quicStream = quicStream;
    leased = new AtomicBoolean();
  }

  @Override
  public boolean isOpen() {
    // The QUIC connection may be terminated without the stream being closed explicitly, for example,
    // by the max idle timeout of either peer. Such a stream is unusable, and the pool must not hand it out.
    return !closed && quicConnection.isConnected();
  }

  /**
   * Takes a lease on the QUIC connection when the connection is lent from the pool.
   *
   * @return true if leased, false if the QUIC connection has been given up on meanwhile
   */
  boolean lease() {
    if (quicConnection.acquire()) {
      leased.set(true);
      return true;
    }
    return false;
  }

  /**
   * Releases the lease when the connection is returned to the pool.
   * <p>
   * Releases only once, even if the connection is returned more than once.
   */
  void unlease() {
    if (leased.compareAndSet(true, false)) {
      quicConnection.release();
    }
  }

  @Override
  public void close() {
    closed = true;    // even if closing the streams fails: the connection must not be used anymore
    try {
      QuicheTripTransport.closeStream(quicStream);
    }
    catch (IOException e) {
      throw new TripRuntimeException("closing " + quicStream + " failed", e);
    }
  }

  /**
   * {@inheritDoc}
   * <p>
   * Resets both halves of the stream instead of closing them orderly, which may have to wait for
   * flow control. What reliably releases a thread blocked on the stream is closing the whole QUIC
   * connection, which the pool does when it is aborted.
   */
  @Override
  public void abort() {
    closed = true;
    try {
      quicStream.abortReading(ABORT_ERROR_CODE);
    }
    catch (RuntimeException e) {
      LOGGER.fine("aborting the input of " + quicStream + " failed: " + e.getMessage());
    }
    try {
      quicStream.resetStream(ABORT_ERROR_CODE);
    }
    catch (RuntimeException e) {
      LOGGER.fine("resetting the output of " + quicStream + " failed: " + e.getMessage());
    }
  }

  @Override
  public String toString() {
    return quicStream.toString();
  }

}
