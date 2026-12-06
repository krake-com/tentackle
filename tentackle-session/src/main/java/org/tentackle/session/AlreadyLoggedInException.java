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

import org.tentackle.misc.FormatHelper;
import org.tentackle.reflect.CanonicalConstructor;
import org.tentackle.reflect.CanonicalGetter;
import org.tentackle.trip.TripIgnore;

import java.io.Serial;
import java.text.MessageFormat;
import java.util.Date;

/**
 * Exception thrown if the user is already logged in.<br>
 * Usually for application servers that don't allow a user logged in more than once.
 *
 * @author harald
 */
public class AlreadyLoggedInException extends LoginFailedException {

  @Serial
  private static final long serialVersionUID = 1L;

  // don't tell too much about the user's session
  private final String hostInfo;
  private final long since;


  @CanonicalConstructor
  protected AlreadyLoggedInException(String hostInfo, long since) {
    this.hostInfo = hostInfo;
    this.since = since;
  }

  /**
   * Creates an {@code AlreadyLoggedInException}.
   *
   * @param session the session
   * @param loginInfo the login session info
   */
  public AlreadyLoggedInException(Session session, SessionInfo loginInfo) {
    super(session);
    if (loginInfo != null) {
      this.hostInfo = loginInfo.getHostInfo();
      this.since = loginInfo.getSince();
    }
    else {
      this.hostInfo = "?";
      this.since = 0;
    }
  }

  /**
   * Creates an {@code AlreadyLoggedInException}.
   *
   * @param loginInfo the login session info
   */
  public AlreadyLoggedInException(SessionInfo loginInfo) {
    this(null, loginInfo);
  }


  /**
   * Gets the application session info.
   *
   * @return the session info
   */
  @CanonicalGetter(ordinal = 0)
  public String getHostInfo() {
    return hostInfo;
  }

  @CanonicalGetter(ordinal = 1)
  public long getSince() {
    return since;
  }


  /**
   * {@inheritDoc}
   * <p>
   * Overridden due to the localized message.
   */
  @Override
  @TripIgnore   // always created from loginInfo
  public String getMessage() {
    return MessageFormat.format(SessionBundle.getString("YOU ARE ALREADY LOGGED IN AT {0} SINCE {1}"),
                                getHostInfo(),
                                FormatHelper.formatShortTimestamp(new Date(getSince())));
  }

  @Override
  @TripIgnore   // not used
  public Throwable getCause() {
    return super.getCause();
  }

}
