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

import org.tentackle.common.Constants;
import org.tentackle.common.EncryptedProperties;
import org.tentackle.io.KeyStorePasswordProvider;
import org.tentackle.io.KeyStoreProvider;
import org.tentackle.io.SslParameters;
import org.tentackle.keyring.SecretsHelper;
import org.tentackle.log.Logger;
import org.tentackle.misc.PropertiesUtilities;
import org.tentackle.session.BackendConfiguration;
import org.tentackle.session.SessionBundle;
import org.tentackle.session.SessionInfo;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.UnrecoverableKeyException;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.text.MessageFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Enumeration;

/**
 * Obtains the {@link CertificateCredentials} to log in with the client certificate.
 * <p>
 * The certificate itself is presented by the TLS connection, which is configured by the
 * transport URI ({@code ksfile}, {@code ksalias}, see {@link SslParameters}). Up to two secrets
 * may be needed in addition, and both are asked for via {@link CredentialsPrompt#promptSecret(String)}:
 * <ol>
 *   <li>the <b>password of the client keystore</b>, if the URI configures a keystore but not its password.
 *   It is verified right away, so a typo is reported before the connection is established, and registered
 *   at the {@link KeyStorePasswordProvider}, where the TLS layer picks it up. It unlocks the private key
 *   on the client and never leaves it.</li>
 *   <li>a <b>secret verified by the server</b>, such as a PIN, if {@value Constants#BACKEND_AUTHENTICATION_SECRET}
 *   is {@code true}. It is sent with the credentials and checked by the server's
 *   {@link AuthenticationProvider} as a second factor.</li>
 * </ol>
 * Selected in {@code backend.properties} by:
 * <pre>
 *   url=trips://server.example.com:28000?ksfile=/home/me/me.p12&amp;tsfile=/etc/myapp/trust.p12&amp;tspass=...
 *   authentication=certificate
 *   authenticationSecret=true
 * </pre>
 * With {@code ksfile=@keyring} the certificate is kept in the keyring of the operating system instead of a file, see
 * {@link CertificateKeyring}. If there is none yet, or it is expired or unusable, the user is asked for a keystore file
 * to import it from. Its password is only needed for the import.
 *
 * @author harald
 */
@CredentialsProviderService(CertificateCredentials.SCHEME)
public class CertificateCredentialsProvider implements CredentialsProvider {

  private static final Logger LOGGER = Logger.get(CertificateCredentialsProvider.class);

  /** the maximum number of attempts to enter the keystore password. */
  public static final int MAX_PASSWORD_ATTEMPTS = 3;


  /**
   * Creates the provider.
   */
  public CertificateCredentialsProvider() {
    // see -Xlint:missing-explicit-ctor since Java 16
  }


  /**
   * {@inheritDoc}
   * <p>
   * The login view shows a sign-in button instead of the username and password fields:
   * the user is determined by the certificate.
   *
   * @return true
   */
  @Override
  public boolean isInteractive() {
    return true;
  }

  @Override
  public Credentials createCredentials(SessionInfo sessionInfo, CredentialsPrompt prompt) {
    SslParameters sslParameters = getSslParameters(sessionInfo);
    if (sslParameters != null && sslParameters.isKeyStoreFromKeyring() &&
        !loadCertificate(sessionInfo, sslParameters) && !importCertificate(sessionInfo, prompt)) {
      return null;    // canceled
    }
    if (sslParameters != null && sslParameters.isKeyStorePasswordMissing() && !unlockKeyStore(sslParameters, prompt)) {
      return null;    // canceled
    }
    if (prompt.isCanceled()) {
      return null;
    }
    char[] secret = null;
    if (isSecretRequired(sessionInfo)) {
      secret = prompt.promptSecret(SessionBundle.getString("PIN"));
      if (secret == null) {
        return null;  // canceled
      }
    }
    try {
      return new CertificateCredentials(secret);    // copies the secret
    }
    finally {
      if (secret != null) {
        Arrays.fill(secret, ' ');
      }
    }
  }


  /**
   * Returns whether the certificate is kept in the keyring.
   *
   * @param sessionInfo the session info
   * @return true if the keystore is configured as {@value SslParameters#KEYRING_KEYSTORE}
   */
  public boolean isKeyringConfigured(SessionInfo sessionInfo) {
    try {
      SslParameters sslParameters = getSslParameters(sessionInfo);
      return sslParameters != null && sslParameters.isKeyStoreFromKeyring();
    }
    catch (IllegalArgumentException ix) {
      LOGGER.warning("malformed backend url", ix);    // will be reported when connecting
      return false;
    }
  }

  /**
   * Asks the user for a keystore file and imports the certificate into the keyring.<br>
   * A certificate already stored is replaced, but only if the new one is usable.
   * After a successful import, the user is asked whether to delete the file.
   *
   * @param sessionInfo the session info
   * @param prompt the user interaction
   * @return true if imported, false if the user canceled
   * @throws AuthenticationException if the file provides no usable certificate, the password was wrong
   *         {@value #MAX_PASSWORD_ATTEMPTS} times, or the keyring is not secure and persistent
   */
  public boolean importCertificate(SessionInfo sessionInfo, CredentialsPrompt prompt) {
    SslParameters sslParameters = getSslParameters(sessionInfo);
    if (sslParameters == null || !sslParameters.isKeyStoreFromKeyring()) {
      throw new AuthenticationException("client certificate is not kept in the keyring");
    }
    if (prompt.isCanceled()) {
      return false;
    }
    Path file = prompt.promptFile(SessionBundle.getString("IMPORT CERTIFICATE"), "p12", "pfx", "jks");
    if (file == null) {
      return false;
    }
    for (int attempt = 0; attempt < MAX_PASSWORD_ATTEMPTS; attempt++) {
      if (prompt.isCanceled()) {
        return false;
      }
      char[] password = prompt.promptSecret(SessionBundle.getString("CERTIFICATE PASSWORD"));
      if (password == null) {
        return false;
      }
      KeyStore keyStore;
      String alias = null;
      try {
        keyStore = loadKeyStore(file, password);
        if (keyStore != null) {
          alias = findKeyAlias(keyStore, sslParameters.getKeyStoreAlias());
          if (alias == null) {
            throw new AuthenticationException(SessionBundle.getString("FILE DOES NOT CONTAIN A UNIQUE CERTIFICATE WITH A PRIVATE KEY"));
          }
          if (isExpired(keyStore, alias)) {
            throw new AuthenticationException(SessionBundle.getString("CERTIFICATE IS EXPIRED"));
          }
          register(getCertificateKeyring().store(sessionInfo, getBackendName(sessionInfo), keyStore, password, alias));
          LOGGER.info("client certificate imported into the keyring");
        }
      }
      catch (GeneralSecurityException | IOException ex) {
        throw new AuthenticationException(SessionBundle.getString("CERTIFICATE CANNOT BE READ FROM THE FILE"), ex);
      }
      finally {
        SecretsHelper.wipe(password);
      }
      if (keyStore != null) {
        offerFileDeletion(sessionInfo, prompt, file, keyStore, alias);
        return true;
      }
      prompt.showMessage(SessionBundle.getString("WRONG PASSWORD, PLEASE TRY AGAIN"));
    }
    throw new AuthenticationException("wrong password for keystore " + file);
  }


  /**
   * Asks the user whether to delete the file after its certificate has been imported into the keyring.
   * <p>
   * The file still contains the private key and is protected by nothing but its password.
   * The user is only asked if the certificate can be loaded back from the keyring, since the file may be the only copy.
   * A failure to delete the file does not affect the import.
   *
   * @param sessionInfo the session info
   * @param prompt the user interaction
   * @param file the imported file
   * @param keyStore the keystore loaded from the file
   * @param alias the alias of the imported certificate
   */
  protected void offerFileDeletion(SessionInfo sessionInfo, CredentialsPrompt prompt, Path file, KeyStore keyStore, String alias) {
    String question;
    try {
      if (!isStored(sessionInfo, keyStore.getCertificate(alias))) {
        LOGGER.warning("imported client certificate could not be loaded back from the keyring -> file {0} kept", file);
        return;
      }
      question = MessageFormat.format(SessionBundle.getString("CERTIFICATE IMPORTED, FILE {0} STILL CONTAINS THE PRIVATE KEY"), file.getFileName());
      if (countKeys(keyStore) > 1) {
        question += " " + SessionBundle.getString("FILE CONTAINS FURTHER KEYS THAT WERE NOT IMPORTED");
      }
    }
    catch (KeyStoreException | RuntimeException ex) {
      LOGGER.warning("cannot verify the imported client certificate -> file " + file + " kept", ex);
      return;
    }
    question += "\n\n" + SessionBundle.getString("DELETE THE FILE NOW?");

    while (!prompt.isCanceled() && prompt.promptYesNo(question)) {
      try {
        Files.delete(file.toRealPath());    // the file itself, not just a symbolic link to it
        LOGGER.info("imported keystore file {0} deleted", file);
        return;
      }
      catch (NoSuchFileException nx) {
        return;   // already gone
      }
      catch (IOException iox) {
        LOGGER.warning("cannot delete the imported keystore file " + file, iox);
        question = MessageFormat.format(SessionBundle.getString("FILE {0} COULD NOT BE DELETED, TRY AGAIN?"), file.getFileName());
      }
    }
  }

  /**
   * Gets the certificate keyring to use if the certificate is kept in the keyring.
   *
   * @return the certificate keyring
   */
  protected CertificateKeyring getCertificateKeyring() {
    return CertificateKeyring.getInstance();
  }

  /**
   * Loads the certificate from the keyring and registers it for the TLS layer.
   *
   * @param sessionInfo the session info
   * @param sslParameters the SSL parameters
   * @return true if registered, false if missing, expired or unusable, i.e. must be imported
   */
  protected boolean loadCertificate(SessionInfo sessionInfo, SslParameters sslParameters) {
    CertificateKeyring.ProtectedKeyStore stored = getCertificateKeyring().load(sessionInfo, getBackendName(sessionInfo));
    if (stored == null) {
      return false;
    }
    try {
      String alias = findKeyAlias(stored.keyStore(), sslParameters.getKeyStoreAlias());
      if (alias == null) {
        LOGGER.warning("client certificate in the keyring does not match the configured alias");
        return false;
      }
      if (isExpired(stored.keyStore(), alias)) {
        LOGGER.warning("client certificate in the keyring is expired");
        return false;
      }
      register(stored);
      return true;
    }
    catch (KeyStoreException kx) {
      LOGGER.warning("client certificate in the keyring is unusable", kx);
      return false;
    }
    finally {
      SecretsHelper.wipe(stored.password());
    }
  }

  /**
   * Gets the name of the backend configuration the session connects to.
   *
   * @param sessionInfo the session info
   * @return the name, null if the backend is not configured in the user- or system preferences
   */
  protected String getBackendName(SessionInfo sessionInfo) {
    BackendConfiguration backendConfiguration = getBackendConfiguration(sessionInfo);
    return backendConfiguration == null ? null : backendConfiguration.getName();
  }

  /**
   * Gets the SSL parameters of the connection to the server.
   *
   * @param sessionInfo the session info
   * @return the SSL parameters, null if the session does not connect to a server via a URI
   */
  protected SslParameters getSslParameters(SessionInfo sessionInfo) {
    String url = getBackendUrl(sessionInfo);
    if (url == null || url.startsWith(Constants.BACKEND_JDBC_URL_INTRO) || url.startsWith(Constants.BACKEND_JNDI_URL_INTRO)) {
      return null;
    }
    return new SslParameters(URI.create(url));
  }

  /**
   * Gets the URL of the backend the session connects to.<br>
   * If the backend is redirected by {@link Constants#BACKEND_INFO}, the URL is taken from there.
   *
   * @param sessionInfo the session info
   * @return the URL, null if none
   */
  protected String getBackendUrl(SessionInfo sessionInfo) {
    EncryptedProperties properties = sessionInfo.getProperties();
    BackendConfiguration backendConfiguration = getBackendConfiguration(sessionInfo);
    if (backendConfiguration != null) {
      return backendConfiguration.getUrl();
    }
    String backendInfo = properties.getPropertyIgnoreCase(Constants.BACKEND_INFO);
    if (backendInfo != null && !isPreferencesBackend(backendInfo) && !backendInfo.equals(properties.getName())) {
      try {
        properties = PropertiesUtilities.getInstance().load(backendInfo);
      }
      catch (FileNotFoundException fx) {
        LOGGER.warning("backend properties '" + backendInfo + "' not found", fx);   // will be reported when connecting
        return null;
      }
    }
    return properties.getPropertyIgnoreCase(Constants.BACKEND_URL);
  }

  /**
   * Returns whether the user must enter a secret verified by the server.
   *
   * @param sessionInfo the session info
   * @return true if {@value Constants#BACKEND_AUTHENTICATION_SECRET} is {@code true}
   */
  protected boolean isSecretRequired(SessionInfo sessionInfo) {
    return Boolean.parseBoolean(sessionInfo.getProperties().getPropertyIgnoreCase(Constants.BACKEND_AUTHENTICATION_SECRET));
  }

  /**
   * Asks the user for the keystore password and registers it at the {@link KeyStorePasswordProvider}.
   *
   * @param sslParameters the SSL parameters
   * @param prompt the user interaction
   * @return true if unlocked, false if the user canceled
   * @throws AuthenticationException if the password was wrong {@value #MAX_PASSWORD_ATTEMPTS} times
   */
  protected boolean unlockKeyStore(SslParameters sslParameters, CredentialsPrompt prompt) {
    for (int attempt = 0; attempt < MAX_PASSWORD_ATTEMPTS; attempt++) {
      if (prompt.isCanceled()) {
        return false;
      }
      char[] password = prompt.promptSecret(SessionBundle.getString("CERTIFICATE PASSWORD"));
      if (password == null) {
        return false;
      }
      try {
        if (sslParameters.checkKeyStorePassword(password)) {
          KeyStorePasswordProvider.getInstance().setPassword(sslParameters.getKeyStoreFile(), password);
          return true;
        }
      }
      finally {
        Arrays.fill(password, ' ');
      }
      prompt.showMessage(SessionBundle.getString("WRONG PASSWORD, PLEASE TRY AGAIN"));
    }
    throw new AuthenticationException("wrong password for keystore " + sslParameters.getKeyStoreFile());
  }


  /**
   * Returns whether the backend info refers to the user- or system preferences.
   *
   * @param backendInfo the backend info
   * @return true if preferences, false if name of a properties file
   */
  private boolean isPreferencesBackend(String backendInfo) {
    return backendInfo.startsWith(Constants.BACKEND_INFO_USER) || backendInfo.startsWith(Constants.BACKEND_INFO_SYSTEM);
  }

  /**
   * Gets the backend configuration the session connects to.
   *
   * @param sessionInfo the session info
   * @return the configuration, null if not configured in the user- or system preferences
   */
  private BackendConfiguration getBackendConfiguration(SessionInfo sessionInfo) {
    String backendInfo = sessionInfo.getProperties().getPropertyIgnoreCase(Constants.BACKEND_INFO);
    if (backendInfo != null && isPreferencesBackend(backendInfo) && sessionInfo.getApplicationName() != null) {
      int ndx = backendInfo.indexOf(':');
      if (ndx >= 0 && ndx < backendInfo.length() - 1) {
        return BackendConfiguration.getBackendConfigurations(
          sessionInfo.getApplicationName(), backendInfo.startsWith(Constants.BACKEND_INFO_SYSTEM)).get(backendInfo.substring(ndx + 1));
      }
    }
    return null;
  }

  /**
   * Registers the certificate for the TLS layer.
   *
   * @param protectedKeyStore the keystore from the keyring, the password will be wiped
   */
  private void register(CertificateKeyring.ProtectedKeyStore protectedKeyStore) {
    try {
      KeyStorePasswordProvider.getInstance().setPassword(SslParameters.KEYRING_KEYSTORE, protectedKeyStore.password());
      KeyStoreProvider.getInstance().setKeyStore(SslParameters.KEYRING_KEYSTORE, protectedKeyStore.keyStore());
    }
    finally {
      SecretsHelper.wipe(protectedKeyStore.password());
    }
  }

  /**
   * Loads a keystore of any type from a file.
   *
   * @param file the file
   * @param password the password
   * @return the keystore, null if the password is wrong
   */
  private KeyStore loadKeyStore(Path file, char[] password) throws GeneralSecurityException, IOException {
    try {
      return KeyStore.getInstance(file.toFile(), password);
    }
    catch (IllegalArgumentException ix) {
      throw new IOException("no such file: " + file, ix);
    }
    catch (IOException iox) {
      if (iox.getCause() instanceof UnrecoverableKeyException) {
        return null;    // wrong password
      }
      throw iox;
    }
  }

  /**
   * Finds the key entry to use.
   *
   * @param keyStore the keystore
   * @param configuredAlias the configured alias, null if none
   * @return the alias, null if there is no such entry or there is more than one and no alias is configured
   */
  private String findKeyAlias(KeyStore keyStore, String configuredAlias) throws KeyStoreException {
    if (configuredAlias != null) {
      return isCertificateEntry(keyStore, configuredAlias) ? configuredAlias : null;
    }
    String found = null;
    for (Enumeration<String> aliases = keyStore.aliases(); aliases.hasMoreElements(); ) {
      String alias = aliases.nextElement();
      if (isCertificateEntry(keyStore, alias)) {
        if (found != null) {
          return null;
        }
        found = alias;
      }
    }
    return found;
  }

  /**
   * Returns whether an entry consists of a private key and an X.509 certificate.
   *
   * @param keyStore the keystore
   * @param alias the alias
   * @return true if usable as a client certificate
   */
  private boolean isCertificateEntry(KeyStore keyStore, String alias) throws KeyStoreException {
    return keyStore.isKeyEntry(alias) && keyStore.getCertificate(alias) instanceof X509Certificate;
  }

  /**
   * Counts the private keys.
   *
   * @param keyStore the keystore
   * @return the number of key entries
   */
  private int countKeys(KeyStore keyStore) throws KeyStoreException {
    int count = 0;
    for (Enumeration<String> aliases = keyStore.aliases(); aliases.hasMoreElements(); ) {
      if (keyStore.isKeyEntry(aliases.nextElement())) {
        count++;
      }
    }
    return count;
  }

  /**
   * Returns whether a certificate can be loaded from the keyring.
   *
   * @param sessionInfo the session info
   * @param certificate the certificate
   * @return true if stored
   */
  private boolean isStored(SessionInfo sessionInfo, Certificate certificate) throws KeyStoreException {
    CertificateKeyring.ProtectedKeyStore stored = getCertificateKeyring().load(sessionInfo, getBackendName(sessionInfo));
    if (stored == null) {
      return false;
    }
    SecretsHelper.wipe(stored.password());
    return stored.keyStore().getCertificateAlias(certificate) != null;
  }

  /**
   * Returns whether the certificate is expired.
   *
   * @param keyStore the keystore
   * @param alias the alias of the certificate
   * @return true if expired
   */
  private boolean isExpired(KeyStore keyStore, String alias) throws KeyStoreException {
    return ((X509Certificate) keyStore.getCertificate(alias)).getNotAfter().before(new Date());
  }

}
