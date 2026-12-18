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

import org.tentackle.log.LogThrottle;

import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Restricts what a server accepts from a client that is not authenticated yet.
 * <p>
 * Server-only TLS does not authenticate the client: anyone with a route to the server can talk
 * TRIP to it, even without a login. Until the application marks the client transport as
 * authenticated (see {@link org.tentackle.trip.transport.TransportClientInfo#authenticate()}),
 * a server with a policy installed (see {@link Transport#setPreAuthenticationPolicy(PreAuthenticationPolicy)}):
 * <ul>
 *   <li>resolves only the class names on the allowlist, checked <em>before</em> any class is loaded,</li>
 *   <li>limits the size of a message, the number of elements of arrays, collections and maps, and the nesting depth,</li>
 *   <li>refuses back-references to anything but immutable values, so that the received object graph is a tree,</li>
 *   <li>does not wait for dictionary entries the client never sent,</li>
 *   <li>serves only the registry and the remote objects registered by name,</li>
 *   <li>limits the number of unauthenticated connections and how long they may wait before sending their first or next message,</li>
 *   <li>limits the rate at which a host opens new connections.</li>
 * </ul>
 * Once authenticated, none of these restrictions applies anymore and the policy costs nothing.
 * <p>
 * The connection limits apply to all transports sharing the same policy instance.
 */
public interface PreAuthenticationPolicy {

  /**
   * Throttles the log messages about peers that are not authenticated.
   * <p>
   * Every rejected connection is logged: an invalid magic, a broken handshake, a policy violation, an evicted
   * or refused connection. Anybody who can reach the port can open connections as fast as the network allows,
   * so these messages could fill the disk. By default, at most 100 messages per minute are logged.
   * <p>
   * The limit is global, not per host, policy or transport: an attacker with many addresses would otherwise
   * multiply it. For the same reason, it must not be used with keys.
   */
  LogThrottle REJECTION_THROTTLE = new LogThrottle("unauthenticated peers", 100, 60000);


  /**
   * How violations are handled.
   */
  enum Mode {

    /** Violations are refused: the connection is closed. */
    ENFORCE,

    /** Violations are logged only, to find out what an application really needs before enforcing. */
    AUDIT

  }

  /**
   * The admission of a connection that is not authenticated yet.
   */
  interface Admission {

    /**
     * Notifies that a complete message was received and its call is about to be processed.<br>
     * Ends the deadline for the next message.
     */
    void messageReceived();

    /**
     * Notifies that the call of the last message received was processed.<br>
     * Starts the deadline for the next message.
     * A connection with a call in progress is evicted only if there is no other choice.
     */
    void callCompleted();

    /**
     * Releases the admission.<br>
     * Invoked when the connection is closed or the client is authenticated.
     */
    void release();

  }


  /**
   * Gets the mode.
   *
   * @return the mode
   */
  Mode getMode();

  /**
   * Returns whether violations are refused.
   *
   * @return true if {@link Mode#ENFORCE}, false if only logged
   */
  boolean isEnforcing();

  /**
   * Handles a violation.<br>
   * Throws a {@link TripPolicyViolationException} if enforcing, otherwise logs the violation.
   *
   * @param message the violation
   * @throws TripPolicyViolationException if enforcing
   */
  void violation(String message);

  /**
   * Returns whether an unauthenticated client may send an object of the given class.
   * <p>
   * The name is checked as received, i.e. before it is resolved to a class.
   *
   * @param className the class name as sent over the wire
   * @return true if allowed
   * @see org.tentackle.reflect.ReflectionHelper#getSerializableClassName(Class)
   */
  boolean isClassAllowed(String className);

  /**
   * Returns whether an unauthenticated client may invoke the given remote object.
   *
   * @param registry the registry of the transport
   * @param remoteId the ID of the remote object
   * @return true if allowed
   */
  boolean isDelegateAllowed(Registry registry, UUID remoteId);

  /**
   * Gets the maximum number of bytes of a single message.
   *
   * @return the maximum size, 0 if unlimited
   */
  int getMaxMessageSize();

  /**
   * Gets the maximum number of elements of an array, collection or map.
   *
   * @return the maximum number of elements, 0 if unlimited
   */
  int getMaxElements();

  /**
   * Gets the maximum number of bytes allocated ahead of their data per message, such as for arrays.<br>
   * Unlike {@link #getMaxElements()}, this limits the total of all arrays of a message.
   *
   * @return the maximum number of bytes, 0 if unlimited
   * @see TripStream#checkAllocation(long)
   */
  long getMaxAllocation();

  /**
   * Gets the maximum nesting depth of objects, arrays, collections and maps.
   *
   * @return the maximum depth, 0 if unlimited
   */
  int getMaxDepth();

  /**
   * Gets the maximum number of messages a connection may send before the client is authenticated.
   *
   * @return the maximum number of messages, 0 if unlimited
   */
  int getMaxMessages();

  /**
   * Gets the time to wait for a dictionary entry referenced by an ordinal not received yet.
   *
   * @return the wait time in milliseconds
   */
  long getDictionaryWaitTime();

  /**
   * Admits a new connection.<br>
   * Invoked before anything is read from the connection.
   *
   * @param host the client's host, null if unknown
   * @param closer closes the connection, invoked to evict it or when its next message is overdue
   * @param authenticated tells whether the client got authenticated meanwhile
   * @return the admission, null if the connection is refused
   */
  Admission admit(String host, Runnable closer, BooleanSupplier authenticated);

}
