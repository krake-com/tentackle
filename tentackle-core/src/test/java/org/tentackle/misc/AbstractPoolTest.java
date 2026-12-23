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

package org.tentackle.misc;

import org.testng.annotations.Test;

import org.tentackle.common.TentackleRuntimeException;
import org.tentackle.log.Logger;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNotSame;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

/**
 * Tests for {@link AbstractPool}.
 */
@SuppressWarnings("missing-explicit-ctor")
public class AbstractPoolTest {

  /** generous upper bound for the tests that must not hang. */
  private static final long AWAIT_TIMEOUT = 30000;

  /** shutdown timeout used to detect a blocking shutdown(). */
  private static final long SHUTDOWN_TIMEOUT = 4000;


  @Test
  public void lendsAndReturnsTheSameResource() {
    TestPool pool = new TestPool();
    TestResource first = pool.get();
    pool.put(first);
    assertSame(pool.get(), first);
    assertEquals(pool.getCreatedCount(), 1);
  }

  /**
   * A pooled resource may die while sitting unused in the pool, without the pool being notified:
   * the peer closed it, a protocol-level idle timeout struck, the network went away, ...
   * Such a resource must be dropped and replaced instead of being handed out.
   */
  @Test
  public void replacesResourcesThatDiedWhileUnused() {
    TestPool pool = new TestPool();
    TestResource first = pool.get();
    pool.put(first);

    first.open = false;   // died silently while sitting in the pool

    TestResource second = pool.get();
    assertNotSame(second, first);
    assertTrue(second.isOpen());
    assertEquals(pool.getCreatedCount(), 2);
    assertEquals(first.getPoolId(), -1);    // removed from the pool
  }

  /**
   * All pooled resources may die at once, for example because they are multiplexed
   * over a single physical connection.
   */
  @Test
  public void replacesAllResourcesThatDiedWhileUnused() {
    TestPool pool = new TestPool();
    TestResource first = pool.get();
    TestResource second = pool.get();
    assertNotSame(first, second);
    pool.put(first);
    pool.put(second);

    first.open = false;
    second.open = false;

    TestResource third = pool.get();
    assertTrue(third.isOpen());
    assertNotSame(third, first);
    assertNotSame(third, second);
    assertEquals(pool.getCreatedCount(), 3);
  }

  /**
   * Resources that cannot be created in an open state must not make {@code get()} loop forever.
   */
  @Test
  public void givesUpIfResourcesAreNeverOpen() {
    TestPool pool = new TestPool();
    pool.createOpen = false;
    TentackleRuntimeException exception = expectThrows(TentackleRuntimeException.class, pool::get);
    assertTrue(exception.getMessage().contains("no usable resource"), exception.getMessage());
  }


  /**
   * A pool with a negative minimum size shuts down when empty. Once {@code monitor()} has decided so,
   * no resource must be lent anymore, since {@code shutdown()} would close it under the borrower's hands.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void monitorShutdownDoesNotRaceWithGet() throws Exception {
    CountDownLatch inShutdown = new CountDownLatch(1);
    CountDownLatch proceed = new CountDownLatch(1);
    TestPool pool = new TestPool("auto shutdown pool", 0, -1) {
      @Override
      public void shutdown() {
        inShutdown.countDown();
        try {
          proceed.await();
        }
        catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
        }
        super.shutdown();
      }
    };

    Thread monitorThread = new Thread(pool::monitor);
    monitorThread.start();
    inShutdown.await();     // the empty pool is about to be shut down

    assertTrue(pool.isShutdown());
    expectThrows(TentackleRuntimeException.class, pool::get);
    assertEquals(pool.getCreatedCount(), 0, "no resource must be created for a pool being shut down");

    proceed.countDown();
    monitorThread.join(AWAIT_TIMEOUT);
    assertTrue(pool.isShutdown());
  }


  /**
   * {@code monitor()} replaces the resources that died while unused, up to the minimum size.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void monitorRestoresTheMinimumSize() {
    TestPool pool = new TestPool();
    TestResource resource = pool.get();
    pool.put(resource);
    resource.open = false;   // died silently while sitting in the pool

    pool.monitor();

    assertEquals(pool.getSize(), 1);
    assertEquals(pool.getCreatedCount(), 2);
  }

  /**
   * {@link AbstractPool#restoreMinimumSize} may be overridden by pools that cannot create a resource
   * without blocking the shared {@link PoolTimeoutThread} for long. The pool then stays below its
   * minimum size until a resource is requested.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void monitorLeavesRestoringTheMinimumSizeToThePool() {
    TestPool pool = new TestPool();
    TestResource resource = pool.get();
    pool.put(resource);
    resource.open = false;
    pool.restoringMinimumSize = false;

    pool.monitor();

    assertEquals(pool.getSize(), 0, "the dead resource was not removed");
    assertEquals(pool.getCreatedCount(), 1, "the minimum size was restored nevertheless");

    assertTrue(pool.get().isOpen());    // created on demand
    assertEquals(pool.getCreatedCount(), 2);
  }

  /**
   * {@link AbstractPool#isSlotRemovable} may be overridden to veto the removal of a slot.
   * Such a slot must be skipped: {@code monitor()} runs in the shared {@link PoolTimeoutThread}
   * and holds the pool's monitor, so looping on it would block the pool forever.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void monitorSkipsSlotsThatMustNotBeRemoved() {
    TestPool pool = new TestPool();
    TestResource resource = pool.get();
    pool.put(resource);           // sits in the pool's unused list now
    pool.slotsRemovable = false;  // the application vetoes removal

    pool.monitor();

    assertSame(pool.get(), resource, "vetoed slot must be kept in the pool");
  }


  /**
   * Interrupting the shared pool timeout thread must not stop it from sleeping.
   * Restoring the interrupt flag would make every subsequent sleep() throw at once,
   * turning the thread into a busy loop over all registered pools.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void interruptDoesNotMakeTheTimeoutThreadSpin() throws InterruptedException {
    TestPool pool = new TestPool("spin detection pool");
    pool.put(pool.get());     // first get() registers the pool with the timeout thread

    Thread timeoutThread = findPoolTimeoutThread();
    assertNotNull(timeoutThread, "pool timeout thread not started");

    timeoutThread.interrupt();

    int before = pool.monitorCount.get();
    Thread.sleep(500);
    int spins = pool.monitorCount.get() - before;

    // a sleeping thread monitors at most once in 500ms (the interval is 10s),
    // a spinning one does so thousands of times
    assertTrue(spins <= 5, "timeout thread is spinning: " + spins + " monitor() calls within 500ms");
  }


  /**
   * Closing a resource may well need the pool again. {@code shutdown()} must therefore not hold
   * the pool's monitor while waiting for the resources to be closed: the wait would block until
   * the timeout struck and leave the resource unclosed - and it would stall the shared
   * {@link PoolTimeoutThread}, which invokes this via {@code monitor()} for all pools.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void shutdownDoesNotBlockResourcesNeedingThePool() {
    TestPool pool = new TestPool("reentrant close pool");
    pool.setShutdownTimeout(SHUTDOWN_TIMEOUT);
    TestResource resource = pool.get();
    pool.put(resource);
    pool.reenterOnClose = true;

    long started = System.currentTimeMillis();
    pool.shutdown();
    long elapsed = System.currentTimeMillis() - started;

    assertTrue(pool.isShutdown());
    assertFalse(resource.isOpen(), "resource was not closed");
    assertTrue(elapsed < SHUTDOWN_TIMEOUT / 4,
               "shutdown() blocked the closing resource for " + elapsed + "ms");
  }


  /**
   * Pools are not required to have unique names, so the monitoring must not be keyed by name:
   * a colliding registration would silently drop a pool from the monitoring altogether.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void poolsWithTheSameNameAreBothMonitored() {
    TestPool first = new TestPool("same name pool");
    TestPool second = new TestPool("same name pool");
    first.put(first.get());     // the first get() registers with the timeout thread
    second.put(second.get());

    Thread timeoutThread = findPoolTimeoutThread();
    assertNotNull(timeoutThread, "pool timeout thread not started");

    // wake it up rather than waiting for its (10s) interval to elapse
    long deadline = System.currentTimeMillis() + AWAIT_TIMEOUT / 2;
    while ((first.monitorCount.get() == 0 || second.monitorCount.get() == 0)
           && System.currentTimeMillis() < deadline) {
      timeoutThread.interrupt();
    }

    assertTrue(first.monitorCount.get() > 0, "the first pool was never monitored");
    assertTrue(second.monitorCount.get() > 0, "the second pool was never monitored");
  }


  /**
   * {@link AbstractPool#getSlotCountPerThread()} groups lent slots by the lending thread.
   */
  @Test
  public void getSlotCountPerThreadCountsLentSlotsByThread() {
    TestPool pool = new TestPool();
    pool.get();
    pool.get();   // second lease enlarges the pool by incrementSize=1

    List<Map.Entry<String, Integer>> slotCounts = pool.getSlotCountPerThread();

    assertEquals(slotCounts.size(), 1, "both slots were lent by the same (current) thread");
    Map.Entry<String, Integer> entry = slotCounts.get(0);
    assertTrue(entry.getKey().contains(Thread.currentThread().getName()), entry.getKey());
    assertEquals(entry.getValue().intValue(), 2);
  }

  /**
   * {@link AbstractPool#getSlotCountPerThread()} sorts by slot count, highest first.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void getSlotCountPerThreadSortsHighestCountFirst() throws InterruptedException {
    TestPool pool = new TestPool();
    pool.get();   // 1 slot lent by the current (main test) thread

    CountDownLatch leased = new CountDownLatch(1);
    CountDownLatch releaseLease = new CountDownLatch(1);
    Thread background = new Thread(() -> {
      pool.get();
      pool.get();   // 2 slots lent by the background thread
      leased.countDown();
      try {
        releaseLease.await();
      }
      catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
      }
    }, "background-lease-thread");
    background.start();
    leased.await();

    try {
      List<Map.Entry<String, Integer>> slotCounts = pool.getSlotCountPerThread();

      assertEquals(slotCounts.size(), 2, "one entry per lending thread");
      assertEquals(slotCounts.get(0).getValue().intValue(), 2, "background thread leased the most slots");
      assertTrue(slotCounts.get(0).getKey().contains("background-lease-thread"), slotCounts.get(0).getKey());
      assertEquals(slotCounts.get(1).getValue().intValue(), 1);
      assertTrue(slotCounts.get(1).getKey().contains(Thread.currentThread().getName()), slotCounts.get(1).getKey());
    }
    finally {
      releaseLease.countDown();
      background.join(AWAIT_TIMEOUT);
    }
  }

  /**
   * {@link AbstractPool#getSlotCountPerThread()} counts lent slots only, not the ones sitting in the pool.
   */
  @Test
  public void getSlotCountPerThreadIgnoresReturnedSlots() {
    TestPool pool = new TestPool();
    TestResource first = pool.get();
    pool.get();
    pool.put(first);

    List<Map.Entry<String, Integer>> slotCounts = pool.getSlotCountPerThread();

    assertEquals(slotCounts.size(), 1, "returned slots must not be counted");
    assertNotNull(slotCounts.get(0).getKey());
    assertEquals(slotCounts.get(0).getValue().intValue(), 1);
  }

  /**
   * {@link AbstractPool#getSlotCountPerThread()} must not fail on a pool that is shut down.
   */
  @Test
  public void getSlotCountPerThreadIsEmptyAfterShutdown() {
    TestPool pool = new TestPool();
    pool.get();
    pool.shutdown();

    assertTrue(pool.getSlotCountPerThread().isEmpty());
  }

  /**
   * Pool exhaustion is a resource leak candidate, so it must log which threads hold the slots.
   */
  @Test
  public void exhaustingThePoolLogsSlotCountPerThread() {
    TestPool pool = new TestPool("exhausted pool", 1);   // maximum size 1
    pool.get();   // the only slot the pool is allowed to create

    TentackleRuntimeException exception = expectThrows(TentackleRuntimeException.class, pool::get);

    assertTrue(exception.getMessage().contains("max. pool size"), exception.getMessage());
    assertEquals(pool.logSlotCountPerThreadInvocations.get(), 1);
  }


  /**
   * Finds the shared pool timeout thread.
   *
   * @return the thread, null if not running
   */
  private static Thread findPoolTimeoutThread() {
    for (Thread thread : Thread.getAllStackTraces().keySet()) {
      if (thread.getName().startsWith("Pool Timeout Thread")) {
        return thread;
      }
    }
    return null;
  }


  // -------------------------- concurrent slot creation -----------------------

  /**
   * While a new resource is opened, other threads must still be able to return and get resources.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void concurrentCreationDoesNotBlockGetAndPut() throws Exception {
    ConcurrentTestPool pool = new ConcurrentTestPool("concurrent pool", 0);
    TestResource first = pool.get();      // initial slot, created with the monitor held
    pool.armed = true;

    CompletableFuture<TestResource> creator = CompletableFuture.supplyAsync(pool::get);
    assertTrue(pool.creating.await(AWAIT_TIMEOUT, TimeUnit.MILLISECONDS));

    // the creator waits in createSlot: the pool must still be usable
    pool.put(first);
    assertSame(pool.get(), first);
    assertEquals(pool.getSize(), 2);       // the reserved slot counts

    pool.release.countDown();
    TestResource second = creator.get(AWAIT_TIMEOUT, TimeUnit.MILLISECONDS);
    assertNotSame(second, first);
    assertTrue(second.isOpen());
    assertEquals(second.getPoolId(), 2);
    assertEquals(pool.getSize(), 2);
    assertEquals(pool.created.size(), 2);

    pool.put(second);
    pool.put(first);
    assertEquals(pool.getSize(), 2);
    pool.shutdown();
  }

  /**
   * The slot reserved for a resource whose creation failed must be released.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void failedConcurrentCreationReleasesTheSlot() {
    ConcurrentTestPool pool = new ConcurrentTestPool("failing pool", 2);
    TestResource first = pool.get();
    pool.armed = true;
    pool.release.countDown();
    pool.failure = new TentackleRuntimeException("cannot connect");

    TentackleRuntimeException exception = expectThrows(TentackleRuntimeException.class, pool::get);
    assertEquals(exception.getMessage(), "cannot connect");
    assertEquals(pool.getSize(), 1);

    // the slot is free again: the maximum size of 2 is not reached yet
    pool.failure = null;
    TestResource second = pool.get();
    assertNotSame(second, first);
    assertEquals(pool.getSize(), 2);
    pool.shutdown();
  }

  /**
   * A resource created while the pool was shut down must be closed and not lent.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void shutdownDuringConcurrentCreationClosesTheNewResource() throws Exception {
    ConcurrentTestPool pool = new ConcurrentTestPool("shutdown pool", 0);
    pool.get();
    pool.armed = true;

    CompletableFuture<TestResource> creator = CompletableFuture.supplyAsync(pool::get);
    assertTrue(pool.creating.await(AWAIT_TIMEOUT, TimeUnit.MILLISECONDS));
    pool.shutdown();
    pool.release.countDown();

    ExecutionException exception = expectThrows(ExecutionException.class,
                                                () -> creator.get(AWAIT_TIMEOUT, TimeUnit.MILLISECONDS));
    assertTrue(exception.getCause().getMessage().contains("shut down"), exception.getCause().getMessage());
    TestResource orphan = pool.created.getLast();
    long deadline = System.currentTimeMillis() + AWAIT_TIMEOUT;
    while (orphan.isOpen() && System.currentTimeMillis() < deadline) {
      Thread.onSpinWait();    // closed asynchronously
    }
    assertFalse(orphan.isOpen(), "resource created during shutdown was not closed");
  }

  /**
   * Slots reserved for resources being created count against the maximum pool size.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void reservedSlotsCountAgainstTheMaximumSize() throws Exception {
    ConcurrentTestPool pool = new ConcurrentTestPool("max pool", 2);
    pool.get();
    pool.armed = true;

    CompletableFuture<TestResource> creator = CompletableFuture.supplyAsync(pool::get);
    assertTrue(pool.creating.await(AWAIT_TIMEOUT, TimeUnit.MILLISECONDS));

    TentackleRuntimeException exception = expectThrows(TentackleRuntimeException.class, pool::get);
    assertTrue(exception.getMessage().contains("max. pool size"), exception.getMessage());

    pool.release.countDown();
    assertNotNull(creator.get(AWAIT_TIMEOUT, TimeUnit.MILLISECONDS));
    pool.shutdown();
  }

  /**
   * With an increment size greater than one, a pool at its maximum size must still use its free slots.
   */
  @Test
  public void usesFreeSlotsAtMaximumSize() {
    TestPool pool = new TestPool("increment pool", 1, 2, 1, 2);
    TestResource first = pool.get();
    TestResource second = pool.get();
    assertEquals(pool.getSize(), 2);
    second.open = false;
    pool.put(second);                     // closed: removed, its slot becomes free
    assertEquals(pool.getSize(), 1);

    TestResource third = pool.get();      // used to fail with "max. pool size reached"
    assertNotSame(third, first);
    assertEquals(pool.getSize(), 2);
  }


  /**
   * {@code abort()} closes all resources hard, the lent ones included, and must not wait for them:
   * it is invoked to release threads blocked on a resource, whose closing may hang as well.
   * A resource is aborted even if it reports itself closed already, since a hanging regular close may
   * have marked it closed.
   */
  @Test(timeOut = AWAIT_TIMEOUT)
  public void abortClosesAllResourcesHardWithoutWaiting() throws InterruptedException {
    TestPool pool = new TestPool("abort pool");
    TestResource lent = pool.get();
    TestResource unused = pool.get();
    pool.put(unused);
    unused.open = false;    // as if a regular close hung after marking it closed

    CountDownLatch release = new CountDownLatch(1);
    pool.closeRelease = release;    // aborting hangs until released

    long start = System.nanoTime();
    pool.abort();
    long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    assertTrue(elapsedMillis < SHUTDOWN_TIMEOUT / 4, "abort() waited " + elapsedMillis + " ms for the resources");
    assertTrue(pool.isShutdown());
    assertEquals(lent.getPoolId(), -1);
    assertEquals(unused.getPoolId(), -1);
    assertFalse(lent.aborted, "aborted although still hanging");

    release.countDown();
    long deadline = System.currentTimeMillis() + SHUTDOWN_TIMEOUT;
    while ((!lent.aborted || !unused.aborted) && System.currentTimeMillis() < deadline) {
      Thread.sleep(10);
    }
    assertTrue(lent.aborted, "lent resource not aborted");
    assertTrue(unused.aborted, "unused resource not aborted");
    assertFalse(lent.closed, "lent resource closed instead of aborted");
    assertFalse(unused.closed, "unused resource closed instead of aborted");

    expectThrows(TentackleRuntimeException.class, pool::abort);
  }


  /**
   * A minimal poolable for testing.
   */
  private static class TestResource implements Poolable<TestResource> {

    private final int serial;
    private final TestPool owner;         // the creating pool, needed while closing
    private Pool<TestResource> pool;
    private int poolId;
    private volatile boolean open;
    private volatile boolean closed;      // true if closed regularly
    private volatile boolean aborted;     // true if aborted

    private TestResource(TestPool owner, int serial, boolean open) {
      this.owner = owner;
      this.serial = serial;
      this.open = open;
    }

    @Override
    public void setPool(Pool<TestResource> pool) {
      this.pool = pool;
    }

    @Override
    public Pool<TestResource> getPool() {
      return pool;
    }

    @Override
    public void setPoolId(int poolId) {
      this.poolId = poolId;
    }

    @Override
    public int getPoolId() {
      return poolId;
    }

    @Override
    public boolean isOpen() {
      return open;
    }

    @Override
    public void close() {
      if (owner.reenterOnClose) {
        owner.getSize();    // needs the pool's monitor
      }
      open = false;
      closed = true;
    }

    private void abort() {
      owner.awaitCloseRelease();
      open = false;
      aborted = true;
    }

    @Override
    public String toString() {
      return "TestResource#" + serial;
    }
  }


  /**
   * A pool of {@link TestResource}s counting the created instances.
   */
  private static class TestPool extends AbstractPool<TestResource> {

    private final AtomicInteger monitorCount = new AtomicInteger();   // number of monitor() invocations
    private final AtomicInteger logSlotCountPerThreadInvocations = new AtomicInteger();
    private final AtomicInteger createdCount = new AtomicInteger();   // atomic: slots may be created concurrently
    private boolean createOpen = true;
    private boolean slotsRemovable = true;
    private boolean restoringMinimumSize = true;
    private volatile boolean reenterOnClose;    // resources re-enter the pool while closing
    private volatile CountDownLatch closeRelease;   // if set, aborting a resource hangs until released

    private TestPool() {
      this("test pool");
    }

    private TestPool(String name) {
      super(name, 1, 1, 1, 0, 0, 0);
    }

    private TestPool(String name, int maximumSize) {
      super(name, 1, 1, 1, maximumSize, 0, 0);
    }

    private TestPool(String name, int initialSize, int minimumSize) {
      super(name, initialSize, 1, minimumSize, 0, 0, 0);
    }

    private TestPool(String name, int initialSize, int incrementSize, int minimumSize, int maximumSize) {
      super(name, initialSize, incrementSize, minimumSize, maximumSize, 0, 0);
    }

    @Override
    public void logSlotCountPerThread(Logger.Level level) {
      logSlotCountPerThreadInvocations.incrementAndGet();
      super.logSlotCountPerThread(level);
    }

    private int getCreatedCount() {
      return createdCount.get();
    }

    private void awaitCloseRelease() {
      CountDownLatch latch = closeRelease;
      if (latch != null) {
        try {
          latch.await();
        }
        catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
        }
      }
    }

    @Override
    public void monitor() {
      // deliberately not synchronized: super.monitor() must be free to shut the pool down
      // without holding the pool's monitor
      monitorCount.incrementAndGet();
      super.monitor();
    }

    @Override
    protected void restoreMinimumSize(int num) {
      if (restoringMinimumSize) {
        super.restoreMinimumSize(num);
      }
    }

    @Override
    protected boolean isSlotRemovable(PoolSlot<TestResource> slot) {
      return slotsRemovable && super.isSlotRemovable(slot);
    }

    @Override
    protected PoolSlot<TestResource> createSlot(int slotNumber) {
      return new AbstractPoolSlot<>(this, slotNumber, new TestResource(this, createdCount.incrementAndGet(), createOpen)) {
        @Override
        protected TentackleRuntimeException createException(String msg) {
          return new TentackleRuntimeException(msg);
        }

        @Override
        public boolean isObsolete() {
          TestResource resource = getPoolable();
          return resource != null && !resource.isOpen();
        }

        @Override
        protected void abortPoolable(TestResource resource) {
          resource.abort();
        }
      };
    }

    @Override
    protected TentackleRuntimeException createException(String msg) {
      return new TentackleRuntimeException(msg);
    }

    @Override
    protected TentackleRuntimeException createException(TestResource resource, String msg) {
      return new TentackleRuntimeException(resource + ": " + msg);
    }
  }


  /**
   * A {@link TestPool} creating its slots without holding the pool's monitor.<br>
   * Once armed, the creation of a slot waits until released and may fail.
   */
  private static class ConcurrentTestPool extends TestPool {

    private volatile boolean armed;                                     // true to wait in createSlot
    private final CountDownLatch creating = new CountDownLatch(1);      // a thread waits in createSlot
    private final CountDownLatch release = new CountDownLatch(1);       // let it continue
    private volatile RuntimeException failure;                         // thrown by createSlot if set
    private final List<TestResource> created = new CopyOnWriteArrayList<>();

    private ConcurrentTestPool(String name, int maximumSize) {
      super(name, maximumSize);
    }

    private ConcurrentTestPool(String name, int initialSize, int incrementSize, int minimumSize, int maximumSize) {
      super(name, initialSize, incrementSize, minimumSize, maximumSize);
    }

    @Override
    protected boolean isCreatingSlotsConcurrently() {
      return true;
    }

    @Override
    protected PoolSlot<TestResource> createSlot(int slotNumber) {
      if (armed) {
        assertFalse(Thread.holdsLock(this), "slot must be created without holding the pool's monitor");
        creating.countDown();
        try {
          assertTrue(release.await(AWAIT_TIMEOUT, TimeUnit.MILLISECONDS), "not released");
        }
        catch (InterruptedException ex) {
          Thread.currentThread().interrupt();
        }
        if (failure != null) {
          throw failure;
        }
      }
      PoolSlot<TestResource> slot = super.createSlot(slotNumber);
      created.add(slot.getPoolable());
      return slot;
    }
  }

}
