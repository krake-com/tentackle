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

import org.tentackle.pdo.InvokeInBuddyDelegate;
import org.tentackle.pdo.NotInvokedInBuddyDelegateException;
import org.tentackle.pdo.test.AbstractMethodConflictChecker;
import org.tentackle.pdo.test.OperationMethodConflictChecker;
import org.tentackle.pdo.test.PdoMethodConflictChecker;
import org.tentackle.reflect.ClassMapper;
import org.tentackle.reflect.DefaultClassMapper;
import org.tentackle.reflect.Interceptable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

/**
 * Tests that the checkers verify the methods redirected via {@link InvokeInBuddyDelegate}.<br>
 * The checks are symmetric. Hence, the redirecting side is just called the source.
 */
@SuppressWarnings({ "missing-explicit-ctor", "unused" })
public class BuddyDelegateCheckerTest {

  /** The entity the violations are reported for. */
  public interface Thing {}

  /** A sub entity. */
  public interface SubThing extends Thing {}


  /** Generic super interface: the implementing method gets a bridge method. */
  public interface GenericSource<K> extends Interceptable {
    String generic(K key);
  }

  /** The interface of the redirecting delegate. */
  public interface Source extends GenericSource<Long> {
    String same(String name);
    int renamed(int value);
    void hidden();
    Number related();
  }

  /** The redirecting delegate. */
  public static class SourceImpl implements Source {

    @Override
    @InvokeInBuddyDelegate
    public String generic(Long key) {
      throw new NotInvokedInBuddyDelegateException();
    }

    @Override
    @InvokeInBuddyDelegate
    public String same(String name) {
      throw new NotInvokedInBuddyDelegateException();
    }

    @Override
    @InvokeInBuddyDelegate("other")
    public int renamed(int value) {
      throw new NotInvokedInBuddyDelegateException();
    }

    @Override
    @InvokeInBuddyDelegate
    public void hidden() {
      throw new NotInvokedInBuddyDelegateException();
    }

    @Override
    @InvokeInBuddyDelegate
    public Number related() {
      throw new NotInvokedInBuddyDelegateException();
    }
  }

  /** Base class of the valid buddy. */
  public static class BaseBuddy<K> {

    public String generic(K key) {
      return "";
    }

    public String same(String name) {
      return name;
    }

    private String hidden() {
      return "ignored";
    }
  }

  /** A buddy providing all methods. */
  public static class ValidBuddy extends BaseBuddy<Long> {

    public Integer other(int value) {
      return value;
    }

    public Object related() {
      return 1;
    }
  }

  /** A buddy with wrong methods. */
  public static class BrokenBuddy implements Interceptable {

    public String generic(Object key) {   // matches the bridge method
      return "";
    }

    public String same(Object name) {     // wrong parameter type
      return "";
    }

    public long other(int value) {        // wrong return type
      return value;
    }

    @InvokeInBuddyDelegate
    public void hidden() {                // redirected back
      throw new NotInvokedInBuddyDelegateException();
    }

    public void related() {               // no result
    }
  }

  /** An abstract buddy without any methods. */
  public abstract static class AbstractBuddy {}

  /** A concrete buddy without any methods. */
  public static class EmptyBuddy extends AbstractBuddy {}


  /** Persistence interface. */
  public interface Persistence extends Interceptable {
    void store();
  }

  /** Domain interface. */
  public interface Domain extends Interceptable {
    void compute();
  }

  /** The proxied interface. */
  public interface Mapped extends Persistence, Domain {}

  /** Persistence implementation with a broken redirection. */
  public static class PersistenceImpl implements Persistence {
    @Override
    @InvokeInBuddyDelegate("missingInDomain")
    public void store() {
      throw new NotInvokedInBuddyDelegateException();
    }
  }

  /** Domain implementation with a broken redirection. */
  public static class DomainImpl implements Domain {
    @Override
    @InvokeInBuddyDelegate("missingInPersistence")
    public void compute() {
      throw new NotInvokedInBuddyDelegateException();
    }
  }

  /** Makes the mapped check accessible. */
  public static class MappedPdoChecker extends PdoMethodConflictChecker {
    List<String> checkMapped(ClassMapper persistenceMapper, ClassMapper domainMapper) {
      checkDelegates(Mapped.class, persistenceMapper, Persistence.class, domainMapper, Domain.class);
      return getViolations();
    }
  }

  /** Makes the mapped check accessible. */
  public static class MappedOperationChecker extends OperationMethodConflictChecker {
    List<String> checkMapped(ClassMapper persistenceMapper, ClassMapper domainMapper) {
      checkDelegates(Mapped.class, persistenceMapper, Persistence.class, domainMapper, Domain.class);
      return getViolations();
    }
  }


  @Test(groups = "local")
  public void validRedirects() {
    List<String> messages = new ArrayList<>();
    PdoMethodConflictChecker checker = new PdoMethodConflictChecker(null, messages::add);
    checker.checkRedirects(Thing.class, Source.class, SourceImpl.class, null, ValidBuddy.class);
    assertNoViolations(checker);
    // all redirections were found
    for (String name : List.of("generic(Object)", "same(String)", "renamed(int)", "hidden()", "related()")) {
      assertTrue(messages.stream().anyMatch(m -> m.startsWith("SourceImpl." + name + " is invoked in the buddy delegate")),
                 name + " missing in " + messages);
    }
  }

  @Test(groups = "local")
  public void brokenRedirects() {
    PdoMethodConflictChecker checker = new PdoMethodConflictChecker();
    checker.checkRedirects(Thing.class, Source.class, SourceImpl.class, null, BrokenBuddy.class);
    checker.checkRedirects(SubThing.class, Source.class, SourceImpl.class, null, BrokenBuddy.class);

    List<String> violations = checker.getViolations();
    String all = String.join("\n", violations);
    assertEquals(violations.size(), 4, all);    // reported only once for both
    assertViolation(violations, "SourceImpl.same(String) cannot be invoked in the buddy delegate: " +
                                "no method same(String) in BrokenBuddy or its superclasses, found only BrokenBuddy.same(Object)");
    assertViolation(violations, "SourceImpl.renamed(int) cannot be invoked in the buddy delegate: " +
                                "BrokenBuddy.other(int) returns long instead of int");
    assertViolation(violations, "SourceImpl.hidden() cannot be invoked in the buddy delegate: " +
                                "BrokenBuddy.hidden() is annotated with @InvokeInBuddyDelegate as well");
    assertViolation(violations, "SourceImpl.related() cannot be invoked in the buddy delegate: " +
                                "BrokenBuddy.related() returns void instead of Number");
    for (String violation : violations) {
      assertTrue(violation.endsWith(" (SubThing, Thing)"), violation);
    }
  }

  @Test(groups = "local")
  public void abstractBuddy() {
    PdoMethodConflictChecker checker = new PdoMethodConflictChecker();
    checker.checkRedirects(Thing.class, Source.class, SourceImpl.class, null, AbstractBuddy.class);
    assertNoViolations(checker);

    // but the sub entity's implementation must provide the methods
    checker.checkRedirects(SubThing.class, Source.class, SourceImpl.class, null, EmptyBuddy.class);
    List<String> violations = checker.getViolations();
    assertEquals(violations.size(), 5, String.join("\n", violations));
    assertViolation(violations, "no method other(int) in EmptyBuddy or its superclasses (SubThing)");
  }

  @Test(groups = "local")
  public void shadowedRedirects() {
    // the methods never reach the redirecting delegate, which is reported as a conflict already
    PdoMethodConflictChecker checker = new PdoMethodConflictChecker();
    checker.checkRedirects(Thing.class, Source.class, SourceImpl.class, Source.class, EmptyBuddy.class);
    assertNoViolations(checker);
  }

  @Test(groups = "local")
  public void bothDirections() {
    for (List<String> violations : List.of(
        new MappedPdoChecker().checkMapped(mapper(PersistenceImpl.class), mapper(DomainImpl.class)),
        new MappedOperationChecker().checkMapped(mapper(PersistenceImpl.class), mapper(DomainImpl.class)))) {
      assertEquals(violations.size(), 2, String.join("\n", violations));
      assertViolation(violations, "PersistenceImpl.store() cannot be invoked in the buddy delegate: " +
                                  "no method missingInDomain() in DomainImpl");
      assertViolation(violations, "DomainImpl.compute() cannot be invoked in the buddy delegate: " +
                                  "no method missingInPersistence() in PersistenceImpl");
    }
  }

  @Test(groups = "local")
  public void missingDelegate() {
    // operations may lack one of the delegates
    List<String> violations = new MappedOperationChecker().checkMapped(mapper(PersistenceImpl.class), mapper(null));
    assertEquals(violations.size(), 1, String.join("\n", violations));
    assertViolation(violations, "PersistenceImpl.store() cannot be invoked in the buddy delegate: there is no such delegate");

    violations = new MappedOperationChecker().checkMapped(mapper(null), mapper(DomainImpl.class));
    assertEquals(violations.size(), 1, String.join("\n", violations));
    assertViolation(violations, "DomainImpl.compute() cannot be invoked in the buddy delegate: there is no such delegate");

    // PDOs need both: the classpath is incomplete
    violations = new MappedPdoChecker().checkMapped(mapper(PersistenceImpl.class), mapper(null));
    assertTrue(violations.isEmpty(), String.join("\n", violations));
    violations = new MappedPdoChecker().checkMapped(mapper(null), mapper(DomainImpl.class));
    assertTrue(violations.isEmpty(), String.join("\n", violations));
  }


  private ClassMapper mapper(Class<?> implementation) {
    return new DefaultClassMapper("test", getClass().getClassLoader(),
                                  implementation == null ? Map.of() : Map.of(Mapped.class.getName(), implementation.getName()),
                                  null);
  }

  private void assertNoViolations(AbstractMethodConflictChecker checker) {
    List<String> violations = checker.getViolations();
    assertTrue(violations.isEmpty(), String.join("\n", violations));
  }

  private void assertViolation(List<String> violations, String text) {
    assertTrue(violations.stream().anyMatch(v -> v.contains(text)), text + " not found in:\n" + String.join("\n", violations));
  }

}
