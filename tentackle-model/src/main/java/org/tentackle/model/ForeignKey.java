/*
 * Tentackle - https://tentackle.org.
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

package org.tentackle.model;

import org.tentackle.sql.Backend;

/**
 * Foreign key for referential integrity.
 * <p>
 * Because Tentackle references PDOs only by ID, there is only one attribute per foreign key.
 *
 * @author harald
 */
public interface ForeignKey {

  /**
   * Gets the referencing entity.<br>
   * If the referencing attribute is inherited, this is the entity whose table contains the column.
   *
   * @return the referencing entity
   */
  Entity getReferencingEntity();

  /**
   * Gets the referencing attribute.
   *
   * @return the referencing attribute
   */
  Attribute getReferencingAttribute();

  /**
   * Gets the referenced entity.
   *
   * @return the referenced entity
   */
  Entity getReferencedEntity();

  /**
   * Gets the referenced attribute.
   *
   * @return the referenced attribute
   */
  Attribute getReferencedAttribute();

  /**
   * Returns whether the reference is via a composite relation.
   *
   * @return true if composite
   */
  boolean isComposite();

  /**
   * Returns whether the database deletes the referencing row along with the referenced row.<br>
   * This is the case if the referencing entity is the component, i.e., for component lists and reversed components.
   * In a component object relation, however, the parent refers to its component. Cascading would delete the
   * parent along with its component. Hence, the database must refuse to delete a component that is still referenced.
   *
   * @return true if ON DELETE CASCADE, provided that the integrity of components is checked by the database
   */
  boolean isDeletionCascaded();

  /**
   * Gets the deferrability of this foreign key constraint.<br>
   * Foreign keys are not user-declared in the model, so this is derived purely from the
   * {@code deferred}/{@code deferrable} model defaults option, never from a per-foreign-key
   * override.
   *
   * @return the deferrability, {@link Deferrability#NOT_DEFERRABLE} if none
   */
  Deferrability getDeferrability();

  /**
   * Creates the foreign key creation SQL code.
   *
   * @param backend the backend to create SQL code for
   * @return the SQL code
   */
  String sqlCreateForeignKey(Backend backend);

  /**
   * Gets the entity that provides the table for the referencing entity.
   *
   * @return the entity, never null
   */
  Entity getReferencingTableProvidingEntity();

  /**
   * Gets the entity that provides the table for the referenced entity.
   *
   * @return the entity, never null
   */
  Entity getReferencedTableProvidingEntity();

}
