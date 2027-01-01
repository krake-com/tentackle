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

import org.testng.annotations.AfterClass;
import org.testng.annotations.Test;

import org.tentackle.model.Attribute;
import org.tentackle.model.Deferrability;
import org.tentackle.model.Entity;
import org.tentackle.model.ForeignKey;
import org.tentackle.model.Index;
import org.tentackle.model.Integrity;
import org.tentackle.model.MethodArgument;
import org.tentackle.model.Model;
import org.tentackle.model.ModelDefaults;
import org.tentackle.model.ModelException;
import org.tentackle.model.ModelManager;
import org.tentackle.model.Relation;
import org.tentackle.model.RelationType;
import org.tentackle.model.parse.Document;
import org.tentackle.model.print.EntityPrinter;
import org.tentackle.model.print.PrintConfiguration;
import org.tentackle.sql.BackendFactory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;
import static org.testng.Assert.fail;

/**
 * Regression tests for defects that made the model layer loop endlessly,
 * swallow errors or invert options.
 *
 * @author harald
 */
@SuppressWarnings({ "exports", "missing-explicit-ctor" })
public class ModelRegressionTest {

  /** timeout for the tests loading a model: they used to loop endlessly. */
  private static final long TIMEOUT_MS = 30000;

  /** the temporary model directories created by the tests. */
  private final List<Path> modelDirs = new ArrayList<>();


  @AfterClass
  public void removeModelDirs() throws IOException {
    for (Path modelDir : modelDirs) {
      try (var files = Files.list(modelDir)) {
        for (Path file : files.toList()) {
          Files.deleteIfExists(file);
        }
      }
      Files.deleteIfExists(modelDir);
    }
  }


  /**
   * The model must not be re-read forever if a model file changed in the meantime.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void getAllEntitiesTerminatesAfterModelChange() throws Exception {
    Path modelDir = createModelDir("terminates",
                                   Map.of("simple.map", entityModel("Simple", 1, "simple", "")));
    Model model = createModel("terminates");
    model.loadFromDirectory(modelDir.toString(), true);
    assertEquals(model.getAllEntities().size(), 1);

    // touch the model file so that EntityInfo#hasChanged() reports a change
    File modelFile = modelDir.resolve("simple.map").toFile();
    if (modelFile.setLastModified(modelFile.lastModified() + 10000)) {
      Collection<Entity> entities = model.getAllEntities();   // used to loop forever
      assertEquals(entities.size(), 1, "entities must not be collected more than once");
    }
  }


  /**
   * The associated entities must contain the entities reachable via relations, in both directions.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void associatedEntitiesAreTransitive() throws Exception {
    Path modelDir = createModelDir("associated",
                                   Map.of("invoice.map", entityModel("Invoice", 1, "invoice",
                                                                     "long customerId customer_id the customer\n" +
                                                                     "\nCustomer: select = lazy\n"),
                                          "customer.map", entityModel("Customer", 2, "customer",
                                                                      "long countryId country_id the country\n" +
                                                                      "\nCountry: select = lazy\n"),
                                          "country.map", entityModel("Country", 3, "country", "")));
    Model model = createModel("associated");
    model.loadFromDirectory(modelDir.toString(), true);

    Entity invoice = model.getByEntityName("Invoice");
    Entity customer = model.getByEntityName("Customer");
    Entity country = model.getByEntityName("Country");
    assertNotNull(invoice);

    // forward, transitively
    assertTrue(invoice.getAssociatedEntities().contains(invoice));
    assertTrue(invoice.getAssociatedEntities().contains(customer));
    assertTrue(invoice.getAssociatedEntities().contains(country));

    // and backwards, from the referenced to the referencing entity
    assertTrue(country.getAssociatedEntities().contains(customer));
    assertTrue(country.getAssociatedEntities().contains(invoice));
  }


  /**
   * A cyclic inheritance must be rejected instead of hanging when the hierarchy is walked.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void cyclicInheritanceIsRejected() throws Exception {
    Path modelDir = createModelDir("cyclic",
                                   Map.of("alpha.map", extendingEntityModel("Alpha", "alpha", "Beta"),
                                          "beta.map", extendingEntityModel("Beta", "beta", "Alpha")));
    Model model = createModel("cyclic");
    try {
      model.loadFromDirectory(modelDir.toString(), true);    // used to loop forever
      fail("cyclic inheritance not detected");
    }
    catch (ModelException mex) {
      assertTrue(mex.getMessage().contains("cyclic inheritance"), mex.getMessage());
    }
  }


  /**
   * Model defaults may switch an option off, not only on.
   */
  @Test
  public void negatedModelDefaultsTurnOptionsOff() throws Exception {
    Document document = new Document(entityModel("Simple", 1, "simple", ""));
    Entity entity = createModel("defaults").getEntityFactory()
                    .createEntity(document, new ModelDefaults("!bind, !size, !autoselect"));
    assertFalse(entity.getOptions().isBindable());
    assertFalse(entity.getOptions().isMaxCol());
    assertFalse(entity.getOptions().isAutoSelect());
    assertEquals(entity.getOptions().getBindOptions(), "");

    document = new Document(entityModel("Simple", 1, "simple", ""));
    entity = createModel("defaultsOn").getEntityFactory()
             .createEntity(document, new ModelDefaults("bind, size, autoselect"));
    assertTrue(entity.getOptions().isBindable());
    assertTrue(entity.getOptions().isMaxCol());
    assertTrue(entity.getOptions().isAutoSelect());
  }


  /**
   * An object relation without its linking {@code <name>Id} attribute must be rejected.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void missingRelationAttributeIsRejected() throws Exception {
    Path modelDir = createModelDir("missing",
                                   Map.of("invoice.map", entityModel("Invoice", 1, "invoice",
                                                                     "\nCustomer: select = lazy\n"),
                                          "customer.map", entityModel("Customer", 2, "customer", "")));
    Model model = createModel("missing");
    try {
      model.loadFromDirectory(modelDir.toString(), true);
      fail("missing relation attribute not detected");
    }
    catch (ModelException mex) {
      assertTrue(mex.getMessage().contains("missing attribute 'customerId'"), mex.getMessage());
    }
  }


  /**
   * Values of options in attribute option lines must keep their case.
   */
  @Test
  public void optionLineValuesKeepTheirCase() throws Exception {
    Document document = new Document(entityModel("Simple", 1, "simple",
                                                 "\ncode: init \"Abc\", @NotNull\n"));
    Entity entity = createModel("optionLine").getEntityFactory().createEntity(document, null);
    Attribute code = entity.getAttributeByJavaName("code", false);
    assertEquals(code.getOptions().getInitialValue(), "\"Abc\"");
    assertEquals(code.getOptions().getAnnotations(), List.of("@NotNull"));
  }

  /**
   * The value of a binding option such as the filler character must keep its case.
   * Removing an option without a value removes that option with any value, but not other options
   * containing its name.
   */
  @Test
  public void bindOptionValues() throws Exception {
    Document document = new Document(entityModel("Simple", 1, "simple",
                                                 "String(10) name name the name [filler='x', cols=5, maxcols=10, -cols]\n"));
    Entity entity = createModel("bindOptions").getEntityFactory().createEntity(document, null);
    String bindOptions = entity.getAttributeByJavaName("name", false).getOptions().getBindOptions();
    assertTrue(bindOptions.contains("FILLER='x'"), bindOptions);
    assertTrue(bindOptions.contains("MAXCOLS=10"), bindOptions);
    assertFalse(bindOptions.contains("COLS=5"), bindOptions);
    assertFalse(bindOptions.startsWith("="), bindOptions);
  }

  /**
   * The keyword WHERE in an index line must be a separate word.
   */
  @Test
  public void indexFilterKeywordIsWholeWord() throws Exception {
    Document document = new Document(entityModel("Simple", 1, "simple",
                                                 "long somewhereId somewhere_id somewhere\n" +
                                                 "\nindex somewhere := somewhere_id\n" +
                                                 "index filtered := code where code is not null\n"));
    Entity entity = createModel("indexWhere").getEntityFactory().createEntity(document, null);
    for (Index index : entity.getIndexes()) {
      ((IndexImpl) index).parse(entity);
    }
    Index somewhere = entity.getIndexes().getFirst();
    assertNull(somewhere.getFilterCondition());
    assertEquals(somewhere.getAttributes().getFirst().getColumnName(), "somewhere_id");
    assertEquals(entity.getIndexes().get(1).getFilterCondition(), "code is not null");
  }

  /**
   * The default deferrability of the model defaults must not be applied to function-based unique indexes,
   * which cannot be deferrable.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void defaultDeferrabilityIgnoresFunctionBasedIndexes() throws Exception {
    Path modelDir = createModelDir("deferrable",
                                   Map.of("simple.map", entityModel("Simple", 1, "simple",
                                                                    "\nunique index code := code\n" +
                                                                    "unique index ucode := upper(code)\n")));
    Model model = createModel("deferrable");
    model.setModelDefaults(new ModelDefaults("deferrable"));
    model.loadFromDirectory(modelDir.toString(), true);
    Entity entity = model.getByEntityName("Simple");
    assertEquals(entity.getIndexes().getFirst().getDeferrability(), Deferrability.DEFERRABLE_IMMEDIATE);
    assertEquals(entity.getIndexes().get(1).getDeferrability(), Deferrability.NOT_DEFERRABLE);
  }

  /**
   * The model default for cascaded delete applies to component lists only,
   * since object relations are always deleted cascaded.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void cascadeDefaultAppliesToComponentListsOnly() throws Exception {
    Path modelDir = createModelDir("cascade",
                                   Map.of("invoice.map", entityModel("Invoice", 1, "invoice",
                                                                     "long addressId address_id the address\n" +
                                                                     "\nAddress: relation = component, select = eager\n" +
                                                                     "\nInvoiceLine: relation = component list, select = lazy\n"),
                                          "address.map", entityModel("Address", 2, "address", ""),
                                          "invoiceline.map", entityModel("InvoiceLine", 3, "invoiceline",
                                                                         "long invoiceId invoice_id the invoice\n")));
    Model model = createModel("cascade");
    model.setModelDefaults(new ModelDefaults("cascade"));
    model.loadFromDirectory(modelDir.toString(), true);   // used to fail for the 1:1 component
    Entity invoice = model.getByEntityName("Invoice");
    assertFalse(invoice.getRelation("Address", false).isDeletionCascaded());
    assertTrue(invoice.getRelation("InvoiceLine", false).isDeletionCascaded());
  }

  /**
   * Clearing the model must also clear the cached foreign keys.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void clearModelClearsForeignKeys() throws Exception {
    Path modelDir = createModelDir("foreignKeys",
                                   Map.of("invoice.map", entityModel("Invoice", 1, "invoice",
                                                                     "long customerId customer_id the customer\n" +
                                                                     "\nCustomer: select = lazy\n")
                                                         .replace("integrity := none", "integrity := related"),
                                          "customer.map", entityModel("Customer", 2, "customer", "")
                                                          .replace("integrity := none", "integrity := related")));
    Model model = createModel("foreignKeys");
    model.loadFromDirectory(modelDir.toString(), true);
    assertFalse(model.getForeignKeys().isEmpty());
    model.clearModel();
    assertTrue(model.getForeignKeys().isEmpty());
  }

  /**
   * A boolean method argument must be accessed via its {@code is}-getter.
   */
  @Test
  public void booleanMethodArgumentUsesIsGetter() throws Exception {
    Document document = new Document(entityModel("Simple", 1, "simple",
                                                 "boolean active active the flag [super]\n" +
                                                 "long clientId client_id the client\n" +
                                                 "\nCustomer: name = Client\n"));
    Entity entity = createModel("booleanArg").getEntityFactory().createEntity(document, null);
    MethodArgument argument = new MethodArgument(entity.getRelations().getFirst(),
                                                 entity.getAttributeByJavaName("active", false));
    assertEquals(argument.getMethodArgument(), "isActive()");
  }


  /**
   * All spellings of a reversed relation mean the same.
   */
  @Test
  public void reversedObjectIsASynonymForReversed() throws Exception {
    int count = 0;
    for (String spelling : List.of("reversed", "reversed object", "object reversed", "reversed list", "list reversed")) {
      for (String component : List.of("", "component ")) {
        Relation relation = loadReversed("spelling" + count++, component + spelling, "")
                            .getByEntityName("Invoice").getRelation("Address", false);
        assertTrue(relation.isReversed(), spelling);
        assertEquals(relation.isComposite(), !component.isEmpty(), spelling);
        assertEquals(relation.getRelationType(), RelationType.LIST, spelling);
        assertEquals(relation.getGetterName(), "getAddress", spelling);
      }
    }
  }

  /**
   * The foreign key of a reversed component refers from the component to its parent.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void reversedComponentIsDeletedWithItsParent() throws Exception {
    Model model = loadReversed("foreignKey", "component reversed object", "");
    Collection<ForeignKey> foreignKeys = model.getForeignKeys();
    assertEquals(foreignKeys.size(), 1);
    ForeignKey foreignKey = foreignKeys.iterator().next();
    assertEquals(foreignKey.getReferencingEntity().getName(), "Address");
    assertEquals(foreignKey.getReferencingAttribute().getName(), "invoiceId");
    assertEquals(foreignKey.getReferencedEntity().getName(), "Invoice");
    assertTrue(foreignKey.isComposite());
    assertTrue(foreignKey.isDeletionCascaded());

    Entity address = model.getByEntityName("Address");
    assertFalse(address.isRootEntity());
    // the parent is the root entity: its id is known without an extra column
    assertFalse(address.isProvidingRootIdAccordingToModel());
    assertEquals(address.getRelation("Invoice", false).getForeignRelation().getName(), "Address");
  }

  /**
   * In a component object relation, the parent refers to its component.
   * Hence, the parent must not be deleted along with the component, whether the component refers back or not.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void componentObjectDoesNotDeleteItsParent() throws Exception {
    for (String backReference : List.of("", "\nInvoice: relation = reversed\n")) {
      String name = "componentObject" + backReference.length();
      Path modelDir = createModelDir(name,
              Map.of("invoice.map", entityModel("Invoice", 1, "invoice",
                                                "long addressId address_id the address\n" +
                                                "\nAddress: relation = component\n" +
                                                "\nInvoiceLine: relation = component list\n")
                                    .replace("[]", "[root, tracked]")
                                    .replace("integrity := none", "integrity := full"),
                     "address.map", entityModel("Address", 2, "address", backReference)
                                    .replace("[]", "[tracked]")
                                    .replace("integrity := none", "integrity := full"),
                     "invoiceline.map", entityModel("InvoiceLine", 3, "invoiceline",
                                                    "long invoiceId invoice_id the invoice\n")
                                    .replace("[]", "[tracked]")
                                    .replace("integrity := none", "integrity := full")));
      Model model = createModel(name);
      model.loadFromDirectory(modelDir.toString(), true);

      Collection<ForeignKey> foreignKeys = model.getForeignKeys();
      assertEquals(foreignKeys.size(), 2, foreignKeys.toString());
      for (ForeignKey foreignKey : foreignKeys) {
        assertTrue(foreignKey.isComposite(), foreignKey.toString());
        assertEquals(foreignKey.isDeletionCascaded(), "InvoiceLine".equals(foreignKey.getReferencingEntity().getName()),
                     foreignKey.toString());
      }
    }
  }

  /**
   * A component of more than one root entity needs the rootclassid, even if the root entities refer to it by its id.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void multiHomedObjectComponentProvidesRootClassId() throws Exception {
    Map<String, String> models = Map.of(
            "Invoice", "long addressId address_id the address\n\nAddress: relation = component\n",
            "Order", "long addressId address_id the address\n\nAddress: relation = component\n",
            "Address", "");
    Entity address = loadAggregates("multiHomed", "full", models).getByEntityName("Address");
    assertTrue(address.getOptions().isRootIdProvided());
    assertTrue(address.getOptions().isRootClassIdProvided());
    assertTrue(address.isDeletableByRootId());

    // single-homed
    models = Map.of("Invoice", "long addressId address_id the address\n\nAddress: relation = component\n",
                    "Address", "");
    address = loadAggregates("singleHomed", "full", models).getByEntityName("Address");
    assertTrue(address.getOptions().isRootIdProvided());
    assertFalse(address.getOptions().isRootClassIdProvided());
    assertTrue(address.isDeletableByRootId());

    // the root id is ambiguous without the class id
    models = Map.of("Invoice", "long addressId address_id the address\n\nAddress: relation = component\n",
                    "Order", "long addressId address_id the address\n\nAddress: relation = component\n",
                    "Address", "#nodefaults rootid");
    Model model = loadAggregates("ambiguous", "full", models);
    address = model.getByEntityName("Address");
    assertTrue(address.getOptions().isRootIdProvided());
    assertFalse(address.getOptions().isRootClassIdProvided());
    assertFalse(address.isDeletableByRootId());
    assertDeletedByRootId(model, "Invoice", "");
  }

  /**
   * The components of object relations are deleted by the root id only if the integrity checks components in the database.
   * Otherwise, they must be deleted individually, because of the modification logs.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void integrityDeterminesDeletionByRootId() throws Exception {
    Map<String, String> models = Map.of(
            "Invoice", "\nLine: relation = component list\n",
            "Line", "long invoiceId invoice_id the invoice\nlong noteId note_id the note\n\nNote: relation = component\n",
            "Note", "");
    for (Integrity integrity : Integrity.values()) {
      boolean byDatabase = switch (integrity) {
        case NONE, SOFT, RELATED, RELATED_DBONLY -> false;
        case COMPOSITE, COMPOSITE_DBONLY, FULL, FULL_DBONLY -> true;
      };
      Model model = loadAggregates("integrity" + integrity, integrity.toString().toLowerCase(Locale.ROOT), models);
      assertEquals(model.getByEntityName("Note").isDeletableByRootId(), byDatabase, integrity.toString());
      assertDeletedByRootId(model, "Invoice", byDatabase ? "Note" : "");
      assertEquals(model.getByEntityName("Invoice").getRelation("Line", false).isDeletedByRootId(), byDatabase);
      // if only the line is removed, its note must be deleted explicitly
      assertFalse(model.getByEntityName("Line").getRelation("Note", false).isDeletedByRootId());
      assertDeletedByRootId(model, "Line", "");
    }
  }

  /**
   * A component must be deleted after all others referring to it, and in the order of declaration if independent.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void componentsDeletedByRootIdAreSorted() throws Exception {
    Model model = loadAggregates("sorted", "full", Map.of(
            "Invoice", "long zetaId zeta_id z\nlong betaId beta_id b\nlong alphaId alpha_id a\n" +
                       "\nZeta: relation = component\n\nBeta: relation = component\n\nAlpha: relation = component\n" +
                       "\nLine: relation = component list\n",
            "Alpha", "long betaId beta_id b\n\nBeta: relation = component\n",
            "Beta", "\nItem: relation = component list\n",
            "Item", "long betaId beta_id b\nlong gammaId gamma_id c\n\nGamma: relation = component\n",
            "Gamma", "",
            "Line", "long invoiceId invoice_id i\nlong gammaId gamma_id c\n\nGamma: relation = component\n",
            "Zeta", ""));
    // lists are deleted by the database
    assertDeletedByRootId(model, "Invoice", "Zeta Alpha Beta Gamma");
  }

  /**
   * Whatever cannot be deleted by a single statement must still be deleted explicitly.
   */
  @Test(timeOut = TIMEOUT_MS)
  public void componentsNotDeletableByRootId() throws Exception {
    String invoice = "long noteId note_id the note\n\nNote: relation = component\n";

    // no root id
    Model model = loadAggregates("noRootId", "full", Map.of("Invoice", invoice, "Note", "#nodefaults"));
    assertDeletedByRootId(model, "Invoice", "");

    // a component below without root id
    model = loadAggregates("noRootIdBelow", "full", Map.of(
            "Invoice", invoice,
            "Note", "long textId text_id t\n\nText: relation = component\n", "Text", "#nodefaults"));
    assertFalse(model.getByEntityName("Note").isDeletableByRootId());
    assertDeletedByRootId(model, "Invoice", "");

    // components to be deleted one by one
    model = loadAggregates("cascaded", "full", Map.of(
            "Invoice", invoice,
            "Note", "\nText: relation = component list, delete = cascade\n", "Text", "long noteId note_id n\n"));
    assertDeletedByRootId(model, "Invoice", "");

    // cyclic composition via object relations
    model = loadAggregates("cyclic", "full", Map.of(
            "Invoice", invoice,
            "Note", "long textId text_id t\n\nText: relation = component\n",
            "Text", "long noteId note_id n\n\nNote: relation = component\n"));
    assertDeletedByRootId(model, "Invoice", "");

    // recursive lists are no problem
    model = loadAggregates("recursive", "full", Map.of(
            "Invoice", "\nLine: relation = component list\n",
            "Line", "long invoiceId invoice_id i\nlong lineId line_id l\nlong noteId note_id n\n" +
                    "\nLine: relation = component list\n\nNote: relation = component\n",
            "Note", ""));
    assertDeletedByRootId(model, "Invoice", "Note");

    // a root entity within a root entity: its components refer to the inner one
    model = loadAggregates("nestedRoot", "full", Map.of(
            "Folder", "long folderId folder_id f\nlong noteId note_id n\n" +
                      "\nFolder: relation = component list\n\nNote: relation = component\n",
            "Note", ""));
    assertDeletedByRootId(model, "Folder", "Note");
    assertFalse(model.getByEntityName("Folder").getRelation("Folder", false).isDeletedByRootId());
    assertTrue(model.getByEntityName("Folder").getRelation("Note", false).isDeletedByRootId());

    // either a root entity or a component
    model = loadAggregates("dualRoot", "full", Map.of(
            "Invoice", "\nLine: relation = component list\n",
            "Line", "#root\nlong invoiceId invoice_id i\nlong noteId note_id n\n\nNote: relation = component\n",
            "Note", ""));
    assertDeletedByRootId(model, "Invoice", "");
    assertDeletedByRootId(model, "Line", "");
  }

  /**
   * The components of an inheritance hierarchy can only be deleted by a single statement if mapped to a single table.
   */
  @Test
  public void componentsDeletedByRootIdRequireSingleTable() throws Exception {
    for (String inheritance : List.of("single", "plain", "multi")) {
      boolean plain = "plain".equals(inheritance);
      boolean single = "single".equals(inheritance);
      String name = "roottables" + inheritance;
      Path modelDir = createModelDir(name, Map.of(
              "invoice.map", entityModel("Invoice", 1, "invoice", "long noteId note_id the note\n\nNote: relation = component\n")
                             .replace("[]", "[tracked]").replace("integrity := none", "integrity := full"),
              "note.map", entityModel("Note", 0, "note", "")
                          .replace("id := 0\n", "inheritance := " + inheritance + "\n")
                          .replace("table := note\n", plain ? "" : "table := note\n")
                          .replace("[]", "[tracked]").replace("integrity := none", "integrity := full"),
              "textnote.map", entityModel("TextNote", 2, "textnote", "").replace("code code", "text text")
                              .replace("table := textnote\n", single ? "" : "table := textnote\n")
                              .replace("integrity := none", "integrity := full\nextends := Note")
                              .replace("[]", "[tracked]")));
      Model model = createModel(name);
      model.setModelDefaults(new ModelDefaults("tracked, root, rootid, rootclassid"));
      model.loadFromDirectory(modelDir.toString(), true);
      assertDeletedByRootId(model, "Invoice", single ? "Note" : "");
    }
  }

  private void assertDeletedByRootId(Model model, String entityName, String componentNames) throws ModelException {
    assertEquals(model.getByEntityName(entityName).getComponentsDeletedByRootId().stream()
                      .map(Entity::getName).collect(Collectors.joining(" ")), componentNames);
  }

  /**
   * Loads entities with the usual model defaults.
   *
   * @param name the model name
   * @param integrity the integrity
   * @param models the entity names mapped to their additional lines, optionally preceded by a line with options
   * @return the model
   */
  private Model loadAggregates(String name, String integrity, Map<String, String> models) throws Exception {
    Map<String, String> sources = new HashMap<>();
    int classId = 1;
    for (Map.Entry<String, String> entry : models.entrySet()) {
      String lines = entry.getValue();
      String options = "";
      if (lines.startsWith("#")) {
        int ndx = lines.indexOf('\n');
        options = ndx < 0 ? lines.substring(1) : lines.substring(1, ndx);
        lines = ndx < 0 ? "" : lines.substring(ndx + 1);
      }
      sources.put(entry.getKey().toLowerCase(Locale.ROOT) + ".map",
                  entityModel(entry.getKey(), classId++, "t_" + entry.getKey().toLowerCase(Locale.ROOT), lines)
                  .replace("[]", "[" + (options + " tracked").trim().replace(" ", ", ") + "]")
                  .replace("integrity := none", "integrity := " + integrity));
    }
    Path modelDir = createModelDir(name, sources);
    Model model = createModel(name);
    model.setModelDefaults(new ModelDefaults("tracked, root, rootid, rootclassid"));
    model.loadFromDirectory(modelDir.toString(), true);
    return model;
  }

  /**
   * Options that make no sense for a single object must be rejected.
   */
  @Test
  public void reversedRelationRejectsListOptions() {
    for (String option : List.of("nm = Country", "link = setInvoice position")) {
      ModelException ex = expectThrows(ModelException.class,
                                       () -> loadReversed("rejected-" + option.charAt(0), "component reversed", ", " + option));
      assertTrue(ex.getMessage().contains("reversed"), option + ": " + ex.getMessage());
    }
    ModelException ex = expectThrows(ModelException.class,
                                     () -> loadReversed("rejected-blunt", "component tracked reversed blunt", ""));
    assertTrue(ex.getMessage().contains("reversed"), ex.getMessage());
  }

  /**
   * The list of an N:M relation follows the changes of the link list, which requires a tracked list.
   */
  @Test
  public void nmRelationMustBeTracked() throws Exception {
    for (String options : List.of("[root, tracked]", "[root]")) {
      String name = "nm" + options.length();
      Path modelDir = createModelDir(name,
              Map.of("invoice.map", entityModel("Invoice", 1, "invoice",
                                                "\nInvoiceTag: relation = component list, nm = Tag\n")
                                    .replace("[]", options),
                     "invoicetag.map", entityModel("InvoiceTag", 2, "invoicetag",
                                                   "long invoiceId invoice_id the invoice\n" +
                                                   "long tagId tag_id the tag\n" +
                                                   "\nTag: relation = object\n"),
                     "tag.map", entityModel("Tag", 3, "tag", "").replace("[]", "[root]")));
      Model model = createModel(name);
      if (options.contains("tracked")) {
        model.loadFromDirectory(modelDir.toString(), true);
        assertEquals(model.getByEntityName("Invoice").getRelation("InvoiceTag", false).getNmName(), "Tag");
      }
      else {
        ModelException ex = expectThrows(ModelException.class, () -> model.loadFromDirectory(modelDir.toString(), true));
        assertTrue(ex.getMessage().contains("untracked") && ex.getMessage().contains("nm"), ex.getMessage());
      }
    }
  }

  /**
   * The modification state of an embedding entity includes the embedded ones, which must be tracked therefore.
   */
  @Test
  public void embeddedEntityMustBeTracked() throws Exception {
    assertEmbeddedEntity("untracked", "[]", null, false);
    assertEmbeddedEntity("tracked", "[tracked]", null, true);
    assertEmbeddedEntity("attracked", "[attracked]", null, true);
    assertEmbeddedEntity("fulltracked", "[fulltracked]", null, true);
    // the model defaults are applied after the entity has been parsed
    assertEmbeddedEntity("default", "[]", "tracked", true);
    assertEmbeddedEntity("nodefaults", "[nodefaults]", "tracked", false);
  }

  private void assertEmbeddedEntity(String name, String options, String defaults, boolean valid) throws Exception {
    Path modelDir = createModelDir("embedded" + name, Map.of(
            "customer.map", entityModel("Customer", 1, "customer", "\nContact: name = Contact\n")
                            .replace("[]", "[root, tracked]"),
            "contact.map", entityModel("Contact", 0, "contact", "")
                           .replace("id := 0\ntable := contact\n", "inheritance := embedded\n")
                           .replace("[]", options)));
    Model model = createModel("embedded" + name);
    if (defaults != null) {
      model.setModelDefaults(new ModelDefaults(defaults));
    }
    if (valid) {
      model.loadFromDirectory(modelDir.toString(), true);
      assertTrue(model.getByEntityName("Contact").isTracked(), name);
      assertTrue(model.getByEntityName("Customer").getRelation("Contact", false).isEmbedding(), name);
    }
    else {
      ModelException ex = expectThrows(ModelException.class, () -> model.loadFromDirectory(modelDir.toString(), true));
      assertTrue(ex.getMessage().contains("embedded entity Contact must be tracked"), name + ": " + ex.getMessage());
    }
  }

  /**
   * All levels of an aggregate must be found, including the components of the sub entities of a component,
   * even if the components are recursive.
   */
  @Test
  public void allComponentsAreFound() throws Exception {
    Path modelDir = createModelDir("allcomponents", Map.of(
            "invoice.map", entityModel("Invoice", 1, "invoice", "\nInvoiceLine: relation = component list\n")
                           .replace("[]", "[root]"),
            "line.map", entityModel("InvoiceLine", 2, "invoiceline",
                                    "long invoiceId invoice_id the invoice\n" +
                                    "\nPart: relation = component list\n"),
            "part.map", entityModel("Part", 0, "part",
                                    "long invoiceLineId line_id the line\n" +
                                    "long parentId parent_id the parent\n" +
                                    "\nPart: relation = component list, method = ParentId, name = Children\n")
                        .replace("id := 0\n", "") + "\ninheritance := multi\n",
            "nestedpart.map", extendingEntityModel("NestedPart", "nestedpart", "Part") +
                              "\nDetail: relation = component list\n",
            "detail.map", entityModel("Detail", 5, "detail", "long nestedPartId part_id the part\n")));
    Model model = createModel("allcomponents");
    model.loadFromDirectory(modelDir.toString(), true);
    assertEquals(model.getByEntityName("Invoice").getAllComponents().toString(), "[Detail, InvoiceLine, Part]");
    assertEquals(model.getByEntityName("Invoice").getComponents().toString(), "[InvoiceLine]");
    assertEquals(model.getByEntityName("Part").getAllComponents().toString(), "[Detail, Part]");
    assertTrue(model.getByEntityName("Detail").getAllComponents().isEmpty());
  }

  /**
   * The printed model must be parsed to the same relation.
   */
  @Test
  public void reversedComponentIsPrinted() throws Exception {
    Model model = loadReversed("printed", "component reversed object", "");
    String text = new EntityPrinter(model.getByEntityName("Invoice"),
                                    new PrintConfiguration(false, false, false, null, List.of(), 2)).print();
    assertTrue(text.contains("relation = component referenced reversed,"), text);
    assertFalse(text.contains("reversed object"), text);
  }

  /**
   * Loads a model for an invoice with an address that holds the invoice id.
   *
   * @param name the model name
   * @param relation the relation property
   * @param options additional relation options
   * @return the model
   * @throws Exception if the model is broken
   */
  private Model loadReversed(String name, String relation, String options) throws Exception {
    Path modelDir = createModelDir(name,
                                   Map.of("invoice.map", entityModel("Invoice", 1, "invoice",
                                                                     "\nAddress: relation = " + relation + options + "\n")
                                                         .replace("[]", "[root, tracked]")
                                                         .replace("integrity := none", "integrity := full"),
                                          "address.map", entityModel("Address", 2, "address",
                                                                     "long invoiceId invoice_id the invoice\n" +
                                                                     "long countryId country_id the country\n" +
                                                                     "\nInvoice: relation = object\n" +
                                                                     "\nCountry: relation = object\n")
                                                         .replace("[]", "[tracked]")
                                                         .replace("integrity := none", "integrity := full"),
                                          "country.map", entityModel("Country", 3, "country", "")));
    Model model = createModel("reversed-" + name);
    model.loadFromDirectory(modelDir.toString(), true);
    return model;
  }


  /**
   * Creates a model source for an entity.
   *
   * @param name the entity name
   * @param classId the class id
   * @param tableName the table name
   * @param extraLines optional attribute- and relation lines
   * @return the model source
   */
  private String entityModel(String name, int classId, String tableName, String extraLines) {
    return "#@" + name + ".java:0\n" +
           "name := " + name + "\n" +
           "id := " + classId + "\n" +
           "table := " + tableName + "\n" +
           "integrity := none\n" +
           "\n[]\n" +
           "String(30) code code the code\n" +
           extraLines;
  }

  /**
   * Creates a model source for an abstract entity extending another one.
   *
   * @param name the entity name
   * @param tableName the table name
   * @param superEntityName the name of the extended entity
   * @return the model source
   */
  private String extendingEntityModel(String name, String tableName, String superEntityName) {
    return "#@" + name + ".java:0\n" +
           "name := " + name + "\n" +
           "table := " + tableName + "\n" +
           "integrity := none\n" +
           "inheritance := plain\n" +
           "extends := " + superEntityName + "\n" +
           "\n[]\n" +
           "String(30) code" + name + " code_" + tableName + " the code\n";
  }

  /**
   * Creates a temporary model directory.
   *
   * @param name the directory name prefix
   * @param models the model sources by filename
   * @return the directory
   * @throws IOException if creation failed
   */
  private Path createModelDir(String name, Map<String,String> models) throws IOException {
    Path modelDir = Files.createTempDirectory("tentackle-model-" + name);
    modelDirs.add(modelDir);
    for (Map.Entry<String,String> model : models.entrySet()) {
      Files.writeString(modelDir.resolve(model.getKey()), model.getValue(), StandardCharsets.UTF_8);
    }
    return modelDir;
  }

  /**
   * Creates a model of its own, so that the tests don't interfere with each other.
   *
   * @param name the model name
   * @return the model
   */
  private Model createModel(String name) {
    return ModelManager.getInstance().getModel(ModelRegressionTest.class.getSimpleName() + "-" + name);
  }

  /**
   * If a list refers to a subclass, but the column is inherited, the foreign key belongs to the table with the column.
   * It must be created only once, even if there is another list for the superclass.
   */
  @Test
  public void inheritedAttributeProvidesForeignKey() throws Exception {
    for (String inheritance : List.of("multi", "single", "plain")) {
      for (String superList : List.of("", "\nLine: relation = component list\n")) {
        boolean plain = "plain".equals(inheritance);
        boolean single = "single".equals(inheritance);
        String name = "inherited" + inheritance + superList.length();
        Path modelDir = createModelDir(name, Map.of(
                "invoice.map", entityModel("Invoice", 1, "invoice",
                                           "\nTextLine: relation = component list\n" + superList)
                               .replace("[]", "[root, tracked]").replace("integrity := none", "integrity := full"),
                "line.map", entityModel("Line", 0, "line", "long invoiceId invoice_id the invoice\n")
                            .replace("id := 0\n", "inheritance := " + inheritance + "\n")
                            .replace("table := line\n", plain ? "" : "table := line\n")
                            .replace("[]", "[tracked]").replace("integrity := none", "integrity := full"),
                "textline.map", entityModel("TextLine", 2, "textline", "").replace("code code", "note note")
                                .replace("table := textline\n", single ? "" : "table := textline\n")
                                .replace("[]", "[tracked]")
                                .replace("integrity := none", "integrity := full\nextends := Line")));
        Model model = createModel(name);
        model.loadFromDirectory(modelDir.toString(), true);
        List<ForeignKey> foreignKeys = model.getForeignKeys().stream()
                .filter(key -> "invoice_id".equals(key.getReferencingAttribute().getColumnName())).toList();
        assertEquals(foreignKeys.size(), 1, name + ": " + foreignKeys);
        ForeignKey foreignKey = foreignKeys.getFirst();
        assertEquals(foreignKey.getReferencingEntity().getName(), plain ? "TextLine" : "Line", name);
        assertTrue(foreignKey.isDeletionCascaded(), name);
        String sql = foreignKey.sqlCreateForeignKey(BackendFactory.getInstance().getBackendByName("H2"));
        assertTrue(sql.contains("ALTER TABLE " + (plain ? "textline " : "line ")), sql);
        assertFalse(sql.contains("null_"), sql);
      }
    }
  }

}
