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

package org.tentackle.fx.rdc.login;

import org.tentackle.common.Service;
import org.tentackle.common.ServiceFactory;
import org.tentackle.keyring.Keyring;


interface LoginKeyringFactoryHolder {
  LoginKeyringFactory INSTANCE = ServiceFactory.createService(LoginKeyringFactory.class, LoginKeyringFactory.class);
}


/**
 * The factory for {@link LoginKeyring}s.
 */
@Service(LoginKeyringFactory.class)   // defaults to self
public class LoginKeyringFactory {

  /**
   * The singleton.
   *
   * @return the singleton
   */
  public static LoginKeyringFactory getInstance() {
    return LoginKeyringFactoryHolder.INSTANCE;
  }


  /**
   * Creates the factory.
   */
  public LoginKeyringFactory() {
    // see -Xlint:missing-explicit-ctor since Java 16
  }


  /**
   * Creates a login keyring for a given keyring.
   *
   * @param keyring the keyring
   * @param application the application name
   * @param backend the name of the backend configuration, null if none
   * @return the login keyring, null if the keyring is not secure and persistent
   */
  public LoginKeyring create(Keyring keyring, String application, String backend) {
    return keyring.isSecure() && keyring.isPersistent() ? new LoginKeyring(keyring, application, backend) : null;
  }

}
