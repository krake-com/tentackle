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

package org.tentackle.model.impl;

import org.tentackle.model.Entity;
import org.tentackle.model.InheritanceType;
import org.tentackle.model.Relation;
import org.tentackle.model.RelationType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Determines the components that can be deleted along with their root entity by a single statement per table.
 * <p>
 * If the integrity checks the components in the database, the database deletes the components of lists and reversed
 * relations along with their parent. It cannot delete the components of non-reversed object relations, because the parent refers to
 * them and not vice versa. However, if they provide the ID of their root entity, all of them can be deleted by that ID
 * when the root entity is deleted, no matter how deep they are located within the aggregate.
 * <p>
 * The components of an inheritance hierarchy are always analyzed as a whole, i.e. starting at the top super entity,
 * because the concrete class is only known at runtime.
 */
final class RootIdDeletion {

  private RootIdDeletion() {
  }

  /**
   * Returns whether all components of an entity, and everything below them, can be deleted by the ID of the root entity.
   *
   * @param component the component
   * @return true if deletable
   * @see Entity#isDeletableByRootId()
   */
  static boolean isDeletable(Entity component) {
    return isProvidingRoot(component) && isCovered(component);
  }

  /**
   * Returns whether the components of a relation are deleted along with the root entity.
   *
   * @param relation the relation
   * @return true if deleted
   * @see Relation#isDeletedByRootId()
   */
  static boolean isDeleted(Relation relation) {
    if (!relation.isComposite() || relation.isEmbedding() || relation.getForeignEntity() == null ||
        !relation.getEntity().getIntegrity().isCompositesCheckedByDatabase()) {
      return false;
    }
    for (Entity leaf : relation.getEntity().getTopSuperEntity().getLeafEntities()) {
      if (!leaf.isRootEntity() || !leaf.isRootEntityAccordingToModel()) {
        return false;   // may be a component of another entity
      }
    }
    if (relation.getRelationType() == RelationType.OBJECT) {
      return isDeletable(relation.getForeignEntity());
    }
    return !relation.isDeletionCascaded() && isCovered(relation.getForeignEntity());
  }

  /**
   * Gets the components that must be deleted by the ID of the root entity.
   *
   * @param root the root entity
   * @return the components, parents first
   * @see Entity#getComponentsDeletedByRootId()
   */
  static List<Entity> getComponents(Entity root) {
    Deque<Entity> sortedEntities = new ArrayDeque<>();    // parents first
    Set<Entity> objectComponents = new HashSet<>();
    if (!root.isAbstract()) {
      List<Relation> relations = root.getRelationsIncludingInherited().stream().filter(RootIdDeletion::isDeleted).toList();
      sort(relations, new HashSet<>(), sortedEntities, objectComponents);
    }
    return sortedEntities.stream().filter(objectComponents::contains).toList();
  }

  /**
   * Sorts the components topologically, in the order of their declaration if they are independent of each other.
   *
   * @param relations the relations to the components
   * @param visitedEntities the entities visited so far
   * @param sortedEntities the sorted entities
   * @param objectComponents the components the database cannot delete
   */
  private static void sort(List<Relation> relations, Set<Entity> visitedEntities,
                           Deque<Entity> sortedEntities, Set<Entity> objectComponents) {
    for (Relation relation : relations.reversed()) {
      Entity component = relation.getForeignEntity().getTopSuperEntity();
      if (relation.getRelationType() == RelationType.OBJECT) {
        objectComponents.add(component);
      }
      if (visitedEntities.add(component)) {
        sort(getComponentRelations(component), visitedEntities, sortedEntities, objectComponents);
        sortedEntities.addFirst(component);
      }
    }
  }

  /**
   * Returns whether the component knows its root entity and is mapped to a single table.
   */
  private static boolean isProvidingRoot(Entity component) {
    Entity topEntity = component.getTopSuperEntity();
    if (!topEntity.getIntegrity().isCompositesCheckedByDatabase() || !topEntity.getOptions().isRootIdProvided() ||
        topEntity.getInheritanceType() != InheritanceType.NONE && topEntity.getInheritanceType() != InheritanceType.SINGLE) {
      return false;
    }
    if (topEntity.getOptions().isRootClassIdProvided()) {
      return true;
    }
    // the root ID is unique only if there is exactly one root entity
    Set<Entity> rootEntities = new HashSet<>();
    List<Entity> entities = new ArrayList<>(topEntity.getAllSubEntities());
    entities.add(topEntity);
    for (Entity entity : entities) {
      for (List<Relation> compositePath : entity.getCompositePaths()) {
        rootEntities.add(compositePath.getFirst().getEntity());
        for (Relation relation : compositePath) {
          if (relation.getEntity().isRootEntity()) {
            rootEntities.add(relation.getEntity());   // either a root entity or a component, known at runtime only
          }
        }
      }
    }
    return rootEntities.size() == 1;
  }

  /**
   * Returns whether all components below the given component are either deleted by the database or can be deleted by the
   * ID of the root entity.
   */
  private static boolean isCovered(Entity component) {
    for (Entity entity : getReachableEntities(component)) {
      if (entity.isRootEntity() || entity.isEmbedded() || entity.getInheritanceType() == InheritanceType.MULTI) {
        return false;
      }
      for (Relation relation : entity.getAllRelations()) {
        if (relation.isComposite()) {
          if (relation.getForeignEntity() == null) {
            return false;
          }
          if (relation.isEmbedding()) {
            if (relation.getForeignEntity().getAllComponents().stream().anyMatch(c -> !c.isEmbedded())) {
              return false;   // the components of embedded entities are not known to the root entity
            }
          }
          else if (relation.getRelationType() == RelationType.OBJECT) {
            if (!isProvidingRoot(relation.getForeignEntity()) ||
                // cyclic composition: there is no order that satisfies the foreign keys
                getReachableEntities(relation.getForeignEntity()).contains(entity)) {
              return false;
            }
          }
          else if (relation.isDeletionCascaded()) {
            return false;   // must be deleted one by one
          }
        }
      }
    }
    return true;
  }

  /**
   * Gets the component and all components below it, represented by their top super entity.
   */
  private static Set<Entity> getReachableEntities(Entity component) {
    Set<Entity> entities = new LinkedHashSet<>();
    Deque<Entity> pendingEntities = new ArrayDeque<>();
    pendingEntities.add(component.getTopSuperEntity());
    while (!pendingEntities.isEmpty()) {
      Entity entity = pendingEntities.removeFirst();
      if (entities.add(entity)) {
        for (Relation relation : getComponentRelations(entity)) {
          pendingEntities.add(relation.getForeignEntity().getTopSuperEntity());
        }
      }
    }
    return entities;
  }

  private static List<Relation> getComponentRelations(Entity topEntity) {
    return topEntity.getAllRelations().stream()
                    .filter(r -> r.isComposite() && !r.isEmbedding() && r.getForeignEntity() != null).toList();
  }

}
