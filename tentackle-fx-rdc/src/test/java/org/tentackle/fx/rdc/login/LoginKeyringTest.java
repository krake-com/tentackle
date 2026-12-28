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

import org.testng.annotations.Test;

import org.tentackle.keyring.Keyring;
import org.tentackle.keyring.KeyringException;
import org.tentackle.keyring.MemoryKeyring;
import org.tentackle.keyring.SecretId;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;

/**
 * Tests the {@link LoginKeyring}.
 */
@SuppressWarnings("missing-explicit-ctor")
public class LoginKeyringTest {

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
   * A secure and persistent keyring that cannot be accessed.
   */
  private static class FailingKeyring implements Keyring {

    @Override
    public String getName() {
      return "failing";
    }

    @Override
    public boolean isSecure() {
      return true;
    }

    @Override
    public boolean isPersistent() {
      return true;
    }

    @Override
    public void store(SecretId id, String label, char[] secret) {
      throw new KeyringException("store failed");
    }

    @Override
    public char[] load(SecretId id) {
      throw new KeyringException("load failed");
    }

    @Override
    public boolean remove(SecretId id) {
      throw new KeyringException("remove failed");
    }
  }


  @Test
  public void testNotCreatedForInsecureKeyring() {
    assertNull(LoginKeyringFactory.getInstance().create(new MemoryKeyring(), "app", null), "memory keyring is neither secure nor persistent");
    assertNotNull(LoginKeyringFactory.getInstance().create(new SecureKeyring(), "app", null));
  }

  @Test
  public void testService() {
    Keyring keyring = new SecureKeyring();
    assertEquals(LoginKeyringFactory.getInstance().create(keyring, "app", null).getService(), "org.tentackle.fx.rdc/login/app");
    assertEquals(LoginKeyringFactory.getInstance().create(keyring, "app", " ").getService(), "org.tentackle.fx.rdc/login/app");
    assertEquals(LoginKeyringFactory.getInstance().create(keyring, "app", "prod").getService(), "org.tentackle.fx.rdc/login/app/prod");
  }

  @Test
  public void testStoreAndLoad() {
    Keyring keyring = new SecureKeyring();
    LoginKeyring loginKeyring = LoginKeyringFactory.getInstance().create(keyring, "app", null);
    assertNull(loginKeyring.loadUsername());
    assertNull(loginKeyring.loadPassword("joe"));

    char[] password = "secret".toCharArray();
    loginKeyring.store("joe", password, true);
    assertEquals(password, "secret".toCharArray(), "password not modified");
    assertEquals(loginKeyring.loadUsername(), "joe");
    assertEquals(loginKeyring.loadPassword("joe"), "secret".toCharArray());
    assertNull(loginKeyring.loadPassword("jane"));
    assertEquals(keyring.load(new SecretId("org.tentackle.fx.rdc/login/app", "joe")), "secret".toCharArray());

    // a new instance sees the same secrets
    assertEquals(LoginKeyringFactory.getInstance().create(keyring, "app", null).loadUsername(), "joe");
  }

  @Test
  public void testForgetPassword() {
    LoginKeyring loginKeyring = LoginKeyringFactory.getInstance().create(new SecureKeyring(), "app", null);
    loginKeyring.store("joe", "secret".toCharArray(), true);
    loginKeyring.store("joe", "secret".toCharArray(), false);
    assertEquals(loginKeyring.loadUsername(), "joe", "username is always remembered");
    assertNull(loginKeyring.loadPassword("joe"), "password removed");

    loginKeyring.store("jane", null, true);
    assertEquals(loginKeyring.loadUsername(), "jane");
    assertNull(loginKeyring.loadPassword("jane"), "no password");
  }

  @Test
  public void testBackendsAreSeparate() {
    Keyring keyring = new SecureKeyring();
    LoginKeyring prod = LoginKeyringFactory.getInstance().create(keyring, "app", "prod");
    LoginKeyring test = LoginKeyringFactory.getInstance().create(keyring, "app", "test");
    LoginKeyring none = LoginKeyringFactory.getInstance().create(keyring, "app", null);
    prod.store("joe", "prodpw".toCharArray(), true);
    test.store("jane", "testpw".toCharArray(), true);
    assertEquals(prod.loadUsername(), "joe");
    assertEquals(prod.loadPassword("joe"), "prodpw".toCharArray());
    assertEquals(test.loadUsername(), "jane");
    assertEquals(test.loadPassword("jane"), "testpw".toCharArray());
    assertNull(test.loadPassword("joe"));
    assertNull(none.loadUsername());
  }

  @Test
  public void testBlankUsernameIsIgnored() {
    LoginKeyring loginKeyring = LoginKeyringFactory.getInstance().create(new SecureKeyring(), "app", null);
    loginKeyring.store(" ", "secret".toCharArray(), true);
    loginKeyring.store(null, "secret".toCharArray(), true);
    assertNull(loginKeyring.loadUsername());
    assertNull(loginKeyring.loadPassword(null));
  }

  @Test
  public void testFailuresAreNotThrown() {
    LoginKeyring loginKeyring = LoginKeyringFactory.getInstance().create(new FailingKeyring(), "app", null);
    loginKeyring.store("joe", "secret".toCharArray(), true);
    loginKeyring.store("joe", null, false);
    assertNull(loginKeyring.loadUsername());
    assertNull(loginKeyring.loadPassword("joe"));
  }

}
