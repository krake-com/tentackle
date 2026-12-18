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

package org.tentackle.openfeature;

import dev.openfeature.sdk.EvaluationContext;

import org.tentackle.common.ServiceFactory;


interface EvaluationContextFactoryHolder {
  EvaluationContextFactory INSTANCE = ServiceFactory.createService(EvaluationContextFactory.class,
                                                                   DefaultEvaluationContextFactory.class);
}


/**
 * Creates the OpenFeature {@link EvaluationContext} for a feature request.
 * <p>
 * The evaluation context tells OpenFeature on whose behalf a feature is evaluated, such as a user or a tenant.
 * Rollout strategies and targeting rules depend on it.
 * <p>
 * The {@link DefaultEvaluationContextFactory} does not provide a context. Applications replace it by a
 * factory annotated with {@code @Service(EvaluationContextFactory.class)}:
 * <pre>{@code
 *   @Service(EvaluationContextFactory.class)
 *   public class MyEvaluationContextFactory implements EvaluationContextFactory {
 *
 *     @Override
 *     public EvaluationContext create(Object context) {
 *       if (context instanceof DomainContextProvider provider) {    // domain delegates of PDOs and operations
 *         return new ImmutableContext(Long.toString(provider.getDomainContext().getSessionInfo().getUserId()));
 *       }
 *       return null;
 *     }
 *   }
 * }</pre>
 * The factory is a singleton and must be threadsafe. It is invoked for each feature request, i.e. for each
 * invocation of a toggled method, and should therefore be fast.
 */
public interface EvaluationContextFactory {

  /**
   * The singleton.
   *
   * @return the singleton
   */
  static EvaluationContextFactory getInstance() {
    return EvaluationContextFactoryHolder.INSTANCE;
  }


  /**
   * Creates the evaluation context.
   * <p>
   * Keep in mind that the OpenFeature provider may send the context to an external service.
   * <p>
   * If the method throws a {@link RuntimeException}, the feature is not evaluated at all and considered to be
   * disabled, since an evaluation without the context could enable it by mistake.
   *
   * @param context the context object of the feature request, null if none. For feature toggles, this is the object
   *                implementing the toggled method, such as the domain delegate of a PDO.
   * @return the evaluation context, null if none
   */
  EvaluationContext create(Object context);

}
