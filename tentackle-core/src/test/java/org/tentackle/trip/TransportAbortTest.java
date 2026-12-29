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

import org.testng.annotations.AfterClass;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import org.tentackle.io.SslParameters;
import org.tentackle.io.TcpServerSocketFactory;
import org.tentackle.trip.transport.SslTransport;
import org.tentackle.trip.transport.TcpTransport;

import javax.net.ssl.SSLSocket;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotSame;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;
import static org.testng.Assert.fail;

/**
 * Tests {@link Transport#abort()}: it must return at once and make a thread blocked in a remote invocation fail,
 * whether the thread is blocked reading the response or writing the call to a peer that stopped reading.
 * Afterward, the {@link TransportManager} must hand out a new transport for the same endpoint.
 */
@SuppressWarnings({ "missing-explicit-ctor", "exports" })
public class TransportAbortTest {

  /** the longest abort() may take, although it should return immediately. */
  private static final long ABORT_MILLIS = 500;

  /** the longest the blocked invocation may take to fail after the abort. */
  private static final long FAIL_SECONDS = 5;

  /** the size of an argument that cannot be written to a peer that does not read. */
  private static final int HUGE_SIZE = 64 * 1024 * 1024;


  public interface BlockingService extends Remote {

    /**
     * Returns immediately.
     *
     * @return "pong"
     */
    String ping();

    /**
     * Blocks until released by the test.
     *
     * @return "released"
     */
    String block();

    /**
     * Receives an argument.
     *
     * @param data the data
     * @return the data's length
     */
    int receive(byte[] data);
  }

  public static class BlockingServiceImpl implements BlockingService {

    private final CountDownLatch entered;
    private final CountDownLatch release;

    public BlockingServiceImpl(CountDownLatch entered, CountDownLatch release) {
      this.entered = entered;
      this.release = release;
    }

    @Override
    public String ping() {
      return "pong";
    }

    @Override
    public String block() {
      entered.countDown();
      try {
        release.await();
      }
      catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
      }
      return "released";
    }

    @Override
    public int receive(byte[] data) {
      return data.length;
    }
  }


  private Path serverKeyStore;
  private Path clientTrustStore;

  private CountDownLatch entered;           // the server entered block()
  private CountDownLatch release;           // releases block() at the server
  private Transport server;                 // the TRIP server
  private ServerSocket deafServer;          // accepts connections but never reads, null if none
  private final List<Socket> deafSockets = new ArrayList<>();   // the connections accepted by the deaf server
  private int port;
  private Thread invoker;                   // the thread invoking the remote method


  @BeforeClass
  public void createStores() throws Exception {
    serverKeyStore = SslClientCertificateTest.generateKeyPair("server");
    clientTrustStore = SslClientCertificateTest.deriveTrustStore(serverKeyStore, "server");
  }

  @AfterClass(alwaysRun = true)
  public void deleteStores() throws Exception {
    for (Path path : new Path[] { serverKeyStore, clientTrustStore }) {
      if (path != null) {
        Files.deleteIfExists(path);
      }
    }
  }

  @AfterMethod(alwaysRun = true)
  void cleanup() throws IOException {
    if (release != null) {
      release.countDown();
    }
    if (server != null) {
      server.close();
      server = null;
    }
    if (deafServer != null) {
      deafServer.close();
      deafServer = null;
    }
    synchronized (deafSockets) {
      for (Socket socket : deafSockets) {
        socket.close();
      }
      deafSockets.clear();
    }
  }


  @DataProvider
  public Object[][] protocols() {
    return new Object[][] { { TcpTransport.PROTOCOL }, { SslTransport.PROTOCOL } };
  }


  /**
   * A thread blocked reading the response of a remote invocation fails when the transport is aborted,
   * and the transport manager hands out a new transport afterward.
   */
  @Test(dataProvider = "protocols", timeOut = 60000)
  void abortReleasesBlockedRead(String protocol) throws Exception {
    startServer(protocol);
    URI uri = clientUri(protocol);
    TransportManager manager = TransportManager.getInstance();
    Transport transport = manager.requestTransport(uri);
    BlockingService service = transport.lookup(BlockingService.class, "blocking");
    assertEquals(service.ping(), "pong");

    CompletableFuture<String> invocation = invokeInThread(service::block);
    assertTrue(entered.await(FAIL_SECONDS, TimeUnit.SECONDS), "remote method not entered");

    assertAbortReleases(transport, invocation);

    // the manager replaces the aborted transport
    Transport replacement = manager.requestTransport(uri);
    try {
      assertNotSame(replacement, transport);
      assertFalse(replacement.isClosed());
      assertEquals(replacement.lookup(BlockingService.class, "blocking").ping(), "pong");
      manager.releaseTransport(transport);    // harmless, although replaced meanwhile
    }
    finally {
      manager.releaseTransport(replacement);
    }
    assertTrue(replacement.isClosed());
  }

  /**
   * A thread blocked writing a remote invocation to a peer that stopped reading fails when the transport is aborted.
   * For SSL, this must not depend on the TLS shutdown, which waits for the thread holding the write lock.
   */
  @Test(dataProvider = "protocols", timeOut = 60000)
  void abortReleasesBlockedWrite(String protocol) throws Exception {
    startDeafServer(protocol);
    Transport transport = TripFactory.getInstance().createTransport(clientUri(protocol));
    try {
      // no lookup: the deaf server would never answer
      BlockingService service = TripFactory.getInstance().createRemoteProxy(UUID.randomUUID(), transport,
                                                                             BlockingService.class);
      byte[] huge = new byte[HUGE_SIZE];
      ThreadLocalRandom.current().nextBytes(huge);    // random: zeros would be serialized compactly
      CompletableFuture<Integer> invocation = invokeInThread(() -> service.receive(huge));
      awaitBlockedInSocketWrite(invocation);

      assertAbortReleases(transport, invocation);
    }
    finally {
      transport.close();
    }
  }


  private void assertAbortReleases(Transport transport, CompletableFuture<?> invocation) throws Exception {
    long start = System.nanoTime();
    transport.abort();
    long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    assertTrue(elapsedMillis < ABORT_MILLIS, "abort() took " + elapsedMillis + " ms");
    assertTrue(transport.isClosed());

    ExecutionException failure = expectThrows(ExecutionException.class,
                                              () -> invocation.get(FAIL_SECONDS, TimeUnit.SECONDS));
    assertTrue(failure.getCause() instanceof RuntimeException, "unexpected failure: " + failure.getCause());
    expectThrows(TripRuntimeException.class, transport::getConnection);
  }

  /**
   * Waits until the invoking thread is blocked writing to the socket.
   */
  private void awaitBlockedInSocketWrite(CompletableFuture<?> invocation) throws InterruptedException {
    long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(FAIL_SECONDS);
    while (System.currentTimeMillis() < deadline) {
      assertFalse(invocation.isDone(), "invocation completed although the peer does not read");
      for (StackTraceElement element : invoker.getStackTrace()) {
        if (element.getClassName().contains("NioSocketImpl") && element.getMethodName().contains("Write")) {
          return;
        }
      }
      Thread.sleep(50);
    }
    fail("invocation not blocked in a socket write");
  }

  private <T> CompletableFuture<T> invokeInThread(Supplier<T> invocation) {
    CompletableFuture<T> future = new CompletableFuture<>();
    Thread thread = new Thread(() -> {
      try {
        future.complete(invocation.get());
      }
      catch (Throwable t) {
        future.completeExceptionally(t);
      }
    }, "blocked invoker");
    thread.setDaemon(true);
    invoker = thread;
    thread.start();
    return future;
  }

  private void startServer(String protocol) throws Exception {
    port = freePort();
    URI uri = serverUri(protocol);
    entered = new CountDownLatch(1);
    release = new CountDownLatch(1);
    server = TripFactory.getInstance().createTransport(uri);
    server.accept();
    server.getRegistry().register(new BlockingServiceImpl(entered, release), "blocking");
  }

  /**
   * Starts a server that accepts connections, completes the TLS handshake if SSL, but never reads.
   */
  private void startDeafServer(String protocol) throws Exception {
    port = freePort();
    TcpServerSocketFactory factory = SslTransport.PROTOCOL.equals(protocol) ?
                                     new TcpServerSocketFactory(new SslParameters(serverUri(protocol))) :
                                     new TcpServerSocketFactory();
    deafServer = factory.createServerSocket(port, 50, InetAddress.getLoopbackAddress());
    ServerSocket serverSocket = deafServer;
    Thread acceptor = new Thread(() -> {
      try {
        while (!serverSocket.isClosed()) {
          Socket socket = serverSocket.accept();
          synchronized (deafSockets) {
            deafSockets.add(socket);
          }
          if (socket instanceof SSLSocket sslSocket) {
            sslSocket.startHandshake();
          }
        }
      }
      catch (IOException e) {
        // closed by cleanup()
      }
    }, "deaf server");
    acceptor.setDaemon(true);
    acceptor.start();
  }

  private URI serverUri(String protocol) throws Exception {
    String query = SslTransport.PROTOCOL.equals(protocol) ?
                   "?ksfile=" + SslClientCertificateTest.uriPath(serverKeyStore) +
                   "&kspass=" + SslClientCertificateTest.STORE_PASSWORD : "";
    return new URI(protocol + "://127.0.0.1:" + port + query);
  }

  private URI clientUri(String protocol) throws Exception {
    String query = SslTransport.PROTOCOL.equals(protocol) ?
                   "?tsfile=" + SslClientCertificateTest.uriPath(clientTrustStore) +
                   "&tspass=" + SslClientCertificateTest.STORE_PASSWORD + "&hostcheck=false" : "";
    return new URI(protocol + "://127.0.0.1:" + port + query);
  }

  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
      return socket.getLocalPort();
    }
  }

}
