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

import org.tentackle.common.ServiceFactory;

import java.security.KeyStore;


interface KeyStoreProviderHolder {
  KeyStoreProvider INSTANCE = ServiceFactory.createService(KeyStoreProvider.class, DefaultKeyStoreProvider.class);
}


/**
 * Provides the keystores that are not loaded from a file.
 * <p>
 * If the keystore is configured as {@value SslParameters#KEYRING_KEYSTORE}, the client certificate is kept in the
 * {@link org.tentackle.keyring.Keyring} of the operating system. Which secret holds it depends on the application
 * and the backend, neither of which is known to the TLS layer. Therefore, the client loads the keystore before the
 * connection is established, usually by a credentials provider at login, and registers it here, where it is picked up
 * by the {@link SslParameters}. Its password is registered at the {@link KeyStorePasswordProvider} under the same name.
 * <p>
 * There is only one keystore per name. Registering another one affects new transports only.
 *
 * @author harald
 */
public interface KeyStoreProvider {

  /**
   * Gets the keystore provider singleton.
   *
   * @return the provider, never null
   */
  static KeyStoreProvider getInstance() {
    return KeyStoreProviderHolder.INSTANCE;
  }


  /**
   * Gets a keystore.
   *
   * @param name the name of the keystore, such as {@value SslParameters#KEYRING_KEYSTORE}
   * @return the keystore, null if none is registered
   */
  KeyStore getKeyStore(String name);

  /**
   * Registers a keystore.
   *
   * @param name the name of the keystore
   * @param keyStore the loaded keystore, null to remove it
   */
  void setKeyStore(String name, KeyStore keyStore);

  /**
   * Removes a keystore.
   *
   * @param name the name of the keystore
   */
  void clear(String name);

}
