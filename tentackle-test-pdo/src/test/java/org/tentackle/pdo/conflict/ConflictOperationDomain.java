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

import org.tentackle.pdo.DomainOperation;
import org.tentackle.session.SessionHolder;

/**
 * Domain interface of the conflicting test operation.
 */
public interface ConflictOperationDomain extends DomainOperation<ConflictOperation>, SharedNaming {

  /**
   * Conflicts with {@link ConflictOperationPersistence#getLabel()}.
   *
   * @return the label
   */
  String getLabel();

  /**
   * Conflicts with the persistence implementation's {@code getSessionHolder()}.
   *
   * @return the session holder
   */
  SessionHolder getSessionHolder();

  /**
   * No conflict.
   *
   * @return the text
   */
  String getText();

}
