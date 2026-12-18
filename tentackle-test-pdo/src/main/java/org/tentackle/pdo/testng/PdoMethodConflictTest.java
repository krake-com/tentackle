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

package org.tentackle.pdo.testng;

import org.testng.Assert;
import org.testng.Reporter;
import org.testng.annotations.Test;

import org.tentackle.model.ModelException;
import org.tentackle.pdo.test.PdoMethodConflictChecker;

import java.util.List;
import java.util.function.Consumer;

/**
 * TestNG test to verify that no domain method of a PDO is silently ignored.<br>
 * Simply extend this class and put that in a test source folder.
 * <p>
 * If a method of the domain interface is declared in the persistence interface as well, or has the signature
 * of a method of the persistence implementation or one of its superclasses, the domain implementation is never
 * invoked. Furthermore, each method redirected via {@link org.tentackle.pdo.InvokeInBuddyDelegate} must find its
 * counterpart in the buddy delegate. All PDOs of the model are checked and all violations are reported at once.
 * See {@link PdoMethodConflictChecker} for details.
 * <p>
 * The test works via reflection only and needs no database. However, the persistence and domain implementations
 * must be on the test classpath.
 * <p>
 * Example:
 * <pre>
 *  public class TestPdoMethods extends PdoMethodConflictTest {}
 * </pre>
 *
 * @author harald
 */
public abstract class PdoMethodConflictTest {

  private final String packagePrefix;

  /**
   * Creates the PDO method conflict test.
   *
   * @param packagePrefix optional prefix of the PDO class names, null or empty if all
   */
  public PdoMethodConflictTest(String packagePrefix) {
    this.packagePrefix = packagePrefix;
  }

  /**
   * Creates the PDO method conflict test w/o package prefix.
   */
  public PdoMethodConflictTest() {
    this(null);
  }

  /**
   * Checks all PDOs of the model.
   */
  @Test(alwaysRun = true)
  public void testPdoMethods() {
    PdoMethodConflictChecker checker = createChecker(packagePrefix, msg -> Reporter.log(msg + "<br>", true));
    try {
      List<String> violations = checker.checkModel();
      if (!violations.isEmpty()) {
        Assert.fail(violations.size() + " PDO method conflict(s):\n" + String.join("\n", violations));
      }
      Reporter.log(checker.getCheckedCount() + " PDOs checked<br>", true);
    }
    catch (ModelException mx) {
      Assert.fail("loading the model failed", mx);
    }
  }

  /**
   * Creates the checker.<br>
   * Override to customize the checks.
   *
   * @param packagePrefix optional prefix of the PDO class names, null or empty if all
   * @param logger the logger
   * @return the checker
   */
  protected PdoMethodConflictChecker createChecker(String packagePrefix, Consumer<String> logger) {
    return new PdoMethodConflictChecker(packagePrefix, logger);
  }

}
