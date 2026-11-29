package com.termux.app.terminal;

import android.content.Context;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Spinner;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.shared.termux.TermuxConstants;
import com.termux.terminal.TerminalSession;

import java.io.File;

public class AIChatManager {
    private final TermuxActivity activity;
    private final CLIAgentManager cliAgentManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final java.util.List<FileObserver> registryObservers = new java.util.ArrayList<>();
    private final Runnable refreshRunnable = this::refreshAgentSpinner;
    private boolean hasLaunchedInitialAgent = false;

    /**
     * agentId -> when its install command was last sent to a terminal session.
     * An install command is sent ONCE: never for an already-installed agent,
     * and never re-sent while a previous send is still fresh (install running
     * or terminal already open with it). After the window a manual retry is
     * allowed again (the earlier install may have failed).
     */
    private static final java.util.Map<String, Long> INSTALL_SENT_AT = new java.util.HashMap<>();
    private static final long INSTALL_RESEND_WINDOW_MS = 20 * 60 * 1000L;

    private Spinner providerSpinner;
    private java.util.List<CLIAgentManager.CLIAgent> enabledAgents = new java.util.ArrayList<>();
    private boolean suppressSpinnerCallback = false;
    private boolean assistantMode = false;
    private String[] currentSpinnerSignature = new String[0];

    public AIChatManager(TermuxActivity activity) {
        this.activity = activity;
        this.cliAgentManager = new CLIAgentManager(activity);
        
        providerSpinner = activity.findViewById(R.id.chat_provider_spinner);
        if (activity.getIntent() != null
                && (activity.getIntent().hasExtra("com.xyzide.execute.command")
                || "com.xyzide.app.INSTALL_AGENT".equals(activity.getIntent().getAction()))) {
            // An explicit launch or install command is queued; skip auto-launching default coding agent.
            hasLaunchedInitialAgent = true;
            assistantMode = activity.getIntent().getBooleanExtra("com.xyzide.execute.is_assistant", false);
        }
        
        if (providerSpinner != null) {
            providerSpinner.setVisibility(View.VISIBLE);
            refreshAgentSpinner(false);
            startCustomAgentsObservers();
            syncInstalledAgentsAsync();

            providerSpinner.setOnTouchListener((v, event) -> {
                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    refreshAgentSpinner();
                }
                return false;
            });

            providerSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                    if (suppressSpinnerCallback) return;
                    if (position < 0 || position >= enabledAgents.size()) return;
                    CLIAgentManager.CLIAgent agent = enabledAgents.get(position);
                    
                    if (!hasLaunchedInitialAgent) {
                        cliAgentManager.setSelectedAgent(agent.id);
                        hasLaunchedInitialAgent = true;
                        launchAgent(agent, true);
                    } else if (!agent.id.equals(cliAgentManager.getSelectedAgent().id)) {
                        cliAgentManager.setSelectedAgent(agent.id);
                        launchAgent(agent, false);
                    }
                }
                @Override
                public void onNothingSelected(AdapterView<?> parent) {}
            });
        }
    }

    @SuppressWarnings("deprecation")
    private void startCustomAgentsObservers() {
        CLIAgentManager.ensureSharedRegistryDirExists();
        java.util.Set<String> watchedDirs = new java.util.HashSet<>();
        for (File candidate : CLIAgentManager.getCandidateCustomAgentFiles()) {
            File dir = candidate.getParentFile();
            if (dir == null || !dir.isDirectory()) continue;
            String path = dir.getAbsolutePath();
            if (!watchedDirs.add(path)) continue;
            int mask = FileObserver.CREATE | FileObserver.CLOSE_WRITE
                    | FileObserver.MOVED_TO | FileObserver.MODIFY | FileObserver.DELETE;
            FileObserver observer = new FileObserver(path, mask) {
                @Override
                public void onEvent(int event, String relPath) {
                    if (relPath != null && !"custom_agents.json".equals(relPath)) return;
                    mainHandler.removeCallbacks(refreshRunnable);
                    mainHandler.postDelayed(refreshRunnable, 150);
                }
            };
            try {
                observer.startWatching();
                registryObservers.add(observer);
            } catch (Exception ignored) {
            }
        }
    }

    private void syncInstalledAgentsAsync() {
        new Thread(() -> {
            try {
                cliAgentManager.getAgentStatuses();
                mainHandler.post(() -> refreshAgentSpinner(true));
            } catch (Exception ignored) {
            }
        }, "ai-agent-sync").start();
    }

    /** Stop filesystem watchers when TermuxActivity is destroyed. */
    public void destroy() {
        mainHandler.removeCallbacks(refreshRunnable);
        for (FileObserver observer : registryObservers) {
            try {
                observer.stopWatching();
            } catch (Exception ignored) {
            }
        }
        registryObservers.clear();
    }

    public void setAssistantMode(boolean enabled) {
        this.assistantMode = enabled;
        if (providerSpinner != null) {
            providerSpinner.setVisibility(enabled ? View.GONE : View.VISIBLE);
        }
    }

    /** Reload the terminal agent spinner so agents registered by another CLI agent appear right away. */
    public void refreshAgentSpinner() {
        refreshAgentSpinner(true);
    }

    private void refreshAgentSpinner(boolean preserveSelectionOnly) {
        if (providerSpinner == null) return;
        providerSpinner.setVisibility(assistantMode ? View.GONE : View.VISIBLE);
        java.util.List<CLIAgentManager.CLIAgent> nextEnabled = new java.util.ArrayList<>();
        for (CLIAgentManager.CLIAgent agent : cliAgentManager.getAllAgents()) {
            if (cliAgentManager.isAgentEnabled(agent.id)) {
                nextEnabled.add(agent);
            }
        }
        String[] sig = new String[nextEnabled.size()];
        for (int i = 0; i < nextEnabled.size(); i++) {
            sig[i] = nextEnabled.get(i).id + ":" + nextEnabled.get(i).name;
        }
        if (preserveSelectionOnly && java.util.Arrays.equals(sig, currentSpinnerSignature)) {
            return;
        }
        currentSpinnerSignature = sig;
        enabledAgents = nextEnabled;

        if (enabledAgents.isEmpty()) {
            suppressSpinnerCallback = true;
            try {
                ArrayAdapter<String> emptyAdapter = new ArrayAdapter<>(
                        activity, R.layout.spinner_item_white, new String[]{"No Agent (Shell)"});
                emptyAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item_white);
                providerSpinner.setAdapter(emptyAdapter);
                providerSpinner.setSelection(0, false);
            } finally {
                suppressSpinnerCallback = false;
            }
            return;
        }

        String[] providers = new String[enabledAgents.size()];
        String[] providerIds = new String[enabledAgents.size()];
        for (int i = 0; i < enabledAgents.size(); i++) {
            providers[i] = enabledAgents.get(i).name;
            providerIds[i] = enabledAgents.get(i).id;
        }

        if (preserveSelectionOnly) suppressSpinnerCallback = true;
        try {
            ArrayAdapter<String> spinAdapter = new ArrayAdapter<>(activity, R.layout.spinner_item_white, providers);
            spinAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item_white);
            providerSpinner.setAdapter(spinAdapter);

            String selectedId = cliAgentManager.getSelectedAgent().id;
            boolean foundSelection = false;
            for (int i = 0; i < providerIds.length; i++) {
                if (providerIds[i].equals(selectedId)) {
                    providerSpinner.setSelection(i, false);
                    foundSelection = true;
                    break;
                }
            }
            if (!foundSelection) {
                providerSpinner.setSelection(0, false);
                cliAgentManager.setSelectedAgent(providerIds[0]);
            }
        } finally {
            suppressSpinnerCallback = false;
        }
    }

    private void launchAgent(CLIAgentManager.CLIAgent agent, boolean isInitial) {
        Handler handler = new Handler(Looper.getMainLooper());
        handler.post(new Runnable() {
            int retries = 0;
            @Override
            public void run() {
                TerminalSession currentSession = activity.getCurrentSession();
                if (currentSession != null) {
                    String workspace = activity.getSharedPreferences("ZeroCodePrefs", Context.MODE_PRIVATE)
                            .getString("workspace_path", TermuxConstants.TERMUX_HOME_DIR_PATH);
                    String cmd = cliAgentManager.buildLaunchCommand(agent, "", workspace);
                    
                    if (isInitial) {
                        // Running-agent check: on activity recreation /
                        // terminal reopen this "initial" launch fires again
                        // while the agent's TUI is still live in the session —
                        // typing the start command would land inside that TUI.
                        // The check reads live /proc state, so a dead agent
                        // (no process) still starts normally.
                        String runningId = currentSession.getPid() > 0
                                ? CLIAgentManager.findRunningAgentIdForSessionPid(currentSession.getPid())
                                : null;
                        if (runningId == null) {
                            currentSession.write("clear && " + cmd + "\r\n");
                        }
                    } else {
                        // Create a NEW session for the new agent
                        activity.getTermuxTerminalSessionClient().addNewSession(false, agent.name);
                        
                        // Wait for the new session to become active
                        handler.postDelayed(new Runnable() {
                            int checkRetries = 0;
                            @Override
                            public void run() {
                                TerminalSession newSession = activity.getCurrentSession();
                                if (newSession != null && newSession != currentSession) {
                                    // Kill the old session completely
                                    int pid = currentSession.getPid();
                                    currentSession.finishIfRunning();
                                    if (pid > 0) {
                                        try {
                                            Runtime.getRuntime().exec("kill -9 " + pid);
                                        } catch (Exception e) {}
                                    }
                                    activity.getTermuxTerminalSessionClient().removeFinishedSession(currentSession);
                                    
                                    // Run command in new session
                                    newSession.write("clear && " + cmd + "\r\n");
                                } else if (checkRetries < 20) {
                                    checkRetries++;
                                    handler.postDelayed(this, 100);
                                } else {
                                    // Fallback: kill current foreground and run —
                                    // but NEVER inject ^C/^D + a start command
                                    // into a session where an agent TUI is live;
                                    // that is exactly the reopen garbling bug.
                                    String runningId = currentSession.getPid() > 0
                                            ? CLIAgentManager.findRunningAgentIdForSessionPid(currentSession.getPid())
                                            : null;
                                    if (runningId == null) {
                                        currentSession.write("\003\004");
                                        currentSession.write("clear && " + cmd + "\r\n");
                                    }
                                }
                            }
                        }, 100);
                    }
                } else if (retries < 20) {
                    // Wait up to 2 seconds for terminal session to be created
                    retries++;
                    handler.postDelayed(this, 100);
                }
            }
        });
    }
    public void installAgent(String agentId) {
        CLIAgentManager.CLIAgent agent = cliAgentManager.findAgentById(agentId);
        if (agent == null || agent.installCommand == null || agent.installCommand.isEmpty()) {
            return;
        }
        // Short 5s debounce to prevent accidental double-taps, never locking retries out.
        long now = System.currentTimeMillis();
        synchronized (INSTALL_SENT_AT) {
            Long last = INSTALL_SENT_AT.get(agentId);
            if (last != null && now - last < 5000L) {
                return;
            }
            INSTALL_SENT_AT.put(agentId, now);
        }
        com.termux.app.RepoCompatInstaller.ensureInstalled();
        cliAgentManager.setAgentEnabled(agent.id, true);
        cliAgentManager.invalidateInstallCache();
        refreshAgentSpinner();

        Handler handler = new Handler(Looper.getMainLooper());
        String installCmd = cliAgentManager.buildInstallCommand(agent);
        handler.post(new Runnable() {
            int serviceWait = 0;
            @Override
            public void run() {
                if (activity.getTermuxService() == null) {
                    if (serviceWait++ < 25) {
                        handler.postDelayed(this, 200);
                    }
                    return;
                }
                TerminalSession prev = activity.getCurrentSession();
                activity.getTermuxTerminalSessionClient().addNewSession(false, "Install " + agent.name);
                handler.postDelayed(new Runnable() {
                    int retries = 0;
                    @Override
                    public void run() {
                        TerminalSession s = activity.getCurrentSession();
                        if (s != null && s != prev && s.getEmulator() != null) {
                            // Wait slightly longer on fresh PRoot login so bash prompt settles before writing.
                            handler.postDelayed(() -> s.write(
                                    "clear && " + installCmd
                                            + " && echo '' && echo '[Xyz.IDE] " + agent.name + " installed!'"
                                            + " || echo '[Xyz.IDE] Install failed — check errors above.'\r\n"),
                                    900);
                        } else if (retries < 25) {
                            retries++;
                            handler.postDelayed(this, 200);
                        } else if (s != null) {
                            s.write("clear && " + installCmd + "\r\n");
                        }
                    }
                }, 250);
            }
        });
    }

    /**
     * Handle a captured child-app crash by copying a ready-to-paste fix prompt and
     * sending it straight into an active agent TUI (or printing the crash header in shell).
     */
    public void handleCrashFixRequest(String crashPackage, String workspacePath) {
        String prompt = com.termux.app.build.DebugCrashReporterConfig.buildCrashFixPrompt(crashPackage);
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Fix Crash Prompt", prompt));
            }
        } catch (Exception ignored) {
        }

        Handler handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(() -> {
            TerminalSession session = activity.getCurrentSession();
            if (session == null) return;
            String runningId = session.getPid() > 0
                    ? CLIAgentManager.findRunningAgentIdForSessionPid(session.getPid())
                    : null;
            if (runningId != null) {
                session.write(prompt + "\r");
            } else {
                android.widget.Toast.makeText(
                        activity,
                        "Saved CRASH_REPORT.md — prompt copied to clipboard!",
                        android.widget.Toast.LENGTH_LONG).show();
            }
        }, 700);
    }
}
