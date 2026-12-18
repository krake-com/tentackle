# Feature Toggles with OpenFeature — the tentackle-openfeature module

## Overview and Motivation

Tentackle's [feature toggles](../../../../tentackle-core/src/main/docs/feature-toggles.md) leave the decision whether a
feature is enabled to a pluggable `FeatureProvider`. The default provider reads the features from the preferences.
That is sufficient for simple switches, but not for percentage rollouts, targeting rules, experiments or an audit trail.
Feature management services provide all of that, and [OpenFeature](https://openfeature.dev) is the vendor-neutral
standard to access them: flagd, LaunchDarkly, Unleash, Flagsmith, ConfigCat and many others.

`tentackle-openfeature` is the adapter between the two:

```
 @FeatureToggle ──▶ OpenFeatureProvider ──▶ OpenFeature SDK ──▶ provider of the vendor ──▶ service
                            │
                            ▼
                 EvaluationContextFactory   (who is asking?)
```

- Artifact: `org.tentackle:tentackle-openfeature`
- Package: `org.tentackle.openfeature`
- Based on the OpenFeature Java SDK (`dev.openfeature:sdk`)

> Mind the names: both APIs have a type called `FeatureProvider`. Tentackle's `org.tentackle.toggle.FeatureProvider`
> is implemented by this module. OpenFeature's `dev.openfeature.sdk.FeatureProvider` is implemented by the vendor.

---

## Setup

Add the module to the tier that executes the toggled methods, usually the server, along with the OpenFeature provider
of your choice:

```xml
<dependency>
  <groupId>org.tentackle</groupId>
  <artifactId>tentackle-openfeature</artifactId>
</dependency>
```

Configure the vendor's provider once at startup, before the first feature is evaluated:

```java
OpenFeatureAPI.getInstance().setProviderAndWait(new FlagdProvider());
```

[`OpenFeatureProvider`](../java/org/tentackle/openfeature/OpenFeatureProvider.java) is registered under the name
`openfeature`, so that toggles refer to it by name:

```java
  @Override
  @FeatureToggle(value = "billingV2", provider = "openfeature")
  public void createPendingInvoices(Customer customer) {
    // default implementation
  }

  @Feature("billingV2")
  private void createPendingInvoicesV2(Customer customer) {
    // feature implementation
  }
```

The feature name is the flag key, and the flag must be a boolean. If a toggle lists several features, the first enabled
one is used. Configuration values are read from flags of the corresponding type:

```java
  FeatureProvider features = FeatureProviderFactory.getInstance().get(OpenFeatureProvider.PROVIDER_NAME);
  int maxItems = features.getInt(this, "billingV2.maxItems", 100);
```

`getLong` depends on the vendor's provider. Without native support for `long`, the SDK evaluates the flag as a `double`
and reports values beyond ±(2⁵³−1) as errors.

### OpenFeature as the default provider

To omit `provider = "openfeature"`, register a subclass without a name. It
[replaces the default provider](../../../../tentackle-core/src/main/docs/feature-toggles.md#replacing-the-default-provider):

```java
@FeatureProviderService
public class MyFeatureProvider extends OpenFeatureProvider {}
```

All toggles without an explicit `provider` then use OpenFeature, including those evaluated in remote clients. Register
the subclass only in the server, or better stick to named toggles, see
[Evaluate Features in the Server](#evaluate-features-in-the-server).

### OpenFeature domains

OpenFeature binds providers to *domains*, which is useful if the flags are spread over several services. Override
`createClient()` to use the client of a domain. The method is invoked once, when the first feature is evaluated:

```java
@FeatureProviderService("billing")      // @FeatureToggle(value = "billingV2", provider = "billing")
public class BillingFeatureProvider extends OpenFeatureProvider {

  @Override
  protected Client createClient() {
    return OpenFeatureAPI.getInstance().getClient("billing");
  }
}
```

---

## Evaluate Features in the Server

> **Toggles referring to OpenFeature should run in the server only.** A feature is evaluated in the JVM that executes
> the toggled method. If a remote client invokes it, the client asks the feature management service.

This is the major difference to Tentackle's default provider:

- **The default provider is transparent to remote clients.** It reads the features from the
  [persisted preferences](../../../../tentackle-core/src/main/docs/preferences.md), which are remoting-capable. The
  client holds them in memory, and changes are
  [propagated automatically](../../../../tentackle-core/src/main/docs/preferences.md#how-a-change-propagates-to-other-clients).
  Evaluating a feature in a remote client works the same as in the server.
- **OpenFeature is not.** The vendor's provider does whatever it needs to evaluate the flag, for example, talk to a
  flagd server. For remote clients, this is usually not desirable: each client needs the vendor's provider, its
  configuration and credentials, and a connection to the service. Often, it is not even possible, because the client can
  only reach the Tentackle server. The toggle then [falls back](#errors) to the default implementation, while the
  server may use the feature.

This is one of the reasons why `tentackle-openfeature` does not register a default provider: a toggle must explicitly
refer to OpenFeature.

As a rule of thumb:

- Use OpenFeature only for toggled methods that are executed in the server.
- If the logic is called from the client, go through an
  [operation](../../../../tentackle-pdo/src/main/docs/operation.md#a-persistence-only-operation-with-remoting) with a
  remoting-enabled persistence delegate.
- For all other toggles, keep Tentackle's default provider or an
  [application-specific extension](../../../../tentackle-core/src/main/docs/feature-toggles.md#extending-feature-toggles)
  of it.

For example, the client invokes `BillingOperation.runBilling`, which is executed in the server and invokes the toggled
method `createPendingInvoices` from there:

```java
  @Override
  @RemoteMethod
  public void runBilling(Customer customer) {
    // @wurblet runBilling RemoteMethod
    // ... generated code: if the session is remote, invoke the remote delegate and return ...

    on(Invoice.class).createPendingInvoices(customer);      // in the server: evaluates "billingV2"
  }
```

Don't annotate the `@RemoteMethod` itself with `@FeatureToggle`. Interceptors are invoked before the method's body, and
it is the body that delegates to the server. The feature would be evaluated in the client and, if enabled, its
implementation would be executed there as well.

---

## The Evaluation Context

Rollouts and targeting rules need to know on whose behalf a feature is evaluated. OpenFeature calls this the
`EvaluationContext`: a *targeting key*, usually the ID of a user or tenant, and optional attributes.

Tentackle passes a context object to the feature provider. For toggles, this is the object implementing the toggled
method: for a PDO its domain delegate, for an operation the operation's domain delegate. The
[`EvaluationContextFactory`](../java/org/tentackle/openfeature/EvaluationContextFactory.java) translates it to an
evaluation context. What belongs in there only the application knows. Therefore, the default factory provides
**no context at all**, and the application replaces it:

```java
@Service(EvaluationContextFactory.class)
public class MyEvaluationContextFactory implements EvaluationContextFactory {

  @Override
  public EvaluationContext create(Object context) {
    if (context instanceof DomainContextProvider provider) {      // domain delegates, PDOs and operations
      SessionInfo sessionInfo = provider.getDomainContext().getSessionInfo();
      return new ImmutableContext(Long.toString(sessionInfo.getUserId()));
    }
    return null;                                                  // no context
  }
}
```

From a domain delegate, the factory can also get at the PDO itself:

```java
    if (context instanceof InvoiceDomainImpl invoice) {
      return new ImmutableContext(Long.toString(invoice.getPdo().getCustomerId()),
                                  Map.of("currency", new Value(invoice.getPdo().getCurrency())));
    }
```

Rules for factories:

- **They are thread-safe singletons and must be fast**: they are invoked for each call of a toggled method. Avoid
  database queries.
- **They don't invoke toggled methods** evaluated by this provider. That would be an endless recursion.
- **They pass on as little as possible.** Depending on the vendor, the evaluation context is sent to an external service.
  Prefer technical IDs to names or email addresses.
- **They may fail.** If the factory throws a `RuntimeException`, the feature is considered disabled. It is not evaluated
  without the context, since a rule could then enable it for the wrong user.

The context is added to the global, transaction and client contexts of the OpenFeature SDK. Attributes that are the same
for the whole JVM, such as the stage or the version, are best set once via
`OpenFeatureAPI.getInstance().setEvaluationContext(…)`.

---

## Errors

Feature toggles must not break the application. If a flag cannot be evaluated, for whatever reason, the feature is
disabled and the default implementation is executed. The getters return the given default value. No exception is thrown.

This also applies as long as the vendor's provider is not initialized yet, or if none is configured.

---

## Logging

Features are evaluated for each call of a toggled method. A misconfigured flag would flood the log in no time. Hence, all
messages of the `OpenFeatureProvider` are throttled by a
[`LogThrottle`](../../../../tentackle-core/src/main/java/org/tentackle/log/LogThrottle.java): a message is logged once
every 5 minutes, and the next one is preceded by the number of messages suppressed in the meantime.

| Event                                                             | Level   | Throttled per       |
|-------------------------------------------------------------------|---------|---------------------|
| OpenFeature provider missing, not ready or in a fatal state       | WARNING | cause, not per flag |
| OpenFeature provider became stale or failed                       | WARNING | event               |
| The evaluation context could not be created (with stacktrace)     | WARNING | context class       |
| Any other error, such as a wrong type                             | WARNING | flag and error      |
| Flag not found                                                    | INFO    | flag                |
| OpenFeature provider is ready                                     | INFO    | event               |
| Flag not found, with `null` as the default value (existence test) | FINE    | flag                |
| Flag evaluated: value, variant and reason                         | FINE    | flag and value      |
| Flag configuration changed                                        | FINE    | event               |

The evaluation context is never logged, as it may contain personal data.

The limits can be changed at runtime, for example, to see every evaluation while debugging:

```java
  OpenFeatureProvider provider = (OpenFeatureProvider) FeatureProviderFactory.getInstance().get("openfeature");
  provider.getLogThrottle().setInterval(0);     // don't throttle
```

The SDK itself and the vendor's provider log via SLF4J and are not throttled.

---

## Modularity and Packaging

The OpenFeature SDK is not modularized. Therefore, `tentackle-openfeature` has no `module-info` either, but the
automatic module name `org.tentackle.openfeature`. On the class path, there is nothing to consider. In modular
applications:

- The module that configures OpenFeature or implements the `EvaluationContextFactory` needs both modules:

  ```java
    requires org.tentackle.openfeature;
    requires dev.openfeature.sdk;
  ```

  Don't rely on the module just being on the module path: the JVM only loads modules something refers to. Otherwise,
  `@FeatureToggle(provider = "openfeature")` may fail because the provider is unknown.
  
- jlink cannot link modules that depend on automatic modules. The
  [jlink plugin](../../../../tentackle-jlink-maven-plugin/src/main/docs/jlinkpackage.md) still creates an image, but
  leaves the application's modules outside the `jimage` file. To avoid that, don't require the modules above, but
  access OpenFeature via a *decoupling module*.

### Decoupling OpenFeature

[Decoupling Automatic Modules](../../../../tentackle-jlink-maven-plugin/src/main/docs/jlinkpackage.md#decoupling-automatic-modules)
describes the steps in detail. Applied to OpenFeature, the server only knows a facade, declares it with `uses` in its
`module-info`, and invokes it at startup:

```java
public interface FeatureManagement {
  void start();
}
```

Everything that refers to the OpenFeature SDK goes to the decoupling module, which has no `module-info`:

```java
@Service(FeatureManagement.class)
public class OpenFeatureManagement implements FeatureManagement {

  @Override
  public void start() {
    OpenFeatureAPI.getInstance().setProviderAndWait(new FlagdProvider());
  }
}
```

```java
@FeatureProviderService("rollout")      // @FeatureToggle(value = "billingV2", provider = "rollout")
public class RolloutFeatureProvider extends OpenFeatureProvider {

  @Override
  protected EvaluationContext createEvaluationContext(Object context) {
    // see "The Evaluation Context"
  }
}
```

The provider is only necessary if an evaluation context is needed. Otherwise, `provider = "openfeature"` will do.

The SDK logs via SLF4J, which is a real module and therefore not loaded on behalf of the SDK. Unless the application
uses `tentackle-log-slf4j`, add a `requires org.slf4j` to the server's `module-info`. The same applies to any other
real module the SDK or the vendor's provider depends on.

Services in automatic modules come
[after those in real modules](../../../../tentackle-common/src/main/docs/services.md#ordering-and-overriding), and
there is no defined order among automatic modules. Therefore, two of the recipes above don't work from within a
decoupling module:

- A provider without a name does not become the default provider, because the one of `tentackle-core` comes first.
  Use a named provider.
- An `EvaluationContextFactory` does not reliably replace the default factory, which is in an automatic module as
  well. Override `createEvaluationContext` instead, as shown above.

For OSGi, there is a [bundle](../../../../tentackle-osgi/src/main/docs/osgi.md) `tentackle.openfeature.osgi`.

---

## Testing

The SDK comes with an in-memory provider that makes tests independent of any service:

```java
  Flag<Boolean> flag = Flag.<Boolean>builder()
                           .variant("on", true).variant("off", false).defaultVariant("on").build();
  OpenFeatureAPI.getInstance().setProviderAndWait(new InMemoryProvider(Map.of("billingV2", flag)));
```

---

## Related Documentation

- [Feature Toggles](../../../../tentackle-core/src/main/docs/feature-toggles.md) — the toggles and the provider API.
- [Service and Configuration API](../../../../tentackle-common/src/main/docs/services.md) — how providers and factories are registered and replaced.
- [Tentackle Logging](../../../../tentackle-core/src/main/docs/logging.md) — the logging API and the throttling.
- [Tentackle Domain](../../../../tentackle-domain/src/main/docs/domain.md) — the domain delegates.
