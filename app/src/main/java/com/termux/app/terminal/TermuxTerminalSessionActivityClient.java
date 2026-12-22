package com.termux.app.terminal;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.text.TextUtils;
import android.widget.ListView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.shared.interact.ShareUtils;
import com.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.shared.termux.interact.TextInputDialogUtils;
import com.termux.app.RepoCompatInstaller;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.shared.termux.TermuxConstants;
import com.termux.app.TermuxService;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import com.termux.shared.termux.terminal.io.BellHandler;
import com.termux.shared.logger.Logger;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.terminal.TextStyle;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Properties;

/** The {@link TerminalSessionClient} implementation that may require an {@link Activity} for its interface methods. */
public class TermuxTerminalSessionActivityClient extends TermuxTerminalSessionClientBase {

    private final TermuxActivity mActivity;

    private static final int MAX_SESSIONS = 8;

    private SoundPool mBellSoundPool;

    private int mBellSoundId;

    private static final String LOG_TAG = "TermuxTerminalSessionActivityClient";

    public TermuxTerminalSessionActivityClient(TermuxActivity activity) {
        this.mActivity = activity;
    }

    /**
     * Should be called when mActivity.onCreate() is called
     */
    public void onCreate() {
        // Set terminal fonts and colors
        checkForFontAndColors();
    }

    /**
     * Should be called when mActivity.onStart() is called
     */
    public void onStart() {
        // The service has connected, but data may have changed since we were last in the foreground.
        // Get the session stored in shared preferences stored by {@link #onStop} if its valid,
        // otherwise get the last session currently running.
        if (mActivity.getTermuxService() != null) {
            setCurrentSession(getCurrentStoredSessionOrLast());
            termuxSessionListNotifyUpdated();
        }

        // The current terminal session may have changed while being away, force
        // a refresh of the displayed terminal.
        mActivity.getTerminalView().onScreenUpdated();

        // Scan-on-display: whatever login screen is already rendered gets
        // its auth-URL check now, even if it was printed while this
        // activity was away (onTextChanged is visibility-gated, so those
        // prints never triggered a scan).
        scanCurrentSessionForAuthUrl();

        // The intent is now handled explicitly in TermuxActivity.onServiceConnected
        // and TermuxActivity.onNewIntent. We no longer process it here in onStart 
        // to avoid race conditions with session creation.
    }

    public void handleExecuteIntent(android.content.Intent intent) {
        if (intent == null) return;
        
        String cwdToCd = intent.getStringExtra("com.xyzide.execute.cwd");
        String fileToRun = intent.getStringExtra("com.xyzide.execute.file_to_run");
        String commandToRun = intent.getStringExtra("com.xyzide.execute.command");
        boolean openNewTab = intent.getBooleanExtra("com.xyzide.execute.new_tab", false);
        String tabTitle = intent.getStringExtra("com.xyzide.execute.tab_title");
        
        if (cwdToCd != null || fileToRun != null || commandToRun != null) {
            TerminalSession session = mActivity.getCurrentSession();
            if (session != null && session.getEmulator() != null) {
                // Running-agent check: when an agent TUI is already live in
                // this session, ANY text written here lands inside that TUI —
                // reopening the terminal used to type `cd "<dir>" && clear`
                // and even the agent start command into e.g. OpenCode's
                // model picker, garbling whatever the user was typing. The
                // check reads the session's live /proc process tree, so once
                // the agent exits the normal send behaviour returns by itself.
                String runningAgentId = session.getPid() > 0
                        ? CLIAgentManager.findRunningAgentIdForSessionPid(session.getPid())
                        : null;
                if (runningAgentId != null) {
                    if (openNewTab && commandToRun != null) {
                        if (mActivity.getTermuxService() != null) {
                            mActivity.getTermuxService().killAllSessionsForReplacement();
                        }
                        addNewSession(false, (tabTitle != null && !tabTitle.isEmpty()) ? tabTitle : "Assistant");
                        final String cwdExec = cwdToCd;
                        final String fileExec = fileToRun;
                        final String cmdExec = commandToRun;
                        final TerminalSession freshTab = mActivity.getCurrentSession();
                        writeWhenSessionReady(freshTab, () -> writeExecuteCommands(freshTab, cwdExec, fileExec, cmdExec));
                    } else {
                        CLIAgentManager.CLIAgent running = CLIAgentManager.findAgent(runningAgentId);
                        String targetOpenCodeSid = "opencode".equals(runningAgentId)
                                ? CLIAgentManager.extractSessionFlagArg(commandToRun) : null;
                        String attachedOpenCodeSid = "opencode".equals(runningAgentId)
                                ? CLIAgentManager.getOpenCodeAttachedSessionIdInSession(session.getPid()) : null;
                        if ("opencode".equals(runningAgentId)
                                && targetOpenCodeSid != null
                                && !targetOpenCodeSid.equals(attachedOpenCodeSid)) {
                            if (mActivity.getTermuxService() != null) {
                                mActivity.getTermuxService().killAllSessionsForReplacement();
                            }
                            addNewSession(false, "OpenCode");
                            final String cwdExec = cwdToCd;
                            final String fileExec = fileToRun;
                            final String cmdExec = commandToRun;
                            final TerminalSession linked = mActivity.getCurrentSession();
                            writeWhenSessionReady(linked, () -> writeExecuteCommands(linked, cwdExec, fileExec, cmdExec));
                            mActivity.showToast("🔗 Opened linked OpenCode session", false);
                        } else if ("opencode".equals(runningAgentId)
                                && OpenCodeLink.isServerUp()
                                && CLIAgentManager.isStandaloneOpenCodeTuiInSession(session.getPid())) {
                            mActivity.showToast("⚡ This OpenCode window is a separate session — "
                                    + "it is NOT synced with the GUI chat. Close this TUI and reopen "
                                    + "the terminal to join the shared session.",
                                    true);
                        } else {
                            mActivity.showToast("⚡ " + (running != null ? running.name : "Agent")
                                    + " is already running in this terminal — not sending commands again",
                                    true);
                        }
                    }
                } else {
                    final String cwdExec = cwdToCd;
                    final String fileExec = fileToRun;
                    final String cmdExec = commandToRun;
                    writeWhenSessionReady(session, () -> writeExecuteCommands(session, cwdExec, fileExec, cmdExec));
                }
            }
            intent.removeExtra("com.xyzide.execute.cwd"); // Consume it so it only runs once
            intent.removeExtra("com.xyzide.execute.file_to_run");
            intent.removeExtra("com.xyzide.execute.command");
            intent.removeExtra("com.xyzide.execute.new_tab");
            intent.removeExtra("com.xyzide.execute.tab_title");
        }
    }

    /**
     * Wait until {@code session} has an active shell PID and emulator, then allow PRoot login
     * bash to settle before running {@code action} (so writes are never dropped silently).
     */
    public void writeWhenSessionReady(@Nullable final TerminalSession session, @NonNull final Runnable action) {
        if (session == null) return;
        authScanHandler.post(new Runnable() {
            int retries = 0;
            @Override
            public void run() {
                if (mActivity.isFinishing()) return;
                if (session.getPid() > 0 && session.getEmulator() != null) {
                    authScanHandler.postDelayed(() -> {
                        if (!mActivity.isFinishing() && session.getPid() > 0 && session.getEmulator() != null) {
                            action.run();
                        }
                    }, 900);
                } else if (retries++ < 35) {
                    authScanHandler.postDelayed(this, 200);
                }
            }
        });
    }

    private static void writeExecuteCommands(TerminalSession session, String cwdToCd,
                                             String fileToRun, String commandToRun) {
        if (cwdToCd != null) {
            session.write(CLIAgentManager.cdWorkspaceShell(cwdToCd) + "clear\n");
        }
        if (fileToRun != null) {
            String cmd;
            if (fileToRun.endsWith(".py")) cmd = "python \"" + fileToRun + "\"";
            else if (fileToRun.endsWith(".js")) cmd = "node \"" + fileToRun + "\"";
            else if (fileToRun.endsWith(".sh")) cmd = "bash \"" + fileToRun + "\"";
            else cmd = "cat \"" + fileToRun + "\"";
            session.write(cmd + "\n");
        }
        if (commandToRun != null) {
            session.write(commandToRun + "\n");
        }
    }

    /**
     * Should be called when mActivity.onResume() is called
     */
    public void onResume() {
        // Just initialize the mBellSoundPool and load the sound, otherwise bell might not run
        // the first time bell key is pressed and play() is called, since sound may not be loaded
        // quickly enough before the call to play(). https://stackoverflow.com/questions/35435625
        loadBellSoundPool();

        // A login screen may already be sitting fully rendered when the
        // user returns to the terminal — no text change will ever fire for
        // it, so scan what is on screen right now (see the auth-scan
        // trigger notes at checkTerminalForAuthUrl).
        scanCurrentSessionForAuthUrl();
    }

    /**
     * Should be called when mActivity.onStop() is called
     */
    public void onStop() {
        // Store current session in shared preferences so that it can be restored later in
        // {@link #onStart} if needed.
        setCurrentStoredSession();
        authScanHandler.removeCallbacks(authTrailingScan);
        authTrailingScanPending = false;
        lastAuthBuffer = null;

        // Release mBellSoundPool resources, specially to prevent exceptions like the following to be thrown
        // java.util.concurrent.TimeoutException: android.media.SoundPool.finalize() timed out after 10 seconds
        // Bell is not played in background anyways
        // Related: https://stackoverflow.com/a/28708351/14686958
        releaseBellSoundPool();
    }

    /**
     * Should be called when mActivity.reloadActivityStyling() is called
     */
    public void onReloadActivityStyling() {
        // Set terminal fonts and colors
        checkForFontAndColors();
    }



    private long lastErrorCheckTime = 0;
    private long lastPopupTime = 0;
    private long lastAuthUrlCheckTime = 0;

    // Trailing auth scan: the 2s throttle below is edge-triggered — when a
    // login screen's final chunk lands INSIDE a throttle window, no scan
    // ever runs on the settled screen, because a CLI waiting at an
    // "Authorization code…" prompt produces no further output (exactly
    // the static Antigravity screen X screenshotted: no browser, no
    // toast). A throttled change therefore schedules ONE delayed re-scan.
    private final android.os.Handler authScanHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean authTrailingScanPending = false;
    private TerminalBuffer lastAuthBuffer;
    private long lastAuthScroll;
    private final Runnable authTrailingScan = new Runnable() {
        @Override
        public void run() {
            authTrailingScanPending = false;
            lastAuthUrlCheckTime = System.currentTimeMillis();
            TerminalSession current = mActivity.getCurrentSession();
            if (current != null && mActivity.isVisible()) checkTerminalForAuthUrl(current, false);
        }
    };

    @Override
    public void onTextChanged(@NonNull TerminalSession changedSession) {
        if (!mActivity.isVisible()) return;

        if (mActivity.getCurrentSession() == changedSession) {
            mActivity.getTerminalView().onScreenUpdated();

            long now = System.currentTimeMillis();
            if (now - lastErrorCheckTime > 5000) { // Check every 5s max
                lastErrorCheckTime = now;
                checkTerminalForErrors(changedSession);
            }
            if (now - lastAuthUrlCheckTime > 2000) { // Check every 2s max
                lastAuthUrlCheckTime = now;
                checkTerminalForAuthUrl(changedSession, false);
            } else if (!authTrailingScanPending) {
                // Throttled — but the settled text still gets scanned
                // once, shortly after output stops.
                authTrailingScanPending = true;
                authScanHandler.postDelayed(authTrailingScan, 2200);
            }
        }
    }

    /**
     * Scan whatever session is on screen right now for a sign-in URL.
     * Called when the terminal is (re)displayed — activity start/resume —
     * because a login screen printed earlier (or while the activity was
     * away) produces no text-change event to trigger the scan. Bypasses
     * the throttle on purpose: it IS the display event.
     */
    public void scanCurrentSessionForAuthUrl() {
        TerminalSession current = mActivity.getCurrentSession();
        if (current == null) return;
        lastAuthUrlCheckTime = System.currentTimeMillis();
        checkTerminalForAuthUrl(current, true);
    }

    /**
     * Agent CLIs print OAuth URLs and wait ("Your browser should open
     * automatically. If not: …") — in a phone terminal nothing opens by
     * itself, so scan the transcript tail and open a recognised sign-in URL
     * in the browser, once per unique URL (see AuthUrlOpener). The
     * joined-lines transcript re-joins display-wrapped lines, so a wrapped
     * OAuth URL is seen whole.
     *
     * <p>Trigger set (a phone test showed text-change alone is not
     * enough — the Antigravity login screen sat fully rendered and
     * static, and nothing fired): text changes (2s throttle + one
     * trailing re-scan), activity start/resume, and session switches —
     * i.e. every moment the user can be LOOKING at the screen. The
     * extraction itself was verified against the real emulator for
     * main-screen, alt-screen and cursor-painted renderings
     * (AuthUrlTerminalScanTest).</p>
     */
    /**
     * How much of the transcript tail the AUTO-scan looks at. This used
     * to be 12000 chars — on a real device the login URL prints into a
     * session that may already hold the workshop boot log, install
     * output and earlier TUI frames, and a hard-wrapped URL whose first
     * segment sat more than 12000 chars behind the end was severed
     * before the detector ever saw it (the JVM tests all used short
     * transcripts, so this never showed there). 60000 chars covers a
     * full scrollback of login-relevant output while staying cheap at
     * the scan's 2s throttle; the manual Sign-in button scans the FULL
     * transcript with no cut at all.
     */
    private static final int AUTH_SCAN_TAIL_CHARS = 60000;

    private void checkTerminalForAuthUrl(TerminalSession session, boolean onDisplay) {
        if (session.getEmulator() == null) return;
        TerminalBuffer buffer = session.getEmulator().getScreen();
        if (buffer == null) return;
        long scroll = buffer.getScrolledRows();
        // Cursor-painted TUIs can change any visible row. Include newly scrolled
        // rows plus overlap for login URLs split across output callbacks.
        int history = buffer.getActiveTranscriptRows();
        if (!onDisplay && buffer == lastAuthBuffer) {
            history = (int) Math.min(history, scroll - lastAuthScroll + 64);
        }
        lastAuthBuffer = buffer;
        lastAuthScroll = scroll;
        String tail = buffer.getRecentTranscriptText(history, AUTH_SCAN_TAIL_CHARS);
        if (AuthUrlOpener.findAuthUrl(tail) != null) {
            mActivity.runOnUiThread(() ->
                    AuthUrlOpener.openAuthUrlIfPresent(mActivity, tail, "agent"));
        }
    }

    /** The FULL transcript of a session's screen — no tail cut. */
    private static String fullTranscriptOf(TerminalSession session) {
        if (session == null || session.getEmulator() == null
                || session.getEmulator().getScreen() == null) return null;
        return session.getEmulator().getScreen().getTranscriptTextWithFullLinesJoined();
    }

    /**
     * The deterministic sign-in path: the user tapped the "🔐 Sign-in"
     * button in the terminal's top bar. Scans the ENTIRE transcript of
     * the current session (scrollback included, no tail cut) and opens
     * the sign-in URL when a complete one is there — independent of the
     * auto-scan's timing, throttles and visibility gates. When there is
     * no complete link, the toast says which case it is: a link that is
     * visibly still printing/incomplete, or no link on screen at all.
     */
    public void onSignInButtonClicked() {
        TerminalSession current = mActivity.getCurrentSession();
        String transcript = fullTranscriptOf(current);
        if (transcript == null || transcript.isEmpty()) {
            mActivity.showToast("No complete sign-in link on screen yet", true);
            return;
        }
        AuthUrlOpener.AuthAssessment assessment =
                AuthUrlOpener.openAuthUrlManually(mActivity, transcript, "agent");
        switch (assessment.state) {
            case COMPLETE:
                break; // openAuthUrlManually already toasted why it opened
            case PARTIAL:
                mActivity.showToast("⏳ Sign-in link is still printing / incomplete"
                        + " — wait a moment and tap 🔐 again", true);
                break;
            default:
                mActivity.showToast("No complete sign-in link on screen yet", true);
                break;
        }
    }

    private void checkTerminalForErrors(TerminalSession session) {
        android.content.SharedPreferences prefs = mActivity.getSharedPreferences("termux_preferences", android.content.Context.MODE_PRIVATE);
        boolean autoDebug = prefs.getBoolean("auto_ai_debug", false);
        if (!autoDebug) return;
        
        long now = System.currentTimeMillis();
        if (now - lastPopupTime < 30000) return;

        if (session.getEmulator() == null || session.getEmulator().getScreen() == null) return;
        
        TerminalBuffer buffer = session.getEmulator().getScreen();
        String last3000 = buffer.getRecentTranscriptText(buffer.getActiveTranscriptRows(), 3000);
        ErrorDetector.DetectedError error = ErrorDetector.detect(last3000, null);

        if (error != null) {
            String hash = String.valueOf(error.fullBlock.hashCode());
            String lastHash = prefs.getString("last_error_hash", "");
            if (!hash.equals(lastHash)) {
                prefs.edit().putString("last_error_hash", hash).apply();
                
                mActivity.runOnUiThread(() -> {
                    lastPopupTime = System.currentTimeMillis();
                    showErrorChip(error);
                });
            }
        }
    }

    private android.view.View currentErrorChip = null;

    private void showErrorChip(ErrorDetector.DetectedError error) {
        if (currentErrorChip != null) {
            android.view.ViewGroup parent = (android.view.ViewGroup) currentErrorChip.getParent();
            if (parent != null) parent.removeView(currentErrorChip);
        }

        android.view.ViewGroup overlay = mActivity.findViewById(R.id.terminal_view);
        if (overlay == null || overlay.getParent() == null) return;
        android.widget.FrameLayout container = (android.widget.FrameLayout) overlay.getParent();

        android.view.View chip = mActivity.getLayoutInflater().inflate(R.layout.error_explain_chip, container, false);
        android.widget.TextView errorLabel = chip.findViewById(R.id.error_label);
        errorLabel.setText(error.type.name().replace("_", " ") + " detected");

        chip.findViewById(R.id.btn_explain).setOnClickListener(v -> {
            container.removeView(chip);
            currentErrorChip = null;
            new ErrorExplanationSheet(mActivity, error, null).show();
        });

        chip.findViewById(R.id.btn_dismiss).setOnClickListener(v -> {
            container.removeView(chip);
            currentErrorChip = null;
        });

        container.addView(chip);
        currentErrorChip = chip;
    }

    @Override
    public void onTitleChanged(@NonNull TerminalSession updatedSession) {
        if (!mActivity.isVisible()) return;

        if (updatedSession != mActivity.getCurrentSession()) {
            // Only show toast for other sessions than the current one, since the user
            // probably consciously caused the title change to change in the current session
            // and don't want an annoying toast for that.
            mActivity.showToast(toToastTitle(updatedSession), true);
        }

        termuxSessionListNotifyUpdated();
    }

    @Override
    public void onSessionFinished(@NonNull TerminalSession finishedSession) {
        TermuxService service = mActivity.getTermuxService();

        if (service == null || service.wantsToStop()) {
            // The service wants to stop as soon as possible.
            mActivity.finishActivityIfNotFinishing();
            return;
        }

        service.releaseWakeLockIfIdle();
        int index = service.getIndexOfSession(finishedSession);

        // For plugin commands that expect the result back, we should immediately close the session
        // and send the result back instead of waiting fo the user to press enter.
        // The plugin can handle/show errors itself.
        boolean isPluginExecutionCommandWithPendingResult = false;
        TermuxSession termuxSession = service.getTermuxSession(index);
        if (termuxSession != null) {
            isPluginExecutionCommandWithPendingResult = termuxSession.getExecutionCommand().isPluginExecutionCommandWithPendingResult();
            if (isPluginExecutionCommandWithPendingResult)
                Logger.logVerbose(LOG_TAG, "The \"" + finishedSession.mSessionName + "\" session will be force finished automatically since result in pending.");
        }

        if (mActivity.isVisible() && finishedSession != mActivity.getCurrentSession()) {
            // Show toast for non-current sessions that exit.
            // Verify that session was not removed before we got told about it finishing:
            if (index >= 0)
                mActivity.showToast(toToastTitle(finishedSession) + " - exited", true);
        }

        if (mActivity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
            // On Android TV devices we need to use older behaviour because we may
            // not be able to have multiple launcher icons.
            if (service.getTermuxSessionsSize() > 1 || isPluginExecutionCommandWithPendingResult) {
                removeFinishedSession(finishedSession);
            }
        } else {
            // Once we have a separate launcher icon for the failsafe session, it
            // should be safe to auto-close session on exit code '0' or '130'.
            if (finishedSession.getExitStatus() == 0 || finishedSession.getExitStatus() == 130 || isPluginExecutionCommandWithPendingResult) {
                removeFinishedSession(finishedSession);
            }
        }
    }

    @Override
    public void onCopyTextToClipboard(@NonNull TerminalSession session, String text) {
        if (!mActivity.isVisible()) return;

        ShareUtils.copyTextToClipboard(mActivity, text);
    }

    @Override
    public void onPasteTextFromClipboard(@Nullable TerminalSession session) {
        if (!mActivity.isVisible()) return;

        String text = ShareUtils.getTextStringFromClipboardIfSet(mActivity, true);
        if (text != null)
            mActivity.getTerminalView().mEmulator.paste(text);
    }

    @Override
    public void onBell(@NonNull TerminalSession session) {
        if (!mActivity.isVisible()) return;

        switch (mActivity.getProperties().getBellBehaviour()) {
            case TermuxPropertyConstants.IVALUE_BELL_BEHAVIOUR_VIBRATE:
                BellHandler.getInstance(mActivity).doBell();
                break;
            case TermuxPropertyConstants.IVALUE_BELL_BEHAVIOUR_BEEP:
                loadBellSoundPool();
                if (mBellSoundPool != null)
                    mBellSoundPool.play(mBellSoundId, 1.f, 1.f, 1, 0, 1.f);
                break;
            case TermuxPropertyConstants.IVALUE_BELL_BEHAVIOUR_IGNORE:
                // Ignore the bell character.
                break;
        }
    }

    @Override
    public void onColorsChanged(@NonNull TerminalSession changedSession) {
        if (mActivity.getCurrentSession() == changedSession)
            updateBackgroundColor();
    }

    @Override
    public void onTerminalCursorStateChange(boolean enabled) {
        // Do not start cursor blinking thread if activity is not visible
        if (enabled && !mActivity.isVisible()) {
            Logger.logVerbose(LOG_TAG, "Ignoring call to start cursor blinking since activity is not visible");
            return;
        }

        // If cursor is to enabled now, then start cursor blinking if blinking is enabled
        // otherwise stop cursor blinking
        mActivity.getTerminalView().setTerminalCursorBlinkerState(enabled, false);
    }

    @Override
    public void setTerminalShellPid(@NonNull TerminalSession terminalSession, int pid) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;
        
        TermuxSession termuxSession = service.getTermuxSessionForTerminalSession(terminalSession);
        if (termuxSession != null)
            termuxSession.getExecutionCommand().mPid = pid;
    }


    /**
     * Should be called when mActivity.onResetTerminalSession() is called
     */
    public void onResetTerminalSession() {
        // Ensure blinker starts again after reset if cursor blinking was disabled before reset like
        // with "tput civis" which would have called onTerminalCursorStateChange()
        mActivity.getTerminalView().setTerminalCursorBlinkerState(true, true);
    }



    @Override
    public Integer getTerminalCursorStyle() {
        return mActivity.getProperties().getTerminalCursorStyle();
    }



    /** Load mBellSoundPool */
    private synchronized void loadBellSoundPool() {
        if (mBellSoundPool == null) {
            mBellSoundPool = new SoundPool.Builder().setMaxStreams(1).setAudioAttributes(
                new AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build()).build();

            try {
                mBellSoundId = mBellSoundPool.load(mActivity, com.termux.shared.R.raw.bell, 1);
            } catch (Exception e){
                // Catch java.lang.RuntimeException: Unable to resume activity {com.termux/com.termux.app.TermuxActivity}: android.content.res.Resources$NotFoundException: File res/raw/bell.ogg from drawable resource ID
                Logger.logStackTraceWithMessage(LOG_TAG, "Failed to load bell sound pool", e);
            }
        }
    }

    /** Release mBellSoundPool resources */
    private synchronized void releaseBellSoundPool() {
        if (mBellSoundPool != null) {
            mBellSoundPool.release();
            mBellSoundPool = null;
        }
    }



    /** Try switching to session. */
    public void setCurrentSession(TerminalSession session) {
        if (session == null) return;

        if (mActivity.getTerminalView().attachSession(session)) {
            // notify about switched session if not already displaying the session
            notifyOfSessionChange();
        }

        // Switching to a session displays whatever is already on its
        // screen — including a login screen printed earlier, which never
        // got an auth scan (text changes only scan the CURRENT session).
        lastAuthUrlCheckTime = System.currentTimeMillis();
        checkTerminalForAuthUrl(session, true);

        // We call the following even when the session is already being displayed since config may
        // be stale, like current session not selected or scrolled to.
        checkAndScrollToSession(session);
        updateBackgroundColor();
    }

    void notifyOfSessionChange() {
        if (!mActivity.isVisible()) return;

        if (!mActivity.getProperties().areTerminalSessionChangeToastsDisabled()) {
            TerminalSession session = mActivity.getCurrentSession();
            mActivity.showToast(toToastTitle(session), false);
        }
    }

    public void switchToSession(boolean forward) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        TerminalSession currentTerminalSession = mActivity.getCurrentSession();
        int index = service.getIndexOfSession(currentTerminalSession);
        int size = service.getTermuxSessionsSize();
        if (forward) {
            if (++index >= size) index = 0;
        } else {
            if (--index < 0) index = size - 1;
        }

        TermuxSession termuxSession = service.getTermuxSession(index);
        if (termuxSession != null)
            setCurrentSession(termuxSession.getTerminalSession());
    }

    public void switchToSession(int index) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        TermuxSession termuxSession = service.getTermuxSession(index);
        if (termuxSession != null)
            setCurrentSession(termuxSession.getTerminalSession());
    }

    @SuppressLint("InflateParams")
    public void renameSession(final TerminalSession sessionToRename) {
        if (sessionToRename == null) return;

        TextInputDialogUtils.textInput(mActivity, R.string.title_rename_session, sessionToRename.mSessionName, R.string.action_rename_session_confirm, text -> {
            renameSession(sessionToRename, text);
            termuxSessionListNotifyUpdated();
        }, -1, null, -1, null, null);
    }

    private void renameSession(TerminalSession sessionToRename, String text) {
        if (sessionToRename == null) return;
        sessionToRename.mSessionName = text;
        TermuxService service = mActivity.getTermuxService();
        if (service != null) {
            TermuxSession termuxSession = service.getTermuxSessionForTerminalSession(sessionToRename);
            if (termuxSession != null)
                termuxSession.getExecutionCommand().shellName = text;
        }
    }

    public void addNewSession(boolean isFailSafe, String sessionName) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        if (service.getTermuxSessionsSize() >= MAX_SESSIONS) {
            new AlertDialog.Builder(mActivity).setTitle(R.string.title_max_terminals_reached).setMessage(R.string.msg_max_terminals_reached)
                .setPositiveButton(android.R.string.ok, null).show();
        } else {
            TerminalSession currentSession = mActivity.getCurrentSession();

            String workingDirectory;
            if (currentSession == null) {
                android.content.Intent intent = mActivity.getIntent();
                workingDirectory = intent != null ? intent.getStringExtra("com.xyzide.execute.cwd") : null;
                if (workingDirectory == null) {
                    workingDirectory = mActivity.getProperties().getDefaultWorkingDirectory();
                }
            } else {
                workingDirectory = currentSession.getCwd();
            }

            String executablePath = null;
            String[] arguments = null;

            if (!isFailSafe) {
                // The boot script below may pkg-install proot-distro; repo .debs
                // need the translation layer first (see RepoCompatInstaller).
                RepoCompatInstaller.ensureInstalled();
                executablePath = TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/bin/bash";
                String distro = mActivity.getSharedPreferences("ZeroCodePrefs", android.content.Context.MODE_PRIVATE)
                    .getString("workshop_distro", "ubuntu");
                if (!distro.matches("[a-z][a-z0-9_.-]*")) distro = "ubuntu";
                CLIAgentManager.ensureGuestShellProfile(distro);
                String bootScript = "export TERMUX_PKG_NO_MIRROR_SELECT=1; " +
                    "if ! command -v proot-distro &> /dev/null; then " +
                    "echo -e '\\e[1;32m[Xyz.IDE] Installing Ubuntu CLI Workshop Environment...\\e[0m'; " +
                    "pkg update -y && pkg install -y ncurses ncurses-utils proot-distro; " +
                    "fi; " +
                    "if [ ! -d \"$PREFIX/var/lib/proot-distro/installed-rootfs/" + distro + "\" ] && [ ! -d \"$PREFIX/var/lib/proot-distro/containers/" + distro + "/rootfs\" ]; then " +
                    "echo -e '\\e[1;34m[Xyz.IDE] Downloading " + distro + " Rootfs (This may take a few minutes)...\\e[0m'; " +
                    "proot-distro install " + distro + "; " +
                    "fi; " +
                    "for _rf in \"$PREFIX/var/lib/proot-distro/containers/" + distro + "/rootfs\" \"$PREFIX/var/lib/proot-distro/installed-rootfs/" + distro + "\"; do " +
                    "[ -d \"$_rf/etc\" ] || continue; " +
                    "[ -f \"$_rf/etc/profile.d/xyzide.sh\" ] || { mkdir -p \"$_rf/etc/profile.d\" \"$_rf/root\"; printf '%s\\n' "
                    + CLIAgentManager.singleQuote(CLIAgentManager.buildGuestShellProfileSnippet())
                    + " > \"$_rf/etc/profile.d/xyzide.sh\"; cat \"$_rf/etc/profile.d/xyzide.sh\" >> \"$_rf/etc/bash.bashrc\"; cat \"$_rf/etc/profile.d/xyzide.sh\" >> \"$_rf/root/.bashrc\"; }; " +
                    "done; " +
                    "echo -e '\\e[1;32m[Xyz.IDE] Starting " + distro + " CLI Workshop...\\e[0m'; " +
                    "mkdir -p " + CLIAgentManager.singleQuote(TermuxConstants.TERMUX_HOME_DIR_PATH) + " 2>/dev/null || true; " +
                    "proot-distro login " + distro + " --bind "
                    + CLIAgentManager.singleQuote(TermuxConstants.TERMUX_HOME_DIR_PATH + ":" + TermuxConstants.TERMUX_HOME_DIR_PATH)
                    + " || { echo -e '\\e[1;31m[Xyz.IDE] Failed to start " + distro + ". Dropping to bash...\\e[0m'; bash; }";
                arguments = new String[]{"-c", bootScript};
            }

            TermuxSession newTermuxSession = service.createTermuxSession(executablePath, arguments, null, workingDirectory, isFailSafe, sessionName);
            if (newTermuxSession == null) return;

            TerminalSession newTerminalSession = newTermuxSession.getTerminalSession();
            setCurrentSession(newTerminalSession);

            mActivity.getDrawer().closeDrawers();
        }
    }

    public void setCurrentStoredSession() {
        TerminalSession currentSession = mActivity.getCurrentSession();
        if (currentSession != null)
            mActivity.getPreferences().setCurrentSession(currentSession.mHandle);
        else
            mActivity.getPreferences().setCurrentSession(null);
    }

    /** The current session as stored or the last one if that does not exist. */
    public TerminalSession getCurrentStoredSessionOrLast() {
        TerminalSession stored = getCurrentStoredSession();

        if (stored != null) {
            // If a stored session is in the list of currently running sessions, then return it
            return stored;
        } else {
            // Else return the last session currently running
            TermuxService service = mActivity.getTermuxService();
            if (service == null) return null;

            TermuxSession termuxSession = service.getLastTermuxSession();
            if (termuxSession != null)
                return termuxSession.getTerminalSession();
            else
                return null;
        }
    }

    private TerminalSession getCurrentStoredSession() {
        String sessionHandle = mActivity.getPreferences().getCurrentSession();

        // If no session is stored in shared preferences
        if (sessionHandle == null)
            return null;

        // Check if the session handle found matches one of the currently running sessions
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return null;

        return service.getTerminalSessionForHandle(sessionHandle);
    }

    public void removeFinishedSession(TerminalSession finishedSession) {
        // Return pressed with finished session - remove it.
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        int index = service.removeTermuxSession(finishedSession);

        int size = service.getTermuxSessionsSize();
        if (size == 0) {
            // There are no sessions to show, so finish the activity.
            mActivity.finishActivityIfNotFinishing();
        } else {
            if (index >= size) {
                index = size - 1;
            }
            TermuxSession termuxSession = service.getTermuxSession(index);
            if (termuxSession != null)
                setCurrentSession(termuxSession.getTerminalSession());
        }
    }

    public void termuxSessionListNotifyUpdated() {
        mActivity.termuxSessionListNotifyUpdated();
    }

    public void checkAndScrollToSession(TerminalSession session) {
        if (!mActivity.isVisible()) return;
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        final int indexOfSession = service.getIndexOfSession(session);
        if (indexOfSession < 0) return;
        // final ListView termuxSessionsListView = mActivity.findViewById(R.id.terminal_sessions_list);
        // if (termuxSessionsListView == null) return;

        // termuxSessionsListView.setItemChecked(indexOfSession, true);
        // Delay is necessary otherwise sometimes scroll to newly added session does not happen
        // termuxSessionsListView.postDelayed(() -> termuxSessionsListView.smoothScrollToPosition(indexOfSession), 1000);

    }


    String toToastTitle(TerminalSession session) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return null;

        final int indexOfSession = service.getIndexOfSession(session);
        if (indexOfSession < 0) return null;
        StringBuilder toastTitle = new StringBuilder("[" + (indexOfSession + 1) + "]");
        if (!TextUtils.isEmpty(session.mSessionName)) {
            toastTitle.append(" ").append(session.mSessionName);
        }
        String title = session.getTitle();
        if (!TextUtils.isEmpty(title)) {
            // Space to "[${NR}] or newline after session name:
            toastTitle.append(session.mSessionName == null ? " " : "\n");
            toastTitle.append(title);
        }
        return toastTitle.toString();
    }


    public void checkForFontAndColors() {
        try {
            File colorsFile = TermuxConstants.TERMUX_COLOR_PROPERTIES_FILE;
            File fontFile = TermuxConstants.TERMUX_FONT_FILE;

            final Properties props = new Properties();
            if (colorsFile.isFile()) {
                try (InputStream in = new FileInputStream(colorsFile)) {
                    props.load(in);
                }
            }

            TerminalColors.COLOR_SCHEME.updateWith(props);
            TerminalSession session = mActivity.getCurrentSession();
            if (session != null && session.getEmulator() != null) {
                session.getEmulator().mColors.reset();
            }
            updateBackgroundColor();

            final Typeface newTypeface = (fontFile.exists() && fontFile.length() > 0) ? Typeface.createFromFile(fontFile) : Typeface.MONOSPACE;
            mActivity.getTerminalView().setTypeface(newTypeface);
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Error in checkForFontAndColors()", e);
        }
    }

    public void updateBackgroundColor() {
        if (!mActivity.isVisible()) return;
        TerminalSession session = mActivity.getCurrentSession();
        if (session != null && session.getEmulator() != null) {
            mActivity.getWindow().getDecorView().setBackgroundColor(session.getEmulator().mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND]);
        }
    }

}
