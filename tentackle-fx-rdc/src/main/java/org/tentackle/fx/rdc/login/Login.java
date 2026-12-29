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

import org.tentackle.app.Application;
import org.tentackle.common.Constants;
import org.tentackle.common.StringHelper;
import org.tentackle.fx.AbstractFxController;
import org.tentackle.fx.Fx;
import org.tentackle.fx.FxControllerService;
import org.tentackle.fx.component.FxButton;
import org.tentackle.fx.component.FxCheckBox;
import org.tentackle.fx.component.FxComboBox;
import org.tentackle.fx.component.FxLabel;
import org.tentackle.fx.component.FxPasswordField;
import org.tentackle.fx.component.FxTextField;
import org.tentackle.fx.component.Note;
import org.tentackle.fx.rdc.app.DesktopApplication;
import org.tentackle.fx.rdc.app.RestartCredentials;
import org.tentackle.keyring.Keyring;
import org.tentackle.keyring.KeyringException;
import org.tentackle.keyring.SecretsHelper;
import org.tentackle.log.Logger;
import org.tentackle.session.BackendConfiguration;
import org.tentackle.session.SessionInfo;
import org.tentackle.session.auth.AuthenticationException;
import org.tentackle.session.auth.CertificateCredentialsProvider;
import org.tentackle.session.auth.CredentialsProvider;

import javafx.application.Platform;
import javafx.concurrent.Service;
import javafx.concurrent.Task;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.stage.WindowEvent;
import java.util.Objects;
import java.util.ResourceBundle;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Login controller.<br>
 * Collects the credentials according to the configured authentication method: the username and password,
 * or, for an interactive (single sign-on) method, a sign-in button that runs the {@link CredentialsProvider}
 * in the background. Optionally, the user can select and edit the backend to connect to.
 * <p>
 * If the {@link org.tentackle.keyring.Keyring} is the credential store of the operating system, the username of
 * the last successful login is remembered and preset, and optionally the password, if the user checked
 * "remember password". See {@link LoginKeyring}. The keyring is never used with autologin, and only as a
 * fallback if neither the session info nor the backend configuration provides a username.
 * <p>
 * If the user logs in by a client certificate kept in the keyring, a button allows importing another one.
 * See {@link CertificateCredentialsProvider}.
 *
 * @author harald
 */
@FxControllerService(binding = FxControllerService.BINDING.NO)
public class Login extends AbstractFxController implements LoginController {

  private static final Logger LOGGER = Logger.get(Login.class);

  private SessionInfo sessionInfo;                    // the session info
  private boolean autoLogin;                          // true if login immediately
  private boolean backendFromSystemPrefs;             // if select backend from system preferences
  private char[] password;                            // password buffer
  private TimeoutThread timeoutThread;                // != null if timeout thread started
  private boolean backendsEditable;                   // true if the user can edit the backends configuration
  private int inactivityTimeout;                      // inactivity timeout in seconds (0 if turned off)
  private long lastActivity;                          // last key press epochal time
  private CredentialsProvider credentialsProvider;    // the configured authentication method
  private FxCredentialsPrompt credentialsPrompt;      // != null while an interactive login is running
  private String fixedBackendName;                    // name of the fixed backend configuration, null if none
  private LoginKeyring loginKeyring;                  // != null if credentials are remembered in the keyring
  private String keyringUsername;                     // the username preset from the keyring, null if none
  private LoginKeyring pendingKeyring;                // != null if credentials to store after successful login
  private String pendingUsername;                     // the username to store
  private char[] pendingPassword;                     // the password to store
  private boolean pendingRemember;                    // true if store the password, else remove it

  @FXML
  private ResourceBundle resources;

  @FXML
  private GridPane loginPane;

  @FXML
  private FxLabel backendLabel;
  @FXML
  private FxComboBox<BackendConfiguration> backendField;
  @FXML
  private FxButton backendButton;

  @FXML
  private FxLabel usernameLabel;
  @FXML
  private FxTextField usernameField;

  @FXML
  private FxLabel passwordLabel;
  @FXML
  private HBox passwordBox;
  @FXML
  private FxPasswordField passwordField;

  @FXML
  private Label messageLabel;

  @FXML
  private ProgressBar progressBar;

  @FXML
  private FxCheckBox rememberField;

  @FXML
  private FxButton loginButton;

  @FXML
  private FxButton ssoButton;

  @FXML
  private FxButton importButton;

  @FXML
  private FxButton cancelButton;

  @FXML
  private FxButton revealButton;


  /**
   * Creates the login controller.
   */
  public Login() {
    // see -Xlint:missing-explicit-ctor since Java 16
  }

  @FXML
  private void initialize() {
    progressBar.setVisible(false);
    setCapsLockMessage(isCapsLock());
    cancelButton.setOnAction(_ -> cancel());
    cancelButton.setGraphic(Fx.createGraphic("cancel"));
    loginButton.setOnAction(_ -> login());
    loginButton.setGraphic(Fx.createGraphic("login"));
    ssoButton.setOnAction(_ -> login());
    ssoButton.setGraphic(Fx.createGraphic("login"));
    importButton.setOnAction(_ -> importCertificate());
    importButton.setGraphic(Fx.createGraphic("file"));
    setVisibleAndManaged(importButton, false);
    setSingleSignOn(false);   // until the session info tells us the authentication method
    usernameField.setAutoSelect(true);
    passwordField.setOnAction(_ -> login());
    passwordField.setAutoSelect(true);
    // password needs listeners since it wouldn't work in unbound mode with character buffers
    passwordField.addViewToModelListener(() -> password = passwordField.getPassword());   // this clears the password in the component!
    passwordField.addModelToViewListener(() -> passwordField.setPassword(password));
    backendButton.setGraphic(Fx.createGraphic("edit"));
    backendButton.setOnAction(_ -> Backends.editBackends(getView(), sessionInfo.getApplicationName(), backendFromSystemPrefs, this::loadBackendConfigurations));
    backendField.setOnAction(_ -> {
      presetUserAndPassword(backendField.getValue());
      updateImportButton();   // depends on the backend's url
    });
    revealButton.setGraphic(Fx.createGraphic("view"));
    revealButton.setTooltip(new Tooltip(resources.getString("reveal password")));
    revealButton.setOnAction(_ -> {
      // show some feedback (because nothing changed visually, except perhaps the save button)
      Note infoNote = Fx.create(Note.class);
      infoNote.setType(Note.Type.STICKY);
      infoNote.setPosition(Note.Position.BOTTOM);
      infoNote.setText(passwordField.getText() == null ? resources.getString("empty password") : passwordField.getText());
      infoNote.setFadeEffect(500, 1000, 1000);
      infoNote.show(passwordField);
    });
  }


  /**
   * Presets the username and password fields from the backend configuration.<br>
   * Applies only to remote backends, since the user and password of a JDBC or JNDI backend
   * are used to connect to the database.
   * <p>
   * Otherwise, the username and password remembered in the keyring for that backend are preset,
   * unless the username was entered or provided by the session info.
   *
   * @param backendConfiguration the backend config, null if none
   */
  public void presetUserAndPassword(BackendConfiguration backendConfiguration) {
    if (isSingleSignOn()) {
      return;   // there are no user- and password fields to preset
    }
    if (backendConfiguration != null && backendConfiguration.getUrl() != null &&
        !backendConfiguration.getUrl().startsWith(Constants.BACKEND_JDBC_URL_INTRO) &&
        !backendConfiguration.getUrl().startsWith(Constants.BACKEND_JNDI_URL_INTRO) &&
        backendConfiguration.getUser() != null) {
      // copy the user and password from the backend config
      // (for jdbc/jndi the user/pw is used to connect to the database only)
      setUsername(backendConfiguration.getUser());
      setPassword(backendConfiguration.getPassword());
      keyringUsername = null;   // not from the keyring
    }
    updateLoginKeyring();
  }

  /**
   * Sets the username in the username field.
   *
   * @param username the username
   */
  public void setUsername(String username) {
    usernameField.setText(username);
  }

  /**
   * Sets the password in the password field.
   *
   * @param password the password
   */
  public void setPassword(char[] password) {
    this.password = password;
    passwordField.setPassword(password);
  }


  /**
   * Gets the inactivity timeout.
   *
   * @return the timeout in seconds, 0 if disabled (default)
   */
  public int getInactivityTimeout() {
    return inactivityTimeout;
  }

  /**
   * Sets the inactivity timeout.<br>
   * If there is no keyboard input, the application will terminate.
   * This feature is only available for simple login dialogs with the backend configuration disabled.
   *
   * @param inactivityTimeout the timeout in seconds, 0 to disable
   */
  public void setInactivityTimeout(int inactivityTimeout) {
    this.inactivityTimeout = inactivityTimeout;
  }


  @Override
  public void configure() {
    getView().addEventFilter(KeyEvent.KEY_RELEASED, event -> {
      lastActivity = System.currentTimeMillis();
      if (event.getCode() == KeyCode.ESCAPE) {
        cancel();
      }
      if (event.getCode() == KeyCode.CAPS) {
        Platform.runLater(() -> setCapsLockMessage(isCapsLock()));
      }
    });

    getView().sceneProperty().addListener(
        (_, _, newValue) -> {
          if (newValue != null) {
            newValue.windowProperty().addListener(
                (_, _, newValue1) -> {
                  if (newValue1 != null) {
                    newValue1.addEventHandler(WindowEvent.WINDOW_SHOWN, _ -> {
                      if (timeoutThread == null) {
                        timeoutThread = new TimeoutThread();
                        timeoutThread.start();
                      }
                    });
                    newValue1.addEventHandler(WindowEvent.WINDOW_HIDDEN, _ -> {
                      if (timeoutThread != null) {
                        timeoutThread.interrupt();
                      }
                    });
                  }
                });
          }
        });
  }

  /**
   * Returns whether the configured authentication method logs in interactively,
   * i.e., without the username and password fields.
   *
   * @return true if single sign-on
   */
  public boolean isSingleSignOn() {
    return credentialsProvider != null && credentialsProvider.isInteractive();
  }

  /**
   * Switches the view between the username/password fields and the single sign-on button.
   *
   * @param singleSignOn true for single sign-on
   */
  protected void setSingleSignOn(boolean singleSignOn) {
    setVisibleAndManaged(usernameLabel, !singleSignOn);
    setVisibleAndManaged(usernameField, !singleSignOn);
    setVisibleAndManaged(passwordLabel, !singleSignOn);
    setVisibleAndManaged(passwordBox, !singleSignOn);
    setVisibleAndManaged(loginButton, !singleSignOn);
    setVisibleAndManaged(ssoButton, singleSignOn);
    setVisibleAndManaged(rememberField, !singleSignOn && loginKeyring != null);
  }

  /**
   * Shows or hides a node without leaving a gap in the layout.
   *
   * @param node the node
   * @param visible true to show
   */
  private void setVisibleAndManaged(Node node, boolean visible) {
    node.setVisible(visible);
    node.setManaged(visible);
  }

  /**
   * Sets the initial focus.
   */
  @Override
  public void requestInitialFocus() {
    Platform.runLater(isSingleSignOn() ? ssoButton::requestFocus : usernameField::requestFocus);
  }

  /**
   * Sets the session info.
   *
   * @param sessionInfo the session info
   */
  @Override
  public void setSessionInfo(SessionInfo sessionInfo) {
    this.sessionInfo = sessionInfo;
    fixedBackendName = null;
    credentialsProvider = CredentialsProvider.getInstance(sessionInfo);
    setSingleSignOn(credentialsProvider.isInteractive());
    String backendInfo = sessionInfo.getProperties().getPropertyIgnoreCase(Constants.BACKEND_INFO);
    backendsEditable = false;
    if (Constants.BACKEND_INFO_USER.equals(backendInfo)) {
      backendsEditable = true;
      backendFromSystemPrefs = false;
    }
    else if (Constants.BACKEND_INFO_SYSTEM.equals(backendInfo)) {
      backendsEditable = true;
      backendFromSystemPrefs = true;
    }
    backendLabel.setVisible(backendsEditable);
    backendLabel.setManaged(backendsEditable);
    backendField.setVisible(backendsEditable);
    backendField.setManaged(backendsEditable);
    backendButton.setVisible(backendsEditable);
    backendButton.setManaged(backendsEditable);

    if (backendsEditable) {
      loadBackendConfigurations();
      updateLoginKeyring();
    }
    else if (backendInfo != null) {
      int ndx = backendInfo.indexOf(':');
      if (ndx >= 0) {
        String configName = backendInfo.substring(ndx + 1);
        fixedBackendName = configName;
        boolean systemPrefs = backendInfo.substring(0, ndx).equals(Constants.BACKEND_INFO_SYSTEM);
        BackendConfiguration backendConfiguration = BackendConfiguration.getBackendConfigurations(
            sessionInfo.getApplicationName(), systemPrefs).get(configName);
        if (backendConfiguration != null) {
          if (backendConfiguration.getUser() != null &&
              !backendConfiguration.getUrl().startsWith(Constants.BACKEND_JNDI_URL_INTRO) &&
              !backendConfiguration.getUrl().startsWith(Constants.BACKEND_JDBC_URL_INTRO)) {
            // preset user/pw if fixed backend config is remote and user set
            usernameField.setText(backendConfiguration.getUser());
            char[] backendPassword = backendConfiguration.getPassword();
            passwordField.setPassword(backendPassword);   // copies the chars
            StringHelper.blank(backendPassword);
          }
        }
        else {
          LOGGER.warning("no such backend configuration: " + configName);
        }
      }
      updateLoginKeyring();
    }
    else if (!isSingleSignOn()) {
      updateLoginKeyring();
      if (loginKeyring == null) {
        setUsername(sessionInfo.getUserName());
        setPassword(sessionInfo.getPassword());
      }
    }
    updateImportButton();
  }

  /**
   * Gets the session info.
   *
   * @return the session info
   */
  public SessionInfo getSessionInfo() {
    return sessionInfo;
  }

  /**
   * Logs in automatically.
   */
  @Override
  public void autoLogin() {
    autoLogin = true;
    loginKeyring = null;    // never remember the credentials of an autologin
    setVisibleAndManaged(rememberField, false);
    Platform.runLater(() -> {
      usernameField.setEditable(false);
      passwordField.setEditable(false);
      login();
    });
  }

  /**
   * Sets the progress.
   *
   * @param progress &le; 0 login not begun yet, &ge; 1 for completed
   */
  @Override
  public void setProgress(double progress) {
    if (progress <= 0.0 && !autoLogin) {
      progressBar.setProgress(0.0);
      loginButton.setDisable(false);
      ssoButton.setDisable(false);
      importButton.setDisable(false);
      cancelButton.setDisable(false);
      usernameField.setChangeable(true);
      passwordField.setChangeable(true);
      rememberField.setChangeable(true);
      revealButton.setDisable(false);
    }
    else {
      progressBar.setProgress(progress);
      loginButton.setDisable(true);
      ssoButton.setDisable(true);
      importButton.setDisable(true);
      cancelButton.setDisable(!isSingleSignOn());   // sso: allow to abort the browser round-trip
      usernameField.setChangeable(false);
      passwordField.setChangeable(false);
      rememberField.setChangeable(false);
      revealButton.setDisable(true);
    }
    if (progress >= 1.0) {
      storePendingCredentials();    // login succeeded
    }
    else if (progress <= 0.0) {
      clearPendingCredentials();    // login failed or not begun yet
    }
    loginPane.setVisible(determineLoginPaneVisibility(progress));
    progressBar.setVisible(determineProgressBarVisibility(progress));
  }

  /**
   * Determines whether the login pane should be visible, according to the progress.
   *
   * @param progress &le; 0 login not begun yet, &ge; 1 for completed
   * @return true if the login pane should be visible
   */
  protected boolean determineLoginPaneVisibility(double progress) {
    return progress < 1.0;
  }

  /**
   * Determines whether the progress bar should be visible, according to the progress.
   *
   * @param progress &le; 0 login not begun yet, &ge; 1 for completed
   * @return true if the progress bar should be visible
   */
  protected boolean determineProgressBarVisibility(double progress) {
    return progress > 0.0 && progress < 1.0;
  }

  /**
   * Sets the message field.
   *
   * @param message the message
   */
  @Override
  public void setMessage(String message) {
    messageLabel.setText(message);
  }


  /**
   * Returns whether login is in progress.
   *
   * @return true if currently logging in
   */
  private boolean isLoginInProgress() {
    return progressBar.getProgress() > 0.0;
  }

  /**
   * Performs the login.
   */
  @Override
  public void login() {
    if (progressBar.getProgress() <= 0.0) {
      applySelectedBackend();
      setProgress(0.01);    // login is in progress...
      if (isSingleSignOn()) {
        obtainCredentials();
      }
      else {
        sessionInfo.setUserName(usernameField.getText());
        sessionInfo.setPassword(password);
        setPendingCredentials(usernameField.getText(), password);
        ((DesktopApplication<?>) Application.getInstance()).login(getView(), sessionInfo);
      }
    }
    else {
      LOGGER.warning("login already in progress...");
    }
  }

  /**
   * Obtains the credentials from an interactive credentials provider and logs in.
   * <p>
   * The provider runs on a background thread, since it usually waits for the user to
   * authenticate at the identity provider in a browser.
   */
  private void obtainCredentials() {
    FxCredentialsPrompt prompt = new FxCredentialsPrompt(this);
    setMessage(resources.getString("signing in..."));
    runInteraction(prompt, () -> credentialsProvider.createCredentials(sessionInfo, prompt), credentials -> {
      if (credentials == null) {
        // the user canceled or the identity provider refused: let them try again
        setProgress(0.0);
        setMessage(resources.getString("sign in canceled"));
      }
      else {
        sessionInfo.setCredentials(credentials);
        ((DesktopApplication<?>) Application.getInstance()).login(getView(), sessionInfo);
      }
    }, resources.getString("sign in failed"));
  }

  /**
   * Imports a client certificate into the keyring.<br>
   * Replaces the current one, for example, if it is no longer accepted by the server.
   */
  private void importCertificate() {
    if (!isLoginInProgress() && credentialsProvider instanceof CertificateCredentialsProvider certificateProvider) {
      applySelectedBackend();
      setProgress(0.01);
      FxCredentialsPrompt prompt = new FxCredentialsPrompt(this);
      setMessage(resources.getString("importing certificate..."));
      runInteraction(prompt, () -> certificateProvider.importCertificate(sessionInfo, prompt), imported -> {
        setProgress(0.0);
        setMessage(imported ? resources.getString("certificate imported") : resources.getString("import canceled"));
      }, resources.getString("import failed"));
    }
  }

  /**
   * Runs an interaction with the user on a background thread.
   *
   * @param prompt the prompt used by the interaction
   * @param interaction the interaction
   * @param onSucceeded receives the result, invoked on the FX thread
   * @param failedMessage the message to show if the interaction failed
   * @param <T> the type of the result
   */
  private <T> void runInteraction(FxCredentialsPrompt prompt, Supplier<T> interaction, Consumer<T> onSucceeded, String failedMessage) {
    credentialsPrompt = prompt;
    Service<T> service = new Service<>() {
      @Override
      protected Task<T> createTask() {
        return new Task<>() {
          @Override
          protected T call() {
            return interaction.get();
          }
        };
      }
    };
    service.setOnSucceeded(_ -> {
      credentialsPrompt = null;
      onSucceeded.accept(service.getValue());
    });
    service.setOnFailed(_ -> {
      credentialsPrompt = null;
      Throwable t = service.getException();
      LOGGER.severe(failedMessage, t);
      setProgress(0.0);
      String message = failedMessage;
      if ((t instanceof AuthenticationException || t instanceof KeyringException) && t.getLocalizedMessage() != null) {
        message += ": " + t.getLocalizedMessage();    // tell the user why
      }
      setMessage(message);
    });
    service.start();
  }

  /**
   * Applies the selected backend to the session info.
   */
  private void applySelectedBackend() {
    if (backendsEditable) {
      BackendConfiguration backendConfiguration = backendField.getValue();
      // always start from the plain value, since the login may be retried, even with another backend
      String backendInfo = backendFromSystemPrefs ? Constants.BACKEND_INFO_SYSTEM : Constants.BACKEND_INFO_USER;
      sessionInfo.getProperties().setProperty(Constants.BACKEND_INFO,
                                              backendConfiguration == null ? backendInfo : backendInfo + ":" + backendConfiguration);
    }
  }

  /**
   * Shows the button to import a client certificate, if it is kept in the keyring.
   */
  private void updateImportButton() {
    boolean visible = false;
    if (credentialsProvider instanceof CertificateCredentialsProvider certificateProvider) {
      applySelectedBackend();
      visible = certificateProvider.isKeyringConfigured(sessionInfo);
    }
    setVisibleAndManaged(importButton, visible);
  }

  /**
   * Cancels the login and terminates the application.
   */
  private void cancel() {
    if (credentialsPrompt != null) {
      credentialsPrompt.cancel();   // stop waiting for the identity provider
    }
    Fx.getStage(getView()).hide();
  }

  /**
   * Sets the caps lock message.
   *
   * @param capsLock true if caps lock is on
   */
  private void setCapsLockMessage(boolean capsLock) {
    if (capsLock) {
      setMessage(resources.getString("CAPS LOCK!"));
    }
    else {
      setMessage(null);
    }
  }

  /**
   * Returns whether caps lock is active.
   *
   * @return true if CAPS LOCK on
   */
  private boolean isCapsLock() {
    return Platform.isFxApplicationThread() && Platform.isKeyLocked(KeyCode.CAPS).orElse(false);
  }

  /**
   * Creates the login keyring.<br>
   * Override to remember the credentials elsewhere or not at all.
   *
   * @param application the application name
   * @param backend the name of the backend configuration, null if none
   * @return the login keyring, null if the credentials are not remembered
   */
  private LoginKeyring createLoginKeyring(String application, String backend) {
    return LoginKeyringFactory.getInstance().create(Keyring.getInstance(), application, backend);
  }

  /**
   * Gets the name of the backend configuration the user logs in to.
   *
   * @return the name, null if none
   */
  private String getBackendName() {
    if (backendsEditable) {
      BackendConfiguration backendConfiguration = backendField.getValue();
      return backendConfiguration == null ? null : backendConfiguration.getName();
    }
    return fixedBackendName;
  }

  /**
   * Creates the login keyring for the current backend and presets the username and password from it.
   */
  private void updateLoginKeyring() {
    loginKeyring = autoLogin || isSingleSignOn() || sessionInfo == null ||
                   sessionInfo.getProperties().containsKey(Constants.BACKEND_AUTOLOGIN) ||
                   sessionInfo.getProperties().containsKey(RestartCredentials.RESTART_CREDENTIALS) ?
                   null : createLoginKeyring(sessionInfo.getApplicationName(), getBackendName());
    setVisibleAndManaged(rememberField, loginKeyring != null);
    if (loginKeyring != null) {
      presetFromLoginKeyring();
    }
  }

  /**
   * Presets the username and password from the login keyring.<br>
   * Applies only if the username is empty or was preset from the keyring before, i.e. for another backend.
   */
  private void presetFromLoginKeyring() {
    String currentUsername = usernameField.getText();
    if (!StringHelper.isAllWhitespace(currentUsername) && !Objects.equals(keyringUsername, currentUsername)) {
      return;   // provided by the session info, the backend configuration or entered by the user
    }
    String username = loginKeyring.loadUsername();
    if (username != null) {
      char[] keyringPassword = loginKeyring.loadPassword(username);
      setUsername(username);
      setPassword(keyringPassword);   // keeps the reference for the session info
      rememberField.setSelected(keyringPassword != null);
      keyringUsername = username;
    }
    else if (keyringUsername != null) {
      // nothing remembered for this backend: remove the preset of the other one
      setUsername(null);
      setPassword(null);
      rememberField.setSelected(false);
      keyringUsername = null;
    }
  }

  /**
   * Keeps the credentials to store in the keyring after a successful login.
   *
   * @param username the username
   * @param password the password
   */
  private void setPendingCredentials(String username, char[] password) {
    clearPendingCredentials();
    if (loginKeyring != null && !autoLogin) {
      pendingKeyring = loginKeyring;
      pendingUsername = username;
      pendingPassword = password == null ? null : password.clone();   // the session info keeps the original
      pendingRemember = rememberField.isSelected();
    }
  }

  /**
   * Stores the pending credentials in the keyring.
   */
  private void storePendingCredentials() {
    if (pendingKeyring != null) {
      pendingKeyring.store(pendingUsername, pendingPassword, pendingRemember);
    }
    clearPendingCredentials();
  }

  /**
   * Clears the pending credentials.
   */
  private void clearPendingCredentials() {
    SecretsHelper.wipe(pendingPassword);
    pendingPassword = null;
    pendingUsername = null;
    pendingKeyring = null;
  }

  /**
   * Loads the backend configurations.
   */
  private void loadBackendConfigurations() {
    backendField.getItems().setAll(BackendConfiguration.getBackendConfigurations(sessionInfo.getApplicationName(), backendFromSystemPrefs).values());
    BackendConfiguration defaultBackend = BackendConfiguration.getDefault(sessionInfo.getApplicationName(), backendFromSystemPrefs);
    if (defaultBackend != null) {
      backendField.setValue(defaultBackend);
      Platform.runLater(() -> backendField.fireEvent(new ActionEvent()));
    }
  }


  /**
   * Timeout thread.<br>
   * Closes the login dialog if no user activity for a given time.
   */
  private class TimeoutThread extends Thread {

    public TimeoutThread() {
      super("login timeout");
    }

    @Override
    public void run() {
      LOGGER.fine("{0} started", this);
      lastActivity = System.currentTimeMillis();
      while (!interrupted()) {
        try {
          sleep(1000);
          Platform.runLater(() -> {
            long now = System.currentTimeMillis();
            long inactiveSeconds = (now - lastActivity) / 1000;
            if (autoLogin || backendsEditable || isLoginInProgress()) {
              lastActivity = now;
            }
            else {
              if (inactivityTimeout > 0 && inactiveSeconds > inactivityTimeout) {
                LOGGER.info("login timed out after {0} seconds -> closed", inactiveSeconds);
                cancel();
              }
            }
          });
        }
        catch (InterruptedException e) {
          break;
        }
      }
      LOGGER.fine("{0} terminated", this);
    }
  }

}
