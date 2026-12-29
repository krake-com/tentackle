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

package org.tentackle.toggle;

import org.tentackle.common.TentackleRuntimeException;
import org.tentackle.reflect.AbstractInterceptor;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Implementation for the {@link FeatureToggle} interception.
 *
 * @author harald
 */
public final class FeatureToggleInterceptor extends AbstractInterceptor {

  // for fast method lookup
  private record FeatureKey(Class<?> clazz, String feature) {}
  private final ConcurrentHashMap<FeatureKey, Method> methodCache = new ConcurrentHashMap<>();

  private FeatureProvider provider;                               // the feature provider
  private String[] features;                                      // the feature names
  private final Map<String, String> featureMap = new HashMap<>(); // optionally mapped feature names


  /**
   * Creates a {@link FeatureToggle} interceptor.
   */
  public FeatureToggleInterceptor() {
    // see -Xlint:missing-explicit-ctor since Java 16
  }

  @Override
  public void setAnnotation(Annotation annotation) {
    super.setAnnotation(annotation);
    provider = FeatureProviderFactory.getInstance().get(((FeatureToggle) annotation).provider()); // never null
    String[] names = ((FeatureToggle) annotation).value();
    if (names != null) {
      features = new String[names.length];
      for (int i = 0; i < features.length; i++) {
        String name = names[i];
        if (name != null) {
          int ndx = name.indexOf(':');
          if (ndx >= 0) {
            features[i] = name.substring(0, ndx);
            featureMap.put(features[i], name.substring(ndx + 1));
          }
          else {
            features[i] = name;
            featureMap.put(name, name);
          }
        }
      }
    }
  }

  @Override
  public Object proceed(Object delegate, Method method, Object[] args,
                        Object orgDelegate, Method orgMethod, Object[] orgArgs) throws Throwable {

    if (delegate != orgDelegate) {
      throw new TentackleRuntimeException("@FeatureToggle must be the last interceptor in the chain!");
    }
    String feature = provider.evaluate(orgDelegate, features);
    if (feature != null) {
      // map to implementation
      method = findMethod(orgDelegate.getClass(), featureMap.get(feature));
      args = orgArgs;
    }

    try {
      return method.invoke(delegate, args);
    }
    catch (IllegalAccessException e) {
      method.setAccessible(true);
      return method.invoke(delegate, args);
    }
  }


  /**
   * Finds a method declared by the given class or one of its superclasses.<br>
   * Non-public methods are found as well.
   *
   * @param clazz the class
   * @param name the method name
   * @return the method
   * @throws NoSuchMethodException if no such method
   */
  private Method findMethod(Class<?> clazz, String name) throws NoSuchMethodException {
    FeatureKey key = new FeatureKey(clazz, name);
    // fast lookup
    Method cachedMethod = methodCache.get(key);
    if (cachedMethod != null) {
      return cachedMethod;
    }

    // determine once
    outer:
    for (Class<?> cls = clazz; cls != null; cls = cls.getSuperclass()) {
      for (Method method : cls.getDeclaredMethods()) {
        Feature annotation = method.getAnnotation(Feature.class);
        if (annotation != null) {
          if (annotation.value().equals(name)) {
            cachedMethod = method;
            break outer;
          }
        }
      }
    }
    if (cachedMethod == null) {
      throw new NoSuchMethodException(clazz + " does not contain a method annotated with @Feature(\"" + name + "\")");
    }

    methodCache.putIfAbsent(key, cachedMethod);
    return cachedMethod;
  }

}
