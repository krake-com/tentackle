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

package org.tentackle.session.auth;

import org.tentackle.common.Service;
import org.tentackle.common.ServiceFactory;
import org.tentackle.common.StringHelper;
import org.tentackle.keyring.Keyring;
import org.tentackle.keyring.KeyringException;
import org.tentackle.keyring.SecretId;
import org.tentackle.keyring.SecretsHelper;
import org.tentackle.log.Logger;
import org.tentackle.session.SessionBundle;
import org.tentackle.session.SessionInfo;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;


interface CertificateKeyringHolder {
  CertificateKeyring INSTANCE = ServiceFactory.createService(CertificateKeyring.class, CertificateKeyring.class);
}


/**
 * Keeps the client certificate and its private key in the {@link Keyring} of the operating system.
 * <p>
 * Used by the {@link CertificateCredentialsProvider} if the keystore is configured as
 * {@value org.tentackle.io.SslParameters#KEYRING_KEYSTORE}. The keyring must be {@link Keyring#isSecure() secure} and
 * {@link Keyring#isPersistent() persistent}, i.e. the credential store of the operating system
 * (module {@code tentackle-keyring}). There is no fallback to a less secure one.
 * <p>
 * The secret holds a PKCS#12 keystore with nothing but the key entry, together with the random password protecting it.
 * Hence, the keyring alone unlocks the certificate.
 * <p>
 * Replaceable via {@link Service &#64;Service}, for example, to share a certificate between several applications
 * or backends by overriding {@link #createSecretId(SessionInfo, String)}.
 *
 * @author harald
 */
@Service(CertificateKeyring.class)    // defaults to self
public class CertificateKeyring {

  private static final Logger LOGGER = Logger.get(CertificateKeyring.class);

  /**
   * The prefix of the keyring service.
   */
  public static final String SERVICE_PREFIX = "org.tentackle.session/certificate/";

  /**
   * The keyring account.
   */
  public static final String ACCOUNT = "client";

  private static final String KEYSTORE_TYPE = "PKCS12";
  private static final char SEPARATOR = ':';          // between the password and the keystore
  private static final int PASSWORD_LENGTH = 32;      // 32 hex digits = 128 bits


  /**
   * A keystore along with its password.
   *
   * @param keyStore the keystore, holding a single key entry
   * @param password the password of the keystore and the key, to be wiped by the caller
   */
  public record ProtectedKeyStore(KeyStore keyStore, char[] password) {

    @Override
    public String toString() {
      return "ProtectedKeyStore";   // don't reveal anything
    }
  }


  /**
   * The singleton.
   *
   * @return the singleton
   */
  public static CertificateKeyring getInstance() {
    return CertificateKeyringHolder.INSTANCE;
  }


  /**
   * Creates the certificate keyring.
   */
  public CertificateKeyring() {
    // see -Xlint:missing-explicit-ctor since Java 16
  }


  /**
   * Creates the id of the secret holding the certificate.
   * <p>
   * The default is the service {@code org.tentackle.session/certificate/<application>[/<backend>]}
   * and the account {@value #ACCOUNT}.
   *
   * @param sessionInfo the session info
   * @param backend the name of the backend configuration, null if none
   * @return the secret id
   * @throws AuthenticationException if the session info provides no application name
   */
  public SecretId createSecretId(SessionInfo sessionInfo, String backend) {
    String application = sessionInfo.getApplicationName();
    if (StringHelper.isAllWhitespace(application)) {
      throw new AuthenticationException("missing application name to locate the client certificate in the keyring");
    }
    return new SecretId(SERVICE_PREFIX + application + (StringHelper.isAllWhitespace(backend) ? "" : "/" + backend), ACCOUNT);
  }

  /**
   * Loads the certificate from the keyring.
   *
   * @param sessionInfo the session info
   * @param backend the name of the backend configuration, null if none
   * @return the keystore, null if there is none or the stored secret is unusable
   * @throws AuthenticationException if the keyring is not secure and persistent
   * @throws KeyringException if the keyring could not be accessed, or the user denied access
   */
  public ProtectedKeyStore load(SessionInfo sessionInfo, String backend) {
    SecretId id = createSecretId(sessionInfo, backend);
    char[] secret = getSecureKeyring().load(id);
    if (secret == null) {
      return null;
    }
    char[] password = null;
    boolean loaded = false;
    try {
      int ndx = 0;
      while (ndx < secret.length && secret[ndx] != SEPARATOR) {
        ndx++;
      }
      if (ndx >= secret.length) {
        throw new IOException("malformed secret");
      }
      password = Arrays.copyOf(secret, ndx);
      byte[] encoded = new byte[secret.length - ndx - 1];
      for (int i = 0; i < encoded.length; i++) {
        encoded[i] = (byte) secret[ndx + 1 + i];
      }
      KeyStore keyStore = KeyStore.getInstance(KEYSTORE_TYPE);
      keyStore.load(new ByteArrayInputStream(Base64.getDecoder().decode(encoded)), password);
      loaded = true;
      return new ProtectedKeyStore(keyStore, password);
    }
    catch (GeneralSecurityException | IOException | IllegalArgumentException ex) {
      LOGGER.warning("client certificate " + id + " in the keyring is unusable", ex);
      return null;
    }
    finally {
      SecretsHelper.wipe(secret);
      if (!loaded) {
        SecretsHelper.wipe(password);
      }
    }
  }

  /**
   * Stores a certificate in the keyring.<br>
   * An existing one is replaced.
   *
   * @param sessionInfo the session info
   * @param backend the name of the backend configuration, null if none
   * @param source the keystore to take the key entry from
   * @param sourcePassword the password of the key entry, not modified
   * @param alias the alias of the key entry
   * @return the keystore as stored in the keyring
   * @throws GeneralSecurityException if the key entry could not be read
   * @throws AuthenticationException if the keyring is not secure and persistent
   * @throws KeyringException if the certificate could not be stored
   */
  public ProtectedKeyStore store(SessionInfo sessionInfo, String backend,
                                 KeyStore source, char[] sourcePassword, String alias) throws GeneralSecurityException {
    SecretId id = createSecretId(sessionInfo, backend);
    Keyring keyring = getSecureKeyring();
    Key key = source.getKey(alias, sourcePassword);
    char[] password = createPassword();
    char[] secret = null;
    boolean stored = false;
    try {
      KeyStore keyStore = KeyStore.getInstance(KEYSTORE_TYPE);
      keyStore.load(null, null);
      keyStore.setKeyEntry(alias, key, password, source.getCertificateChain(alias));
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      keyStore.store(out, password);
      byte[] encoded = Base64.getEncoder().encode(out.toByteArray());
      secret = new char[password.length + 1 + encoded.length];
      System.arraycopy(password, 0, secret, 0, password.length);
      secret[password.length] = SEPARATOR;
      for (int i = 0; i < encoded.length; i++) {
        secret[password.length + 1 + i] = (char) encoded[i];
      }
      keyring.store(id, createLabel(sessionInfo, backend), secret);
      stored = true;
      return new ProtectedKeyStore(keyStore, password);
    }
    catch (IOException ex) {
      throw new GeneralSecurityException("cannot create the keystore for " + id, ex);
    }
    finally {
      SecretsHelper.wipe(secret);
      if (!stored) {
        SecretsHelper.wipe(password);
      }
    }
  }

  /**
   * Removes the certificate from the keyring.
   *
   * @param sessionInfo the session info
   * @param backend the name of the backend configuration, null if none
   * @return true if removed, false if there was none
   * @throws AuthenticationException if the keyring is not secure and persistent
   * @throws KeyringException if the keyring could not be accessed
   */
  public boolean remove(SessionInfo sessionInfo, String backend) {
    return getSecureKeyring().remove(createSecretId(sessionInfo, backend));
  }


  /**
   * Gets the keyring to use.
   *
   * @return the keyring
   */
  protected Keyring getKeyring() {
    return Keyring.getInstance();
  }

  /**
   * Creates the label shown to the user by the tools of the operating system.
   *
   * @param sessionInfo the session info
   * @param backend the name of the backend configuration, null if none
   * @return the label
   */
  protected String createLabel(SessionInfo sessionInfo, String backend) {
    return sessionInfo.getApplicationName() + " client certificate" +
           (StringHelper.isAllWhitespace(backend) ? "" : " " + backend);
  }


  /**
   * Gets the keyring and checks that it protects the private key.
   *
   * @return the keyring
   * @throws AuthenticationException if the keyring is not secure and persistent
   */
  private Keyring getSecureKeyring() {
    Keyring keyring = getKeyring();
    if (!keyring.isSecure() || !keyring.isPersistent()) {
      LOGGER.severe("keyring ''{0}'' is not secure and persistent: cannot be used for client certificates", keyring.getName());
      throw new AuthenticationException(SessionBundle.getString("NO SECURE KEYRING AVAILABLE FOR THE CERTIFICATE"));
    }
    return keyring;
  }

  /**
   * Creates a random password.
   *
   * @return the password
   */
  private static char[] createPassword() {
    SecureRandom random = new SecureRandom();
    char[] password = new char[PASSWORD_LENGTH];
    for (int i = 0; i < password.length; i++) {
      password[i] = Character.forDigit(random.nextInt(16), 16);
    }
    return password;
  }

}
