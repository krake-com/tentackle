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

import org.tentackle.pdo.InvokeInBuddyDelegate;
import org.tentackle.reflect.ClassMapper;
import org.tentackle.reflect.Mixin;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Base class of the checkers that find domain methods never invoked.
 * <p>
 * PDOs and operations are dynamic proxies over a persistence and a domain delegate. The invocation handler
 * dispatches a method to the persistence delegate if the method's declaring interface belongs to the persistence
 * side, otherwise to the domain delegate. If a method of the domain interface is declared in the persistence
 * interface as well, the persistence implementation takes precedence, and the domain implementation is silently
 * ignored. The same happens if the domain interface declares a method with the signature of a method of the
 * persistence implementation or one of its superclasses, such as {@code AbstractDbObject#prepareSetFields()}:
 * the persistence layer invokes its own method and never the domain one.
 * <p>
 * The latter is fine if the domain implementation's method is annotated with {@link InvokeInBuddyDelegate}, since
 * the invocation is then deliberately redirected to the persistence delegate. However, this does not apply to
 * methods declared in the persistence interface: they never reach the domain delegate in the first place.
 * <p>
 * The checker inspects the classes via reflection only. It needs no session and creates no instances.
 * The violations are collected and de-duplicated, since a conflict in a super interface shows up again in all
 * its sub interfaces.
 *
 * @see PdoMethodConflictChecker
 * @see OperationMethodConflictChecker
 */
public abstract class AbstractMethodConflictChecker {

  private final String packagePrefix;                     // optional package prefix of the class names
  private final Consumer<String> logger;                  // the logger
  private final Class<?> domainBaseInterface;             // the framework's domain interface
  private final Map<String, Set<String>> conflicts;       // conflict description -> class names
  private final List<String> errors;                      // other errors
  private int checkedCount;                               // number of classes checked


  /**
   * Creates a checker.
   *
   * @param packagePrefix optional prefix of the class names to check, null or empty if all
   * @param logger the logger for informational messages, null if none
   * @param domainBaseInterface the framework's domain interface whose methods are ignored
   */
  protected AbstractMethodConflictChecker(String packagePrefix, Consumer<String> logger, Class<?> domainBaseInterface) {
    this.packagePrefix = packagePrefix;
    this.logger = logger == null ? _ -> {} : logger;
    this.domainBaseInterface = Objects.requireNonNull(domainBaseInterface, "domainBaseInterface");
    conflicts = new LinkedHashMap<>();
    errors = new ArrayList<>();
  }


  /**
   * Checks a class for the given persistence and domain interfaces.<br>
   * Without a domain implementation, methods redirected via {@link InvokeInBuddyDelegate} cannot be recognized.
   *
   * @param clazz the PDO or operation interface class
   * @param persistenceInterface the persistence interface, i.e. the persistence mixin's declaring class
   * @param persistenceImplementation the persistence implementation class, null to skip the implementation check
   * @param domainInterface the domain interface, i.e. the domain mixin's declaring class
   */
  public void check(Class<?> clazz, Class<?> persistenceInterface, Class<?> persistenceImplementation,
                    Class<?> domainInterface) {
    check(clazz, persistenceInterface, persistenceImplementation, domainInterface, null);
  }

  /**
   * Checks a class for the given persistence and domain interfaces and implementations.
   *
   * @param clazz the PDO or operation interface class
   * @param persistenceInterface the persistence interface, i.e. the persistence mixin's declaring class
   * @param persistenceImplementation the persistence implementation class, null to skip the implementation check
   * @param domainInterface the domain interface, i.e. the domain mixin's declaring class
   * @param domainImplementation the domain implementation class, null if unknown
   * @see #isInvokedInBuddyDelegate(Class, Method)
   */
  public void check(Class<?> clazz, Class<?> persistenceInterface, Class<?> persistenceImplementation,
                    Class<?> domainInterface, Class<?> domainImplementation) {

    checkedCount++;
    for (Method method : domainInterface.getMethods()) {
      if (Modifier.isStatic(method.getModifiers()) || method.isBridge() || method.isSynthetic() || isIgnored(method)) {
        continue;
      }
      String conflict = null;
      Class<?> declaringClass = method.getDeclaringClass();
      if (declaringClass.isAssignableFrom(persistenceInterface)) {
        // the method's interface belongs to the persistence side as well
        conflict = toString(method) + " is dispatched to the persistence delegate, since " +
                   declaringClass.getSimpleName() + " is a persistence interface as well";
      }
      else {
        Method persistenceMethod = findInterfaceMethod(persistenceInterface, method);
        if (persistenceMethod != null) {
          conflict = toString(method) + " is shadowed by " + toString(persistenceMethod);
        }
        else if (persistenceImplementation != null) {
          persistenceMethod = findImplementationMethod(persistenceImplementation, method);
          if (persistenceMethod != null) {
            if (isInvokedInBuddyDelegate(domainImplementation, method)) {
              log(toString(method) + " is invoked in the buddy delegate -> ok");
            }
            else {
              conflict = toString(method) + " is shadowed by " + toString(persistenceMethod) +
                         " of the persistence implementation";
            }
          }
        }
      }
      if (conflict != null) {
        conflicts.computeIfAbsent(conflict, _ -> new TreeSet<>()).add(clazz.getSimpleName());
      }
    }
  }

  /**
   * Gets the violations found so far.
   *
   * @return the violations, empty if none
   */
  public List<String> getViolations() {
    List<String> violations = new ArrayList<>(errors);
    for (Map.Entry<String, Set<String>> entry : conflicts.entrySet()) {
      violations.add(entry.getKey() + " (" + String.join(", ", entry.getValue()) + ")");
    }
    return violations;
  }

  /**
   * Gets the number of classes checked so far.
   *
   * @return the number of checked classes
   */
  public int getCheckedCount() {
    return checkedCount;
  }

  /**
   * Gets the package prefix.
   *
   * @return the prefix of the class names to check, null or empty if all
   */
  public String getPackagePrefix() {
    return packagePrefix;
  }


  /**
   * Returns whether a class name is accepted by the package prefix.
   *
   * @param className the class name
   * @return true if the class is to be checked
   */
  protected boolean isAccepted(String className) {
    return packagePrefix == null || className.startsWith(packagePrefix);
  }

  /**
   * Logs an informational message.
   *
   * @param message the message
   */
  protected void log(String message) {
    logger.accept(message);
  }

  /**
   * Adds an error that is not a method conflict.
   *
   * @param error the error message
   */
  protected void addError(String error) {
    errors.add(error);
  }

  /**
   * Returns whether errors were found that are not method conflicts.
   *
   * @return true if errors
   */
  protected boolean hasErrors() {
    return !errors.isEmpty();
  }

  /**
   * Checks a class whose delegates are determined via the class mappers like at runtime.
   * <p>
   * Classes without a domain implementation or with a dummy domain implementation are skipped, as well as classes
   * without a persistence implementation. If the persistence implementation is a dummy, only its interface is
   * checked, since a dummy delegate never invokes application methods.
   *
   * @param clazz the PDO or operation interface class
   * @param persistenceMapper the class mapper for the persistence implementations
   * @param persistenceSuper the framework's persistence interface
   * @param domainMapper the class mapper for the domain implementations
   * @param domainSuper the framework's domain interface
   */
  protected void checkDelegates(Class<?> clazz,
                                ClassMapper persistenceMapper, Class<?> persistenceSuper,
                                ClassMapper domainMapper, Class<?> domainSuper) {
    Mixin<?, ?> domainMixin;
    try {
      domainMixin = Mixin.get(domainMapper, clazz, domainSuper);
    }
    catch (ClassNotFoundException nx) {
      log("no domain implementation found for " + clazz.getName() + " -> not checked");
      return;
    }
    catch (IllegalArgumentException ix) {
      addError(clazz.getName() + ": " + ix.getMessage());
      return;
    }
    if (domainMixin.isDummy()) {
      log("dummy domain implementation for " + clazz.getName() + " -> not checked");
      return;
    }

    Mixin<?, ?> persistenceMixin;
    try {
      persistenceMixin = Mixin.get(persistenceMapper, clazz, persistenceSuper);
    }
    catch (ClassNotFoundException nx) {
      log("no persistence implementation found for " + clazz.getName() + " -> not checked");
      return;
    }
    catch (IllegalArgumentException ix) {
      addError(clazz.getName() + ": " + ix.getMessage());
      return;
    }

    log("checking " + clazz.getName());
    check(clazz, persistenceMixin.getDeclaringClass(),
          persistenceMixin.isDummy() ? null : persistenceMixin.getImplementingClass(),
          domainMixin.getDeclaringClass(), domainMixin.getImplementingClass());
  }

  /**
   * Returns whether a method of the domain interface is ignored.<br>
   * The default implementation ignores the methods of the framework's domain interface and its super
   * interfaces, which the persistence side intentionally implements as well, and the public methods of
   * {@link Object}, which are dispatched by the invocation handler itself.
   *
   * @param method the method of the domain interface
   * @return true if ignored
   */
  protected boolean isIgnored(Method method) {
    if (method.getDeclaringClass().isAssignableFrom(domainBaseInterface)) {
      return true;
    }
    try {
      Object.class.getMethod(method.getName(), method.getParameterTypes());
      return true;
    }
    catch (NoSuchMethodException nx) {
      return false;
    }
  }


  /**
   * Returns whether the domain implementation redirects a method to the persistence delegate.<br>
   * This is the case if the implementing method is annotated with {@link InvokeInBuddyDelegate}.
   * The annotation denotes a hidden interceptor, which is only recognized at the implementing method.
   *
   * @param domainImplementation the domain implementation class, null if unknown
   * @param method the method of the domain interface
   * @return true if invoked in the buddy delegate
   */
  protected boolean isInvokedInBuddyDelegate(Class<?> domainImplementation, Method method) {
    if (domainImplementation == null) {
      return false;
    }
    Method implMethod;
    try {
      implMethod = domainImplementation.getMethod(method.getName(), method.getParameterTypes());
    }
    catch (NoSuchMethodException nx) {
      return false;
    }
    if (implMethod.isAnnotationPresent(InvokeInBuddyDelegate.class)) {
      return true;
    }
    if (implMethod.isBridge()) {
      // generic parameter in the interface: check the effective implementation
      for (Method candidate : implMethod.getDeclaringClass().getDeclaredMethods()) {
        if (!candidate.isBridge() && candidate.getName().equals(method.getName()) &&
            isAssignable(method.getParameterTypes(), candidate.getParameterTypes()) &&
            candidate.isAnnotationPresent(InvokeInBuddyDelegate.class)) {
          return true;
        }
      }
    }
    return false;
  }


  private boolean isAssignable(Class<?>[] interfaceTypes, Class<?>[] implementationTypes) {
    if (interfaceTypes.length != implementationTypes.length) {
      return false;
    }
    for (int i = 0; i < interfaceTypes.length; i++) {
      if (!interfaceTypes[i].isAssignableFrom(implementationTypes[i])) {
        return false;
      }
    }
    return true;
  }

  private Method findInterfaceMethod(Class<?> persistenceInterface, Method method) {
    try {
      Method persistenceMethod = persistenceInterface.getMethod(method.getName(), method.getParameterTypes());
      return Modifier.isStatic(persistenceMethod.getModifiers()) ? null : persistenceMethod;
    }
    catch (NoSuchMethodException nx) {
      return null;
    }
  }

  private Method findImplementationMethod(Class<?> persistenceImplementation, Method method) {
    for (Class<?> clazz = persistenceImplementation; clazz != null && clazz != Object.class; clazz = clazz.getSuperclass()) {
      for (Method implMethod : clazz.getDeclaredMethods()) {
        int modifiers = implMethod.getModifiers();
        if (!Modifier.isPrivate(modifiers) && !Modifier.isStatic(modifiers) &&
            !implMethod.isBridge() && !implMethod.isSynthetic() &&
            implMethod.getName().equals(method.getName()) &&
            Arrays.equals(implMethod.getParameterTypes(), method.getParameterTypes())) {
          return implMethod;
        }
      }
    }
    return null;
  }

  private String toString(Method method) {
    StringBuilder buf = new StringBuilder();
    buf.append(method.getDeclaringClass().getSimpleName()).append('.').append(method.getName()).append('(');
    Class<?>[] parameterTypes = method.getParameterTypes();
    for (int i = 0; i < parameterTypes.length; i++) {
      if (i > 0) {
        buf.append(", ");
      }
      buf.append(parameterTypes[i].getSimpleName());
    }
    return buf.append(')').toString();
  }

}
