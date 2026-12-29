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

package org.tentackle.persist.trip;

import org.tentackle.app.LogoutEvent;
import org.tentackle.common.Compare;
import org.tentackle.common.Constants;
import org.tentackle.common.Timestamp;
import org.tentackle.dbms.Db;
import org.tentackle.dbms.trip.RemoteDbDelegateImpl;
import org.tentackle.dbms.trip.RemoteDbSessionImpl;
import org.tentackle.log.Logger;
import org.tentackle.pdo.AdminExtension;
import org.tentackle.pdo.AdminExtension.SessionData;
import org.tentackle.pdo.DomainContext;
import org.tentackle.persist.AdminExtensionAdapter;
import org.tentackle.security.SecurityException;
import org.tentackle.security.SecurityFactory;
import org.tentackle.security.SecurityResult;
import org.tentackle.session.SessionInfo;
import org.tentackle.trip.transport.TcpTransport;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Remote delegate implementation for the {@link AdminExtensionAdapter}.<br>
 * Runs on the server and provides the session administration services
 * to the clients (listing, logging out and killing client sessions).
 *
 * @author harald
 */
public class AdminExtensionAdapterRemoteDelegateImpl extends RemoteDbDelegateImpl<AdminExtensionAdapter>
       implements AdminExtensionAdapterRemoteDelegate {

  private static final Logger LOGGER = Logger.get(AdminExtensionAdapterRemoteDelegateImpl.class);

  /**
   * Creates the remote delegate for the admin extension.
   *
   * @param session the TRIP session
   * @param clazz the serviced class
   */
  public AdminExtensionAdapterRemoteDelegateImpl(RemoteDbSessionImpl session, Class<AdminExtensionAdapter> clazz) {
    super(session, clazz);
  }


  @Override
  public List<SessionData> getSessions(DomainContext context) {
    context.setSession(getSession());
    checkPermission(context);
    List<SessionData> sessions = new ArrayList<>();
    for (RemoteDbSessionImpl remoteSession : RemoteDbSessionImpl.getOpenSessions()) {
      sessions.add(new SessionDataImpl(remoteSession));
    }
    sessions.sort((SessionData o1, SessionData o2) -> {
      int rv = Compare.compare(o1.getUserName(), o2.getUserName());
      if (rv == 0) {
        rv = Long.compare(o1.getSessionNumber(), o2.getSessionNumber());
      }
      return rv;
    });
    return sessions;
  }

  @Override
  public int kill(DomainContext context, long userId, long sessionGroupId,
                  String applicationName, long applicationId) {
    return kill(context, userId, sessionGroupId, applicationName, applicationId, true);
  }

  @Override
  public boolean logout(DomainContext context, long userId, long sessionGroupId,
                        String applicationName, long applicationId) {
    return kill(context, userId, sessionGroupId, applicationName, applicationId, false) > 0;
  }


  /**
   * Kills or logs out the matching sessions.<br>
   * Logout requests are only sent to the modification tracker sessions, which
   * forward a {@link LogoutEvent} to the client application.
   *
   * @param context the invoking user's domain context
   * @param userId the user id
   * @param sessionGroupId the optional session group, 0 = all
   * @param applicationName the optional application name, null = all
   * @param applicationId the optional application ID, 0 = all
   * @param kill true to kill the sessions, false to submit a logout request
   * @return the number of sessions killed or logout requests submitted
   * @throws SecurityException if the invoking user has no execute permission
   */
  protected int kill(DomainContext context, long userId, long sessionGroupId,
                     String applicationName, long applicationId, boolean kill) {

    LOGGER.warning("{0} for userId {1}, groupId {2}, application {3}, applicationId {4}",
                   kill ? "killing session(s)" : "submitting logout request",
                   userId, sessionGroupId, applicationName, applicationId);
    context.setSession(getSession());
    checkPermission(context);
    int count = 0;
    for (RemoteDbSessionImpl openSession : RemoteDbSessionImpl.getOpenSessions()) {
      if (openSession.getClientSessionInfo().getUserId() == userId &&
          (kill || openSession.isModificationTrackerSession()) &&
          (sessionGroupId == 0 || openSession.getSession().getExportedSessionGroupId() == sessionGroupId) &&
          (applicationName == null ||
           Objects.equals(openSession.getClientSessionInfo().getApplicationName(), applicationName)) &&
          (applicationId == 0 || openSession.getClientSessionInfo().getApplicationId() == applicationId)) {

        Db db = openSession.getSession();
        if (kill) {
          if (db != null) {
            // switch owner to prevent any further use and allow close by me
            db.setOwnerThread(Thread.currentThread());
          }
          openSession.close();
        }
        else {
          openSession.addMasterSerialEvent(new LogoutEvent());
        }
        count++;
      }
    }
    return count;
  }

  /**
   * Checks the permissions before executing the method.
   *
   * @param context the invoking user's domain context
   */
  protected void checkPermission(DomainContext context) {
    if (!isAdministrationAllowed(context)) {
      throw new SecurityException("not a privileged session and no explicit execute permission for " + AdminExtension.class.getSimpleName());
    }
  }

  /**
   * Determines whether the client is allowed to administrate the sessions.
   * <p>
   * The administration fails closed: the default implementation requires a security rule that explicitly grants the
   * execute permission for the {@link AdminExtension}, or a privileged session (see
   * {@link RemoteDbSessionImpl#setPrivilegedSession(boolean)}). An execute permission accepted by default,
   * because no rule fired, is not sufficient.
   *
   * @param context the domain context
   * @return true if allowed
   */
  protected boolean isAdministrationAllowed(DomainContext context) {
    if (getServerSession().isPrivilegedSession()) {
      return true;
    }
    SecurityFactory sf = SecurityFactory.getInstance();
    org.tentackle.security.SecurityManager sm = sf.getSecurityManager();
    // the interface, as checked by the client and edited in the SessionsView of the RDC
    SecurityResult sr = sm.evaluate(context, sf.getExecutePermission(), AdminExtension.class);
    if (!sr.isAccepted() || sr.isDefault()) {
      LOGGER.warning("session administration denied for {0}: {1}", getServerSession(),
                     sr.explain("no explicit execute permission"));
      return false;
    }
    return true;
  }


  /**
   * Creates the client host string shown in the session data.<br>
   * The transport is appended, separated by a slash, unless it is plain {@code trip}.
   * For TRIP protocols the leading {@code trip} is omitted, i.e. {@code 127.0.0.1} over {@code tripcq}
   * becomes {@code 127.0.0.1/cq}. Application-specific protocols are appended as a whole.
   *
   * @param host the client host address
   * @param protocol the TRIP protocol of the client's transport, null if unknown
   * @return the client host string
   */
  private static String toClientHost(String host, String protocol) {
    if (protocol == null || protocol.isEmpty() || protocol.equals(TcpTransport.PROTOCOL)) {
      return host;
    }
    return host + "/" + (protocol.startsWith(TcpTransport.PROTOCOL) ?
                         protocol.substring(TcpTransport.PROTOCOL.length()) : protocol);
  }


  /**
   * DTO to transfer the session data.
   */
  private static class SessionDataImpl implements SessionData {

    private long userId;
    private String userName;
    private Timestamp since;
    private String applicationName;
    private long applicationId;
    private String sessionName;
    private String clientVersion;
    private String locale;
    private String vmInfo;
    private String osInfo;
    private String hostInfo;
    private String timeZone;
    private String clientHost;
    private long sessionNumber;
    private long sessionGroup;
    private String options;
    private boolean cloned;

    private SessionDataImpl(RemoteDbSessionImpl remoteSession) {
      SessionInfo info = remoteSession.getClientSessionInfo();
      userId = info.getUserId();
      userName = info.getUserName();
      since = new Timestamp(info.getSince());
      applicationName = info.getApplicationName();
      applicationId = info.getApplicationId();
      sessionName = info.getSessionName();
      clientVersion = info.getClientVersion() == null ? "?" : info.getClientVersion();
      locale = info.getLocale() == null ? "?" : info.getLocale().toString();
      vmInfo = info.getVmInfo();
      osInfo = info.getOsInfo();
      hostInfo = info.getHostInfo();
      if (info.getTimeZone() != null) {
        int offMin = info.getTimeZone().getOffset(System.currentTimeMillis()) / (int) Constants.MINUTE_MS;
        int absMin = Math.abs(offMin);
        timeZone = info.getTimeZone().getID() + " (" +
                   String.format("%s%d:%02d", offMin < 0 ? "-" : "+", absMin / 60, absMin % 60) + ")";
      }
      else {
        timeZone = null;
      }
      clientHost = toClientHost(remoteSession.getClientHostString(), remoteSession.getClientProtocol());
      sessionNumber = remoteSession.getSessionNumber();
      sessionGroup = remoteSession.getSession().getExportedSessionGroupId();
      options = remoteSession.getOptions();
      cloned = remoteSession.getClientSessionInfo().isCloned();
    }

    private SessionDataImpl() {
      // for TRIP
    }

    @Override
    public long getUserId() {
      return userId;
    }

    @Override
    public String getUserName() {
      return userName;
    }

    @Override
    public Timestamp getSince() {
      return since;
    }

    @Override
    public String getApplicationName() {
      return applicationName;
    }

    @Override
    public long getApplicationId() {
      return applicationId;
    }

    @Override
    public String getSessionName() {
      return sessionName;
    }

    @Override
    public String getClientVersion() {
      return clientVersion;
    }

    @Override
    public String getLocale() {
      return locale;
    }

    @Override
    public String getVmInfo() {
      return vmInfo;
    }

    @Override
    public String getOsInfo() {
      return osInfo;
    }

    @Override
    public String getHostInfo() {
      return hostInfo;
    }

    @Override
    public String getTimeZone() {
      return timeZone;
    }

    @Override
    public String getClientHost() {
      return clientHost;
    }

    @Override
    public long getSessionNumber() {
      return sessionNumber;
    }

    @Override
    public long getSessionGroup() {
      return sessionGroup;
    }

    @Override
    public String getOptions() {
      return options;
    }

    @Override
    public boolean isCloned() {
      return cloned;
    }
  }

}
