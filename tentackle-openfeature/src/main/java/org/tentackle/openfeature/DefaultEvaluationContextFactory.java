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

import org.tentackle.common.Service;

/**
 * The default evaluation context factory.
 * <p>
 * Provides no evaluation context at all. What is passed to OpenFeature, and thus possibly to an
 * external service, is deliberately left to the application.
 */
@Service(EvaluationContextFactory.class)
public class DefaultEvaluationContextFactory implements EvaluationContextFactory {

  /**
   * Creates the factory.
   */
  public DefaultEvaluationContextFactory() {
    // see -Xlint:missing-explicit-ctor since Java 16
  }

  @Override
  public EvaluationContext create(Object context) {
    return null;
  }

}
