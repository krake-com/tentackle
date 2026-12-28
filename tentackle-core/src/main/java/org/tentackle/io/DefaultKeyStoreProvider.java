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

import org.tentackle.common.Service;

import java.security.KeyStore;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The default keystore provider.
 * <p>
 * Keeps the registered keystores in memory. The private keys within a keystore remain encrypted
 * by its password.
 *
 * @author harald
 */
@Service(KeyStoreProvider.class)
public class DefaultKeyStoreProvider implements KeyStoreProvider {

  private final Map<String, KeyStore> keyStores;    // name :: keystore


  /**
   * Creates the provider.
   */
  public DefaultKeyStoreProvider() {
    keyStores = new ConcurrentHashMap<>();
  }


  @Override
  public KeyStore getKeyStore(String name) {
    return keyStores.get(Objects.requireNonNull(name, "missing keystore name"));
  }

  @Override
  public void setKeyStore(String name, KeyStore keyStore) {
    Objects.requireNonNull(name, "missing keystore name");
    if (keyStore == null) {
      keyStores.remove(name);
    }
    else {
      keyStores.put(name, keyStore);
    }
  }

  @Override
  public void clear(String name) {
    setKeyStore(name, null);
  }

}
