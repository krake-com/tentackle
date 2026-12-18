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

package org.tentackle.pdo.test;

import org.tentackle.pdo.AbstractOperationFactory;
import org.tentackle.pdo.DomainOperation;
import org.tentackle.pdo.Operation;
import org.tentackle.pdo.OperationFactory;
import org.tentackle.pdo.OperationInvocationHandler;
import org.tentackle.pdo.PersistentOperation;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Finds domain methods of operations that are never invoked and broken redirections to the buddy delegate.
 * <p>
 * The {@link OperationInvocationHandler} dispatches a method to the persistence delegate if the method's declaring
 * interface belongs to the persistence side, otherwise to the domain delegate. See
 * {@link AbstractMethodConflictChecker} for the problems found.
 * <p>
 * Operations are not part of the model. Instead, the operations are taken from the class mappers of the
 * {@link AbstractOperationFactory}. Unlike PDOs, an operation needs only one of its delegates: operations without
 * a domain implementation have nothing to check, and the persistence side of an operation without a persistence
 * implementation is a dummy, whose interface is checked only. However, a method redirected to the buddy delegate via
 * {@link org.tentackle.pdo.InvokeInBuddyDelegate} requires the other side in any case.
 *
 * @see org.tentackle.pdo.testng.OperationMethodConflictTest
 * @see org.tentackle.pdo.junit.OperationMethodConflictTest
 */
public class OperationMethodConflictChecker extends AbstractMethodConflictChecker {

  /**
   * Creates a checker.
   *
   * @param packagePrefix optional prefix of the operation class names to check, null or empty if all
   * @param logger the logger for informational messages, null if none
   */
  public OperationMethodConflictChecker(String packagePrefix, Consumer<String> logger) {
    super(packagePrefix, logger, DomainOperation.class);
  }

  /**
   * Creates a checker for all operations without logging.
   */
  public OperationMethodConflictChecker() {
    this(null, null);
  }


  /**
   * Checks all operations with a persistence or domain implementation on the classpath.<br>
   * An application without operations is fine.
   *
   * @return the violations, empty if none
   */
  public List<String> checkAll() {
    AbstractOperationFactory factory = getFactory();
    if (factory == null) {
      return getViolations();
    }
    Set<String> classNames = new TreeSet<>(factory.getPersistenceMapper().getMap().keySet());
    classNames.addAll(factory.getDomainMapper().getMap().keySet());

    for (String className : classNames) {
      if (isAccepted(className)) {
        try {
          Class<?> clazz = Class.forName(className);
          if (Operation.class.isAssignableFrom(clazz)) {
            check(clazz);
          }
          else {
            log(className + " is not an operation -> not checked");
          }
        }
        catch (ClassNotFoundException | LinkageError ex) {
          addError("cannot load operation class " + className + ": " + ex);
        }
      }
    }

    return getViolations();
  }


  /**
   * Checks an operation class.<br>
   * The persistence and domain implementations are determined like at runtime.
   *
   * @param operationClass the operation interface class
   */
  public void check(Class<?> operationClass) {
    AbstractOperationFactory factory = getFactory();
    if (factory != null) {
      checkDelegates(operationClass,
                     factory.getPersistenceMapper(), PersistentOperation.class,
                     factory.getDomainMapper(), DomainOperation.class);
    }
  }


  /**
   * {@inheritDoc}
   * <p>
   * An operation needs only one of its delegates.
   */
  @Override
  protected boolean isDelegateOptional() {
    return true;
  }

  /**
   * Gets the operation factory providing the class mappers.
   *
   * @return the factory, null if the factory does not provide class mappers (an error is added)
   */
  protected AbstractOperationFactory getFactory() {
    OperationFactory factory = OperationFactory.getInstance();
    if (factory instanceof AbstractOperationFactory abstractFactory) {
      return abstractFactory;
    }
    String error = "operation factory " + factory.getClass().getName() + " does not provide class mappers";
    if (!getViolations().contains(error)) {
      addError(error);
    }
    return null;
  }

}
