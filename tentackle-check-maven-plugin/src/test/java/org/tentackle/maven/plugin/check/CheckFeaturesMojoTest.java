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

package org.tentackle.maven.plugin.check;

import org.apache.maven.plugin.MojoFailureException;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import org.tentackle.maven.plugin.check.CheckTestSupport.RecordingLog;
import org.tentackle.maven.plugin.check.CheckTestSupport.TestFeaturesMojo;

import java.io.File;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

/**
 * Tests the {@code features} goal end to end.
 * <p>
 * A temporary project is compiled with the real {@code javac}, so the processor sees real
 * {@code @FeatureToggle} and {@code @Feature} annotations. What matters is that every mistake the
 * {@code FeatureToggleInterceptor} would only detect at runtime, when the feature is enabled,
 * fails the build instead.
 */
@SuppressWarnings({ "exports", "missing-explicit-ctor" })
public class CheckFeaturesMojoTest {

  private static final String HEADER = """
      package com.example.app;

      import org.tentackle.toggle.Feature;
      import org.tentackle.toggle.FeatureToggle;

      """;

  private File basedir;
  private File sourceDir;
  private File classesDir;
  private RecordingLog log;
  private TestFeaturesMojo mojo;


  @BeforeMethod
  public void setUp() {
    basedir = CheckTestSupport.createTempDir("check-features");
    sourceDir = CheckTestSupport.createDir(basedir, "src/main/java");
    classesDir = CheckTestSupport.createDir(basedir, "target/classes");
    log = new RecordingLog();

    mojo = new TestFeaturesMojo();
    mojo.setLogger(log);
    CheckTestSupport.setField(mojo, "mavenProject", CheckTestSupport.createProject(basedir));
    CheckTestSupport.setField(mojo, "sourceDir", sourceDir);
    CheckTestSupport.setField(mojo, "classpathElements", CheckTestSupport.classpathElements(classesDir));
    CheckTestSupport.setField(mojo, "encoding", "UTF-8");
    CheckTestSupport.setField(mojo, "locales", "en_US");
    CheckTestSupport.setField(mojo, "failOnOrphans", true);
  }

  @AfterMethod
  public void tearDown() {
    CheckTestSupport.deleteRecursively(basedir);
  }


  /**
   * All the variants the interceptor supports pass.
   */
  @Test
  public void validTogglesPass() throws Exception {
    source("Base.java", HEADER + """
        public abstract class Base {
          @Feature("inherited")
          protected String inheritedV2() {
            return "inherited";
          }
        }
        """);
    source("Billing.java", HEADER + """
        public class Billing extends Base {

          @FeatureToggle(value = "billingV2", provider = "memory")
          public String create(String customer) {
            return customer;
          }

          @Feature("billingV2")
          public String createV2(String customer) {
            return customer;
          }

          @FeatureToggle(value = "billingV2:sendV2", provider = "memory")
          public void send() {
          }

          @Feature("sendV2")
          private void sendV2() {
          }

          @FeatureToggle(value = { "billingV2:multiV2", "billingV3:multiV3" }, provider = "memory")
          public Object multi() {
            return null;
          }

          @Feature("multiV2")
          public String multiV2() {
            return "covariant";
          }

          @Feature("multiV3")
          public int multiV3() {
            return 3;     // boxed by Method.invoke
          }

          @FeatureToggle(value = "inherited", provider = "memory")
          public String inherited() {
            return "default";
          }
        }
        """);
    source("Plain.java", """
        package com.example.app;

        public class Plain {
        }
        """);

    run();

    assertNoErrors();
    assertTrue(log.getWarnMessages().isEmpty(), log.getWarnMessages().toString());
    assertTrue(RecordingLog.contains(log.getInfoMessages(), "4 toggles, 5 features checked, no errors"),
               log.getInfoMessages().toString());
  }

  /**
   * Superclasses of a dependency are part of the lookup, although they are not among the sources.
   */
  @Test
  public void featuresOfADependencyAreFound() throws Exception {
    File libSourceDir = CheckTestSupport.createDir(basedir, "lib/src");
    File libClassesDir = CheckTestSupport.createDir(basedir, "lib/classes");
    CheckTestSupport.writeFile(libSourceDir, "com/example/lib/LibBase.java", """
        package com.example.lib;

        import org.tentackle.toggle.Feature;

        public abstract class LibBase {
          @Feature("lib")
          protected String createLib() {
            return "lib";
          }
        }
        """);
    CheckTestSupport.compile(libSourceDir, libClassesDir, CheckTestSupport.classpathElements());
    CheckTestSupport.setField(mojo, "classpathElements", CheckTestSupport.classpathElements(classesDir, libClassesDir));

    source("Billing.java", HEADER + """
        public class Billing extends com.example.lib.LibBase {
          @FeatureToggle(value = "lib", provider = "memory")
          public String create() {
            return "default";
          }

          @FeatureToggle(value = "missing", provider = "memory")
          public Integer send() {
            return 0;
          }
        }
        """);

    expectFailure(1, "com.example.app.Billing#send: no method annotated with @Feature(\"missing\") found");
  }

  /**
   * A project without toggles passes.
   */
  @Test
  public void aProjectWithoutTogglesPasses() throws Exception {
    source("Plain.java", """
        package com.example.app;

        public class Plain {
        }
        """);

    run();

    assertTrue(RecordingLog.contains(log.getInfoMessages(), "0 toggles, 0 features checked, no errors"),
               log.getInfoMessages().toString());
  }

  /**
   * The {@code @Feature} a toggle refers to is missing.
   */
  @Test
  public void aMissingFeatureFailsTheBuild() {
    source("Billing.java", HEADER + """
        public class Billing {
          @FeatureToggle(value = "billingV2", provider = "memory")
          public String create() {
            return "default";
          }
        }
        """);

    expectFailure(1, "com.example.app.Billing#create: no method annotated with @Feature(\"billingV2\") found");
  }

  /**
   * The feature of a toggle in an abstract class is provided by its concrete subclasses.
   */
  @Test
  public void aFeatureOfAConcreteSubclassPasses() throws Exception {
    source("Base.java", HEADER + """
        public abstract class Base {
          @FeatureToggle(value = "v2", provider = "memory")
          public String create() {
            return "default";
          }
        }
        """);
    source("Impl.java", HEADER + """
        public class Impl extends Base {
          @Feature("v2")
          public String createV2() {
            return "v2";
          }
        }
        """);

    run();

    assertNoErrors();
  }

  /**
   * Each concrete subclass of an abstract class must provide the feature.
   */
  @Test
  public void aConcreteSubclassWithoutTheFeatureFailsTheBuild() {
    source("Base.java", HEADER + """
        public abstract class Base {
          @FeatureToggle(value = "v2", provider = "memory")
          public String create() {
            return "default";
          }
        }
        """);
    source("Impl.java", HEADER + """
        public class Impl extends Base {
          @Feature("v2")
          public String createV2() {
            return "v2";
          }
        }
        """);
    source("Other.java", """
        package com.example.app;

        public class Other extends Base {
        }
        """);

    expectFailure(1, "com.example.app.Base#create: no method annotated with @Feature(\"v2\") found in " +
                     "com.example.app.Other or its superclasses");
  }

  /**
   * The arguments are passed to the feature as they are.
   */
  @Test
  public void mismatchingParametersFailTheBuild() {
    source("Billing.java", HEADER + """
        public class Billing {
          @FeatureToggle(value = "count", provider = "memory")
          public void create(String customer) {
          }

          @Feature("count")
          public void createCount(String customer, int count) {
          }

          @FeatureToggle(value = "type", provider = "memory")
          public void send(String customer) {
          }

          @Feature("type")
          public void sendType(Object customer) {
          }
        }
        """);

    expectFailure(2, "@Feature(\"count\") com.example.app.Billing#createCount: parameters (java.lang.String, int) " +
                     "don't match (java.lang.String) of @FeatureToggle com.example.app.Billing#create");
    assertTrue(RecordingLog.contains(log.getErrorMessages(), "parameters (java.lang.Object) don't match (java.lang.String)"),
               log.getErrorMessages().toString());
  }

  /**
   * Generic parameters are compared by their erasure, like {@code Method.invoke} does.
   */
  @Test
  public void genericParametersAreErased() throws Exception {
    source("Billing.java", HEADER + """
        import java.util.List;

        public class Billing {
          @FeatureToggle(value = "v2", provider = "memory")
          public void create(List<String> customers) {
          }

          @Feature("v2")
          public void createV2(List<? extends CharSequence> customers) {
          }
        }
        """);

    run();

    assertNoErrors();
  }

  /**
   * The result of the feature must be returnable by the toggled method.
   */
  @Test
  public void incompatibleReturnTypesFailTheBuild() {
    source("Billing.java", HEADER + """
        public class Billing {
          @FeatureToggle(value = "string", provider = "memory")
          public String create() {
            return "default";
          }

          @Feature("string")
          public Integer createV2() {
            return 1;
          }

          @FeatureToggle(value = "void", provider = "memory")
          public void send() {
          }

          @Feature("void")
          public String sendV2() {
            return "sent";
          }

          @FeatureToggle(value = "primitive", provider = "memory")
          public long count() {
            return 0;
          }

          @Feature("primitive")
          public int countV2() {
            return 0;
          }
        }
        """);

    expectFailure(3, "@Feature(\"string\") com.example.app.Billing#createV2: return type java.lang.Integer " +
                     "is not compatible with java.lang.String of @FeatureToggle com.example.app.Billing#create");
    assertTrue(RecordingLog.contains(log.getErrorMessages(), "return type java.lang.String is not compatible with void"),
               log.getErrorMessages().toString());
    assertTrue(RecordingLog.contains(log.getErrorMessages(), "return type int is not compatible with long"),
               log.getErrorMessages().toString());
  }

  /**
   * An undeclared checked exception is a warning only.
   */
  @Test
  public void anUndeclaredCheckedExceptionIsAWarning() throws Exception {
    source("Billing.java", HEADER + """
        import java.io.FileNotFoundException;
        import java.io.IOException;

        public class Billing {
          @FeatureToggle(value = "v2", provider = "memory")
          public void create() throws FileNotFoundException {
          }

          @Feature("v2")
          public void createV2() throws IOException, IllegalStateException {
          }

          @FeatureToggle(value = "v3", provider = "memory")
          public void send() throws IOException {
          }

          @Feature("v3")
          public void sendV3() throws FileNotFoundException {
          }
        }
        """);

    run();

    assertNoErrors();
    assertEquals(log.getWarnMessages().size(), 1, log.getWarnMessages().toString());
    assertTrue(RecordingLog.contains(log.getWarnMessages(),
                                     "@Feature(\"v2\") com.example.app.Billing#createV2: checked exception " +
                                     "java.io.IOException is not declared by @FeatureToggle com.example.app.Billing#create"),
               log.getWarnMessages().toString());
    assertTrue(RecordingLog.contains(log.getInfoMessages(), "2 toggles, 2 features checked, no errors, 1 warning"),
               log.getInfoMessages().toString());
  }

  /**
   * The runtime would silently pick one of two features with the same name.
   */
  @Test
  public void aDuplicateFeatureFailsTheBuild() {
    source("Base.java", HEADER + """
        public class Base {
          @Feature("v2")
          protected String createBase() {
            return "base";
          }
        }
        """);
    source("Billing.java", HEADER + """
        public class Billing extends Base {
          @FeatureToggle(value = "v2", provider = "memory")
          public String create() {
            return "default";
          }

          @Feature("v2")
          public String createV2() {
            return "v2";
          }
        }
        """);

    expectFailure(1, "@Feature(\"v2\") declared more than once in the hierarchy of com.example.app.Billing: " +
                     "com.example.app.Billing#createV2 and com.example.app.Base#createBase");
  }

  /**
   * An overriding feature method is the same implementation, not a duplicate.
   */
  @Test
  public void anOverridingFeatureIsNoDuplicate() throws Exception {
    source("Base.java", HEADER + """
        public class Base {
          @FeatureToggle(value = "v2", provider = "memory")
          public String create() {
            return "default";
          }

          @Feature("v2")
          protected String createV2() {
            return "base";
          }
        }
        """);
    source("Billing.java", HEADER + """
        public class Billing extends Base {
          @Override
          @Feature("v2")
          protected String createV2() {
            return "billing";
          }
        }
        """);

    run();

    assertNoErrors();
  }

  /**
   * Feature names must be well-formed.
   */
  @Test
  public void malformedNamesFailTheBuild() {
    source("Billing.java", HEADER + """
        public class Billing {
          @FeatureToggle(value = { "", "a:", ":b", "a:b:c" }, provider = "memory")
          public void create() {
          }

          @FeatureToggle(value = {}, provider = "memory")
          public void send() {
          }

          @Feature("x:y")
          public void createV2() {
          }
        }
        """);

    expectFailure(6, "@FeatureToggle com.example.app.Billing#create: malformed feature name \"a:b:c\"");
    assertTrue(RecordingLog.contains(log.getErrorMessages(), "@FeatureToggle com.example.app.Billing#send: no feature name"),
               log.getErrorMessages().toString());
    assertTrue(RecordingLog.contains(log.getErrorMessages(), "@Feature com.example.app.Billing#createV2: malformed name \"x:y\""),
               log.getErrorMessages().toString());
  }

  /**
   * A feature not referred to by any toggle is an orphan.
   */
  @Test
  public void anOrphanFailsTheBuild() {
    source("Billing.java", HEADER + """
        public class Billing {
          @Feature("v2")
          public void createV2() {
          }
        }
        """);

    expectFailure(1, "@Feature(\"v2\") com.example.app.Billing#createV2 is not referred to by any @FeatureToggle");
  }

  /**
   * A feature referred to by a toggle of another class hierarchy is an orphan as well.
   */
  @Test
  public void aFeatureOfAnotherHierarchyIsAnOrphan() {
    source("Billing.java", HEADER + """
        public class Billing {
          @FeatureToggle(value = "v2", provider = "memory")
          public void create() {
          }

          @Feature("v2")
          public void createV2() {
          }
        }
        """);
    source("Shipping.java", HEADER + """
        public class Shipping {
          @Feature("v2")
          public void shipV2() {
          }
        }
        """);

    expectFailure(1, "@Feature(\"v2\") com.example.app.Shipping#shipV2 is not referred to by any @FeatureToggle");
  }

  /**
   * Orphans can be downgraded to warnings.
   */
  @Test
  public void orphansAreWarningsIfConfigured() throws Exception {
    CheckTestSupport.setField(mojo, "failOnOrphans", false);
    source("Billing.java", HEADER + """
        public class Billing {
          @Feature("v2")
          public void createV2() {
          }
        }
        """);

    run();

    assertNoErrors();
    assertTrue(RecordingLog.contains(log.getWarnMessages(),
                                     "@Feature(\"v2\") com.example.app.Billing#createV2 is not referred to by any @FeatureToggle"),
               log.getWarnMessages().toString());
  }

  /**
   * A provider not found on the compile-classpath is a warning, since it may be added at runtime.
   * <p>
   * The default {@code DefaultFeatureProvider} and the {@code InMemoryFeatureProvider} named {@code "memory"}
 * of tentackle-core are found.
   */
  @Test
  public void anUnknownProviderIsAWarning() throws Exception {
    source("Billing.java", HEADER + """
        public class Billing {
          @FeatureToggle(value = "v2", provider = "nope")
          public void create() {
          }

          @Feature("v2")
          public void createV2() {
          }

          @FeatureToggle("v3")
          public void send() {
          }

          @Feature("v3")
          public void sendV3() {
          }
        }
        """);

    run();

    assertNoErrors();
    assertTrue(RecordingLog.contains(log.getWarnMessages(),
                                     "no feature provider 'nope' found on the compile classpath for 1 toggle, " +
                                     "e.g. com.example.app.Billing#create"),
               log.getWarnMessages().toString());
    assertFalse(RecordingLog.contains(log.getWarnMessages(), "no default feature provider found"),
                log.getWarnMessages().toString());
    assertTrue(RecordingLog.contains(log.getInfoMessages(), "2 toggles, 2 features checked, no errors, 1 warning"),
               log.getInfoMessages().toString());
  }


  /**
   * Interceptors before the toggle and annotations after it that are no runtime interceptors pass.
   */
  @Test
  public void toggleIsLastInterceptor() throws Exception {
    source("Audit.java", """
        package com.example.app;

        import org.tentackle.reflect.Interception;

        // no @Retention: CLASS retention, never seen by the interceptor chain
        @Interception(type = Interception.Type.HIDDEN)
        public @interface Audit {
        }
        """);
    source("Billing.java", HEADER + """
        import org.tentackle.log.Log;

        public class Billing {
          @Log
          @FeatureToggle("v2")
          @Deprecated
          @Audit
          public void create() {
          }

          @Feature("v2")
          public void createV2() {
          }
        }
        """);

    run();

    assertNoErrors();
    assertTrue(RecordingLog.contains(log.getInfoMessages(), "1 toggle, 1 feature checked, no errors"),
               log.getInfoMessages().toString());
  }

  /**
   * An interceptor following the toggle would make the {@code FeatureToggleInterceptor} fail at runtime.
   */
  @Test
  public void interceptorAfterToggleFails() throws Exception {
    source("Audit.java", """
        package com.example.app;

        import java.lang.annotation.Retention;
        import java.lang.annotation.RetentionPolicy;
        import org.tentackle.reflect.Interception;

        @Retention(RetentionPolicy.RUNTIME)
        @Interception(type = Interception.Type.HIDDEN)
        public @interface Audit {
        }
        """);
    source("Billing.java", HEADER + """
        import org.tentackle.log.Log;

        public class Billing {
          @FeatureToggle("v2")
          @Override
          @Log
          @Audit
          public String toString() {
            return "default";
          }

          @Feature("v2")
          public String toStringV2() {
            return "v2";
          }
        }
        """);

    expectFailure(1, "@FeatureToggle com.example.app.Billing#toString: must be the last interceptor, " +
                     "but is followed by @Log, @Audit");
  }

  /**
   * A toggle in an interface is ignored by the interceptor chain, since it is a hidden interceptor.
   */
  @Test
  public void toggleInInterfaceFails() throws Exception {
    source("Billing.java", HEADER + """
        public interface Billing {
          @FeatureToggle("v2")
          void create();
        }
        """);

    expectFailure(1, "@FeatureToggle com.example.app.Billing#create: " +
                     "hidden interceptor not allowed in an interface, apply it to the implementation");
  }


  private void source(String name, String contents) {
    CheckTestSupport.writeFile(sourceDir, "com/example/app/" + name, contents);
  }

  private void run() throws Exception {
    // the goal runs in process-classes: the annotated classes must already be compiled
    CheckTestSupport.compile(sourceDir, classesDir,
                             CheckTestSupport.getField(mojo, "classpathElements"));
    mojo.prepareExecute();
    assertTrue(CheckTestSupport.callValidate(mojo));
    mojo.executeImpl();
    mojo.finishExecute();
  }

  private void expectFailure(int errors, String expectedMessage) {
    MojoFailureException ex = expectThrows(MojoFailureException.class, this::run);
    assertEquals(ex.getMessage(), errors + " analyze errors", log.getErrorMessages().toString());
    assertTrue(RecordingLog.contains(log.getErrorMessages(), expectedMessage), log.getErrorMessages().toString());
  }

  private void assertNoErrors() {
    assertTrue(log.getErrorMessages().isEmpty(), log.getErrorMessages().toString());
  }

}
