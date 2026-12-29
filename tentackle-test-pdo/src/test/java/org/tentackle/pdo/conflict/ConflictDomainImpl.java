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

import org.tentackle.domain.AbstractDomainObject;
import org.tentackle.pdo.InvokeInBuddyDelegate;
import org.tentackle.pdo.NotInvokedInBuddyDelegateException;

import java.io.Serial;

/**
 * Domain implementation of the conflicting test PDO.<br>
 * Redirects methods to the persistence delegate.
 */
public abstract class ConflictDomainImpl extends AbstractDomainObject<ConflictPdo, ConflictDomainImpl>
       implements ConflictDomain {

  @Serial
  private static final long serialVersionUID = 1L;

  /**
   * Creates the domain object.
   */
  public ConflictDomainImpl() {
    // see -Xlint:missing-explicit-ctor
  }

  /**
   * Still a conflict: declared in {@link ConflictPersistence} as well.
   *
   * @return the label
   */
  @Override
  @InvokeInBuddyDelegate
  public String getLabel() {
    throw new NotInvokedInBuddyDelegateException();
  }

  /**
   * No conflict: invoked in the persistence implementation on purpose.
   */
  @Override
  @InvokeInBuddyDelegate
  public void prepareSetFields() {
    throw new NotInvokedInBuddyDelegateException();
  }

}
