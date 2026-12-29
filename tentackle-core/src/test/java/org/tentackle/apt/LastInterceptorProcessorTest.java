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

package org.tentackle.apt;

import org.testng.annotations.Test;

import org.tentackle.reflect.interceptable.LogIt;
import org.tentackle.reflect.interceptable.Terminal;
import org.tentackle.toggle.FeatureToggle;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.annotation.processing.Processor;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

/**
 * Verifies that an interception declared with {@code @Interception(last = true)} must not be followed
 * by another interception on the same method, and that {@code last = true} requires {@code type = HIDDEN}.
 * <p>
 * Uses the real {@code javac} against the fixtures {@code Terminal} (hidden, last) and {@code LogIt} (all).
 *
 * @author harald
 */
@SuppressWarnings("missing-explicit-ctor")
public class LastInterceptorProcessorTest {

  private static final String CLASSNAME = "org.tentackle.apt.fixture.Impl";

  private static final String PROLOG = """
      package org.tentackle.apt.fixture;
      import org.tentackle.reflect.Interceptable;
      import org.tentackle.reflect.Interception;
      import org.tentackle.reflect.interceptable.LogIt;
      import org.tentackle.reflect.interceptable.Terminal;
      import org.tentackle.toggle.FeatureToggle;
      interface Api extends Interceptable {
        @LogIt
        void run();
      }
      public class Impl implements Api {
        // CLASS retention: never seen by the interceptor chain
        @Interception(type = Interception.Type.HIDDEN)
        @interface Audit {}
        @Override
      """;


  @Test
  public void testLastPrecededByInterceptorsCompiles() {
    DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
    boolean success = compileImpl(diagnostics, "@LogIt @Terminal");
    assertTrue(success, "interceptors before the last one must compile: " + diagnostics.getDiagnostics());
  }

  @Test
  public void testLastFollowedByNonInterceptorsCompiles() {
    DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
    boolean success = compileImpl(diagnostics, "@Terminal @Deprecated @Audit");
    assertTrue(success, "annotations that are no runtime interceptors may follow: " + diagnostics.getDiagnostics());
  }

  @Test
  public void testLastFollowedByInterceptorFails() {
    DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
    boolean success = compileImpl(diagnostics, "@Terminal @Deprecated @LogIt");
    assertFalse(success, "an interceptor following a last one must fail to compile");
    assertErrors(diagnostics, "@Terminal must be the last interceptor of 'run()', but is followed by @LogIt");
  }

  @Test
  public void testTwoLastInterceptorsFail() {
    DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
    boolean success = compileImpl(diagnostics, "@Terminal @FeatureToggle(\"x\")");
    assertFalse(success, "two last interceptors must fail to compile");
    assertErrors(diagnostics, "@Terminal must be the last interceptor of 'run()', but is followed by @FeatureToggle");
  }

  @Test
  public void testLastHiddenInterceptionCompiles() {
    DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
    boolean success = compileInterception(diagnostics, "type = Interception.Type.HIDDEN, last = true");
    assertTrue(success, "last hidden interception must compile: " + diagnostics.getDiagnostics());
  }

  @Test
  public void testLastNonHiddenInterceptionFails() {
    for (String args : List.of("last = true", "type = Interception.Type.ALL, last = true",
                               "type = Interception.Type.PUBLIC, last = true")) {
      DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
      boolean success = compileInterception(diagnostics, args);
      assertFalse(success, "last non-hidden interception must fail to compile: " + args);
      assertErrors(diagnostics, "last = true requires type = HIDDEN, since public interceptors are followed by the hidden ones");
    }
  }


  private void assertErrors(DiagnosticCollector<JavaFileObject> diagnostics, String message) {
    List<String> errors = diagnostics.getDiagnostics().stream()
                                     .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                                     .map(d -> d.getMessage(null))
                                     .toList();
    assertEquals(errors, List.of(message));
  }

  private boolean compileImpl(DiagnosticCollector<JavaFileObject> diagnostics, String annotations) {
    String source = PROLOG + "  " + annotations + """

          public void run() {
          }
        }
        """;
    return compile(diagnostics, source, CLASSNAME,
                   new AllInterceptorAnnotationProcessor(), new HiddenInterceptorAnnotationProcessor());
  }

  private boolean compileInterception(DiagnosticCollector<JavaFileObject> diagnostics, String args) {
    String source = """
        package org.tentackle.apt.fixture;
        import java.lang.annotation.Retention;
        import java.lang.annotation.RetentionPolicy;
        import org.tentackle.reflect.Interception;
        @Retention(RetentionPolicy.RUNTIME)
        @Interception(%s)
        public @interface Final {}
        """.formatted(args);
    return compile(diagnostics, source, "org.tentackle.apt.fixture.Final", new InterceptionAnnotationProcessor());
  }

  private boolean compile(DiagnosticCollector<JavaFileObject> diagnostics, String source, String className,
                          Processor... processors) {
    JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    File outputDir = createTempDir();
    try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, null)) {
      List<String> options = List.of("-d", outputDir.getPath(), "-classpath", classpath());
      JavaCompiler.CompilationTask task = compiler.getTask(
          null, fileManager, diagnostics, options, null, List.of(new StringSource(className, source)));
      task.setProcessors(List.of(processors));
      return task.call();
    }
    catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }

  /**
   * Builds the classpath the fixture sources are compiled against.
   * <p>
   * See {@code NotInterceptableProcessorTest#classpath()}.
   */
  private static String classpath() {
    Set<String> elements = new LinkedHashSet<>();
    for (Class<?> clazz : List.of(Terminal.class, LogIt.class, FeatureToggle.class)) {
      elements.add(classpathEntry(clazz));
    }
    String classPath = System.getProperty("java.class.path");
    if (classPath != null && !classPath.isBlank()) {
      elements.addAll(List.of(classPath.split(File.pathSeparator)));
    }
    return String.join(File.pathSeparator, elements);
  }

  private static String classpathEntry(Class<?> clazz) {
    try {
      return new File(clazz.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
    }
    catch (URISyntaxException ex) {
      throw new IllegalStateException("cannot locate class path entry for " + clazz, ex);
    }
  }

  private static File createTempDir() {
    try {
      return Files.createTempDirectory("last-interceptor-processor-test").toFile();
    }
    catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }


  private static final class StringSource extends SimpleJavaFileObject {

    private final String code;

    StringSource(String className, String code) {
      super(URI.create("string:///" + className.replace('.', '/') + Kind.SOURCE.extension), Kind.SOURCE);
      this.code = code;
    }

    @Override
    public CharSequence getCharContent(boolean ignoreEncodingErrors) {
      return code;
    }
  }

}
