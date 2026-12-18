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
import dev.openfeature.sdk.ImmutableContext;

import org.tentackle.common.Service;

/**
 * Replaces the {@link DefaultEvaluationContextFactory} as an application would do.<br>
 * Passes the tenant as the targeting key.
 */
@Service(EvaluationContextFactory.class)
public class TestEvaluationContextFactory implements EvaluationContextFactory {

  /** Context object that makes the factory fail. */
  public static final Object BROKEN = new Object();

  /**
   * Creates the factory.
   */
  public TestEvaluationContextFactory() {
    // see -Xlint:missing-explicit-ctor since Java 16
  }

  @Override
  public EvaluationContext create(Object context) {
    if (context == BROKEN) {
      throw new IllegalStateException("broken context");
    }
    return switch (context) {
      case GreeterImpl greeter -> new ImmutableContext(greeter.getTenant());
      case String tenant -> new ImmutableContext(tenant);
      case null, default -> null;
    };
  }

}
