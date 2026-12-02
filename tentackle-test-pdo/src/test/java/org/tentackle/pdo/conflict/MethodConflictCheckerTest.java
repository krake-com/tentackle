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

package org.tentackle.pdo.conflict;

import org.testng.annotations.Test;

import org.tentackle.pdo.PersistentOperation;
import org.tentackle.pdo.test.OperationMethodConflictChecker;
import org.tentackle.pdo.test.PdoMethodConflictChecker;

import java.util.List;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

/**
 * Tests the {@link PdoMethodConflictChecker} and the {@link OperationMethodConflictChecker}
 * with a PDO and an operation violating the rules.
 */
public class MethodConflictCheckerTest {

  @Test(groups = "local")
  public void pdoConflicts() {
    PdoMethodConflictChecker checker = new PdoMethodConflictChecker();
    checker.check(ConflictPdo.class, ConflictPersistence.class, ConflictPersistenceImpl.class, ConflictDomain.class);
    checker.check(SubConflictPdo.class, ConflictPersistence.class, ConflictPersistenceImpl.class, ConflictDomain.class);
    assertEquals(checker.getCheckedCount(), 2);

    List<String> violations = checker.getViolations();
    String all = String.join("\n", violations);
    assertEquals(violations.size(), 3, all);

    assertTrue(contains(violations, "SharedNaming.getShortName() is dispatched to the persistence delegate"), all);
    assertTrue(contains(violations, "ConflictDomain.getLabel() is shadowed by ConflictPersistence.getLabel()"), all);
    assertTrue(contains(violations, "ConflictDomain.prepareSetFields() is shadowed by "), all);
    assertTrue(contains(violations, "of the persistence implementation"), all);

    for (String violation : violations) {
      assertTrue(violation.endsWith(" (ConflictPdo, SubConflictPdo)"), violation);
    }
  }

  @Test(groups = "local")
  public void buddyDelegate() {
    PdoMethodConflictChecker checker = new PdoMethodConflictChecker();
    checker.check(ConflictPdo.class, ConflictPersistence.class, ConflictPersistenceImpl.class,
                  ConflictDomain.class, ConflictDomainImpl.class);

    List<String> violations = checker.getViolations();
    String all = String.join("\n", violations);
    assertEquals(violations.size(), 2, all);

    // prepareSetFields is redirected to the persistence delegate on purpose
    assertTrue(contains(violations, "SharedNaming.getShortName() is dispatched to the persistence delegate"), all);
    // getLabel is redirected as well, but it never reaches the domain delegate
    assertTrue(contains(violations, "ConflictDomain.getLabel() is shadowed by ConflictPersistence.getLabel()"), all);
  }

  @Test(groups = "local")
  public void operationConflicts() {
    OperationMethodConflictChecker checker = new OperationMethodConflictChecker();
    checker.check(ConflictOperation.class, ConflictOperationPersistence.class, ConflictOperationPersistenceImpl.class,
                  ConflictOperationDomain.class);

    List<String> violations = checker.getViolations();
    String all = String.join("\n", violations);
    assertEquals(violations.size(), 3, all);

    assertTrue(contains(violations, "SharedNaming.getShortName() is dispatched to the persistence delegate"), all);
    assertTrue(contains(violations,
                        "ConflictOperationDomain.getLabel() is shadowed by ConflictOperationPersistence.getLabel()"), all);
    assertTrue(contains(violations,
                        "ConflictOperationDomain.getSessionHolder() is shadowed by AbstractDbOperation.getSessionHolder() " +
                        "of the persistence implementation"), all);

    for (String violation : violations) {
      assertTrue(violation.endsWith(" (ConflictOperation)"), violation);
    }
  }

  @Test(groups = "local")
  public void dummyPersistenceOperation() {
    // domain-only operation: the persistence side is a dummy, only its interface is checked
    OperationMethodConflictChecker checker = new OperationMethodConflictChecker();
    checker.check(ConflictOperation.class, PersistentOperation.class, null, ConflictOperationDomain.class);
    List<String> violations = checker.getViolations();
    assertTrue(violations.isEmpty(), String.join("\n", violations));
  }

  private boolean contains(List<String> violations, String text) {
    return violations.stream().anyMatch(v -> v.contains(text));
  }

}
