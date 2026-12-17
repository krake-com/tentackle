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

import org.tentackle.common.AnnotationProcessor;
import org.tentackle.reflect.Interception;
import org.tentackle.reflect.Interceptor;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.tools.Diagnostic.Kind;
import java.util.Map;
import java.util.Set;

/**
 * Processor for the {@code @Interception} annotation.<br>
 * Provides annotation checking during compilation and IDE editing.
 * <p>
 * Verifies that at most one of {@code implementedBy}, {@code implementedByName} and {@code implementedByService}
 * is given, and that {@code last = true} is only used with {@code type = HIDDEN}.
 *
 * @author harald
 */
@SupportedAnnotationTypes("org.tentackle.reflect.Interception")
@AnnotationProcessor
public class InterceptionAnnotationProcessor extends AbstractProcessor {

  private static final String ANNO_NAME = Interception.class.getName();


  /**
   * Creates the processor for the {@code @Interception} annotation.
   */
  public InterceptionAnnotationProcessor() {
    // see -Xlint:missing-explicit-ctor since Java 16
  }

  @Override
  public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
    for (TypeElement annotation: annotations) {
      processAnnotation(annotation, roundEnv);
    }
    return true;    // claimed
  }

  @Override
  public SourceVersion getSupportedSourceVersion() {
    return SourceVersion.latest();
  }

  private void processAnnotation(TypeElement annotationType, RoundEnvironment roundEnv) {

    for (Element element : roundEnv.getElementsAnnotatedWith(annotationType)) {
      if (element.getKind().equals(ElementKind.ANNOTATION_TYPE)) {
        for (AnnotationMirror annoMirror : element.getAnnotationMirrors()) {
          if (annoMirror.getAnnotationType().toString().equals(ANNO_NAME)) {
            // verify that only one of the three args is given
            int validCount = 0;
            boolean last = false;
            boolean hidden = false;
            for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> entry :
                annoMirror.getElementValues().entrySet()) {
              String parName = entry.getKey().getSimpleName().toString();
              String parValue = entry.getValue().toString();
              if ("implementedBy".equals(parName) && !Interceptor.class.getName().equals(parValue) ||
                  "implementedByName".equals(parName) && !parValue.isEmpty() ||
                  "implementedByService".equals(parName) && !parValue.isEmpty()) {
                validCount++;
              }
              else if ("last".equals(parName)) {
                last = Boolean.TRUE.equals(entry.getValue().getValue());
              }
              else if ("type".equals(parName)) {
                hidden = entry.getValue().getValue() instanceof VariableElement typeConstant &&
                         typeConstant.getSimpleName().contentEquals(Interception.Type.HIDDEN.name());
              }
            }
            if (last && !hidden) {
              processingEnv.getMessager().printMessage(
                  Kind.ERROR,
                  "last = true requires type = HIDDEN, since public interceptors are followed by the hidden ones",
                  element);
            }
            if (validCount > 1) {
              processingEnv.getMessager().printMessage(
                  Kind.ERROR,
                  "only one of implementedBy, implementedByName or implementedByService must be specified",
                  element);
            }
          }
        }
      }
      else {
        processingEnv.getMessager().printMessage(
                  Kind.ERROR,
                  "annotated element '" + element + "' is not an annotation",
                  element);
      }
    }
  }

}
