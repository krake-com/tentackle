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

package org.tentackle.io;

import org.tentackle.common.TentackleRuntimeException;
import org.tentackle.log.Logger;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedKeyManager;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.UnrecoverableKeyException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.Map;

/**
 * Resolves the SSL/TLS configuration for the TCP socket factories.<br>
 * <p>
 * Unlike the default {@link javax.net.ssl.SSLServerSocketFactory}, which always presents the
 * <em>first</em> suitable certificate found in the keystore, this configuration allows selecting
 * the server (or client) certificate by its <b>alias</b> and tuning the SSL options
 * (enabled protocols, cipher suites, key-exchange groups, client authentication, etc.).
 * <p>
 * Each configuration value is resolved from up to three sources, in order of precedence:
 * <ol>
 *   <li>the URI query parameter (short key, e.g. {@code ksfile}),</li>
 *   <li>the Tentackle system property {@code tentackle.ssl.<name>} (e.g. {@code tentackle.ssl.keyStore}),</li>
 *   <li>the standard JSSE system property {@code javax.net.ssl.<name>} (e.g. {@code javax.net.ssl.keyStore})
 *       as a fallback, so that legacy configurations keep working.</li>
 * </ol>
 * The following parameters are understood:
 * <table>
 *   <caption>SSL configuration parameters</caption>
 *   <tr><th>Query key</th><th>{@code tentackle.ssl.} suffix</th><th>{@code javax.net.ssl.} fallback</th><th>Description</th></tr>
 *   <tr><td>{@code ksfile}</td><td>{@code keyStore}</td><td>{@code keyStore}</td><td>path to the keystore holding the own certificate(s), or {@code @keyring}, see below</td></tr>
 *   <tr><td>{@code kspass}</td><td>{@code keyStorePassword}</td><td>{@code keyStorePassword}</td><td>keystore password</td></tr>
 *   <tr><td>{@code kstype}</td><td>{@code keyStoreType}</td><td>{@code keyStoreType}</td><td>keystore type (default: JDK default, usually {@code PKCS12})</td></tr>
 *   <tr><td>{@code ksalias}</td><td>{@code keyStoreAlias}</td><td>&mdash;</td><td>alias of the certificate to present (optional if the keystore holds a single key entry)</td></tr>
 *   <tr><td>{@code kmpass}</td><td>{@code keyPassword}</td><td>{@code keyPassword}</td><td>private key password (default: keystore password)</td></tr>
 *   <tr><td>{@code tsfile}</td><td>{@code trustStore}</td><td>{@code trustStore}</td><td>path to the truststore verifying the peer (default: JSSE default trust store)</td></tr>
 *   <tr><td>{@code tspass}</td><td>{@code trustStorePassword}</td><td>{@code trustStorePassword}</td><td>truststore password</td></tr>
 *   <tr><td>{@code tstype}</td><td>{@code trustStoreType}</td><td>{@code trustStoreType}</td><td>truststore type</td></tr>
 *   <tr><td>{@code protocol}</td><td>{@code protocol}</td><td>&mdash;</td><td>{@link SSLContext} protocol (default {@code TLS})</td></tr>
 *   <tr><td>{@code protocols}</td><td>{@code protocols}</td><td>&mdash;</td><td>comma-separated list of enabled protocols, e.g. {@code TLSv1.3,TLSv1.2}</td></tr>
 *   <tr><td>{@code ciphers}</td><td>{@code cipherSuites}</td><td>&mdash;</td><td>comma-separated list of enabled cipher suites</td></tr>
 *   <tr><td>{@code namedgroups}</td><td>{@code namedGroups}</td><td>&mdash;</td><td>comma-separated list of enabled key-exchange groups in preference order, e.g. {@code X25519MLKEM768}</td></tr>
 *   <tr><td>{@code clientauth}</td><td>{@code clientAuth}</td><td>&mdash;</td><td>server-side client-certificate policy: {@code none} (default), {@code want} or {@code need}</td></tr>
 *   <tr><td>{@code endpointid}</td><td>{@code endpointIdentification}</td><td>&mdash;</td><td>client-side endpoint identification algorithm (default: {@code HTTPS})</td></tr>
 *   <tr><td>{@code hostcheck}</td><td>{@code hostCheck}</td><td>&mdash;</td><td>client-side check of the server's host name against its certificate (default: {@code true}); any value but {@code true} turns it off</td></tr>
 * </table>
 * <p>
 * The client verifies the server's certificate against the host name of the URI by default, just like the
 * QUIC transports do. A client that connects to a server by an address its certificate is not issued for
 * (e.g. by IP address) can opt out with {@code hostcheck=false}; the certificate chain is still verified.
 * <p>
 * The JDK negotiates the post-quantum hybrid group {@code X25519MLKEM768} by default when both ends support it,
 * but silently falls back to a classical group otherwise. Restricting {@code namedgroups} to post-quantum groups
 * only (e.g. {@code namedgroups=X25519MLKEM768}) turns such a downgrade into a handshake failure.
 * If no group is configured, the JDK default applies (see the {@code jdk.tls.namedGroups} system property).
 * <p>
 * Client certificates are supported by simply providing a keystore (and, if the certificate should be
 * chosen explicitly, an alias) on the client side. The server requests them with {@code clientauth} and verifies
 * them against its truststore, which therefore holds the CAs whose client certificates are accepted.
 * The verified chain is handed to the application's authentication via
 * {@link org.tentackle.trip.transport.TransportClientInfo#peerCertificates()}.
 * <p>
 * If the keystore password is not configured, it is taken from the {@link KeyStorePasswordProvider}, so that
 * the user can enter it before the connection is established, instead of leaving it in a configuration file.
 * <p>
 * If the keystore is {@value #KEYRING_KEYSTORE} instead of a path, the client certificate is kept in the
 * {@link org.tentackle.keyring.Keyring} of the operating system. The login loads it from there and registers it at the
 * {@link KeyStoreProvider}, along with its password at the {@link KeyStorePasswordProvider}. The configured passwords
 * and the keystore type are ignored in this case.
 *
 * @see TcpServerSocketFactory
 * @see TcpSocketFactory
 */
public class SslParameters {

  private static final Logger LOGGER = Logger.get(SslParameters.class);

  /** The prefix for Tentackle SSL system properties. */
  public static final String SYSTEM_PROPERTY_PREFIX = "tentackle.ssl.";

  /**
   * The value of {@code ksfile} or {@code tentackle.ssl.keyStore}, if the certificate is kept in the
   * keyring of the operating system.
   */
  public static final String KEYRING_KEYSTORE = "@keyring";

  /**
   * Client-certificate policy on the server side.
   */
  public enum ClientAuth {
    /** no client certificate is requested. */
    NONE,
    /** a client certificate is requested, but the client may present none. */
    WANT,
    /** the client must present a valid certificate. */
    NEED
  }

  private final URI uri;                        // the transport URI (for diagnostics)
  private final Map<String, String> query;      // the URI query parameters

  private final String keyStoreFile;            // own keystore path, null if none
  private final String keyStorePassword;        // keystore password
  private final String keyStoreType;            // keystore type, null for JDK default
  private final String keyStoreAlias;           // alias to present, null to let JSSE decide
  private final String keyPassword;             // private key password, null falls back to keyStorePassword

  private final String trustStoreFile;          // truststore path, null for JSSE default
  private final String trustStorePassword;      // truststore password
  private final String trustStoreType;          // truststore type, null for JDK default

  private final String protocol;                // SSLContext protocol, null for "TLS"
  private final String[] enabledProtocols;      // enabled protocols, null for JDK default
  private final String[] enabledCipherSuites;   // enabled cipher suites, null for JDK default
  private final String[] namedGroups;           // enabled key-exchange groups, null for JDK default
  private final ClientAuth clientAuth;          // server-side client-certificate policy
  private final String endpointIdentification;  // client-side endpoint identification algorithm
  private final boolean hostCheck;              // true if the client verifies the server's host name

  private KeyStore keyStore;                    // lazily loaded, shared keystore
  private KeyStore trustStore;                  // lazily loaded, shared truststore
  private SSLContext sslContext;                // lazily built, shared context

  /**
   * Creates the SSL parameters from a transport URI.
   *
   * @param uri the transport URI providing the query parameters, never null
   */
  public SslParameters(URI uri) {
    this.uri = uri;
    this.query = UriHelper.getQueryParameters(uri.getQuery(), String::valueOf);

    keyStoreFile = resolve("ksfile", "keyStore", "javax.net.ssl.keyStore");
    keyStorePassword = resolve("kspass", "keyStorePassword", "javax.net.ssl.keyStorePassword");
    keyStoreType = resolve("kstype", "keyStoreType", "javax.net.ssl.keyStoreType");
    keyStoreAlias = resolve("ksalias", "keyStoreAlias", null);
    keyPassword = resolve("kmpass", "keyPassword", "javax.net.ssl.keyPassword");

    trustStoreFile = resolve("tsfile", "trustStore", "javax.net.ssl.trustStore");
    trustStorePassword = resolve("tspass", "trustStorePassword", "javax.net.ssl.trustStorePassword");
    trustStoreType = resolve("tstype", "trustStoreType", "javax.net.ssl.trustStoreType");

    protocol = resolve("protocol", "protocol", null);
    enabledProtocols = split(resolve("protocols", "protocols", null));
    enabledCipherSuites = split(resolve("ciphers", "cipherSuites", null));
    namedGroups = split(resolve("namedgroups", "namedGroups", null));
    clientAuth = parseClientAuth(resolve("clientauth", "clientAuth", null));
    String endpointId = resolve("endpointid", "endpointIdentification", null);
    endpointIdentification = endpointId == null ? "HTTPS" : endpointId;
    String hostCheckValue = resolve("hostcheck", "hostCheck", null);
    hostCheck = hostCheckValue == null || Boolean.parseBoolean(hostCheckValue);
  }


  /**
   * Gets the SSL context built from these parameters.<br>
   * The context is created once and cached; the same instance is shared between the
   * server- and client socket factories.
   *
   * @return the SSL context
   * @throws TentackleRuntimeException if the context cannot be created
   */
  public synchronized SSLContext getSSLContext() {
    if (sslContext == null) {
      try {
        SSLContext context = SSLContext.getInstance(protocol == null ? "TLS" : protocol);
        context.init(createKeyManagers(), createTrustManagers(), null);
        sslContext = context;
        LOGGER.fine("created SSL context {0} for {1}", context.getProtocol(), UriHelper.uriToSafeString(uri));
      }
      catch (GeneralSecurityException | IOException e) {
        throw new TentackleRuntimeException("cannot create SSL context for " + UriHelper.uriToSafeString(uri), e);
      }
    }
    return sslContext;
  }

  /**
   * Loads the keystore holding the own certificate(s).<br>
   * The keystore is loaded once and cached; the same instance is shared between the SSL context and
   * any other consumer (such as the QUIC transport, which hands the keystore to its own TLS stack).
   *
   * @return the keystore, or null if none is configured
   * @throws TentackleRuntimeException if the keystore cannot be loaded
   */
  public synchronized KeyStore getKeyStore() {
    if (keyStore == null && isKeyStoreFromKeyring()) {
      keyStore = KeyStoreProvider.getInstance().getKeyStore(KEYRING_KEYSTORE);
      if (keyStore == null) {
        throw new TentackleRuntimeException("no certificate loaded from the keyring for " + UriHelper.uriToSafeString(uri) +
                                            " (requires a login by client certificate)");
      }
    }
    if (keyStore == null && keyStoreFile != null) {
      char[] password = getKeyStorePassword();
      try {
        keyStore = loadKeyStore(keyStoreFile, keyStoreType, password);
      }
      catch (GeneralSecurityException | IOException e) {
        throw new TentackleRuntimeException("cannot load keystore " + keyStoreFile + " for " + UriHelper.uriToSafeString(uri), e);
      }
      finally {
        wipe(password);
      }
    }
    return keyStore;
  }

  /**
   * Returns whether the certificate is kept in the keyring of the operating system.
   *
   * @return true if the keystore is configured as {@value #KEYRING_KEYSTORE}
   */
  public boolean isKeyStoreFromKeyring() {
    return KEYRING_KEYSTORE.equals(keyStoreFile);
  }

  /**
   * Returns whether the keystore password is configured.<br>
   * If not, it is taken from the {@link KeyStorePasswordProvider}. Always false if
   * {@link #isKeyStoreFromKeyring()}, since a configured password is ignored then.
   *
   * @return true if configured via URI or system property
   */
  public boolean isKeyStorePasswordConfigured() {
    return keyStorePassword != null && !isKeyStoreFromKeyring();
  }

  /**
   * Returns whether a keystore is configured, but its password is neither configured
   * nor registered at the {@link KeyStorePasswordProvider}.<br>
   * Used by the client to decide whether the user must enter the password.
   * Always false if {@link #isKeyStoreFromKeyring()}.
   *
   * @return true if the password is missing
   */
  public boolean isKeyStorePasswordMissing() {
    if (keyStoreFile == null || keyStorePassword != null || isKeyStoreFromKeyring()) {
      return false;
    }
    char[] password = KeyStorePasswordProvider.getInstance().getPassword(keyStoreFile);
    wipe(password);
    return password == null;
  }

  /**
   * Checks whether a password opens the keystore.<br>
   * Allows the client to verify the password entered by the user before it is registered at the
   * {@link KeyStorePasswordProvider} and the connection is established.
   *
   * @param password the password to check
   * @return true if the keystore could be loaded with the password, false if the password is wrong
   * @throws TentackleRuntimeException if no keystore is configured or it cannot be read for another reason
   */
  public boolean checkKeyStorePassword(char[] password) {
    if (keyStoreFile == null) {
      throw new TentackleRuntimeException("no keystore configured for " + UriHelper.uriToSafeString(uri));
    }
    if (isKeyStoreFromKeyring()) {
      throw new TentackleRuntimeException("keystore is kept in the keyring for " + UriHelper.uriToSafeString(uri));
    }
    try {
      loadKeyStore(keyStoreFile, keyStoreType, password);
      return true;
    }
    catch (IOException e) {
      if (e.getCause() instanceof UnrecoverableKeyException) {
        return false;     // wrong password
      }
      throw new TentackleRuntimeException("cannot load keystore " + keyStoreFile + " for " + UriHelper.uriToSafeString(uri), e);
    }
    catch (GeneralSecurityException e) {
      throw new TentackleRuntimeException("cannot load keystore " + keyStoreFile + " for " + UriHelper.uriToSafeString(uri), e);
    }
  }

  /**
   * Gets the server-side client-certificate policy.
   *
   * @return the policy, never null
   */
  public ClientAuth getClientAuth() {
    return clientAuth;
  }

  /**
   * Loads the truststore the peer's certificate is verified against.<br>
   * The truststore is loaded once and cached; the same instance is shared between the SSL context and
   * any other consumer (such as the QUIC transports, which hand it to their own TLS stack).
   *
   * @return the truststore, or null if none is configured and the JSSE default applies
   * @throws TentackleRuntimeException if the truststore cannot be loaded
   */
  public synchronized KeyStore getTrustStore() {
    if (trustStore == null && trustStoreFile != null) {
      try {
        trustStore = loadKeyStore(trustStoreFile, trustStoreType,
                                  trustStorePassword == null ? null : trustStorePassword.toCharArray());
      }
      catch (GeneralSecurityException | IOException e) {
        throw new TentackleRuntimeException("cannot load truststore " + trustStoreFile + " for " + uri, e);
      }
    }
    return trustStore;
  }

  /**
   * Gets the configured truststore path.
   *
   * @return the truststore path, or null if none is configured
   */
  public String getTrustStoreFile() {
    return trustStoreFile;
  }

  /**
   * Gets the configured alias of the certificate.
   *
   * @return the configured alias, null if none
   * @see #getCertificateAlias()
   */
  public String getKeyStoreAlias() {
    return keyStoreAlias;
  }

  /**
   * Gets the alias of the certificate to present.<br>
   * Returns the configured alias if any; otherwise, if the keystore holds exactly one key entry,
   * that entry's alias (see {@link #getKeyStore()}); otherwise null.
   *
   * @return the certificate alias, or null if none is configured and it cannot be inferred
   * @throws TentackleRuntimeException if the keystore cannot be inspected
   */
  public String getCertificateAlias() {
    if (keyStoreAlias != null) {
      return keyStoreAlias;
    }
    KeyStore store = getKeyStore();
    if (store == null) {
      return null;
    }
    try {
      return soleKeyEntryAlias(store);
    }
    catch (KeyStoreException e) {
      throw new TentackleRuntimeException("cannot inspect keystore " + keyStoreFile + " for " + uri, e);
    }
  }

  /**
   * Gets the configured keystore path.
   *
   * @return the keystore path, {@value #KEYRING_KEYSTORE} if kept in the keyring, or null if none is configured
   */
  public String getKeyStoreFile() {
    return keyStoreFile;
  }

  /**
   * Gets the keystore password.<br>
   * If not configured, the password registered at the {@link KeyStorePasswordProvider} is returned.
   *
   * @return the keystore password the caller should wipe once done, or null if none is configured or registered
   */
  public char[] getKeyStorePassword() {
    if (isKeyStorePasswordConfigured()) {
      return keyStorePassword.toCharArray();
    }
    return keyStoreFile == null ? null : KeyStorePasswordProvider.getInstance().getPassword(keyStoreFile);
  }

  /**
   * Gets the private key password, falling back to the keystore password.
   *
   * @return the key password the caller should wipe once done,
   *         or null if neither a key nor a keystore password is configured or registered
   */
  public char[] getKeyPassword() {
    return keyPassword != null && !isKeyStoreFromKeyring() ? keyPassword.toCharArray() : getKeyStorePassword();
  }

  /**
   * Gets the enabled key-exchange groups.<br>
   * Used by the transports with a TLS stack of their own, such as QUIC, to apply the same restriction.
   *
   * @return the group names in preference order, or null if not configured and the default applies
   */
  public String[] getNamedGroups() {
    return namedGroups == null ? null : namedGroups.clone();
  }

  /**
   * Returns whether the client verifies the server's host name against its certificate.
   *
   * @return true if the host name is verified (the default), false if only the certificate chain is
   */
  public boolean isHostCheck() {
    return hostCheck;
  }

  /**
   * Configures a freshly created server socket with the resolved SSL options.<br>
   * Applies the enabled protocols, cipher suites and key-exchange groups and the client-certificate policy.
   *
   * @param socket the SSL server socket to configure
   */
  public void configureServer(SSLServerSocket socket) {
    if (enabledProtocols != null) {
      socket.setEnabledProtocols(enabledProtocols);
    }
    if (enabledCipherSuites != null) {
      socket.setEnabledCipherSuites(enabledCipherSuites);
    }
    if (namedGroups != null) {
      SSLParameters params = socket.getSSLParameters();
      params.setNamedGroups(namedGroups);
      socket.setSSLParameters(params);
    }
    switch (clientAuth) {
      case NEED -> socket.setNeedClientAuth(true);
      case WANT -> socket.setWantClientAuth(true);
      case NONE -> { }
    }
  }

  /**
   * Configures a freshly created client socket with the resolved SSL options.<br>
   * Applies the enabled protocols, cipher suites and key-exchange groups and, unless {@code hostcheck} is
   * turned off, the endpoint identification algorithm used to verify the server's certificate against the host name.
   *
   * @param socket the SSL socket to configure
   */
  public void configureClient(SSLSocket socket) {
    if (enabledProtocols != null) {
      socket.setEnabledProtocols(enabledProtocols);
    }
    if (enabledCipherSuites != null) {
      socket.setEnabledCipherSuites(enabledCipherSuites);
    }
    if (hostCheck || namedGroups != null) {
      SSLParameters params = socket.getSSLParameters();
      if (hostCheck) {
        params.setEndpointIdentificationAlgorithm(endpointIdentification);
      }
      if (namedGroups != null) {
        params.setNamedGroups(namedGroups);
      }
      socket.setSSLParameters(params);
    }
  }


  /**
   * Resolves a configuration value from the query parameters or the system properties.
   *
   * @param queryKey the URI query parameter key
   * @param tentackleSuffix the suffix appended to {@value #SYSTEM_PROPERTY_PREFIX}
   * @param javaxProperty the fallback {@code javax.net.ssl.*} property name, or null if none
   * @return the resolved value, or null if not configured
   */
  private String resolve(String queryKey, String tentackleSuffix, String javaxProperty) {
    String value = query.get(queryKey);
    if (value == null) {
      value = System.getProperty(SYSTEM_PROPERTY_PREFIX + tentackleSuffix);
    }
    if (value == null && javaxProperty != null) {
      value = System.getProperty(javaxProperty);
    }
    return value;
  }

  /**
   * Creates the key managers presenting the own certificate.<br>
   * The certificate is selected by the configured alias. If no alias is configured but the keystore
   * contains exactly one key entry, that entry is used automatically &mdash; mimicking the classic
   * behavior of single-certificate keystores. If several key entries exist and no alias is given,
   * the selection is left to the JSSE default. When an alias is determined, each X.509 key manager
   * is wrapped so that it always presents the certificate stored under that alias.
   *
   * @return the key managers, or null if no keystore is configured
   */
  private KeyManager[] createKeyManagers() throws GeneralSecurityException {
    KeyStore store = getKeyStore();
    if (store == null) {
      return null;    // no own certificate (typical for a plain SSL client)
    }
    KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    char[] password = getKeyPassword();
    try {
      factory.init(store, password);
    }
    finally {
      wipe(password);
    }
    KeyManager[] keyManagers = factory.getKeyManagers();
    String alias = getCertificateAlias();
    if (alias != null) {
      for (int i = 0; i < keyManagers.length; i++) {
        if (keyManagers[i] instanceof X509ExtendedKeyManager manager) {
          keyManagers[i] = new AliasKeyManager(manager, alias);
        }
      }
    }
    return keyManagers;
  }

  /**
   * Determines the alias of the keystore's only key entry.<br>
   * This lets a single-certificate keystore be used without specifying an alias, as was always
   * the case before multiple certificates per keystore were supported.
   *
   * @param keyStore the keystore to inspect
   * @return the sole key entry's alias, or null if the keystore holds zero or more than one key entry
   */
  private static String soleKeyEntryAlias(KeyStore keyStore) throws KeyStoreException {
    String found = null;
    for (Enumeration<String> aliases = keyStore.aliases(); aliases.hasMoreElements(); ) {
      String alias = aliases.nextElement();
      if (keyStore.isKeyEntry(alias)) {
        if (found != null) {
          return null;    // more than one key entry -> an explicit alias is required
        }
        found = alias;
      }
    }
    return found;
  }

  /**
   * Creates the trust managers verifying the peer's certificate.
   *
   * @return the trust managers, or null to use the JSSE default trust store
   */
  private TrustManager[] createTrustManagers() throws GeneralSecurityException, IOException {
    if (trustStoreFile == null) {
      return null;    // JSSE default trust store (cacerts / javax.net.ssl.trustStore)
    }
    KeyStore trustStore = loadKeyStore(trustStoreFile, trustStoreType,
                                       trustStorePassword == null ? null : trustStorePassword.toCharArray());
    TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    factory.init(trustStore);
    return factory.getTrustManagers();
  }

  /**
   * Loads a keystore or truststore from a file.
   *
   * @param file the keystore file path
   * @param type the keystore type, or null for the JDK default
   * @param password the keystore password, or null
   * @return the loaded keystore
   */
  private static KeyStore loadKeyStore(String file, String type, char[] password)
         throws GeneralSecurityException, IOException {
    KeyStore keyStore = KeyStore.getInstance(type == null ? KeyStore.getDefaultType() : type);
    try (InputStream in = new FileInputStream(file)) {
      keyStore.load(in, password);
    }
    return keyStore;
  }

  /**
   * Overwrites a password.
   *
   * @param password the password, null if none
   */
  private static void wipe(char[] password) {
    if (password != null) {
      Arrays.fill(password, ' ');
    }
  }

  /**
   * Splits a comma-separated list into its trimmed elements.
   *
   * @param value the comma-separated value, or null
   * @return the trimmed elements, or null if the value is null
   */
  private static String[] split(String value) {
    if (value == null) {
      return null;
    }
    String[] parts = value.split(",");
    for (int i = 0; i < parts.length; i++) {
      parts[i] = parts[i].trim();
    }
    return parts;
  }

  /**
   * Parses the client-authentication policy.
   *
   * @param value the configured value, or null
   * @return the policy, {@link ClientAuth#NONE} if not configured
   */
  private ClientAuth parseClientAuth(String value) {
    if (value == null) {
      return ClientAuth.NONE;
    }
    try {
      return ClientAuth.valueOf(value.trim().toUpperCase());
    }
    catch (IllegalArgumentException ix) {
      throw new TentackleRuntimeException(
        "invalid client-authentication policy '" + value + "' in " + uri + " (expected none, want or need)", ix);
    }
  }


  /**
   * An X.509 key manager that always presents the certificate stored under a fixed alias.<br>
   * This overrides the JSSE default behavior of picking the first suitable certificate,
   * allowing the certificate to be selected explicitly by its alias.
   */
  private static final class AliasKeyManager extends X509ExtendedKeyManager {

    private final X509ExtendedKeyManager delegate;
    private final String alias;

    AliasKeyManager(X509ExtendedKeyManager delegate, String alias) {
      this.delegate = delegate;
      this.alias = alias;
    }

    @Override
    public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
      return alias;
    }

    @Override
    public String chooseEngineServerAlias(String keyType, Principal[] issuers, SSLEngine engine) {
      return alias;
    }

    @Override
    public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
      return alias;
    }

    @Override
    public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, SSLEngine engine) {
      return alias;
    }

    @Override
    public String[] getClientAliases(String keyType, Principal[] issuers) {
      return delegate.getClientAliases(keyType, issuers);
    }

    @Override
    public String[] getServerAliases(String keyType, Principal[] issuers) {
      return delegate.getServerAliases(keyType, issuers);
    }

    @Override
    public X509Certificate[] getCertificateChain(String alias) {
      return delegate.getCertificateChain(alias);
    }

    @Override
    public PrivateKey getPrivateKey(String alias) {
      return delegate.getPrivateKey(alias);
    }
  }

}
