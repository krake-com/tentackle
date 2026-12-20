# UI Patterns — Tentackle vs. MVC, MVP, MVVM and MVI

## Overview

Developers coming to `tentackle-fx` from another UI stack usually ask which pattern it follows. The
short answer:

> **Tentackle FX is closest to MVP in its *Supervising Controller* variant: a declarative binding moves
> the values, and the controller handles only what is left. It shares the goal of MVVM, no glue code per
> widget, but usually needs no ViewModel, because the domain object already provides what a
> ViewModel would add.**

The reflection-based binding is **the default, not an obligation**. It suits most screens of a business
application, for the reasons given in
[Why Reflection Instead of Properties](#why-reflection-instead-of-properties). But UIs are different,
and there is no single best approach for all of them. That is why each component can opt out with
`setBindable(false)`, whenever another pattern is more appropriate. This is an intended part of the
design: patterns can be [mixed](#mixing-patterns), even within the same screen.

This document compares the [reflection-based binding](../../../../tentackle-core/src/main/docs/binding.md)
with the well-known patterns, including the points where they do better. It assumes the basics of
[tentackle-fx](fx.md).

All these patterns separate the UI from the rest of the application. They differ in how they answer
three questions:

1. **Who holds the state of the screen?** The domain model, a dedicated object, or the widgets.
2. **Who synchronizes the widgets with that state?** Handwritten code or a binding.
3. **When does that happen?** On every change, or at defined moments.

Tentackle's default answers are: the domain model, a binding by name, and defined moments such as a
change of the focus. The third answer is the one that surprises MVVM developers most.

---

## Who Plays Which Role

| Role                   | In Tentackle                                                                                                                                                                                                                                                                                                                                  |
|------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Model                  | Any object with `@Bindable` members, typically a [PDO](../../../../tentackle-pdo/src/main/docs/pdo.md)                                                                                                                                                                                                                                        |
| View                   | The FXML file (or a [view class](fx.md#building-views-without-fxml)) and its `FxComponent`s                                                                                                                                                                                                                                                   |
| Controller / presenter | The `FxController`: holds the components and the model, reacts to actions, opens dialogs                                                                                                                                                                                                                                                      |
| Synchronization        | The `FxComponentBinder`, which pairs components and model members by name, and the `FxTableBinder` for the columns of tables, see [below](#tables-and-tree-tables)                                                                                                                                                                            |
| Conversion             | The `ValueTranslator` of the component, chosen by the type of the model member                                                                                                                                                                                                                                                                |
| Field state            | The [validators](../../../../tentackle-core/src/main/docs/validation.md#mandatory-and-changeable-evaluation) of the model: those implementing `MandatoryBindingEvaluator` (e.g. `@NotNull`) determine whether a field is visualized as mandatory, those implementing `ChangeableBindingEvaluator` (e.g. `@Changeable`) whether it is editable |
| ViewModel              | Optional, a plain class with `@Bindable` members, see [below](#when-to-add-a-presentation-model)                                                                                                                                                                                                                                              |

The model side of the binding lives in `tentackle-core` and knows nothing about JavaFX.

### Tables and Tree-Tables

Tables are bound like any other component, in two steps:

1. The `FxComponentBinder` binds the `FxTableView` or `FxTreeTableView` as a whole to a member of the
   model, usually a list.
2. An `FxTableBinder` binds the columns to the members of the row class. The root of the binding path is
   the object of the row instead of the controller.

The [`UserEditor`](../../../../tentackle-project-archetype/src/main/resources/archetype-resources/__rootArtifactId__-gui/src/main/java/gui/user/UserEditor.java)
of the project archetype shows the groups of a user this way:

```java
@Bindable
private User user;

@FXML
private FxTextField userNameField;                  // -> user.userName

@FXML
private FxTableView<UserGroup> userUserGroupsNode;  // -> user.userGroups
```

There is no code for columns, cell factories or cell value factories. The columns come from the
[table configuration](tables.md#tableconfiguration--the-single-source-of-truth) of the row class, which
by default is derived from the PDO. The table works on the list of the model itself, so added and removed
rows need no transfer back.

Cells follow the same principles as form fields: binding paths, types and `@Bindable` options come from
the model, and editors use the same `ValueTranslator`s. A translator written for an application-specific
type works in both. Two things differ:

- The display of a value is up to the
  [`TableCellType`](tables.md#table-cell-types--rendering-per-value-class) of its class.
- Whether a cell is editable, and whether its input is accepted, is decided by the
  [edit handler](tables.md#edit-handlers) of the table. The validators of the model apply when the
  object is persisted.

---

## The Running Example

The framework's own operation wizard serves as the example. The user enters the name of a domain
interface and the name of its implementation. Without an interface there is no implementation, so the
second field must be cleared and disabled.

### In Tentackle

[`OperationGenerator`](../../../../tentackle-wizard-maven-plugin/src/main/java/org/tentackle/maven/plugin/wizard/OperationGenerator.java)
is a plain class without any JavaFX import (Javadoc omitted):

```java
public class OperationGenerator extends AbstractValidateableGenerator {

  public boolean isDomainValid() {
    return domainInterface != null;
  }

  @Bindable
  @NotNull(message = "missing domain interface", condition = "!$isPersistenceValid")
  public String getDomainInterface() {
    return domainInterface;
  }

  @Bindable
  public void setDomainInterface(String domainInterface) {
    this.domainInterface = domainInterface;
    if (domainInterface == null) {
      domainImplementation = null;
    }
    else if (domainImplementation == null) {
      domainImplementation = NamingRules.getInstance().getOperationDomainImplementation(operationName);
    }
  }

  @Bindable
  @Changeable(condition = "$isDomainValid")
  public String getDomainImplementation() {
    return domainImplementation;
  }
  // ...
}
```

The controller,
[`OperationWizard`](../../../../tentackle-wizard-maven-plugin/src/main/java/org/tentackle/maven/plugin/wizard/fx/OperationWizard.java),
declares the model and the components. The names do the rest:

```java
@FxControllerService(resources = FxControllerService.RESOURCES_NONE)
public class OperationWizard extends AbstractFxController {

  @Bindable
  private OperationGenerator gen;

  @FXML
  private FxTextField genDomainInterface;        // -> gen.domainInterface

  @FXML
  private FxTextField genDomainImplementation;   // -> gen.domainImplementation

  @Override
  public void configure() {
    // changes may also change the model -> update view
    genDomainInterface.addModelToViewListener(genDomainImplementation::updateView);
    // ...
  }
}
```

The binder updates the mandatory and changeable state of *all* fields after each change. The
*value* of the second field is different: the setter changed it behind the back of the view, so the controller
has to refresh that field itself.

The same `OperationGenerator` also runs without a UI, in the batch mode of the wizard plugin and in
its unit test.

### In MVVM

The same two fields with a JavaFX ViewModel:

```java
public class OperationViewModel {

  private final StringProperty domainInterface = new SimpleStringProperty();
  private final StringProperty domainImplementation = new SimpleStringProperty();
  private final BooleanBinding domainValid = domainInterface.isNotEmpty();

  public OperationViewModel() {
    domainValid.addListener((_, _, valid) -> domainImplementation.set(valid ? defaultImplementation() : null));
  }

  public StringProperty domainInterfaceProperty()      { return domainInterface; }
  public StringProperty domainImplementationProperty() { return domainImplementation; }
  public BooleanBinding domainValidProperty()          { return domainValid; }
  // ...
}
```

```java
// in the view, once per widget
domainInterfaceField.textProperty().bindBidirectional(vm.domainInterfaceProperty());
domainImplementationField.textProperty().bindBidirectional(vm.domainImplementationProperty());
domainImplementationField.disableProperty().bind(vm.domainValidProperty().not());
```

No refresh is necessary here, since every property notifies its observers. In return, each field needs
a property, an accessor and a binding. If the data comes from an entity, code that copies it
into the ViewModel and back is needed as well.

---

## Pattern by Pattern

### MVC

In classic MVC, the controller handles the user input, changes the model, and the model notifies its
views. This is [Observer Synchronization](https://martinfowler.com/eaaDev/MediatedSynchronization.html)
in Martin Fowler's terms.

- **Same:** the model knows nothing about the UI.
- **Different:** Tentackle models do not notify anybody. The widgets handle the input, as in all modern
  toolkits, and the controller refreshes the view where needed. This is closer to Fowler's
  [Flow Synchronization](https://martinfowler.com/eaaDev/FlowSynchronization.html).
- **Where MVC is better:** several views showing the same live object stay in sync by themselves.

The term *controller* is therefore misleading for readers with a classic MVC background. It comes from
JavaFX, where the class behind an FXML file is called that way.

### MVP

MVP comes in two variants, and the difference matters here.

**[Passive View](https://martinfowler.com/eaaDev/PassiveScreen.html).** The presenter does everything
and talks to the view through an interface with methods like `setName(String)`.

- **Same:** one presenter per view.
- **Different:** Tentackle has no view interface and no handwritten transfer code.
- **Where Passive View is better:** the presenter can be tested with a mocked view. A Tentackle
  controller holds `FxComponent`s, so a test needs a running JavaFX toolkit.

**[Supervising Controller](https://martinfowler.com/eaaDev/SupervisingPresenter.html).** A declarative
binding covers the simple synchronization, and the controller only the rest.

- **Same:** this describes the split between `FxComponentBinder` and `FxController`.
- **Different:** the binding covers more than values. It also converts types, runs the validators and controls the
  mandatory and changeable state, so less is left to the controller.

### Presentation Model and MVVM

A [Presentation Model](https://martinfowler.com/eaaDev/PresentationModel.html) holds the state and
behavior of a screen independently of the widgets. MVVM is the same idea with a binding engine that
keeps the view in sync.

- **Same:** two-way binding declared instead of coded, converters between model and view types, and no widget
  code for ordinary fields.
- **Different:** who notifies whom, and what is bound.

|                         | MVVM                                      | Tentackle                                                                |
|-------------------------|-------------------------------------------|--------------------------------------------------------------------------|
| Bound object            | A ViewModel written for the screen        | The domain object, or any class with `@Bindable` members                 |
| Change detection        | Observable properties                     | None; values are transferred at defined moments                          |
| Binding declared by     | An expression or a `bind` call per widget | The name of the component's field                                        |
| Conversion              | A converter per binding                   | A translator per type, registered once                                   |
| Validation, field state | Part of the ViewModel                     | Annotations of the model; their scope decides when they are checked      |
| Derived values          | Update by themselves                      | Need an `updateView()`                                                   |

The ViewModel exists because entities in many architectures are not fit for the screen: they carry no
validation state, may be detached, or never leave the server. A PDO has none of these
problems. It travels between the tiers as a complete object, brings its validation along, and knows
whether the user may view or edit it. Copying it into a ViewModel would only duplicate it.

- **Where MVVM is better:** screens with many dependent values, values that change without user
  interaction, and UI logic that should be unit-tested as a whole without a toolkit.

### MVI, Redux and the Elm architecture

Here the screen is a function of one immutable state. User actions become *intents*, a reducer computes
the next state, and the view is rendered from it. Data flows in one direction only.

- **Same:** the view changes at explicit moments, not through a web of observers. Immutable members are
  supported as well: the binding replaces the value object through its
  [from- or with-method](../../../../tentackle-core/src/main/docs/binding.md#from--or-with-method--binding-immutable-members).
- **Different:** almost everything else. Tentackle binds in both directions to a mutable model. There is no
  single state, no reducer and no log of intents.
- **Where MVI is better:** reproducing any state from its history, undo across the whole screen, and
  several asynchronous sources changing the same state.

Tentackle covers the most common reasons for undo differently: `Ctrl-Z` restores the saved value of
[a single field](fx.md#view-modified-tracking), and a
[snapshot](../../../../tentackle-pdo/src/main/docs/snapshot.md) reverts a whole aggregate (or part of it).

### Related ideas

- **HMVC / PAC** compose a screen from nested triads. Tentackle controllers nest as well: `PdoCrud`
  hosts a `PdoEditor`, and a container finds the controllers above it with `getController(Class)`.
- **Naked Objects** generates the UI from the domain model. The
  [default editor](../../../../tentackle-fx-rdc/src/main/docs/gui-provider.md#the-default-editor) does the same
  for entities without a handwritten one.

---

## Why Reflection Instead of Properties

The obvious alternative for a JavaFX framework would have been to build the models from JavaFX
properties. Tentackle does not, for these reasons:

- **The model is not a UI class.** PDOs run on servers without JavaFX and are serialized between the
  tiers. They should not depend on `javafx.beans`.
- **Any class can be bound.** An annotation is enough for entities, records, immutable value objects and
  controller fields.
- **The model instance can be replaced.** The binding describes a path such as `invoice.customer.name`
  and resolves it on each transfer. After a `reload()` or `persist()`, the controller sets the new
  object and updates the view. With properties, everything would have to be unbound and bound again.
- **Input stays in the view until it is complete.** A half-typed date never reaches the model on each
  keystroke, since text is transferred when the field loses the focus.

This has a price:

- **Names are checked at runtime, not by the compiler.** A renamed attribute breaks the binding of its
  field. [`ControllerTest`](../../../../tentackle-test-fx-rdc/src/main/docs/tentackle-test-fx-rdc.md#controllertest)
  finds this for all controllers of an application with a one-line subclass. Projects generated by the
  [project archetype](../../../../tentackle-project-archetype/src/main/docs/tentackle-project-archetype.md)
  already include it and run it with each build.
- **Modular applications must open their packages** to the framework in `module-info.java`.
- **Reflection costs time.** The scan for `@Bindable` members runs once per class and is cached. The
  transfers happen at the pace of a user moving through a form.

---

## When to Add a Presentation Model

Start with the simplest option that fits the screen:

| The screen…                                                  | Bind to                                   | Example                               |
|--------------------------------------------------------------|-------------------------------------------|---------------------------------------|
| edits an entity                                              | the PDO, as a field of the controller     | `UserEditor` of the archetype         |
| has a few values of its own, such as search criteria         | `@Bindable` fields of the controller      | `MessageFinder`, `ChangePasswordView` |
| has rules of its own, or the logic is also used without a UI | a separate class with `@Bindable` members | `OperationGenerator`                  |

The third option *is* a Presentation Model in Fowler's sense. It is testable without JavaFX and
needs no properties. The options can be mixed: a controller may bind a PDO and a few fields of its own.

Before writing such a class, consider whether the rule belongs to the entity. A derived value like a
formatted address can be a `@Bindable` getter in the domain interface of the PDO, where every screen
and the server can use it.

---

## Mixing Patterns

The binding can be turned off at three levels:

| Level              | How                                                                                                                 |
|--------------------|---------------------------------------------------------------------------------------------------------------------|
| A single component | `setBindable(false)`                                                                                                |
| A part of the view | `setBindable(false)` on the container, which passes it on to its components                                         |
| A whole controller | `@FxControllerService(binding = BINDING.NO)`, see [tentackle-fx](fx.md#fxcontrollerservice--declaring-a-controller) |

The binder ignores such components, and the application is free to use JavaFX properties, an MVVM
library or an MVI-style state for them. All other components are bound as usual. For a live dashboard
or a drawing canvas next to an ordinary form, this is the better choice.

Call `setBindable(false)` in the `initialize()` method of the controller, since `configure()` is invoked
after the binding.

The framework uses this as well. The
[`SecurityEditor`](../../../../tentackle-fx-rdc/src/main/java/org/tentackle/fx/rdc/security/SecurityEditor.java)
binds the fields of the security rule, but handles the allow and deny buttons and the permissions with
its own listeners.

---

## Honest Limits

- **Derived values are not refreshed automatically.** If changing one field alters the value of another,
  the controller must call `updateView()` on that component, usually from a
  [listener](fx.md#low-level-listeners). A forgotten call shows a stale value until the component gains the focus or the
  form is updated. This is the main disadvantage compared to MVVM.
- **The transfer moment depends on the control.** Text is transferred when the field loses the focus;
  check boxes, choice boxes and combo boxes transfer at once.
- **The model may temporarily hold invalid input.** The binding writes the value first. When it is
  validated depends on the [scope](../../../../tentackle-core/src/main/docs/validation.md#scopes) of the
  constraint. If that includes the `InteractiveScope`, the value is validated immediately after the
  transfer: the component shows the error and keeps the focus. The constraints of a PDO, however, are by
  default not validated before it is persisted.
  Only input that cannot be converted, such as a malformed date, never reaches the model. Constraints that
  protect the stored data must therefore include the `PersistenceScope`, as they do by default for PDOs.
- **One component per model member.** A binder binds each binding path to a single component. A second view
  of the same value, such as a slider next to a number field, needs a listener.
- **Controllers are not toolkit-free.** Logic worth testing on its own belongs into the domain object or
  a presentation model.

Where one of these limits matters, use another pattern for the components concerned, see
[Mixing Patterns](#mixing-patterns).

---

## Summary

|                                   | MVC             | MVP (Passive View) | MVVM                  | MVI                         | Tentackle FX                            |
|-----------------------------------|-----------------|--------------------|-----------------------|-----------------------------|-----------------------------------------|
| Screen state held by              | Model           | Presenter, view    | ViewModel             | One immutable state         | Domain object or presentation model     |
| Synchronized by                   | Observers       | Presenter code     | Binding engine        | Rendering the state         | Binding by name                         |
| Synchronized when                 | On model change | On presenter calls | On property change    | On each new state           | Focus change, selection, `updateView()` |
| Direction                         | Triangular      | Both, by hand      | Both                  | One way                     | Both                                    |
| Code per ordinary field           | Observer code   | Getter and setter  | Property and binding  | State, intent, reducer case | One component field                     |
| Derived values                    | Automatic       | By hand            | Automatic             | Automatic                   | Field state automatic, values by hand   |
| Wiring errors found by            | Compiler        | Compiler           | Depends on the engine | Compiler                    | Test or first load                      |
| UI logic testable without toolkit | Partly          | Yes                | Yes                   | Yes                         | In the model, not in the controller     |

## Choosing

| If your screen is…                                              | Use                                                                 |
|-----------------------------------------------------------------|---------------------------------------------------------------------|
| A form, table or dialog for entities                            | The binding, directly on the PDO                                    |
| A wizard or dialog with rules of its own                        | The binding with a presentation model                               |
| Showing values that change without user interaction             | JavaFX properties, MVVM style                                       |
| An editor with complex undo or many asynchronous updates        | An MVI-style state, with `setBindable(false)` for its components    |

---

## Related Documentation

- [Binding](../../../../tentackle-core/src/main/docs/binding.md) — how the binding works in detail.
- [tentackle-fx](fx.md) — components, controllers, keyboard and focus handling.
- [Validation](../../../../tentackle-core/src/main/docs/validation.md) — the annotations behind the mandatory and changeable state.
- [InteractiveError](interactive-error.md) — showing validation results at the control that caused them.
- [tentackle-fx-rdc](../../../../tentackle-fx-rdc/src/main/docs/rdc.md) — editors, finders and CRUD dialogs for PDOs.
- [PDOs vs. Traditional ORMs](../../../../tentackle-pdo/src/main/docs/pdo-vs-orm.md) — why a PDO can be bound directly.
- [GUI Architectures](https://martinfowler.com/eaaDev/uiArchs.html) — Martin Fowler's history of MVC, MVP and their relatives.
