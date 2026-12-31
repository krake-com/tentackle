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

package org.tentackle.persist.reversed;

import org.tentackle.pdo.DomainObjectService;
import org.tentackle.pdo.mock.MockDomainObject;

import java.io.Serial;

/**
 * Domain mock for {@link BaseDocument}.
 *
 * @param <T> the document type
 * @param <D> the mock type
 */
@SuppressWarnings("exports")
@DomainObjectService(BaseDocument.class)
public class BaseDocumentDomainMock<T extends BaseDocument<T>, D extends BaseDocumentDomainMock<T, D>>
       extends MockDomainObject<T, D> implements BaseDocumentDomain<T> {

  @Serial
  private static final long serialVersionUID = 1L;

  /**
   * Creates a domain mock for a PDO.
   *
   * @param pdo the persistent domain object
   */
  public BaseDocumentDomainMock(T pdo) {
    super(pdo);
  }

  /**
   * Creates a domain mock.
   */
  public BaseDocumentDomainMock() {
    super();
  }

}
