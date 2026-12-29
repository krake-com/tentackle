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

package org.tentackle.daemon;

import java.lang.ref.Cleaner;
import java.util.Objects;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A thread factory creating daemon threads that are {@link Scavenger}s.
 * <p>
 * Mainly used to create {@link Cleaner}s whose cleaning actions run in a scavenger thread.
 * The threads of the JDK's cleaners cannot be detected reliably as such, since they are
 * instances of an internal thread class.
 * <p>
 * Like the JDK's cleaner threads, the created threads are independent of the thread that happens to create them:
 * they inherit no {@link InheritableThreadLocal}s, have no context class loader, and run with the priority
 * of the JDK's cleaner threads ({@code Thread.MAX_PRIORITY - 2}). Hence, a cleaner created during class
 * initialization does not retain the thread locals or the class loader of the initializing thread.
 *
 * @see #createCleaner(String)
 */
public class ScavengerThreadFactory implements ThreadFactory {

  /**
   * Creates a cleaner whose cleaning actions run in a scavenger thread.
   *
   * @param name the name of the cleaner thread
   * @return the cleaner
   */
  public static Cleaner createCleaner(String name) {
    return Cleaner.create(new ScavengerThreadFactory(name));
  }


  /**
   * The scavenger thread.
   */
  private static class ScavengerThread extends Thread implements Scavenger {

    private ScavengerThread(Runnable runnable, String name) {
      super(null, runnable, name, 0, false);    // don't inherit the creator's inheritable thread locals
      setDaemon(true);
      setContextClassLoader(null);              // don't retain the creator's class loader
      setPriority(Thread.MAX_PRIORITY - 2);     // same as the JDK's cleaner threads
    }
  }


  private final String name;                                    // the base name of the threads
  private final AtomicInteger threadCount = new AtomicInteger(); // number of threads created so far

  /**
   * Creates a thread factory.
   *
   * @param name the base name of the created threads
   */
  public ScavengerThreadFactory(String name) {
    this.name = Objects.requireNonNull(name, "name");
  }

  @Override
  public Thread newThread(Runnable runnable) {
    int count = threadCount.incrementAndGet();
    return new ScavengerThread(runnable, count == 1 ? name : name + "-" + count);
  }

}
