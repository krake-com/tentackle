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

package org.tentackle.session;

import org.tentackle.bind.Bindable;
import org.tentackle.common.Cryptor;
import org.tentackle.keyring.Keyring;
import org.tentackle.keyring.KeyringException;
import org.tentackle.keyring.SecretId;
import org.tentackle.keyring.SecretsHelper;
import org.tentackle.log.Logger;
import org.tentackle.validate.validator.NotNull;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/**
 * Configuration for a database backend.<br>
 * The configuration is stored via the standard {@link Preferences} and provides
 * the parameters necessary to connect to the database backend.<br>
 * The config refers to a {@link DriverConfiguration} that loads the corresponding driver.
 * <p>
 * Whether username and password are optional depends on the use case. If the configuration
 * is used by a standard DesktopApplication (see fx-rdc module), the user/password is mandatory
 * for local sessions (with a driver) and optional for remote sessions (without a driver).<br>
 * Other application types may enforce their own rules.
 * <p>
 * Notice that the implementation does not depend on the tentackle-database or tentackle-sql module!
 * <p>
 * The password of a configuration in the user preferences is kept in the {@link Keyring} if that is
 * {@link Keyring#isSecure() secure} and {@link Keyring#isPersistent() persistent}, i.e. backed by the credential
 * store of the operating system (module {@code tentackle-keyring}). A password still found in the user preferences
 * is moved to the keyring when the configuration is loaded.<br>
 * Otherwise, and always for the system preferences, which are shared by all users of the machine whereas the
 * keyring belongs to one user, the password is stored in the preferences, encrypted if a {@link Cryptor}
 * is configured for the application.
 */
public class BackendConfiguration extends AbstractSessionConfiguration {

  private static final Logger LOGGER = Logger.get(BackendConfiguration.class);

  private static final String NODE_NAME = "backends";
  private static final String URL_KEY = "url";
  private static final String OPTIONS_KEY = "options";
  private static final String DRIVER_KEY = "driver";
  private static final String USER_KEY = "user";
  private static final String PASSWORD_KEY = "password";
  private static final String DEFAULT_KEY = "default";
  private static final String KEYRING_SERVICE = "org.tentackle.session/backend/";

  private static volatile Keyring keyring;    // != null if set for tests


  /**
   * Loads all backend configurations for a given application.
   *
   * @param application the application name
   * @param system true if load from system preferences, else user preferences
   * @return the backend configurations
   */
  public static Map<String, BackendConfiguration> getBackendConfigurations(String application, boolean system) {
    Map<String, BackendConfiguration> backends = new TreeMap<>();    // sort by name
    Preferences applicationPrefs = getPrefNode(system).node(application);
    try {
      for (String name : applicationPrefs.childrenNames()) {
        Preferences backendPrefs = applicationPrefs.node(name);
        String driverName = backendPrefs.get(DRIVER_KEY, null);
        String url = backendPrefs.get(URL_KEY, null);
        String options = backendPrefs.get(OPTIONS_KEY, null);
        DriverConfiguration driver = null;
        if (driverName != null) {
          driver = DriverConfiguration.getDriverConfigurations(system).get(driverName);
          if (driver == null) {
            LOGGER.warning("no such driver: {0}", driverName);
            // don't throw exception to allow the user to fix it
          }
        }
        String user = backendPrefs.get(USER_KEY, null);
        String password = backendPrefs.get(PASSWORD_KEY, null);
        BackendConfiguration configuration = new BackendConfiguration(application, name, url, options, driver, user, password);
        Keyring secureKeyring = getSecureKeyring(system);
        if (secureKeyring != null) {
          if (password != null) {
            configuration.migratePasswordToKeyring(secureKeyring, backendPrefs);
          }
          else {
            configuration.loadPasswordFromKeyring(secureKeyring);
          }
        }
        configuration.setPersisted(true);
        backends.put(name, configuration);
      }
    }
    catch (BackingStoreException bx) {
      throw new PersistenceException("cannot load backend configurations for '" + application + "'", bx);
    }
    return backends;
  }

  /**
   * Removes all backend configurations for the given application.
   *
   * @param application the application name
   * @param system true if remove from system preferences, else user preferences
   */
  public static void removeBackendConfigurations(String application, boolean system) {
    Preferences prefs = getPrefNode(system);
    try {
      Preferences applicationPrefs = prefs.node(application);
      Keyring secureKeyring = getSecureKeyring(system);
      if (secureKeyring != null) {
        for (String name : applicationPrefs.childrenNames()) {
          removePasswordFromKeyring(secureKeyring, application, name);
        }
      }
      applicationPrefs.removeNode();
      prefs.flush();
    }
    catch (BackingStoreException bx) {
      throw new PersistenceException("removing backend configurations for '" + application + "' failed", bx);
    }
  }

  /**
   * Sets the default backend configuration.
   *
   * @param backend the configuration, null to clear
   * @param application the application name
   * @param system true if save to system preferences, else user preferences
   */
  public static void setDefault(BackendConfiguration backend, String application, boolean system) {
    Preferences prefs = getPrefNode(system);
    Preferences node = prefs.node(application);
    try {
      if (backend == null) {
        node.remove(DEFAULT_KEY);
      }
      else {
        node.put(DEFAULT_KEY, backend.getName());
      }
      prefs.flush();
    }
    catch (BackingStoreException bx) {
      throw new PersistenceException("cannot set default backend configuration", bx);
    }
  }

  /**
   * Gets the default backend configuration.
   *
   * @param application the application name
   * @param system true if load from system preferences, else user preferences
   * @return the configuration, null if no default
   */
  public static BackendConfiguration getDefault(String application, boolean system) {
    String name = getPrefNode(system).node(application).get(DEFAULT_KEY, null);
    BackendConfiguration backend = null;
    if (name != null) {
      backend = getBackendConfigurations(application, system).get(name);
    }
    return backend;
  }

  /**
   * Gets the configuration parent node.
   *
   * @param system true if load from system preferences, else user preferences
   * @return the node
   */
  private static Preferences getPrefNode(boolean system) {
    return getPrefNode(NODE_NAME, system);
  }

  /**
   * Sets the keyring.<br>
   * For tests only.
   *
   * @param keyring the keyring, null to use {@link Keyring#getInstance()}
   */
  static void setKeyring(Keyring keyring) {
    BackendConfiguration.keyring = keyring;
  }

  /**
   * Gets the keyring to store the passwords in.
   * <p>
   * The keyring is only used for the user preferences and only if it is secure and persistent,
   * i.e. backed by the credential store of the operating system.
   *
   * @param system true if system preferences, else user preferences
   * @return the keyring, null if the passwords are stored in the preferences
   */
  static Keyring getSecureKeyring(boolean system) {
    if (system) {
      return null;    // the keyring belongs to the current user, the system preferences to all users
    }
    Keyring secureKeyring = keyring;
    if (secureKeyring == null) {
      secureKeyring = Keyring.getInstance();
    }
    return secureKeyring.isSecure() && secureKeyring.isPersistent() ? secureKeyring : null;
  }

  /**
   * Creates the id of the password in the keyring.
   *
   * @param application the application name
   * @param name the backend name
   * @return the secret id
   */
  static SecretId createSecretId(String application, String name) {
    return new SecretId(KEYRING_SERVICE + application, name);
  }

  /**
   * Removes the password from the keyring.<br>
   * Failures are only logged, since an orphaned password is harmless.
   *
   * @param keyring the keyring
   * @param application the application name
   * @param name the backend name
   */
  private static void removePasswordFromKeyring(Keyring keyring, String application, String name) {
    try {
      keyring.remove(createSecretId(application, name));
    }
    catch (KeyringException kx) {
      LOGGER.warning("cannot remove password of backend configuration '" + name + "' from keyring", kx);
    }
  }




  private String application;             // the application name
  private String url;                     // the host- or service url
  private String options;                 // other options (multiline!)
  private DriverConfiguration driver;     // the driver, null if remote
  private String user;                    // the username
  private char[] password;                // the user's password in memory (encrypted if a Cryptor is available)

  /**
   * Creates a backend configuration.
   *
   * @param application the application name
   * @param name the symbolic backend name
   * @param url the host- or service url
   * @param options other options, one per line, null if none
   * @param driver the driver configuration, null if remote or the driver is loaded from the classpath
   * @param user the optional username, null or empty if none
   * @param password the optional password as stored in the preferences, i.e. already encrypted if a {@link Cryptor}
   *                 is configured, null or empty if none. Use {@link #setPassword(char[])} for a plain-text password.
   */
  public BackendConfiguration(String application, String name, String url, String options, DriverConfiguration driver, String user, String password) {
    setName(name);
    this.application = application;
    this.url = url;
    this.options = options;
    this.driver = driver;
    this.user = user;
    this.password = password == null ? null : password.toCharArray();
  }

  /**
   * Gets the application name.
   *
   * @return the application name
   */
  @Bindable
  @NotNull
  public String getApplication() {
    return application;
  }

  /**
   * Sets the application name.
   *
   * @param application the application name
   */
  @Bindable
  public void setApplication(String application) {
    this.application = application;
  }


  /**
   * Gets the host- or service url.
   *
   * @return the url
   */
  @Bindable
  @NotNull
  public String getUrl() {
    return url;
  }

  /**
   * Sets the host- or service url.
   *
   * @param url the url
   */
  @Bindable
  public void setUrl(String url) {
    this.url = url;
  }

  /**
   * Gets other options.<br>
   * Each option goes into a separate line.
   *
   * @return the options
   */
  @Bindable
  public String getOptions() {
    return options;
  }

  /**
   * Sets the options.
   *
   * @param options the options, null if none
   */
  @Bindable
  public void setOptions(String options) {
    this.options = options;
  }

  /**
   * Gets the driver configuration.
   *
   * @return the driver, null if remote or from classpath
   */
  @Bindable
  public DriverConfiguration getDriver() {
    return driver;
  }

  /**
   * Sets the driver configuration.
   *
   * @param driver the driver, null if remote or from classpath
   */
  @Bindable
  public void setDriver(DriverConfiguration driver) {
    this.driver = driver;
  }

  /**
   * Gets the optional username.
   *
   * @return the username
   */
  @Bindable
  public String getUser() {
    return user;
  }

  /**
   * Sets the username.
   *
   * @param user the username
   */
  @Bindable
  public void setUser(String user) {
    this.user = user;
  }

  /**
   * Gets the optional password.<br>
   * The password is decrypted if a {@link Cryptor} is configured.
   * Notice that a password kept in the {@link Keyring} is loaded along with the configuration.
   * <p>
   * Each invocation returns a new array that the caller should wipe after use.
   *
   * @return the plain-text password, null if none
   */
  @Bindable
  public char[] getPassword() {
    if (password == null) {
      return null;
    }
    Cryptor cryptor = Cryptor.getInstance();
    if (cryptor != null) {
      return cryptor.decrypt64ToChars(String.valueOf(password));
    }
    return password.clone();
  }

  /**
   * Sets the password.<br>
   * The password is stored encrypted if a {@link Cryptor} is configured.
   * <p>
   * The given array is copied and not modified. The caller is responsible for wiping it.
   *
   * @param password the plain-text password, null if none
   */
  @Bindable
  public void setPassword(char[] password) {
    SecretsHelper.wipe(this.password);
    if (password == null) {
      this.password = null;
    }
    else {
      Cryptor cryptor = Cryptor.getInstance();
      this.password = cryptor != null ?
                      cryptor.encrypt64(password.clone()).toCharArray() :   // encrypt64 wipes the copy
                      password.clone();
    }
  }

  /**
   * Persists this configuration.
   * <p>
   * The password goes to the keyring if it is secure and persistent and the configuration is
   * stored in the user preferences. Otherwise, it is stored in the preferences.
   *
   * @param system true if store in system preferences (requires extra permission), else user preferences
   */
  public void persist(boolean system) {
    Preferences prefs = getPrefNode(system);
    Preferences node = prefs.node(application).node(getName());
    Keyring secureKeyring = getSecureKeyring(system);
    try {
      node.put(URL_KEY, url);
      if (options != null) {
        node.put(OPTIONS_KEY, options);
      }
      else {
        node.remove(OPTIONS_KEY);
      }
      if (driver != null) {
        node.put(DRIVER_KEY, driver.getName());
      }
      else {
        node.remove(DRIVER_KEY);
      }
      if (user != null && !user.isEmpty()) {
        node.put(USER_KEY, user);
      }
      else {
        node.remove(USER_KEY);
      }
      if (secureKeyring != null) {
        storePasswordInKeyring(secureKeyring);
        node.remove(PASSWORD_KEY);
      }
      else if (password != null && password.length > 0) {
        node.put(PASSWORD_KEY, String.valueOf(password));
      }
      else {
        node.remove(PASSWORD_KEY);
      }
      prefs.flush();
    }
    catch (BackingStoreException | KeyringException ex) {
      throw new PersistenceException("cannot persist backend configuration " + this, ex);
    }
  }

  /**
   * Removes this configuration.
   *
   * @param system true if remove from system preferences (requires extra permission), else user preferences
   */
  public void remove(boolean system) {
    Preferences prefs = getPrefNode(system);
    Preferences node = prefs.node(application).node(getName());
    try {
      node.removeNode();
      prefs.flush();
    }
    catch (BackingStoreException bx) {
      throw new PersistenceException("cannot remove backend configuration " + this, bx);
    }
    Keyring secureKeyring = getSecureKeyring(system);
    if (secureKeyring != null) {
      removePasswordFromKeyring(secureKeyring, application, getName());
    }
  }


  /**
   * Stores the password in the keyring.<br>
   * Removes it from the keyring if there is no password.
   *
   * @param keyring the keyring
   * @throws KeyringException if the keyring could not be accessed
   */
  private void storePasswordInKeyring(Keyring keyring) {
    SecretId id = createSecretId(application, getName());
    char[] secret = getPassword();
    try {
      if (secret != null && secret.length > 0) {
        keyring.store(id, application + " backend " + getName(), secret);
      }
      else {
        keyring.remove(id);
      }
    }
    finally {
      SecretsHelper.wipe(secret);
    }
  }

  /**
   * Loads the password from the keyring.<br>
   * If the keyring cannot be accessed, a warning is logged and the password remains unset.
   *
   * @param keyring the keyring
   */
  private void loadPasswordFromKeyring(Keyring keyring) {
    char[] secret = null;
    try {
      secret = keyring.load(createSecretId(application, getName()));
      if (secret != null) {
        setPassword(secret);
      }
    }
    catch (KeyringException kx) {
      LOGGER.warning("cannot load password of backend configuration '" + getName() + "' from keyring", kx);
      // don't throw exception to allow the user to fix it
    }
    finally {
      SecretsHelper.wipe(secret);
    }
  }

  /**
   * Moves the password found in the preferences to the keyring.<br>
   * If that fails, a warning is logged and the password remains in the preferences.
   *
   * @param keyring the keyring
   * @param node the preferences node of this configuration
   */
  private void migratePasswordToKeyring(Keyring keyring, Preferences node) {
    try {
      storePasswordInKeyring(keyring);
      node.remove(PASSWORD_KEY);
      node.flush();
      LOGGER.info("password of backend configuration ''{0}'' moved to keyring", getName());
    }
    catch (KeyringException | BackingStoreException ex) {
      LOGGER.warning("cannot move password of backend configuration '" + getName() + "' to keyring", ex);
    }
  }


  @Override
  public boolean equals(Object o) {
    if (this == o) return true;
    if (o == null || getClass() != o.getClass()) return false;
    BackendConfiguration that = (BackendConfiguration) o;
    return Objects.equals(application, that.application) &&
        Objects.equals(getName(), that.getName());
  }

  @Override
  public int hashCode() {
    return Objects.hash(application, getName());
  }

}
