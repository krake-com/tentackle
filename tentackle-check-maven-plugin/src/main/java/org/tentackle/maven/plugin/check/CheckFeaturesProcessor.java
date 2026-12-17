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

import org.tentackle.buildsupport.AbstractTentackleProcessor;
import org.tentackle.reflect.Interception;
import org.tentackle.toggle.Feature;
import org.tentackle.toggle.FeatureToggle;

import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.annotation.processing.SupportedOptions;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.PrimitiveType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

/**
 * Feature toggle checker processor.<br>
 * Verifies that each {@code @FeatureToggle} finds its {@code @Feature} implementations the way the
 * {@code FeatureToggleInterceptor} looks them up at runtime, that each toggle is the last interceptor
 * of its method, that no toggle is applied to an interface and that no {@code @Feature} is orphaned.
 * <p>
 * The source classes are collected during the rounds and checked when processing is over.
 * Errors are reported via the {@code Messager} and fail the build. Warnings are collected and
 * logged by the mojo.
 *
 * @author harald
 */
@SupportedOptions("verbosity")
@SupportedAnnotationTypes("*")
public class CheckFeaturesProcessor extends AbstractTentackleProcessor {

  private static final String FEATURE_CLASSNAME = Feature.class.getName();

  private static final String FEATURE_TOGGLE_CLASSNAME = FeatureToggle.class.getName();

  private static final String INTERCEPTION_CLASSNAME = Interception.class.getName();

  private static final String RETENTION_CLASSNAME = Retention.class.getName();


  /**
   * A {@code @FeatureToggle} method.
   *
   * @param method the annotated method
   * @param clazz the class declaring the method
   * @param implNames the names of the feature implementations, i.e. the part after the colon, if any
   * @param provider the name of the feature provider, empty for the default provider
   */
  private record Toggle(ExecutableElement method, TypeElement clazz, List<String> implNames, String provider) {}

  /**
   * A {@code @Feature} method.
   *
   * @param method the annotated method
   * @param clazz the class declaring the method
   * @param name the feature implementation name
   */
  private record FeatureImpl(ExecutableElement method, TypeElement clazz, String name) {}


  private boolean failOnOrphans = true;
  private final List<String> errors;
  private int toggleCount;
  private int featureCount;
  private final List<String> warnings;
  private final Map<String, List<String>> providerUsages;

  /**
   * The qualified names of the source classes of the current compilation task.
   */
  private final Set<String> classNames;

  /**
   * The qualified names of the source interfaces of the current compilation task.
   */
  private final Set<String> interfaceNames;

  /**
   * The messages already reported.<br>
   * The same finding may show up for several classes of a hierarchy.
   */
  private final Set<String> reported;

  private Elements elements;
  private Types types;


  /**
   * Creates the processor.
   */
  public CheckFeaturesProcessor() {
    errors = new ArrayList<>();
    warnings = new ArrayList<>();
    providerUsages = new LinkedHashMap<>();
    classNames = new LinkedHashSet<>();
    interfaceNames = new LinkedHashSet<>();
    reported = new HashSet<>();
  }


  /**
   * Returns whether orphaned features are errors.
   *
   * @return true if errors, false if warnings
   */
  public boolean isFailOnOrphans() {
    return failOnOrphans;
  }

  /**
   * Sets whether orphaned features are errors.
   *
   * @param failOnOrphans true if errors (default), false if warnings
   */
  public void setFailOnOrphans(boolean failOnOrphans) {
    this.failOnOrphans = failOnOrphans;
  }

  /**
   * Gets the errors.<br>
   * They are reported via the {@code Messager} as well, but the compiler may drop them,
   * for example, if the maximum number of errors is exceeded due to compilation errors.
   *
   * @return the error messages
   */
  public List<String> getErrors() {
    return errors;
  }

  /**
   * Gets the warnings.
   *
   * @return the warning messages
   */
  public List<String> getWarnings() {
    return warnings;
  }

  /**
   * Gets the number of {@code @FeatureToggle} methods found in the sources.
   *
   * @return the toggle count
   */
  public int getToggleCount() {
    return toggleCount;
  }

  /**
   * Gets the number of {@code @Feature} methods found in the sources.
   *
   * @return the feature count
   */
  public int getFeatureCount() {
    return featureCount;
  }

  /**
   * Gets the feature providers referred to by the toggles in the sources.
   *
   * @return the map of provider names (empty string for the default provider) to the toggles using them
   */
  public Map<String, List<String>> getProviderUsages() {
    return providerUsages;
  }


  @Override
  public synchronized void init(ProcessingEnvironment processingEnv) {
    super.init(processingEnv);
    // a new compilation task: elements of a former task are invalid
    classNames.clear();
    interfaceNames.clear();
    elements = processingEnv.getElementUtils();
    types = processingEnv.getTypeUtils();
  }

  @Override
  public boolean process(Set<? extends TypeElement> annotationTypes, RoundEnvironment roundEnv) {
    if (roundEnv.processingOver()) {
      check();
    }
    else {
      for (Element element : roundEnv.getRootElements()) {
        collectClasses(element);
      }
    }
    return false;
  }


  /**
   * Collects the classes and interfaces, including the nested ones.
   *
   * @param element the root element
   */
  private void collectClasses(Element element) {
    if (element instanceof TypeElement typeElement) {
      ElementKind kind = typeElement.getKind();
      String name = typeElement.getQualifiedName().toString();
      if (!name.isEmpty()) {    // not local or anonymous
        if (kind == ElementKind.CLASS || kind == ElementKind.ENUM || kind == ElementKind.RECORD) {
          classNames.add(name);
        }
        else if (kind == ElementKind.INTERFACE) {
          interfaceNames.add(name);
        }
      }
      for (Element enclosed : typeElement.getEnclosedElements()) {
        collectClasses(enclosed);
      }
    }
  }


  /**
   * Runs the checks on all collected source classes.
   */
  private void check() {
    List<TypeElement> sourceClasses = new ArrayList<>();
    for (String name : classNames) {
      TypeElement typeElement = elements.getTypeElement(name);
      if (typeElement != null) {
        sourceClasses.add(typeElement);
      }
    }

    // toggles and features declared in the sources
    List<Toggle> sourceToggles = new ArrayList<>();
    List<FeatureImpl> sourceFeatures = new ArrayList<>();
    for (TypeElement clazz : sourceClasses) {
      sourceToggles.addAll(getToggles(clazz, true));
      sourceFeatures.addAll(getFeatures(clazz, true));
    }
    toggleCount += sourceToggles.size();
    featureCount += sourceFeatures.size();

    for (Toggle toggle : sourceToggles) {
      providerUsages.computeIfAbsent(toggle.provider(), _ -> new ArrayList<>()).add(label(toggle.method()));
      checkToggle(toggle, sourceClasses);
      checkLastInterceptor(toggle);
    }

    for (String name : interfaceNames) {
      TypeElement typeElement = elements.getTypeElement(name);
      if (typeElement != null) {
        checkInterface(typeElement);
      }
    }

    for (TypeElement clazz : sourceClasses) {
      checkDuplicates(clazz);
    }

    // all toggles that may refer to a feature in the sources, including those of superclasses
    Set<Toggle> allToggles = new LinkedHashSet<>(sourceToggles);
    for (TypeElement clazz : sourceClasses) {
      for (TypeElement cls : chain(clazz)) {
        allToggles.addAll(getToggles(cls, false));
      }
    }
    for (FeatureImpl feature : sourceFeatures) {
      checkOrphan(feature, allToggles);
    }

    classNames.clear();
    interfaceNames.clear();
  }


  /**
   * Checks a toggle.
   *
   * @param toggle the toggle
   * @param sourceClasses all classes of the sources
   */
  private void checkToggle(Toggle toggle, List<TypeElement> sourceClasses) {
    for (String implName : toggle.implNames()) {
      FeatureImpl feature = findFeature(toggle.clazz(), implName);
      if (feature != null) {
        checkSignature(toggle, feature);
      }
      else if (toggle.clazz().getModifiers().contains(Modifier.ABSTRACT)) {
        // the runtime class is a subclass: each must provide the feature
        List<TypeElement> subclasses = getConcreteSubclasses(toggle.clazz(), sourceClasses);
        if (subclasses.isEmpty()) {
          error(toggle.method(), "@FeatureToggle " + label(toggle.method()) +
                                 ": no method annotated with @Feature(\"" + implName + "\") found in " +
                                 toggle.clazz().getQualifiedName() + ", its superclasses or any concrete subclass");
        }
        for (TypeElement subclass : subclasses) {
          FeatureImpl subFeature = findFeature(subclass, implName);
          if (subFeature != null) {
            checkSignature(toggle, subFeature);
          }
          else {
            error(toggle.method(), "@FeatureToggle " + label(toggle.method()) +
                                   ": no method annotated with @Feature(\"" + implName + "\") found in " +
                                   subclass.getQualifiedName() + " or its superclasses");
          }
        }
      }
      else {
        error(toggle.method(), "@FeatureToggle " + label(toggle.method()) +
                               ": no method annotated with @Feature(\"" + implName + "\") found in " +
                               toggle.clazz().getQualifiedName() + " or its superclasses");
      }
    }
  }

  /**
   * Checks that the toggle is the last interceptor in the chain.<br>
   * The {@code FeatureToggleInterceptor} replaces the method invoked at the end of the chain and fails
   * at runtime if it is not the last one. Since {@code @FeatureToggle} is a hidden interceptor, the public
   * interceptors of the interface method always come first. The hidden interceptors follow in the order of
   * the annotations of the implementing method, so no interceptor annotation may follow the toggle.
   *
   * @param toggle the toggle
   */
  private void checkLastInterceptor(Toggle toggle) {
    StringJoiner followers = new StringJoiner(", ");
    boolean toggleFound = false;
    for (AnnotationMirror mirror : toggle.method().getAnnotationMirrors()) {
      if (mirror.getAnnotationType().asElement() instanceof TypeElement annotationType) {
        if (annotationType.getQualifiedName().contentEquals(FEATURE_TOGGLE_CLASSNAME)) {
          toggleFound = true;
        }
        else if (toggleFound && isInterceptor(annotationType)) {
          followers.add("@" + annotationType.getSimpleName());
        }
      }
    }
    if (followers.length() > 0) {
      error(toggle.method(), "@FeatureToggle " + label(toggle.method()) +
                             ": must be the last interceptor, but is followed by " + followers);
    }
  }

  /**
   * Checks whether an annotation type is an interceptor annotation.<br>
   * Only annotations retained at runtime are seen by the interceptor chain.
   *
   * @param annotationType the annotation type
   * @return true if annotated with {@code @Interception} and retained at runtime
   */
  private boolean isInterceptor(TypeElement annotationType) {
    if (getMirror(annotationType, INTERCEPTION_CLASSNAME) == null) {
      return false;
    }
    AnnotationMirror retention = getMirror(annotationType, RETENTION_CLASSNAME);
    return retention != null &&
           getValue(retention, "value") instanceof VariableElement policy &&
           policy.getSimpleName().contentEquals(RetentionPolicy.RUNTIME.name());
  }

  /**
   * Checks that no method of an interface is annotated with {@code @FeatureToggle}.<br>
   * The toggle is a hidden interceptor: the interceptor chain ignores it in interfaces.
   *
   * @param iface the interface
   */
  private void checkInterface(TypeElement iface) {
    for (Element element : iface.getEnclosedElements()) {
      if (element instanceof ExecutableElement method && element.getKind() == ElementKind.METHOD &&
          getMirror(method, FEATURE_TOGGLE_CLASSNAME) != null) {
        error(method, "@FeatureToggle " + label(method) +
                      ": hidden interceptor not allowed in an interface, apply it to the implementation");
      }
    }
  }

  /**
   * Checks that the feature method can be invoked instead of the toggle method.
   *
   * @param toggle the toggle
   * @param feature the feature
   */
  private void checkSignature(Toggle toggle, FeatureImpl feature) {
    ExecutableElement toggleMethod = toggle.method();
    ExecutableElement featureMethod = feature.method();
    String prefix = "@Feature(\"" + feature.name() + "\") " + label(featureMethod) + ": ";

    // the parameters: the arguments of the toggle method are passed as they are
    List<TypeMirror> toggleParams = erasedParameterTypes(toggleMethod);
    List<TypeMirror> featureParams = erasedParameterTypes(featureMethod);
    boolean paramsMatch = toggleParams.size() == featureParams.size();
    for (int i = 0; paramsMatch && i < toggleParams.size(); i++) {
      paramsMatch = types.isSameType(toggleParams.get(i), featureParams.get(i));
    }
    if (!paramsMatch) {
      error(featureMethod, prefix + "parameters " + format(featureParams) + " don't match " +
                           format(toggleParams) + " of @FeatureToggle " + label(toggleMethod));
    }

    // the return type: the result is returned via the proxy
    TypeMirror toggleReturn = types.erasure(toggleMethod.getReturnType());
    TypeMirror featureReturn = types.erasure(featureMethod.getReturnType());
    if (!isReturnTypeCompatible(toggleReturn, featureReturn)) {
      error(featureMethod, prefix + "return type " + featureReturn + " is not compatible with " +
                           toggleReturn + " of @FeatureToggle " + label(toggleMethod));
    }

    // checked exceptions not declared by the toggle method end up as UndeclaredThrowableException
    for (TypeMirror thrown : featureMethod.getThrownTypes()) {
      TypeMirror thrownType = types.erasure(thrown);
      if (isChecked(thrownType) && !isDeclared(thrownType, toggleMethod)) {
        warning(prefix + "checked exception " + thrownType + " is not declared by @FeatureToggle " +
                label(toggleMethod));
      }
    }
  }

  /**
   * Checks whether the result of the feature method can be returned by the toggle method.
   *
   * @param toggleReturn the erased return type of the toggle method
   * @param featureReturn the erased return type of the feature method
   * @return true if compatible
   */
  private boolean isReturnTypeCompatible(TypeMirror toggleReturn, TypeMirror featureReturn) {
    if (toggleReturn.getKind() == TypeKind.VOID) {
      return featureReturn.getKind() == TypeKind.VOID;
    }
    if (toggleReturn.getKind().isPrimitive()) {
      return types.isSameType(toggleReturn, featureReturn);
    }
    if (featureReturn.getKind() == TypeKind.VOID) {
      return false;
    }
    if (featureReturn.getKind().isPrimitive()) {
      // boxed by Method.invoke
      featureReturn = types.boxedClass((PrimitiveType) featureReturn).asType();
    }
    return types.isSubtype(featureReturn, toggleReturn);
  }

  /**
   * Checks whether an exception is a checked exception.
   *
   * @param exceptionType the erased exception type
   * @return true if checked
   */
  private boolean isChecked(TypeMirror exceptionType) {
    return !isSubtypeOf(exceptionType, RuntimeException.class.getName()) &&
           !isSubtypeOf(exceptionType, Error.class.getName());
  }

  /**
   * Checks whether an exception is declared by a method.
   *
   * @param exceptionType the erased exception type
   * @param method the method
   * @return true if the exception or one of its superclasses is declared
   */
  private boolean isDeclared(TypeMirror exceptionType, ExecutableElement method) {
    for (TypeMirror declared : method.getThrownTypes()) {
      if (types.isSubtype(exceptionType, types.erasure(declared))) {
        return true;
      }
    }
    return false;
  }

  /**
   * Checks whether a type is a subtype of a class given by name.
   *
   * @param type the type
   * @param className the class name
   * @return true if subtype
   */
  private boolean isSubtypeOf(TypeMirror type, String className) {
    TypeElement typeElement = elements.getTypeElement(className);
    return typeElement != null && types.isSubtype(type, types.erasure(typeElement.asType()));
  }


  /**
   * Checks that a feature name is not used more than once within the hierarchy of a class.<br>
   * The runtime would silently pick the first one found.
   *
   * @param clazz the class
   */
  private void checkDuplicates(TypeElement clazz) {
    Map<String, List<FeatureImpl>> featureMap = new LinkedHashMap<>();
    for (TypeElement cls : chain(clazz)) {
      for (FeatureImpl feature : getFeatures(cls, false)) {
        featureMap.computeIfAbsent(feature.name(), _ -> new ArrayList<>()).add(feature);
      }
    }
    for (Map.Entry<String, List<FeatureImpl>> entry : featureMap.entrySet()) {
      List<FeatureImpl> features = entry.getValue();
      for (int i = 0; i < features.size(); i++) {
        FeatureImpl first = features.get(i);
        for (int j = i + 1; j < features.size(); j++) {
          FeatureImpl second = features.get(j);
          // an overriding method is the same implementation
          if (!elements.overrides(first.method(), second.method(), first.clazz()) &&
              !elements.overrides(second.method(), first.method(), second.clazz())) {
            error(first.method(), "@Feature(\"" + entry.getKey() + "\") declared more than once in the hierarchy of " +
                                  clazz.getQualifiedName() + ": " + label(first.method()) + " and " +
                                  label(second.method()));
          }
        }
      }
    }
  }


  /**
   * Checks that a feature is referred to by a toggle.<br>
   * The toggle must be declared in a class of the same hierarchy line, i.e. in the class of the feature,
   * one of its superclasses or one of its subclasses.
   *
   * @param feature the feature declared in the sources
   * @param toggles all toggles that may refer to it
   */
  private void checkOrphan(FeatureImpl feature, Set<Toggle> toggles) {
    TypeMirror featureClass = types.erasure(feature.clazz().asType());
    for (Toggle toggle : toggles) {
      if (toggle.implNames().contains(feature.name())) {
        TypeMirror toggleClass = types.erasure(toggle.clazz().asType());
        if (types.isSubtype(toggleClass, featureClass) || types.isSubtype(featureClass, toggleClass)) {
          return;
        }
      }
    }
    String message = "@Feature(\"" + feature.name() + "\") " + label(feature.method()) +
                     " is not referred to by any @FeatureToggle";
    if (failOnOrphans) {
      error(feature.method(), message);
    }
    else {
      warning(message);
    }
  }


  /**
   * Finds the feature implementation as the {@code FeatureToggleInterceptor} does.
   *
   * @param clazz the runtime class
   * @param implName the name of the feature implementation
   * @return the feature, null if not found
   */
  private FeatureImpl findFeature(TypeElement clazz, String implName) {
    for (TypeElement cls : chain(clazz)) {
      for (FeatureImpl feature : getFeatures(cls, false)) {
        if (feature.name().equals(implName)) {
          return feature;
        }
      }
    }
    return null;
  }

  /**
   * Gets the concrete subclasses of a class among the sources.
   *
   * @param clazz the class
   * @param sourceClasses all classes of the sources
   * @return the concrete subclasses
   */
  private List<TypeElement> getConcreteSubclasses(TypeElement clazz, List<TypeElement> sourceClasses) {
    List<TypeElement> subclasses = new ArrayList<>();
    TypeMirror type = types.erasure(clazz.asType());
    for (TypeElement sourceClass : sourceClasses) {
      if (!sourceClass.equals(clazz) && !sourceClass.getModifiers().contains(Modifier.ABSTRACT) &&
          types.isSubtype(types.erasure(sourceClass.asType()), type)) {
        subclasses.add(sourceClass);
      }
    }
    return subclasses;
  }

  /**
   * Gets the class and its superclasses, up to but excluding {@code java.lang.Object}.<br>
   * Interfaces are not part of the chain, since the interceptor doesn't look there either.
   *
   * @param clazz the class
   * @return the chain, starting with the class itself
   */
  private List<TypeElement> chain(TypeElement clazz) {
    List<TypeElement> chain = new ArrayList<>();
    TypeElement cls = clazz;
    while (cls != null && !cls.getQualifiedName().contentEquals(Object.class.getName())) {
      chain.add(cls);
      TypeMirror superclass = cls.getSuperclass();
      cls = superclass instanceof DeclaredType declaredType &&
            declaredType.asElement() instanceof TypeElement superElement ? superElement : null;
    }
    return chain;
  }


  /**
   * Gets the toggles declared by a class.
   *
   * @param clazz the class
   * @param check true to check and report malformed names
   * @return the toggles with valid feature names
   */
  private List<Toggle> getToggles(TypeElement clazz, boolean check) {
    List<Toggle> toggles = new ArrayList<>();
    for (Element element : clazz.getEnclosedElements()) {
      if (element instanceof ExecutableElement method && element.getKind() == ElementKind.METHOD) {
        AnnotationMirror mirror = getMirror(method, FEATURE_TOGGLE_CLASSNAME);
        if (mirror != null) {
          List<String> implNames = new ArrayList<>();
          List<String> names = getStringArray(mirror, "value");
          if (names.isEmpty() && check) {
            error(method, "@FeatureToggle " + label(method) + ": no feature name");
          }
          for (String name : names) {
            String implName = getImplName(name);
            if (implName != null) {
              implNames.add(implName);
            }
            else if (check) {
              error(method, "@FeatureToggle " + label(method) + ": malformed feature name \"" + name + "\"");
            }
          }
          toggles.add(new Toggle(method, clazz, implNames, getString(mirror, "provider")));
        }
      }
    }
    return toggles;
  }

  /**
   * Gets the name of the implementation from a feature name of a toggle.
   *
   * @param name the feature name, optionally followed by a colon and the implementation name
   * @return the implementation name, null if malformed
   */
  private String getImplName(String name) {
    if (name == null) {
      return null;
    }
    int ndx = name.indexOf(':');
    if (ndx < 0) {
      return name.isBlank() ? null : name;
    }
    String featureName = name.substring(0, ndx);
    String implName = name.substring(ndx + 1);
    return featureName.isBlank() || implName.isBlank() || implName.indexOf(':') >= 0 ? null : implName;
  }

  /**
   * Gets the features declared by a class.
   *
   * @param clazz the class
   * @param check true to check and report malformed names
   * @return the features with valid names
   */
  private List<FeatureImpl> getFeatures(TypeElement clazz, boolean check) {
    List<FeatureImpl> features = new ArrayList<>();
    for (Element element : clazz.getEnclosedElements()) {
      if (element instanceof ExecutableElement method && element.getKind() == ElementKind.METHOD) {
        AnnotationMirror mirror = getMirror(method, FEATURE_CLASSNAME);
        if (mirror != null) {
          String name = getString(mirror, "value");
          if (name.isBlank() || name.indexOf(':') >= 0) {
            if (check) {
              error(method, "@Feature " + label(method) + ": malformed name \"" + name + "\"");
            }
          }
          else {
            features.add(new FeatureImpl(method, clazz, name));
          }
        }
      }
    }
    return features;
  }


  /**
   * Gets the mirror of an annotation.
   *
   * @param element the annotated element
   * @param annotationName the qualified name of the annotation type
   * @return the mirror, null if the element is not annotated with it
   */
  private AnnotationMirror getMirror(Element element, String annotationName) {
    for (AnnotationMirror mirror : element.getAnnotationMirrors()) {
      if (mirror.getAnnotationType().asElement() instanceof TypeElement typeElement &&
          typeElement.getQualifiedName().contentEquals(annotationName)) {
        return mirror;
      }
    }
    return null;
  }

  /**
   * Gets the value of an annotation element, including its default.
   *
   * @param mirror the annotation mirror
   * @param name the name of the annotation element
   * @return the value, null if no such element
   */
  private Object getValue(AnnotationMirror mirror, String name) {
    for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> entry :
         elements.getElementValuesWithDefaults(mirror).entrySet()) {
      if (entry.getKey().getSimpleName().contentEquals(name)) {
        return entry.getValue().getValue();
      }
    }
    return null;
  }

  /**
   * Gets a string value of an annotation element.
   *
   * @param mirror the annotation mirror
   * @param name the name of the annotation element
   * @return the string, empty if missing
   */
  private String getString(AnnotationMirror mirror, String name) {
    Object value = getValue(mirror, name);
    return value instanceof String str ? str : "";
  }

  /**
   * Gets a string array value of an annotation element.
   *
   * @param mirror the annotation mirror
   * @param name the name of the annotation element
   * @return the strings, empty if missing
   */
  private List<String> getStringArray(AnnotationMirror mirror, String name) {
    Object value = getValue(mirror, name);
    if (value instanceof String str) {
      return List.of(str);
    }
    List<String> strings = new ArrayList<>();
    if (value instanceof List<?> list) {
      for (Object item : list) {
        if (item instanceof AnnotationValue annotationValue && annotationValue.getValue() instanceof String str) {
          strings.add(str);
        }
      }
    }
    return strings;
  }


  /**
   * Gets the erased parameter types of a method.
   *
   * @param method the method
   * @return the erased types
   */
  private List<TypeMirror> erasedParameterTypes(ExecutableElement method) {
    List<TypeMirror> paramTypes = new ArrayList<>();
    method.getParameters().forEach(param -> paramTypes.add(types.erasure(param.asType())));
    return paramTypes;
  }

  /**
   * Formats a parameter list.
   *
   * @param paramTypes the parameter types
   * @return the formatted list
   */
  private String format(List<TypeMirror> paramTypes) {
    StringJoiner joiner = new StringJoiner(", ", "(", ")");
    paramTypes.forEach(type -> joiner.add(type.toString()));
    return joiner.toString();
  }

  /**
   * Creates the label of a method.
   *
   * @param method the method
   * @return the label as {@code <class>#<method>}
   */
  private String label(ExecutableElement method) {
    Element enclosing = method.getEnclosingElement();
    String className = enclosing instanceof TypeElement typeElement ?
                       typeElement.getQualifiedName().toString() : String.valueOf(enclosing);
    return className + "#" + method.getSimpleName();
  }


  /**
   * Reports an error once.
   *
   * @param element the element the error refers to
   * @param message the message
   */
  private void error(Element element, String message) {
    if (reported.add(message)) {
      errors.add(message);
      getProcessingEnvironment().getMessager().printMessage(Diagnostic.Kind.ERROR, message, element);
    }
  }

  /**
   * Records a warning once.
   *
   * @param message the message
   */
  private void warning(String message) {
    if (reported.add(message)) {
      warnings.add(message);
    }
  }

}
