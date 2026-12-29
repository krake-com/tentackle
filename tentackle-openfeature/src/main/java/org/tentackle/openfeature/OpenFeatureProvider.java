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

import dev.openfeature.sdk.Client;
import dev.openfeature.sdk.ErrorCode;
import dev.openfeature.sdk.EvaluationContext;
import dev.openfeature.sdk.EventDetails;
import dev.openfeature.sdk.FlagEvaluationDetails;
import dev.openfeature.sdk.ImmutableContext;
import dev.openfeature.sdk.OpenFeatureAPI;

import org.tentackle.log.LogThrottle;
import org.tentackle.log.Logger;
import org.tentackle.log.Logger.Level;
import org.tentackle.toggle.FeatureProvider;
import org.tentackle.toggle.FeatureProviderService;

import java.util.Objects;

/**
 * Feature provider backed by <a href="https://openfeature.dev">OpenFeature</a>.
 * <p>
 * Feature names and keys are passed as flag keys to the OpenFeature {@link Client}. The OpenFeature provider of the
 * feature management service must be configured by the application, usually at startup:
 * <pre>{@code
 *   OpenFeatureAPI.getInstance().setProviderAndWait(new FlagdProvider());
 * }</pre>
 * The evaluation context is created by the {@link EvaluationContextFactory}.
 * <p>
 * Errors never reach the application. If a feature cannot be evaluated, it is disabled, and the getters return the
 * default value. Errors are logged, but {@link #getLogThrottle() throttled}, because features are evaluated for each
 * invocation of a toggled method. The evaluation context is never logged, since it may contain personal data.
 * <p>
 * The provider can be extended, for example, to become the default provider or to use the client of an OpenFeature
 * domain:
 * <pre>{@code
 *   @FeatureProviderService
 *   public class MyFeatureProvider extends OpenFeatureProvider {
 *     @Override
 *     protected Client createClient() {
 *       return OpenFeatureAPI.getInstance().getClient("billing");
 *     }
 *   }
 * }</pre>
 */
@FeatureProviderService(OpenFeatureProvider.PROVIDER_NAME)
public class OpenFeatureProvider implements FeatureProvider {

  /** The provider name. */
  public static final String PROVIDER_NAME = "openfeature";

  /** Default maximum number of log messages per topic and interval. */
  public static final int DEFAULT_MAX_MESSAGES = 1;

  /** Default interval for the log messages in milliseconds. */
  public static final long DEFAULT_INTERVAL = 300000;


  private static final Logger LOGGER = Logger.get(OpenFeatureProvider.class);

  /** Marks a failed creation of the evaluation context, compared by identity. */
  private static final EvaluationContext FAILED = new ImmutableContext();

  /**
   * Evaluates a flag.
   *
   * @param <T> the value type
   */
  @FunctionalInterface
  private interface Evaluator<T> {
    FlagEvaluationDetails<T> evaluate(Client client, String key, T def, EvaluationContext evaluationContext);
  }


  private final LogThrottle logThrottle;
  private volatile Client client;         // created lazily


  /**
   * Creates the provider.
   * <p>
   * Does not access OpenFeature, since providers are created when the
   * {@link org.tentackle.toggle.FeatureProviderFactory} is initialized.
   */
  public OpenFeatureProvider() {
    this(new LogThrottle("OpenFeature", DEFAULT_MAX_MESSAGES, DEFAULT_INTERVAL));
  }

  /**
   * Creates the provider with a given log throttle.
   *
   * @param logThrottle the throttle for the log messages
   */
  protected OpenFeatureProvider(LogThrottle logThrottle) {
    this.logThrottle = Objects.requireNonNull(logThrottle, "logThrottle");
  }


  /**
   * Gets the throttle for the log messages.<br>
   * By default, a message about the same flag and cause is logged once every 5 minutes.
   *
   * @return the throttle, never null
   */
  public LogThrottle getLogThrottle() {
    return logThrottle;
  }


  /**
   * {@inheritDoc}
   * <p>
   * Returns the first enabled feature. All features are evaluated with the same evaluation context.
   */
  @Override
  public String evaluate(Object context, String... feature) {
    if (feature != null && feature.length > 0) {
      EvaluationContext evaluationContext = toEvaluationContext(context);
      if (evaluationContext != FAILED) {
        for (String f : feature) {
          if (f != null && getValue(evaluationContext, f, Boolean.FALSE, Client::getBooleanDetails)) {
            return f;
          }
        }
      }
    }
    return null;
  }

  @Override
  public String getString(Object context, String key, String def) {
    return getValue(toEvaluationContext(context), key, def, Client::getStringDetails);
  }

  @Override
  public boolean getBoolean(Object context, String key, boolean def) {
    return getValue(toEvaluationContext(context), key, def, Client::getBooleanDetails);
  }

  @Override
  public int getInt(Object context, String key, int def) {
    return getValue(toEvaluationContext(context), key, def, Client::getIntegerDetails);
  }

  /**
   * {@inheritDoc}
   * <p>
   * OpenFeature providers without native support for long values evaluate them as doubles. In this case,
   * values beyond +/-(2<sup>53</sup>-1) are treated as errors.
   */
  @Override
  public long getLong(Object context, String key, long def) {
    return getValue(toEvaluationContext(context), key, def, Client::getLongDetails);
  }

  @Override
  public double getDouble(Object context, String key, double def) {
    return getValue(toEvaluationContext(context), key, def, Client::getDoubleDetails);
  }


  /**
   * Creates the OpenFeature client.
   * <p>
   * Invoked once, when the first feature is evaluated.
   * The default implementation returns the client for the default domain.
   *
   * @return the client, never null
   */
  protected Client createClient() {
    return OpenFeatureAPI.getInstance().getClient();
  }

  /**
   * Creates the evaluation context.
   * <p>
   * The default implementation uses the {@link EvaluationContextFactory}.
   *
   * @param context the context object, null if none
   * @return the evaluation context, null if none
   */
  protected EvaluationContext createEvaluationContext(Object context) {
    return EvaluationContextFactory.getInstance().create(context);
  }


  /**
   * Gets the client.
   *
   * @return the client, never null
   */
  private Client getClient() {
    Client c = client;
    if (c == null) {
      synchronized (this) {
        c = client;
        if (c == null) {
          c = Objects.requireNonNull(createClient(), "no OpenFeature client");
          client = c;
          Client newClient = c;
          // Adding a handler waits until a running initialization of the OpenFeature provider is completed,
          // see OpenFeatureAPI#setProviderAndWait. The first feature request must not wait for that.
          Thread.ofVirtual().name("openfeature-handlers").start(() -> addEventHandlers(newClient));
        }
      }
    }
    return c;
  }

  /**
   * Logs the events of the OpenFeature provider.
   *
   * @param client the client
   */
  private void addEventHandlers(Client client) {
    client.onProviderReady(details -> logEvent(Level.INFO, "ready", details));
    client.onProviderStale(details -> logEvent(Level.WARNING, "stale", details));
    client.onProviderError(details -> logEvent(Level.WARNING, "failed", details));
    client.onProviderConfigurationChanged(details -> logEvent(Level.FINE, "configuration changed", details));
  }

  private void logEvent(Level level, String event, EventDetails details) {
    if (logThrottle.isLoggable(LOGGER, level, "provider " + event)) {
      // if the provider is already in that state when the handler is added, the name is missing
      String name = details.getProviderName() == null ? "" : " '" + details.getProviderName() + "'";
      String message = details.getMessage() == null ? "" : " (" + details.getMessage() + ")";
      LOGGER.log(level, "OpenFeature provider{0}: {1}{2}", name, event, message);
    }
  }

  /**
   * Creates the evaluation context and logs errors.
   *
   * @param context the context object, null if none
   * @return the evaluation context, null if none, {@link #FAILED} if creation failed
   */
  private EvaluationContext toEvaluationContext(Object context) {
    try {
      return createEvaluationContext(context);
    }
    catch (RuntimeException rx) {
      String contextName = context == null ? "null" : context.getClass().getName();
      if (logThrottle.isLoggable(LOGGER, Level.WARNING, "context " + contextName)) {
        LOGGER.warning("cannot create the OpenFeature evaluation context for " + contextName + " -> using defaults", rx);
      }
      return FAILED;
    }
  }

  /**
   * Evaluates a flag and logs the result.
   *
   * @param <T> the value type
   * @param evaluationContext the evaluation context, null if none, {@link #FAILED} to return the default
   * @param key the flag key
   * @param def the default value
   * @param evaluator the method to evaluate the flag
   * @return the value, the default value if the flag could not be evaluated
   */
  private <T> T getValue(EvaluationContext evaluationContext, String key, T def, Evaluator<T> evaluator) {
    if (evaluationContext == FAILED) {
      return def;
    }

    FlagEvaluationDetails<T> details;
    try {
      details = evaluator.evaluate(getClient(), key, def, evaluationContext);
    }
    catch (RuntimeException rx) {   // the SDK doesn't throw, but creating the client may fail
      if (logThrottle.isLoggable(LOGGER, Level.WARNING, rx.getClass().getName())) {
        LOGGER.warning("cannot evaluate OpenFeature flag '" + key + "' -> using defaults", rx);
      }
      return def;
    }

    if (details.getErrorCode() != null) {
      logError(details, def);
      return def;
    }

    if (LOGGER.isFineLoggable() &&
        logThrottle.isLoggable(LOGGER, Level.FINE, key + "=" + details.getValue())) {
      LOGGER.fine("OpenFeature flag ''{0}'' = {1} (variant {2}, reason {3})",
                  key, details.getValue(), details.getVariant(), details.getReason());
    }
    return details.getValue() == null ? def : details.getValue();
  }

  private void logError(FlagEvaluationDetails<?> details, Object def) {
    ErrorCode errorCode = details.getErrorCode();
    switch (errorCode) {
      case PROVIDER_NOT_READY, PROVIDER_FATAL -> {
        // affects all flags: don't log that for each of them
        if (logThrottle.isLoggable(LOGGER, Level.WARNING, errorCode)) {
          LOGGER.warning("OpenFeature provider missing or not ready ({0}: {1}) -> using defaults for all flags",
                         errorCode, details.getErrorMessage());
        }
      }
      case FLAG_NOT_FOUND -> {
        // null as the default value is used to test whether a key exists
        Level level = def == null ? Level.FINE : Level.INFO;
        if (logThrottle.isLoggable(LOGGER, level, details.getFlagKey() + ": " + errorCode)) {
          LOGGER.log(level, "OpenFeature flag ''{0}'' not found -> using default {1}", details.getFlagKey(), def);
        }
      }
      default -> {
        if (logThrottle.isLoggable(LOGGER, Level.WARNING, details.getFlagKey() + ": " + errorCode)) {
          LOGGER.warning("cannot evaluate OpenFeature flag ''{0}'' ({1}: {2}) -> using default {3}",
                         details.getFlagKey(), errorCode, details.getErrorMessage(), def);
        }
      }
    }
  }

}
