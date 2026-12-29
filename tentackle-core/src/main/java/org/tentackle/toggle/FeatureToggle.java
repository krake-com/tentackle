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

import org.tentackle.reflect.Interception;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Annotation to redirect the method invocation to implementations of a feature.
 * <p>
 * This is a hidden interceptor, i.e. must be applied to the implementation of
 * an {@link org.tentackle.reflect.Interceptable}, usually the domain implementation of a PDO.
 * <p>
 * A typical usage looks like this:
 * <pre>{@code
 *   @Override
 *   @FeatureToggle("billingV2")
 *   public void createPendingInvoices(Customer customer) {
 *     // default implementation
 *   }
 *
 *   @Feature("billingV2")
 *   private void createPendingInvoicesV2(Customer customer) {
 *     // the feature implementation
 *   }
 * }</pre>
 *
 * Reads: if the feature is enabled, the method {@code createPendingInvoicesV2} is invoked,
 * otherwise the default implementation is invoked.<br>
 * The default implementation and the feature implementation must have the same signature.
 * This can and should be validated by the {@code features} goal of the {@code tentackle-check-maven-plugin}.
 * <p>
 * Optionally, if a feature name contains a colon, the name after the colon is the name of the feature implementation.
 * That enables to use the same feature toggle multiple times for different methods within the same class.
 * <p>
 * Example:
 * <pre>{@code
 *   @Override
 *   @FeatureToggle("billingV2:sendV2")
 *   public void sendInvoices() {
 *     // default implementation
 *   }
 *
 *   @Feature("sendV2")
 *   private void sendInvoicesV2() {
 *     // the feature implementation
 *   }
 * }</pre>
 *
 * The feature toggle can redirect to more than one implementation (more than one feature).
 * The feature provider decides which feature to use.
 * <p>
 * Example:
 * <pre>{@code
 *   @Override
 *   @FeatureToggle({ "billingV2", "billingV3" })
 *   public void createPendingInvoices(Customer customer) {
 *     // default implementation
 *   }
 *
 *   @Feature("billingV2")
 *   private void createPendingInvoicesV2(Customer customer) {
 *     // the feature "billingV2" implementation
 *   }
 *
 *   @Feature("billingV3")
 *   private void createPendingInvoicesV3(Customer customer) {
 *     // the feature "billingV3" implementation
 *   }
 * }</pre>
 *
 * Multiple feature providers can exist concurrently. Feature providers are distinguished by their name.
 * The default provider's name is the empty string. Unless replaced by the application, it is the
 * {@link DefaultFeatureProvider}, backed by the {@link org.tentackle.prefs.PersistedPreferences}.
 * </p>
 * <pre>{@code
 *   @Override
 *   @FeatureToggle(value="billingV2", provider="openfeature")
 *   public void createPendingInvoices(Customer customer) {
 *     // default implementation
 *   }
 *
 *   @Feature("billingV2")
 *   private void createPendingInvoicesV2(Customer customer) {
 *     // the feature implementation
 *   }
 * }</pre>
 * Important: a feature toggle must be the last interceptor in the chain of interceptors!<br>
 * This is verified at compile time, since the toggle is declared with {@code last = true}.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Interception(implementedBy=FeatureToggleInterceptor.class, type = Interception.Type.HIDDEN, last = true)
public @interface FeatureToggle {

  /**
   * The feature name(s).
   *
   * @return the feature name array
   */
  String[] value();

  /**
   * The name of the feature provider.
   * <p>
   * If missing, the default provider is used.
   *
   * @return the feature provider name
   */
  String provider() default "";

}
