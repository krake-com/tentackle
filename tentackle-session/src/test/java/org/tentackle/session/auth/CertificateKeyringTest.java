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
import org.tentackle.keyring.Keyring;
import org.tentackle.keyring.MemoryKeyring;
import org.tentackle.keyring.SecretId;
import org.tentackle.session.BackendConfiguration;
import org.tentackle.session.DefaultSessionInfo;
import org.tentackle.session.SessionInfo;

import org.testng.annotations.AfterClass;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

/**
 * Tests the login by a client certificate kept in the keyring.
 */
@SuppressWarnings({ "exports", "missing-explicit-ctor" })
public class CertificateKeyringTest {

  private static final String APPLICATION = "CertificateKeyringTest";
  private static final String PASSWORD = "secret";
  private static final String URL = "trips://localhost:28000/test?ksfile=@keyring";
  private static final SecretId ID = new SecretId("org.tentackle.session/certificate/" + APPLICATION, "client");

  /**
   * A memory keyring pretending to be something else.
   */
  private static class TestKeyring extends MemoryKeyring {

    private final boolean secure;
    private final boolean persistent;

    TestKeyring(boolean secure, boolean persistent) {
      this.secure = secure;
      this.persistent = persistent;
    }

    @Override
    public boolean isSecure() {
      return secure;
    }

    @Override
    public boolean isPersistent() {
      return persistent;
    }
  }

  /**
   * Answers with a scripted file and secrets.
   */
  private static class ScriptedPrompt implements CredentialsPrompt {

    private final Path file;
    private final Deque<String> secrets;
    private final List<String> messages = new ArrayList<>();
    private final Deque<BooleanSupplier> answers = new ArrayDeque<>();    // to yes/no questions, no if empty
    private final List<String> questions = new ArrayList<>();
    private int fileCount;
    private int secretCount;

    ScriptedPrompt(Path file, String... secrets) {
      this.file = file;
      this.secrets = new ArrayDeque<>(Arrays.asList(secrets));
    }

    @Override
    public void browse(URI uri) {
      throw new AssertionError("no browser needed");
    }

    @Override
    public void showMessage(String message) {
      messages.add(message);
    }

    @Override
    public void setProgress(double progress) {
      // not needed
    }

    @Override
    public char[] promptSecret(String label) {
      secretCount++;
      String secret = secrets.poll();
      return secret == null ? null : secret.toCharArray();
    }

    @Override
    public Path promptFile(String label, String... extensions) {
      fileCount++;
      return file;
    }

    ScriptedPrompt answer(BooleanSupplier answer) {
      answers.add(answer);
      return this;
    }

    @Override
    public boolean promptYesNo(String question) {
      questions.add(question);
      BooleanSupplier answer = answers.poll();
      return answer != null && answer.getAsBoolean();
    }

    @Override
    public boolean isCanceled() {
      return false;
    }
  }


  private final List<Path> files = new ArrayList<>();
  private Path hugo;            // CN=hugo
  private Path emil;            // CN=emil
  private Path expired;         // CN=expired
  private Path ambiguous;       // hugo and emil
  private Path jks;             // CN=jks, not a PKCS#12 keystore

  private Keyring keyring;
  private CertificateCredentialsProvider provider;


  @BeforeClass
  public void createKeyStores() throws Exception {
    hugo = createFile();
    generateKeyPair(hugo, "hugo", "PKCS12", "-validity", "1");
    emil = createFile();
    generateKeyPair(emil, "emil", "PKCS12", "-validity", "1");
    expired = createFile();
    generateKeyPair(expired, "expired", "PKCS12", "-startdate", "-10d", "-validity", "1");
    ambiguous = createFile();
    generateKeyPair(ambiguous, "hugo", "PKCS12", "-validity", "1");
    generateKeyPair(ambiguous, "emil", "PKCS12", "-validity", "1");
    jks = createFile();
    generateKeyPair(jks, "jks", "JKS", "-validity", "1");
  }

  @AfterClass(alwaysRun = true)
  public void deleteKeyStores() throws Exception {
    for (Path file : files) {
      Files.deleteIfExists(file);
    }
  }

  @BeforeMethod
  public void createProvider() {
    useKeyring(new TestKeyring(true, true));
  }

  @AfterMethod(alwaysRun = true)
  public void cleanup() {
    KeyStoreProvider.getInstance().clear(SslParameters.KEYRING_KEYSTORE);
    KeyStorePasswordProvider.getInstance().clear(SslParameters.KEYRING_KEYSTORE);
    BackendConfiguration.removeBackendConfigurations(APPLICATION, false);
  }


  @Test
  public void testImportOnceThenAskNothing() throws Exception {
    ScriptedPrompt prompt = new ScriptedPrompt(hugo, "wrong", PASSWORD);
    assertTrue(provider.createCredentials(sessionInfo(URL), prompt) instanceof CertificateCredentials);
    assertEquals(prompt.fileCount, 1);
    assertEquals(prompt.secretCount, 2);
    assertEquals(prompt.messages.size(), 1);    // the wrong password
    assertNotNull(keyring.load(ID));
    assertRegistered("CN=hugo");

    // next start of the application
    cleanup();
    prompt = new ScriptedPrompt(null);
    assertNotNull(provider.createCredentials(sessionInfo(URL), prompt));
    assertEquals(prompt.fileCount, 0);
    assertEquals(prompt.secretCount, 0);
    assertRegistered("CN=hugo");
  }

  @Test
  public void testImportJks() throws Exception {
    assertTrue(provider.importCertificate(sessionInfo(URL), new ScriptedPrompt(jks, PASSWORD)));
    assertRegistered("CN=jks");
  }

  @Test
  public void testCanceled() {
    assertNull(provider.createCredentials(sessionInfo(URL), new ScriptedPrompt(null)));   // no file selected
    assertNull(provider.createCredentials(sessionInfo(URL), new ScriptedPrompt(hugo)));   // no password entered
    assertNull(keyring.load(ID));
  }

  @Test
  public void testReplace() throws Exception {
    SessionInfo sessionInfo = sessionInfo(URL);
    assertTrue(provider.importCertificate(sessionInfo, new ScriptedPrompt(hugo, PASSWORD)));
    assertTrue(provider.importCertificate(sessionInfo, new ScriptedPrompt(emil, PASSWORD)));
    assertRegistered("CN=emil");
  }

  @Test
  public void testFailedImportKeepsCertificate() throws Exception {
    SessionInfo sessionInfo = sessionInfo(URL);
    assertTrue(provider.importCertificate(sessionInfo, new ScriptedPrompt(hugo, PASSWORD)));
    char[] secret = keyring.load(ID);

    assertThrows(AuthenticationException.class, () -> provider.importCertificate(sessionInfo, new ScriptedPrompt(expired, PASSWORD)));
    assertThrows(AuthenticationException.class, () -> provider.importCertificate(sessionInfo, new ScriptedPrompt(ambiguous, PASSWORD)));
    assertThrows(AuthenticationException.class, () -> provider.importCertificate(sessionInfo, new ScriptedPrompt(emil, "a", "b", "c")));
    assertThrows(AuthenticationException.class,
                 () -> provider.importCertificate(sessionInfo, new ScriptedPrompt(Path.of("does-not-exist.p12"), PASSWORD)));
    Path noKeyStore = createFile();
    Files.writeString(noKeyStore, "this is not a keystore");
    assertThrows(AuthenticationException.class, () -> provider.importCertificate(sessionInfo, new ScriptedPrompt(noKeyStore, PASSWORD)));

    assertEquals(keyring.load(ID), secret);
    assertRegistered("CN=hugo");
  }

  @Test
  public void testFileIsDeletedIfConfirmed() throws Exception {
    Path file = copy(hugo);
    ScriptedPrompt prompt = new ScriptedPrompt(file, "wrong", PASSWORD).answer(() -> true);
    assertNotNull(provider.createCredentials(sessionInfo(URL), prompt));
    assertEquals(prompt.questions.size(), 1);
    assertTrue(prompt.questions.getFirst().contains(file.getFileName().toString()), prompt.questions.getFirst());
    assertFalse(prompt.questions.getFirst().contains("further keys"));
    assertFalse(Files.exists(file));
    assertRegistered("CN=hugo");

    // the certificate remains usable without the file
    prompt = new ScriptedPrompt(null);
    assertNotNull(provider.createCredentials(sessionInfo(URL), prompt));
    assertTrue(prompt.questions.isEmpty());
  }

  @Test
  public void testFileIsKeptIfRefused() throws Exception {
    Path file = copy(hugo);
    ScriptedPrompt prompt = new ScriptedPrompt(file, PASSWORD).answer(() -> false);
    assertTrue(provider.importCertificate(sessionInfo(URL), prompt));
    assertEquals(prompt.questions.size(), 1);
    assertTrue(Files.exists(file));
  }

  @Test
  public void testFurtherKeysAreMentioned() throws Exception {
    ScriptedPrompt prompt = new ScriptedPrompt(copy(ambiguous), PASSWORD);
    assertTrue(provider.importCertificate(sessionInfo(URL + "&ksalias=emil"), prompt));
    assertTrue(prompt.questions.getFirst().contains("further keys"), prompt.questions.getFirst());
  }

  @Test
  public void testNoDeletionWithoutImport() throws Exception {
    Path file = copy(hugo);
    ScriptedPrompt canceled = new ScriptedPrompt(file).answer(() -> true);
    assertFalse(provider.importCertificate(sessionInfo(URL), canceled));
    ScriptedPrompt wrong = new ScriptedPrompt(file, "a", "b", "c").answer(() -> true);
    assertThrows(AuthenticationException.class, () -> provider.importCertificate(sessionInfo(URL), wrong));
    Path unsuitableFile = copy(expired);
    ScriptedPrompt unsuitable = new ScriptedPrompt(unsuitableFile, PASSWORD).answer(() -> true);
    assertThrows(AuthenticationException.class, () -> provider.importCertificate(sessionInfo(URL), unsuitable));
    for (ScriptedPrompt prompt : List.of(canceled, wrong, unsuitable)) {
      assertTrue(prompt.questions.isEmpty());
    }
    assertTrue(Files.exists(file));
    assertTrue(Files.exists(unsuitableFile));
  }

  @Test
  public void testNoDeletionIfNotLoadableFromKeyring() throws Exception {
    useKeyring(new TestKeyring(true, true) {
      @Override
      protected char[] doLoad(SecretId id) {
        return null;    // forgets everything
      }
    });
    Path file = copy(hugo);
    ScriptedPrompt prompt = new ScriptedPrompt(file, PASSWORD).answer(() -> true);
    assertTrue(provider.importCertificate(sessionInfo(URL), prompt));
    assertTrue(prompt.questions.isEmpty());
    assertTrue(Files.exists(file));
  }

  @Test
  public void testFailedDeletionAsksAgain() throws Exception {
    Path file = copy(hugo);
    Path child = file.resolve("child");
    ScriptedPrompt prompt = new ScriptedPrompt(file, PASSWORD)
      .answer(() -> {
        try {
          // a directory that is not empty cannot be deleted
          Files.delete(file);
          Files.createDirectory(file);
          Files.createFile(child);
          return true;
        }
        catch (IOException iox) {
          throw new UncheckedIOException(iox);
        }
      })
      .answer(() -> {
        try {
          assertTrue(Files.exists(child));
          Files.delete(child);
          return true;
        }
        catch (IOException iox) {
          throw new UncheckedIOException(iox);
        }
      });
    assertTrue(provider.importCertificate(sessionInfo(URL), prompt));
    assertEquals(prompt.questions.size(), 2);
    assertFalse(Files.exists(file));
    assertRegistered("CN=hugo");
  }

  @Test
  public void testAliasSelectsCertificate() throws Exception {
    assertNotNull(provider.createCredentials(sessionInfo(URL + "&ksalias=emil"), new ScriptedPrompt(ambiguous, PASSWORD)));
    assertRegistered("CN=emil");
    // only the selected entry is stored, hence another alias requires a new import
    ScriptedPrompt prompt = new ScriptedPrompt(null);
    assertNull(provider.createCredentials(sessionInfo(URL + "&ksalias=hugo"), prompt));
    assertEquals(prompt.fileCount, 1);
  }

  @Test
  public void testExpiredCertificateIsImportedAgain() throws Exception {
    KeyStore keyStore = KeyStore.getInstance(expired.toFile(), PASSWORD.toCharArray());
    provider.getCertificateKeyring().store(sessionInfo(URL), null, keyStore, PASSWORD.toCharArray(), "expired");
    assertNotNull(provider.createCredentials(sessionInfo(URL), new ScriptedPrompt(hugo, PASSWORD)));
    assertRegistered("CN=hugo");
  }

  @Test
  public void testUnusableSecretIsImportedAgain() throws Exception {
    for (String secret : new String[] { "garbage", "pw:garbage", "pw:\u20ac", "pw:" }) {
      keyring.store(ID, null, secret.toCharArray());
      assertNotNull(provider.createCredentials(sessionInfo(URL), new ScriptedPrompt(hugo, PASSWORD)));
      assertRegistered("CN=hugo");
    }
  }

  @Test
  public void testInsecureKeyringIsRefused() {
    for (Keyring insecure : new Keyring[] { new TestKeyring(false, true), new TestKeyring(true, false) }) {
      useKeyring(insecure);
      ScriptedPrompt prompt = new ScriptedPrompt(hugo, PASSWORD);
      assertThrows(AuthenticationException.class, () -> provider.createCredentials(sessionInfo(URL), prompt));
      assertEquals(prompt.fileCount, 0);
      assertNull(insecure.load(ID));
    }
  }

  @Test
  public void testSecretId() {
    CertificateKeyring certificateKeyring = CertificateKeyring.getInstance();
    SessionInfo sessionInfo = sessionInfo(URL);
    assertEquals(certificateKeyring.createSecretId(sessionInfo, null), ID);
    assertEquals(certificateKeyring.createSecretId(sessionInfo, "prod"), new SecretId(ID.service() + "/prod", ID.account()));
    sessionInfo.setApplicationName(null);
    assertThrows(AuthenticationException.class, () -> certificateKeyring.createSecretId(sessionInfo, null));
  }

  @Test
  public void testBackendConfiguration() throws Exception {
    new BackendConfiguration(APPLICATION, "prod", URL, null, null, null, null).persist(false);
    new BackendConfiguration(APPLICATION, "plain", "trips://localhost:28000/test", null, null, null, null).persist(false);
    SessionInfo sessionInfo = sessionInfo(null);

    sessionInfo.getProperties().setProperty(Constants.BACKEND_INFO, Constants.BACKEND_INFO_USER);
    assertFalse(provider.isKeyringConfigured(sessionInfo));
    sessionInfo.getProperties().setProperty(Constants.BACKEND_INFO, Constants.BACKEND_INFO_USER + ":plain");
    assertFalse(provider.isKeyringConfigured(sessionInfo));
    sessionInfo.getProperties().setProperty(Constants.BACKEND_INFO, Constants.BACKEND_INFO_USER + ":prod");
    assertTrue(provider.isKeyringConfigured(sessionInfo));

    assertNotNull(provider.createCredentials(sessionInfo, new ScriptedPrompt(hugo, PASSWORD)));
    assertNull(keyring.load(ID));
    assertNotNull(keyring.load(new SecretId(ID.service() + "/prod", ID.account())));
    assertRegistered("CN=hugo");
  }

  @Test
  public void testKeyringConfigured() {
    assertTrue(provider.isKeyringConfigured(sessionInfo(URL)));
    assertFalse(provider.isKeyringConfigured(sessionInfo("trips://localhost:28000/test?ksfile=my.p12")));
    assertFalse(provider.isKeyringConfigured(sessionInfo("jdbc:h2:mem:test")));
    assertFalse(provider.isKeyringConfigured(sessionInfo("not a url")));
    assertFalse(provider.isKeyringConfigured(sessionInfo(null)));
  }


  /**
   * Asserts that the TLS layer finds the certificate and its key.
   */
  private void assertRegistered(String subject) throws Exception {
    SslParameters parameters = new SslParameters(URI.create(URL));
    KeyStore keyStore = parameters.getKeyStore();
    String alias = parameters.getCertificateAlias();
    assertEquals(((X509Certificate) keyStore.getCertificate(alias)).getSubjectX500Principal().getName(), subject);
    assertNotNull(keyStore.getKey(alias, parameters.getKeyPassword()));
    assertNotNull(parameters.getSSLContext());
  }

  private void useKeyring(Keyring keyring) {
    this.keyring = keyring;
    CertificateKeyring certificateKeyring = new CertificateKeyring() {
      @Override
      protected Keyring getKeyring() {
        return keyring;
      }
    };
    provider = new CertificateCredentialsProvider() {
      @Override
      protected CertificateKeyring getCertificateKeyring() {
        return certificateKeyring;
      }
    };
  }

  private SessionInfo sessionInfo(String url) {
    SessionInfo sessionInfo = new DefaultSessionInfo(null, null, null);
    sessionInfo.setApplicationName(APPLICATION);
    EncryptedProperties properties = new EncryptedProperties();
    if (url != null) {
      properties.setProperty(Constants.BACKEND_URL, url);
    }
    sessionInfo.setProperties(properties);
    return sessionInfo;
  }

  private Path createFile() throws Exception {
    Path file = Files.createTempFile("tentackle-keyring", ".p12");
    Files.delete(file);   // keytool creates it
    files.add(file);
    return file;
  }

  private Path copy(Path keyStore) throws Exception {
    return Files.copy(keyStore, createFile());
  }

  private static void generateKeyPair(Path file, String alias, String type, String... options) throws Exception {
    List<String> command = new ArrayList<>(List.of(
      Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
      "-genkeypair", "-alias", alias, "-dname", "CN=" + alias, "-keyalg", "EC", "-keystore", file.toString(),
      "-storetype", type, "-storepass", PASSWORD, "-keypass", PASSWORD));
    command.addAll(List.of(options));
    Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes());
    assertEquals(process.waitFor(), 0, "keytool failed: " + output);
  }

}
