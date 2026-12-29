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

package org.tentackle.pdo.junit;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;

import org.tentackle.pdo.test.OperationMethodConflictChecker;

import java.util.List;
import java.util.function.Consumer;

/**
 * JUnit 5 test to verify that no domain method of an operation is silently ignored.<br>
 * Simply extend this class and put that in a test source folder.
 * <p>
 * If a method of the domain interface is declared in the persistence interface as well, or has the signature
 * of a method of the persistence implementation or one of its superclasses, the domain implementation is never
 * invoked. Furthermore, each method redirected via {@link org.tentackle.pdo.InvokeInBuddyDelegate} must find its
 * counterpart in the buddy delegate. All operations with a persistence or domain implementation on the classpath
 * are checked and all violations are reported at once. An application without operations passes.
 * See {@link OperationMethodConflictChecker} for details.
 * <p>
 * The test works via reflection only and needs no database. However, the persistence and domain implementations
 * must be on the test classpath. Otherwise, the operations are not found.
 * <p>
 * Example:
 * <pre>
 *  public class TestOperationMethods extends OperationMethodConflictTest {}
 * </pre>
 *
 * @author harald
 */
public abstract class OperationMethodConflictTest {

  private final String packagePrefix;

  /**
   * Creates the operation method conflict test.
   *
   * @param packagePrefix optional prefix of the operation class names, null or empty if all
   */
  public OperationMethodConflictTest(String packagePrefix) {
    this.packagePrefix = packagePrefix;
  }

  /**
   * Creates the operation method conflict test w/o package prefix.
   */
  public OperationMethodConflictTest() {
    this(null);
  }


  /**
   * Checks all operations.
   *
   * @param reporter the test reporter
   */
  @Test
  public void testOperationMethods(TestReporter reporter) {
    OperationMethodConflictChecker checker = createChecker(packagePrefix, reporter::publishEntry);
    List<String> violations = checker.checkAll();
    if (!violations.isEmpty()) {
      Assertions.fail(violations.size() + " operation method conflict(s):\n" + String.join("\n", violations));
    }
    reporter.publishEntry(checker.getCheckedCount() + " operations checked");
  }


  /**
   * Creates the checker.<br>
   * Override to customize the checks.
   *
   * @param packagePrefix optional prefix of the operation class names, null or empty if all
   * @param logger the logger
   * @return the checker
   */
  protected OperationMethodConflictChecker createChecker(String packagePrefix, Consumer<String> logger) {
    return new OperationMethodConflictChecker(packagePrefix, logger);
  }

}
