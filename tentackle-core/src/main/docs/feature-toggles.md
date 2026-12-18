# Feature Toggles — Switching Implementations at Runtime

## Overview and Motivation

A *feature toggle* (also *feature flag* or *feature switch*) selects at runtime which implementation
of a method is executed. Typical uses are:

- **Dark launches** — ship a new implementation together with the old one, but keep it disabled
  until it is ready to be switched on.
- **Gradual rollout** — enable the new implementation for some users, tenants or installations first.
- **Kill switches** — fall back to the proven implementation when the new one misbehaves in
  production, without a redeployment.
- **Variants** — offer alternative implementations of the same operation side by side.

Tentackle's feature toggles (package `org.tentackle.toggle`, module `tentackle-core`) are built on the
[interception API](interceptors.md). Instead of scattering `if (featureEnabled(…))` branches across the
business code, a method is annotated with [`@FeatureToggle`](../java/org/tentackle/toggle/FeatureToggle.java),
and the alternative implementation with [`@Feature`](../java/org/tentackle/toggle/Feature.java):

```java
public class InvoiceDomainImpl extends AbstractDomainObject<Invoice, InvoiceDomainImpl>
       implements InvoiceDomain {

  @Override
  @FeatureToggle("billingV2")
  public void createPendingInvoices(Customer customer) {
    // the default implementation
  }

  @Feature("billingV2")
  private void createPendingInvoicesV2(Customer customer) {
    // the implementation of the feature "billingV2"
  }
}
```

Reads: if the feature `billingV2` is enabled, an invocation of `createPendingInvoices` is redirected to
`createPendingInvoicesV2`, otherwise the default implementation runs. The decision is made for **each
invocation** by a pluggable [`FeatureProvider`](#feature-providers).

### Design principles

- **Declarative.** The old and the new implementation live side by side in the same class, the business
  code contains no toggle logic. Removing a feature after its rollout means deleting a method and an
  annotation.
- **Pluggable providers.** Where the features are configured and how they are evaluated is the business
  of a [`FeatureProvider`](../java/org/tentackle/toggle/FeatureProvider.java). The default provider reads
  them from the [persisted preferences](preferences.md), but an application can add its own providers or
  replace the default one. An adapter to external feature management services is
  [available as a module](#openfeature).
- **Checked at build time.** A feature implementation is looked up only when its feature becomes enabled,
  possibly long after deployment. The [`features` goal](../../../../tentackle-check-maven-plugin/src/main/docs/tentackle-check-maven-plugin.md#the-features-goal)
  of the `tentackle-check-maven-plugin` verifies all toggles at build time
  (see [Build-Time Verification](#build-time-verification)).

---

## Using Feature Toggles

### The basic toggle

`@FeatureToggle` is a *hidden* interceptor: it is applied to the **implementation** of an
[`Interceptable`](interceptors.md#the-interceptable-marker), usually the domain implementation of a PDO
or an operation, not to the interface. The toggled method and its feature implementation must have the
same signature: the arguments of the toggled method are passed to the feature as they are, and the
feature's result is returned in place of the toggled method's result.

The feature implementation may be `private`, and it may also be declared in a superclass of the
implementation. It is found by the name given in `@Feature`, not by its method name.

### One feature, several methods

A feature usually affects more than one method. Since a `@Feature` name must be unique within a class
hierarchy, the toggle can map the feature to a differently named implementation: the part after the
colon is the name of the `@Feature`.

```java
  @Override
  @FeatureToggle("billingV2")
  public void createPendingInvoices(Customer customer) {
    // default implementation
  }

  @Feature("billingV2")
  private void createPendingInvoicesV2(Customer customer) {
    // feature implementation
  }

  @Override
  @FeatureToggle("billingV2:sendV2")
  public void sendInvoices() {
    // default implementation
  }

  @Feature("sendV2")
  private void sendInvoicesV2() {
    // feature implementation, enabled by "billingV2" as well
  }
```

### More than one feature

A toggle can redirect to more than one feature. The feature provider decides which one is used. The
providers shipped with Tentackle pick the first enabled feature in the order of declaration.

```java
  @Override
  @FeatureToggle({ "billingV2", "billingV3" })
  public void createPendingInvoices(Customer customer) {
    // default implementation
  }

  @Feature("billingV2")
  private void createPendingInvoicesV2(Customer customer) {
    // implementation of "billingV2"
  }

  @Feature("billingV3")
  private void createPendingInvoicesV3(Customer customer) {
    // implementation of "billingV3"
  }
```

Mapped names can be combined with this, as in `{ "billingV2:multiV2", "billingV3:multiV3" }`.

### Choosing a provider

Several feature providers can exist concurrently. They are distinguished by their name, the default
provider's name is the empty string. A toggle selects a provider via `provider`:

```java
  @Override
  @FeatureToggle(value = "billingV2", provider = "openfeature")
  public void createPendingInvoices(Customer customer) {
    // default implementation
  }
```

### Configuration values

Besides the on/off decision, a provider supplies configuration values related to its features, such as
limits or labels. They are not tied to a toggle and can be read anywhere:

```java
  FeatureProvider features = FeatureProvider.get();   // the default provider
  int maxItems = features.getInt(this, "billingV2.maxItems", 100);
```

---

## Invoke Toggled Methods Through the Proxy — `me()`

> **A toggle only fires if the method is invoked via the proxy.** `@FeatureToggle` is an interceptor like
> any other, and [only the proxy is interceptable](interceptors.md#design-principles). A call from within
> the implementation that goes to `this` reaches the default implementation directly and silently
> bypasses the toggle — the feature implementation is never invoked, no matter whether the feature is
> enabled.

Inside a domain implementation, invoke toggled methods through the PDO (or operation) proxy, which
[`me()`](../../../../tentackle-domain/src/main/docs/domain.md) returns — exactly as you would for a
method annotated with `@Transaction`, `@Secured` or any other intercepted method:

```java
  @Override
  public void closeMonth() {
    for (Customer customer : findCustomersToBill()) {
      createPendingInvoices(customer);         // WRONG: bypasses the toggle, always runs the default
      me().createPendingInvoices(customer);    // right: the toggle decides
    }
  }
```

The same applies to operations (`AbstractDomainOperation.me()`) and to any other `Interceptable`:
callers outside the implementation hold the proxy anyway, so the pitfall only exists for calls from
within the implementing class or its superclasses.

---

## How It Works

`@FeatureToggle` is meta-annotated with
`@Interception(implementedBy = FeatureToggleInterceptor.class, type = Interception.Type.HIDDEN)`.
When the proxy's interceptor chain for a method is built (see
[How It Is Wired at Runtime](interceptors.md#how-it-is-wired-at-runtime)), one
[`FeatureToggleInterceptor`](../java/org/tentackle/toggle/FeatureToggleInterceptor.java) is created for the
method. In `setAnnotation()` it

- obtains the provider from the [`FeatureProviderFactory`](../java/org/tentackle/toggle/FeatureProviderFactory.java).
  An unknown provider name throws a `TentackleRuntimeException`;
- splits each feature name at the colon into the feature name and the name of its implementation.

On each invocation the interceptor

1. asks the provider to evaluate the request: `provider.evaluate(delegate, features)`. The *context* passed
   to the provider is the implementation object the method is invoked on, for a PDO its domain delegate.
   From there, a context-aware provider reaches the PDO (`getPdo()`) and the domain context;
2. invokes the default implementation if the provider returns `null`;
3. otherwise, looks up the method annotated with the matching `@Feature` in the implementation's class
   and its superclasses — including non-public ones — and invokes it with the original arguments.
   The lookup is done once per class and feature and cached.

Some consequences:

- **The toggle must be the last interceptor in the chain**, since it replaces the method to invoke at the
  end of the chain. `@FeatureToggle` is declared with `@Interception(last = true)`, so the compiler rejects
  an interceptor annotation following it (see
  [Interceptors that must be last](interceptors.md#interceptors-that-must-be-last)). Since hidden
  interceptors follow the public ones (see [Chaining and Execution Order](interceptors.md#chaining-and-execution-order)),
  the public interceptors of the interface method — `@Transaction`, `@Secured`, `@Log` and so on — wrap the
  default and the feature implementation alike. Additional hidden interceptors on the implementing method
  must be placed before `@FeatureToggle`.
- **The feature implementation itself is not intercepted.** Interception annotations on a `@Feature`
  method have no effect.
- **Exceptions propagate unchanged.** An exception thrown by the feature implementation reaches the caller
  as if the toggled method had thrown it. A checked exception the toggled method does not declare,
  however, surfaces as an `UndeclaredThrowableException` at the proxy.
- **A missing feature implementation is detected late**: only when the feature gets enabled, the lookup
  fails with a `NoSuchMethodException`. Use the [build-time check](#build-time-verification).
- **The feature is evaluated in the JVM that executes the implementation**, with that JVM's provider
  and configuration.

---

## Feature Providers

### The contract

A [`FeatureProvider`](../java/org/tentackle/toggle/FeatureProvider.java) evaluates feature requests and
supplies configuration values:

| Method                                                      | Purpose                                                          |
|-------------------------------------------------------------|------------------------------------------------------------------|
| `String evaluate(Object context, String... feature)`        | The enabled feature among the requested ones, `null` if none.    |
| `getString`, `getBoolean`, `getInt`, `getLong`, `getDouble` | The value of a key, or the given default value if there is none. |

The getters are deliberately a subset of both `PersistedPreferences` and OpenFeature's
`dev.openfeature.sdk.Features`, so that adapters are straightforward. `getString(context, key, null)`
tests whether a key exists at all.

Rules for providers:

- Feature names and keys are strings that must not contain a colon. A dot usually denotes a hierarchy,
  e.g. a value related to a feature such as `billingV2.maxItems`.
- The context is optional (`null` if none). For toggles it is the implementation object, see above.
- Providers are **singletons and must be thread-safe**.
- Providers are instantiated when the `FeatureProviderFactory` is initialized, so their constructor must
  not access the backing store yet.

### Discovery

Providers are annotated with [`@FeatureProviderService`](../java/org/tentackle/toggle/FeatureProviderService.java),
which is a `@MappedService(FeatureProvider.class)`: the build registers them under their name, the empty
string for the default provider (see the [Service and Configuration API](../../../../tentackle-common/src/main/docs/services.md)).
The [`FeatureProviderFactory`](../java/org/tentackle/toggle/FeatureProviderFactory.java) — a replaceable
`@Service` itself, implemented by `DefaultFeatureProviderFactory` — creates one instance per name and
hands it out via `get(name)`. An unknown name throws a `TentackleRuntimeException`.

### The default provider — `DefaultFeatureProvider`

Unless replaced by the application, the default provider is the
[`DefaultFeatureProvider`](../java/org/tentackle/toggle/DefaultFeatureProvider.java). It reads the features
and their values from the system node of the [persisted preferences](preferences.md) for the package
`org.tentackle.toggle`, i.e. `/org/tentackle/toggle`. Like packages for classes, dots in a name refer to
sub nodes: the part after the last dot is the key, the dots before are path separators.

| Feature name or key | Node                               | Key         |
|---------------------|------------------------------------|-------------|
| `billingV2`         | `/org/tentackle/toggle`            | `billingV2` |
| `billing.maxItems`  | `/org/tentackle/toggle/billing`    | `maxItems`  |
| `billing.v2.limit`  | `/org/tentackle/toggle/billing/v2` | `limit`     |

- A feature is enabled if its key holds the boolean value `true`. Of several requested features, the first
  enabled one wins.
- The provider is read-only. A missing key or node yields the default value, and missing nodes are never
  created.
- The base node is determined for each request, so changes become effective immediately, as far as the
  `PersistedPreferencesFactory` supports it. With the database-backed preferences, a change made on one
  client [propagates to the others](preferences.md#how-a-change-propagates-to-other-clients).
- The features can be maintained with any preferences tool, e.g. the
  [Preferenzr](preferences.md#preferenzr--browsing-and-editing-the-store).
- The context is ignored. See [Extending Feature Toggles](#extending-feature-toggles) for context-aware
  evaluation.

### The in-memory provider — `InMemoryFeatureProvider`

[`InMemoryFeatureProvider`](../java/org/tentackle/toggle/InMemoryFeatureProvider.java) is registered under
the name `memory`. It keeps the features in a map, ignores the context and is meant for tests, where it
switches features without any preferences:

```java
  // the toggles under test use provider = "memory"
  InMemoryFeatureProvider provider =
      (InMemoryFeatureProvider) FeatureProviderFactory.getInstance().get(InMemoryFeatureProvider.PROVIDER_NAME);

  provider.setFeature("billingV2", true);     // enable
  provider.setFeature("billingV2.maxItems", 10);
  provider.removeFeature("billingV2");        // back to the default implementation
```

Values may be booleans or strings, which are parsed with `Boolean.parseBoolean`.

---

## Extending Feature Toggles

### Context-aware evaluation

`DefaultFeatureProvider` is designed for extension. Override `getBaseNode(context)` to read the features
from another node, `resolve(context, key)` to change how names map to nodes and keys, or `evaluate` to
implement rollout strategies. The following provider lets users have their own feature settings, falling
back to the shared ones:

```java
@FeatureProviderService
public class UserFeatureProvider extends DefaultFeatureProvider {

  @Override
  protected PersistedPreferences getBaseNode(Object context) {
    PersistedPreferences base = super.getBaseNode(context);
    if (context instanceof DomainContextProvider provider) {
      String path = "users/" + provider.getDomainContext().getSessionInfo().getUserName();
      try {
        if (base.nodeExists(path)) {
          return base.node(path);
        }
      }
      catch (BackingStoreException bx) {
        throw new TentackleRuntimeException("cannot access feature node '" + path + "'", bx);
      }
    }
    return base;
  }
}
```

### Replacing the default provider

Annotating an application's provider with `@FeatureProviderService` *without* a name — as in the example
above — makes it the default provider. Both the application's provider and `DefaultFeatureProvider` are
registered under the empty name, and the first along the service path wins: since the application's
module depends on `tentackle-core`, its provider takes precedence (see
[Ordering and Overriding](../../../../tentackle-common/src/main/docs/services.md#ordering-and-overriding)).
All toggles without an explicit `provider` now use it.

### Adding a named provider

A provider with a name is used only by the toggles that refer to it. That is the way to connect an
external source of features without affecting the other toggles:

```java
@FeatureProviderService("license")
public class LicenseFeatureProvider implements FeatureProvider {

  @Override
  public String evaluate(Object context, String... feature) {
    for (String f : feature) {
      if (license().contains(f)) {
        return f;
      }
    }
    return null;
  }

  // getString, getBoolean, getInt, getLong, getDouble accordingly...
}
```

```java
  @Override
  @FeatureToggle(value = "billingV2", provider = "license")
  public void createPendingInvoices(Customer customer) { ... }
```

Remember that providers are thread-safe singletons, created when the factory is initialized: obtain
connections or clients lazily, not in the constructor.

### OpenFeature

For feature management services, there is no need to write a provider. The opt-in module
[tentackle-openfeature](../../../../tentackle-openfeature/src/main/docs/openfeature.md) provides one named `openfeature`
for any service supported by [OpenFeature](https://openfeature.dev), including context-aware rollouts.

### Replacing the factory

The way providers are located and instantiated can be changed as a whole by replacing the factory with
an implementation annotated with `@Service(FeatureProviderFactory.class)`.

---

## Build-Time Verification

Because a feature implementation is only looked up when its feature gets enabled, a typo or a forgotten
method surfaces in production — at the worst possible moment. The
[`features` goal](../../../../tentackle-check-maven-plugin/src/main/docs/tentackle-check-maven-plugin.md#the-features-goal)
of the `tentackle-check-maven-plugin` verifies at build time that

- every feature of a `@FeatureToggle` has a `@Feature` implementation in the class hierarchy,
- the implementation can be invoked in place of the toggled method (parameters, return type),
- feature names are well-formed and not duplicated,
- no `@Feature` is orphaned,

and warns about checked exceptions the toggled method does not declare and about missing providers.
Add it to every module that implements feature toggles.

---

## Related Documentation

- [Interceptors](interceptors.md) — the interception API the toggles are built on.
- [Feature Toggles with OpenFeature](../../../../tentackle-openfeature/src/main/docs/openfeature.md) — the provider for feature management services.
- [Preferences](preferences.md) — the store behind the default feature provider.
- [Service and Configuration API](../../../../tentackle-common/src/main/docs/services.md) — how providers are registered and overridden.
- [Tentackle Domain](../../../../tentackle-domain/src/main/docs/domain.md) — the domain implementations and `me()`.
- [Checker Maven Plugin](../../../../tentackle-check-maven-plugin/src/main/docs/tentackle-check-maven-plugin.md#the-features-goal) — the `features` goal.
- [Tentackle Core](core.md) — the module overview.
