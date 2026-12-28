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
 *
 */

package org.tentackle.fx.rdc.login;

import org.tentackle.common.StringHelper;
import org.tentackle.keyring.Keyring;
import org.tentackle.keyring.KeyringException;
import org.tentackle.keyring.SecretId;
import org.tentackle.keyring.SecretsHelper;
import org.tentackle.log.Logger;

/**
 * Remembers the username and password of the login dialog in the {@link Keyring}.
 * <p>
 * Used only if the keyring is {@link Keyring#isSecure() secure} and {@link Keyring#isPersistent() persistent},
 * i.e. backed by the credential store of the operating system (module {@code tentackle-keyring}).
 * The secrets of an application, optionally for a particular backend configuration, share the service
 * {@code org.tentackle.fx.rdc/login/<application>[/<backend>]}:
 * <ul>
 *   <li>the last username is stored with the account {@code last} under the service with {@code /user} appended,</li>
 *   <li>the password is stored with the username as the account.</li>
 * </ul>
 * Failures to access the keyring are logged, but never thrown, since the user can always type
 * the username and password.
 *
 * @author harald
 */
public class LoginKeyring {

  private static final Logger LOGGER = Logger.get(LoginKeyring.class);

  /**
   * The prefix of the keyring service.
   */
  public static final String SERVICE_PREFIX = "org.tentackle.fx.rdc/login/";

  private static final String USER_SERVICE_SUFFIX = "/user";
  private static final String USER_ACCOUNT = "last";


  /**
   * Creates a login keyring for the credential store of the operating system.
   *
   * @param application the application name
   * @param backend the name of the backend configuration, null if none
   * @return the login keyring, null if the keyring is not the credential store of the operating system
   */
  public static LoginKeyring create(String application, String backend) {
    return create(Keyring.getInstance(), application, backend);
  }

  /**
   * Creates a login keyring for a given keyring.
   *
   * @param keyring the keyring
   * @param application the application name
   * @param backend the name of the backend configuration, null if none
   * @return the login keyring, null if the keyring is not secure and persistent
   */
  static LoginKeyring create(Keyring keyring, String application, String backend) {
    return keyring.isSecure() && keyring.isPersistent() ? new LoginKeyring(keyring, application, backend) : null;
  }


  private final Keyring keyring;          // the keyring
  private final String application;       // the application name
  private final String service;           // the service of the secrets

  /**
   * Creates a login keyring.
   *
   * @param keyring the keyring
   * @param application the application name
   * @param backend the name of the backend configuration, null if none
   */
  private LoginKeyring(Keyring keyring, String application, String backend) {
    this.keyring = keyring;
    this.application = application;
    this.service = SERVICE_PREFIX + application + (StringHelper.isAllWhitespace(backend) ? "" : "/" + backend);
  }

  /**
   * Gets the service of the secrets in the keyring.
   *
   * @return the service
   */
  public String getService() {
    return service;
  }

  /**
   * Loads the username of the last successful login.
   *
   * @return the username, null if none or the keyring could not be accessed
   */
  public String loadUsername() {
    char[] secret = null;
    try {
      secret = keyring.load(createUsernameId());
      return secret == null ? null : String.valueOf(secret);
    }
    catch (KeyringException kx) {
      LOGGER.warning("cannot load the username from the keyring", kx);
      return null;
    }
    finally {
      SecretsHelper.wipe(secret);
    }
  }

  /**
   * Loads the password of a user.
   *
   * @param username the username
   * @return the password, null if none or the keyring could not be accessed. The caller should wipe it after use.
   */
  public char[] loadPassword(String username) {
    if (StringHelper.isAllWhitespace(username)) {
      return null;
    }
    try {
      return keyring.load(createPasswordId(username));
    }
    catch (KeyringException | IllegalArgumentException ex) {
      LOGGER.warning("cannot load the password of '" + username + "' from the keyring", ex);
      return null;
    }
  }

  /**
   * Stores the credentials of a successful login.
   * <p>
   * The username is always stored. The password is stored if it should be remembered, otherwise
   * a password stored before is removed.
   *
   * @param username the username
   * @param password the password, null if none. Not modified.
   * @param rememberPassword true to store the password, false to remove it
   */
  public void store(String username, char[] password, boolean rememberPassword) {
    if (StringHelper.isAllWhitespace(username)) {
      return;
    }
    char[] user = username.toCharArray();
    try {
      keyring.store(createUsernameId(), application + " login user", user);
      SecretId passwordId = createPasswordId(username);
      if (rememberPassword && password != null && password.length > 0) {
        keyring.store(passwordId, application + " login " + username, password);
      }
      else {
        keyring.remove(passwordId);
      }
    }
    catch (KeyringException | IllegalArgumentException ex) {
      LOGGER.warning("cannot store the credentials of '" + username + "' in the keyring", ex);
    }
    finally {
      SecretsHelper.wipe(user);
    }
  }

  @Override
  public String toString() {
    return service;
  }


  /**
   * Creates the id of the last username.
   *
   * @return the secret id
   */
  private SecretId createUsernameId() {
    return new SecretId(service + USER_SERVICE_SUFFIX, USER_ACCOUNT);
  }

  /**
   * Creates the id of a user's password.
   *
   * @param username the username
   * @return the secret id
   */
  private SecretId createPasswordId(String username) {
    return new SecretId(service, username);
  }

}
