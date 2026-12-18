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

import org.tentackle.model.Entity;
import org.tentackle.model.EntityInfo;
import org.tentackle.model.Model;
import org.tentackle.model.ModelException;
import org.tentackle.pdo.DomainObject;
import org.tentackle.pdo.PdoFactory;
import org.tentackle.pdo.PdoInvocationHandler;
import org.tentackle.pdo.PersistentDomainObject;
import org.tentackle.pdo.PersistentObject;
import org.tentackle.reflect.ClassMapper;
import org.tentackle.session.SessionUtilities;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Finds domain methods of PDOs that are never invoked and broken redirections to the buddy delegate.
 * <p>
 * The {@link PdoInvocationHandler} dispatches a method to the persistence delegate if the method's declaring
 * interface belongs to the persistence side, otherwise to the domain delegate. See
 * {@link AbstractMethodConflictChecker} for the problems found.
 * <p>
 * The PDOs are taken from the model. The checker creates no PDOs, which would not be possible for the abstract
 * entities of an inheritance hierarchy anyway. A conflict in the domain interface of a super entity is reported
 * only once, together with all its sub entities.
 *
 * @see org.tentackle.pdo.testng.PdoMethodConflictTest
 * @see org.tentackle.pdo.junit.PdoMethodConflictTest
 */
public class PdoMethodConflictChecker extends AbstractMethodConflictChecker {

  /**
   * Creates a checker.
   *
   * @param packagePrefix optional prefix of the PDO class names to check, null or empty if all
   * @param logger the logger for informational messages, null if none
   */
  public PdoMethodConflictChecker(String packagePrefix, Consumer<String> logger) {
    super(packagePrefix, logger, DomainObject.class);
  }

  /**
   * Creates a checker for all PDOs without logging.
   */
  public PdoMethodConflictChecker() {
    this(null, null);
  }


  /**
   * Checks all PDOs of the model.
   * <p>
   * The model is loaded from the classpath. Embedded entities and low-level persistence objects are no PDOs
   * and are skipped. Entities whose PDO class cannot be determined are skipped as well. This applies to abstract
   * entities without a table and class ID, whose methods are checked with their sub entities.
   *
   * @return the violations, empty if none
   * @throws ModelException if loading the model failed
   * @see Model#loadFromResources(boolean)
   */
  public List<String> checkModel() throws ModelException {
    Map<String, String> pdoClassNames = new HashMap<>();    // simple name -> class name
    addClassNames(pdoClassNames, PdoFactory.getInstance().getPersistenceMapper());
    addClassNames(pdoClassNames, PdoFactory.getInstance().getDomainMapper());

    for (EntityInfo entityInfo : Model.getInstance().loadFromResources(true)) {
      Entity entity = entityInfo.getEntity();
      if (entity.isEmbedded()) {
        continue;
      }
      String className = determineClassName(entity, pdoClassNames);
      if (className == null) {
        log("no PDO class found for entity " + entity.getName() +
            (entity.isAbstract() ? " (abstract, checked with its sub entities)" : ""));
      }
      else if (isAccepted(className)) {
        try {
          Class<?> clazz = Class.forName(className);
          if (PersistentDomainObject.class.isAssignableFrom(clazz)) {
            check(clazz);
          }
          else {
            log(className + " is not a PDO -> not checked");
          }
        }
        catch (ClassNotFoundException | LinkageError ex) {
          addError("cannot load PDO class " + className + " of entity " + entity.getName() + ": " + ex);
        }
      }
    }

    if (getCheckedCount() == 0 && !hasErrors()) {
      addError("no PDO checked (persistence and domain implementations missing on the classpath?)");
    }

    return getViolations();
  }

  /**
   * Checks a PDO class.<br>
   * The persistence and domain implementations are determined like at runtime.
   * PDOs without a persistence or domain implementation are skipped.
   *
   * @param pdoClass the PDO interface class
   */
  public void check(Class<?> pdoClass) {
    checkDelegates(pdoClass,
                   PdoFactory.getInstance().getPersistenceMapper(), PersistentObject.class,
                   PdoFactory.getInstance().getDomainMapper(), DomainObject.class);
  }


  /**
   * Determines the PDO class name of an entity.
   *
   * @param entity the entity
   * @param pdoClassNames the PDO class names of the mapped implementations by simple name
   * @return the class name, null if not found
   */
  protected String determineClassName(Entity entity, Map<String, String> pdoClassNames) {
    SessionUtilities utilities = SessionUtilities.getInstance();
    String className = null;
    if (entity.getClassId() != 0) {
      className = utilities.getClassName(entity.getClassId());
    }
    if (className == null && entity.getTableName() != null) {
      className = utilities.getClassName(entity.getTableName());
    }
    if (className == null) {
      className = pdoClassNames.get(entity.getName());
    }
    return className;
  }


  private void addClassNames(Map<String, String> pdoClassNames, ClassMapper mapper) {
    for (String className : mapper.getMap().keySet()) {
      pdoClassNames.putIfAbsent(className.substring(className.lastIndexOf('.') + 1), className);
    }
  }

}
