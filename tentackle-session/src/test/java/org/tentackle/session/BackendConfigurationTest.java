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

import org.tentackle.keyring.Keyring;
import org.tentackle.keyring.MemoryKeyring;
import org.tentackle.keyring.SecretId;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.util.Arrays;
import java.util.Map;
import java.util.prefs.Preferences;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/**
 * Tests the backend configuration stored in the user preferences.
 * <p>
 * Complements {@link BackendDriverConfigurationTest}, which covers the plain round trip.
 * Everything here goes into the user preferences under a name of its own and is removed again.
 */
@SuppressWarnings({ "exports", "missing-explicit-ctor" })
public class BackendConfigurationTest {

  private static final String APPLICATION = "BackendConfigurationTest";
  private static final String DRIVER_NAME = "XpDrvBcTst";

  /**
   * A keyring standing in for the credential store of the operating system: secure and persistent.
   */
  private static class SecureKeyring extends MemoryKeyring {
    @Override
    public boolean isPersistent() {
      return true;
    }
  }

  /**
   * Loads the configurations of this test's application.
   *
   * @return the configurations by name
   */
  private static Map<String, BackendConfiguration> load() {
    return BackendConfiguration.getBackendConfigurations(APPLICATION, false);
  }

  /**
   * Creates a backend configuration without a driver, i.e. a remote one.
   *
   * @param name the backend name
   * @return the configuration
   */
  private static BackendConfiguration remoteBackend(String name) {
    return new BackendConfiguration(APPLICATION, name, "tripq://host:1234", null, null, null, null);
  }


  /**
   * Gets the preferences node of a backend configuration of this test's application.
   *
   * @param name the backend name
   * @return the node
   */
  private static Preferences node(String name) {
    return Preferences.userNodeForPackage(AbstractSessionConfiguration.class)
        .node("backends").node(APPLICATION).node(name);
  }

  /**
   * Loads a password from the keyring.
   *
   * @param keyring the keyring
   * @param name the backend name
   * @return the password, null if none
   */
  private static String keyringPassword(Keyring keyring, String name) {
    char[] secret = keyring.load(new SecretId("org.tentackle.session/backend/" + APPLICATION, name));
    return secret == null ? null : new String(secret);
  }

  /**
   * Installs a secure keyring.
   *
   * @return the keyring
   */
  private static Keyring useSecureKeyring() {
    Keyring keyring = new SecureKeyring();
    BackendConfiguration.setKeyring(keyring);
    return keyring;
  }


  @AfterMethod
  public void cleanup() {
    BackendConfiguration.removeBackendConfigurations(APPLICATION, false);
    BackendConfiguration.setKeyring(null);
    DriverConfiguration.getDriverConfigurations(false).values().stream()
        .filter(driver -> DRIVER_NAME.equals(driver.getName()))
        .forEach(driver -> driver.remove(false));
  }


  @Test
  public void testNewConfigurationIsNotPersistedYet() {
    BackendConfiguration backend = remoteBackend("plain");
    assertFalse(backend.isPersisted());
    assertEquals(backend.getApplication(), APPLICATION);
    assertEquals(backend.getName(), "plain");
    assertEquals(backend.toString(), "plain");

    backend.persist(false);
    BackendConfiguration loaded = load().get("plain");
    assertTrue(loaded.isPersisted(), "a configuration read back from the preferences is persisted");
    assertEquals(loaded.getUrl(), "tripq://host:1234");
    assertNull(loaded.getDriver(), "a remote backend has no driver");
    assertNull(loaded.getUser());
    assertNull(loaded.getPassword());
    assertNull(loaded.getOptions());
  }

  /**
   * Re-persisting a configuration whose optional values were cleared must clear them in the
   * preferences too, or the old values would come back on the next load.
   */
  @Test
  public void testClearedValuesAreRemovedFromThePreferences() {
    BackendConfiguration backend = remoteBackend("clearing");
    backend.setUser("hugo");
    backend.setPassword("secret".toCharArray());
    backend.setOptions("readOnly=true");
    backend.setDriver(new DriverConfiguration(DRIVER_NAME, "xx.yy.Driver", "file"));
    backend.getDriver().persist(false);
    backend.persist(false);

    BackendConfiguration loaded = load().get("clearing");
    assertEquals(loaded.getUser(), "hugo");
    assertEquals(loaded.getPassword(), "secret".toCharArray());
    assertEquals(loaded.getOptions(), "readOnly=true");
    assertEquals(loaded.getDriver().getName(), DRIVER_NAME);

    backend.setUser("");        // the empty string clears it as well
    backend.setPassword(null);
    backend.setOptions(null);
    backend.setDriver(null);
    backend.persist(false);

    loaded = load().get("clearing");
    assertNull(loaded.getUser());
    assertNull(loaded.getPassword());
    assertNull(loaded.getOptions());
    assertNull(loaded.getDriver());
  }

  /**
   * A backend referring to a driver that is gone is still loaded, so that the user can fix it.
   */
  @Test
  public void testVanishedDriverDoesNotBreakTheConfiguration() {
    DriverConfiguration driver = new DriverConfiguration(DRIVER_NAME, "xx.yy.Driver", "file");
    driver.persist(false);
    BackendConfiguration backend = remoteBackend("orphan");
    backend.setDriver(driver);
    backend.persist(false);
    driver.remove(false);

    BackendConfiguration loaded = load().get("orphan");
    assertNotEquals(loaded, null, "the backend must still be loadable");
    assertNull(loaded.getDriver(), "the driver is gone");
    assertEquals(loaded.getUrl(), "tripq://host:1234");
  }

  @Test
  public void testDefaultBackend() {
    assertNull(BackendConfiguration.getDefault(APPLICATION, false), "no default configured yet");

    BackendConfiguration backend = remoteBackend("thedefault");
    backend.persist(false);
    BackendConfiguration.setDefault(backend, APPLICATION, false);

    BackendConfiguration loaded = BackendConfiguration.getDefault(APPLICATION, false);
    assertEquals(loaded, backend);

    BackendConfiguration.setDefault(null, APPLICATION, false);
    assertNull(BackendConfiguration.getDefault(APPLICATION, false));
  }

  /**
   * A default pointing at a backend that was removed in the meantime is simply no default.
   */
  @Test
  public void testDefaultOfARemovedBackend() {
    BackendConfiguration backend = remoteBackend("gone");
    backend.persist(false);
    BackendConfiguration.setDefault(backend, APPLICATION, false);
    backend.remove(false);
    assertNull(BackendConfiguration.getDefault(APPLICATION, false));
  }

  @Test
  public void testRemoveDropsOnlyTheGivenBackend() {
    remoteBackend("first").persist(false);
    remoteBackend("second").persist(false);
    assertEquals(load().size(), 2);

    load().get("first").remove(false);
    assertEquals(load().keySet(), java.util.Set.of("second"));
  }

  /**
   * Backends are identified by their application and name, drivers by their name.
   */
  @Test
  public void testEqualsAndHashCode() {
    BackendConfiguration backend = remoteBackend("same");
    assertEquals(backend, remoteBackend("same"));
    assertEquals(backend.hashCode(), remoteBackend("same").hashCode());
    assertNotEquals(backend, remoteBackend("other"));
    assertNotEquals(backend, new BackendConfiguration("OtherApplication", "same",
                                                     "tripq://host:1234", null, null, null, null));
    assertNotEquals(backend, null);

    DriverConfiguration driver = new DriverConfiguration(DRIVER_NAME, "xx.yy.Driver", "file");
    assertEquals(driver, new DriverConfiguration(DRIVER_NAME, "zz.other.Driver", "otherfile"));
    assertEquals(driver.hashCode(), new DriverConfiguration(DRIVER_NAME, "zz.other.Driver", "x").hashCode());
    assertNotEquals(driver, new DriverConfiguration("OtherDriver", "xx.yy.Driver", "file"));
  }


  @Test
  public void testPasswordIsStoredInSecureKeyring() {
    Keyring keyring = useSecureKeyring();
    BackendConfiguration backend = remoteBackend("secure");
    backend.setUser("hugo");
    backend.setPassword("secret".toCharArray());
    backend.persist(false);

    assertNull(node("secure").get("password", null), "password must not be stored in the preferences");
    assertEquals(keyringPassword(keyring, "secure"), "secret");

    BackendConfiguration loaded = load().get("secure");
    assertEquals(loaded.getUser(), "hugo");
    assertEquals(loaded.getPassword(), "secret".toCharArray());

    loaded.setPassword(null);
    loaded.persist(false);
    assertNull(keyringPassword(keyring, "secure"), "a cleared password is removed from the keyring");
    assertNull(load().get("secure").getPassword());
  }

  /**
   * A password found in the preferences is moved to the keyring when loaded.
   */
  @Test
  public void testPasswordIsMigratedToSecureKeyring() {
    BackendConfiguration backend = remoteBackend("legacy");
    backend.setPassword("oldsecret".toCharArray());
    backend.persist(false);    // no secure keyring yet: goes to the preferences
    assertNotNull(node("legacy").get("password", null));

    Keyring keyring = useSecureKeyring();
    BackendConfiguration loaded = load().get("legacy");
    assertEquals(loaded.getPassword(), "oldsecret".toCharArray());
    assertNull(node("legacy").get("password", null), "password must have been removed from the preferences");
    assertEquals(keyringPassword(keyring, "legacy"), "oldsecret");
    assertEquals(load().get("legacy").getPassword(), "oldsecret".toCharArray());
  }

  @Test
  public void testRemoveDropsPasswordFromSecureKeyring() {
    Keyring keyring = useSecureKeyring();
    BackendConfiguration first = remoteBackend("first");
    first.setPassword("one".toCharArray());
    first.persist(false);
    BackendConfiguration second = remoteBackend("second");
    second.setPassword("two".toCharArray());
    second.persist(false);

    first.remove(false);
    assertNull(keyringPassword(keyring, "first"));
    assertEquals(keyringPassword(keyring, "second"), "two");

    BackendConfiguration.removeBackendConfigurations(APPLICATION, false);
    assertNull(keyringPassword(keyring, "second"));
  }

  /**
   * Renaming in the backends dialog removes the old configuration and persists it under the new name.
   */
  @Test
  public void testRenameKeepsPasswordInSecureKeyring() {
    Keyring keyring = useSecureKeyring();
    BackendConfiguration backend = remoteBackend("oldname");
    backend.setPassword("secret".toCharArray());
    backend.persist(false);

    BackendConfiguration loaded = load().get("oldname");
    loaded.remove(false);
    loaded.setName("newname");
    loaded.persist(false);

    assertNull(keyringPassword(keyring, "oldname"));
    assertEquals(keyringPassword(keyring, "newname"), "secret");
    assertEquals(load().get("newname").getPassword(), "secret".toCharArray());
  }

  @Test
  public void testSecureKeyringIsUsedForUserPreferencesOnly() {
    useSecureKeyring();
    assertNotNull(BackendConfiguration.getSecureKeyring(false));
    assertNull(BackendConfiguration.getSecureKeyring(true), "system preferences never use the keyring");
  }

  /**
   * The memory keyring is secure, but forgets the passwords when the application terminates.
   */
  @Test
  public void testNonPersistentKeyringIsNotUsed() {
    BackendConfiguration.setKeyring(new MemoryKeyring());
    assertNull(BackendConfiguration.getSecureKeyring(false));

    BackendConfiguration backend = remoteBackend("memory");
    backend.setPassword("secret".toCharArray());
    backend.persist(false);
    assertNotNull(node("memory").get("password", null), "password must be stored in the preferences");
    assertEquals(load().get("memory").getPassword(), "secret".toCharArray());
  }

  /**
   * The setter must not modify the given array and the getter must return a copy,
   * so that both sides can wipe their arrays independently.
   */
  @Test
  public void testPasswordArraysAreCopied() {
    BackendConfiguration backend = remoteBackend("copies");
    char[] password = "secret".toCharArray();
    backend.setPassword(password);
    assertEquals(password, "secret".toCharArray(), "setter must not modify its argument");

    Arrays.fill(password, '\0');
    char[] loaded = backend.getPassword();
    assertEquals(loaded, "secret".toCharArray(), "setter must copy its argument");

    Arrays.fill(loaded, '\0');
    assertEquals(backend.getPassword(), "secret".toCharArray(), "getter must return a copy");
  }

}
