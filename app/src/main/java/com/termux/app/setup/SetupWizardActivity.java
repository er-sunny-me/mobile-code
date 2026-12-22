package com.termux.app.setup;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;
import com.termux.app.RepoCompatInstaller;
import com.termux.app.TermuxInstaller;
import com.termux.app.terminal.CLIAgentManager;
import com.termux.shared.termux.TermuxConstants;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * First-run setup wizard. On the very first app open it downloads and sets up everything
 * coding agents need, with visible per-step progress:
 *
 * <ol>
 *   <li>Storage access (workspaces live on shared storage),</li>
 *   <li>Termux base system (bootstrap),</li>
 *   <li>Linux system — Ubuntu (bundled in the APK), Debian or Alpine,</li>
 *   <li>Coding agents — agy, opencode, grok, kiro from the APK bundle when present,
 *       the rest (npm-based) via their normal installers.</li>
 * </ol>
 *
 * <p>Every step degrades to its network installer when the bundle is absent, so lean builds
 * without {@code assets/workshop} work exactly like before — just slower.</p>
 */
public class SetupWizardActivity extends AppCompatActivity {

    private static final String PREFS = "ZeroCodePrefs";
    private static final String KEY_SETUP_DONE = "setup_completed";

    private static final String STEP_STORAGE = "storage";
    private static final String STEP_BOOTSTRAP = "bootstrap";
    private static final String STEP_DISTRO = "distro";
    private static final String STEP_AGENTS = "agents";
    private static final String STEP_ASSISTANTS = "assistants";

    private final List<SetupStep> steps = new ArrayList<>();
    private SetupStepAdapter adapter;
    private SetupAgentAdapter agentAdapter;
    private SetupAgentAdapter assistantAdapter;
    private CLIAgentManager cliManager;
    private com.termux.app.assistant.PersonalAssistantManager assistantManager;
    private TextView logView;
    private ScrollView logScroll;
    private TextView tvLogToggle;
    private TextView btnStart;
    private TextView btnSkip;
    private TextView tvDistroDetail;
    private TextView tvLinuxSelectedBadge, tvLinuxChevron;
    private TextView tvCodingSelectedBadge, tvCodingChevron;
    private TextView tvAssistantSelectedBadge, tvAssistantChevron;
    private View panelLinuxOptions, panelCodingOptions, panelAssistantOptions;
    private View distroUbuntu;
    private View distroDebian;
    private View distroAlpine;
    private View distroArch;

    private String selectedDistro = "ubuntu";
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private volatile Process currentProcess;
    private volatile CountDownLatch storageLatch;
    private volatile boolean waitingForStorage;

    private final StringBuilder logBuffer = new StringBuilder();

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_setup_wizard);

        selectedDistro = CLIAgentManager.getWorkshopDistro(this);
        cliManager = new CLIAgentManager(this);
        assistantManager = new com.termux.app.assistant.PersonalAssistantManager(this);

        RecyclerView recyclerView = findViewById(R.id.recycler_setup_steps);
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        adapter = new SetupStepAdapter();
        recyclerView.setAdapter(adapter);

        tvLinuxSelectedBadge = findViewById(R.id.tv_linux_selected_badge);
        tvLinuxChevron = findViewById(R.id.tv_linux_chevron);
        tvCodingSelectedBadge = findViewById(R.id.tv_coding_selected_badge);
        tvCodingChevron = findViewById(R.id.tv_coding_chevron);
        tvAssistantSelectedBadge = findViewById(R.id.tv_assistant_selected_badge);
        tvAssistantChevron = findViewById(R.id.tv_assistant_chevron);

        panelLinuxOptions = findViewById(R.id.panel_linux_options);
        panelCodingOptions = findViewById(R.id.panel_coding_options);
        panelAssistantOptions = findViewById(R.id.panel_assistant_options);

        wireCollapsibleCard(R.id.card_setup_linux_header, panelLinuxOptions, tvLinuxChevron);
        wireCollapsibleCard(R.id.card_setup_coding_header, panelCodingOptions, tvCodingChevron);
        wireCollapsibleCard(R.id.card_setup_assistant_header, panelAssistantOptions, tvAssistantChevron);

        // Coding-agent picker: unchecked by default; user picks what to install.
        RecyclerView agentList = findViewById(R.id.recycler_setup_agents);
        agentList.setLayoutManager(new LinearLayoutManager(this));
        agentAdapter = new SetupAgentAdapter((agent, checked) -> {
            cliManager.setAgentEnabled(agent.id, checked);
            updateSelectionSummaryBadges();
            appendLog(agent.name + (checked ? " selected." : " deselected."));
        });
        agentList.setAdapter(agentAdapter);
        buildAgentRows();

        // Personal AI Assistant picker: same card & checklist UI, unchecked by default.
        RecyclerView assistantList = findViewById(R.id.recycler_setup_assistants);
        assistantList.setLayoutManager(new LinearLayoutManager(this));
        assistantAdapter = new SetupAgentAdapter((agent, checked) -> {
            updateSelectionSummaryBadges();
            appendLog(agent.name + (checked ? " selected." : " deselected."));
        });
        assistantList.setAdapter(assistantAdapter);
        buildAssistantRows();
        updateSelectionSummaryBadges();

        logView = findViewById(R.id.tv_setup_log);
        logScroll = findViewById(R.id.scroll_setup_log);
        tvLogToggle = findViewById(R.id.tv_setup_log_toggle);
        View logHeader = findViewById(R.id.setup_log_header);
        if (logHeader != null && logScroll != null) {
            logHeader.setOnClickListener(v -> {
                boolean opening = logScroll.getVisibility() != View.VISIBLE;
                logScroll.setVisibility(opening ? View.VISIBLE : View.GONE);
                if (tvLogToggle != null) {
                    tvLogToggle.setText(opening ? "Setup log  ▾" : "Setup log  ▸");
                }
            });
        }
        btnStart = findViewById(R.id.btn_setup_start);
        btnSkip = findViewById(R.id.btn_setup_skip);
        tvDistroDetail = findViewById(R.id.tv_distro_detail);
        distroUbuntu = findViewById(R.id.distro_ubuntu);
        distroDebian = findViewById(R.id.distro_debian);
        distroAlpine = findViewById(R.id.distro_alpine);
        distroArch = findViewById(R.id.distro_arch);

        findViewById(R.id.btn_copy_log).setOnClickListener(v -> {
            try {
                android.content.ClipboardManager clipboard =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                String text = logBuffer.toString();
                if (text.trim().isEmpty()) text = "(log is empty)";
                clipboard.setPrimaryClip(
                        android.content.ClipData.newPlainText("Xyz.IDE setup log", text));
                Toast.makeText(this, "Setup log copied — paste it anywhere.", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "Copy failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });

        steps.add(new SetupStep(STEP_STORAGE, "Storage access",
                "Read & write workspace files on device storage."));
        steps.add(new SetupStep(STEP_BOOTSTRAP, "Termux base system",
                "Core shell, pkg manager & tools."));
        steps.add(new SetupStep(STEP_DISTRO, "Linux system",
                "Ubuntu offline bundle or Debian / Alpine / Arch Linux."));
        steps.add(new SetupStep(STEP_AGENTS, "Coding agents",
                "Installs only the coding agents ticked above."));
        steps.add(new SetupStep(STEP_ASSISTANTS, "Personal AI assistants",
                "Installs only the personal assistants ticked above."));
        adapter.setItems(steps);
        refreshDistroButtons();

        View.OnClickListener distroTap = v -> {
            if (running.get()) return;
            if (v == distroUbuntu) selectedDistro = "ubuntu";
            else if (v == distroDebian) selectedDistro = "debian";
            else if (v == distroAlpine) selectedDistro = "alpine";
            else if (v == distroArch) selectedDistro = "archlinux";
            CLIAgentManager.setWorkshopDistro(this, selectedDistro);
            refreshDistroButtons();
            appendLog("Linux system: " + selectedDistro + " selected.");
        };
        distroUbuntu.setOnClickListener(distroTap);
        distroDebian.setOnClickListener(distroTap);
        distroAlpine.setOnClickListener(distroTap);
        distroArch.setOnClickListener(distroTap);

        btnStart.setOnClickListener(v -> {
            if (running.get()) return;
            if (allDone() || wizardCompleted) {
                finish();
                return;
            }
            if (logScroll != null && logScroll.getVisibility() != View.VISIBLE) {
                logScroll.setVisibility(View.VISIBLE);
                if (tvLogToggle != null) tvLogToggle.setText("Setup log  ▾");
            }
            startSetup();
        });
        btnSkip.setOnClickListener(v -> {
            if (running.get()) {
                cancelled.set(true);
                Process p = currentProcess;
                if (p != null) {
                    try {
                        p.destroy();
                    } catch (Exception ignored) {
                    }
                }
                appendLog("Cancelled by user.");
            } else {
                markRemainingSkipped();
                completeWizard(false);
            }
        });

        boolean hasBundle = WorkshopBundleInstaller.hasBundle(this);
        appendLog(hasBundle
                ? "Offline bundle found in APK — setup will be fast."
                : "No offline bundle in this build — everything downloads (slower).");
        String installed = CLIAgentManager.installedWorkshopDistro();
        if (installed != null) {
            selectedDistro = installed;
            CLIAgentManager.setWorkshopDistro(this, installed);
            refreshDistroButtons();
            appendLog("Found existing Linux system: " + installed + ".");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (waitingForStorage && storageLatch != null) {
            waitingForStorage = false;
            storageLatch.countDown();
        }
    }

    @Override
    protected void onDestroy() {
        cancelled.set(true);
        Process p = currentProcess;
        if (p != null) {
            try {
                p.destroy();
            } catch (Exception ignored) {
            }
        }
        super.onDestroy();
    }

    /** True when the wizard was fully completed before (first-run hook uses this). */
    public static boolean isSetupCompleted(android.content.Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean(KEY_SETUP_DONE, false);
    }

    // ------------------------------------------------------------------
    // UI helpers
    // ------------------------------------------------------------------

    private void wireCollapsibleCard(int headerId, View panel, TextView chevron) {
        View header = findViewById(headerId);
        if (header == null || panel == null) return;
        header.setOnClickListener(v -> {
            boolean opening = panel.getVisibility() != View.VISIBLE;
            panel.setVisibility(opening ? View.VISIBLE : View.GONE);
            if (chevron != null) chevron.setText(opening ? "▾" : "▸");
        });
    }

    private void updateSelectionSummaryBadges() {
        int codingCount = 0;
        if (agentAdapter != null) {
            for (SetupAgentAdapter.Row r : agentAdapter.getItems()) {
                if (r.checked) codingCount++;
            }
        }
        if (tvCodingSelectedBadge != null) {
            tvCodingSelectedBadge.setText(codingCount == 0
                    ? "None selected • Tap to choose (optional)"
                    : codingCount + " selected • Will install on setup");
            tvCodingSelectedBadge.setTextColor(codingCount == 0 ? 0xFF9CA3AF : 0xFF38BDF8);
        }

        int paCount = 0;
        if (assistantAdapter != null) {
            for (SetupAgentAdapter.Row r : assistantAdapter.getItems()) {
                if (r.checked) paCount++;
            }
        }
        if (tvAssistantSelectedBadge != null) {
            tvAssistantSelectedBadge.setText(paCount == 0
                    ? "None selected • Tap to choose (optional)"
                    : paCount + " selected • Will install on setup");
            tvAssistantSelectedBadge.setTextColor(paCount == 0 ? 0xFF9CA3AF : 0xFFA5F3FC);
        }
    }

    private void buildAssistantRows() {
        java.util.Properties manifest = WorkshopBundleInstaller.loadManifest(this);
        String arch = WorkshopBundleInstaller.deviceBundleArch();
        List<SetupAgentAdapter.Row> rows = new ArrayList<>();
        for (com.termux.app.assistant.PersonalAssistantManager.AssistantEngine engine : assistantManager.getAllEngines()) {
            CLIAgentManager.CLIAgent asRow = new CLIAgentManager.CLIAgent(
                    engine.id, engine.name, engine.description, engine.binaryName,
                    engine.installCommand, engine.startCommand, "", engine.emoji, true
            );
            boolean bundled = WorkshopBundleInstaller.hasOfflinePackageForAgent(manifest, engine.id, arch);
            rows.add(new SetupAgentAdapter.Row(asRow, bundled, bundled));
        }
        assistantAdapter.setItems(rows);
        new Thread(() -> {
            try {
                java.util.Set<String> ready = new java.util.HashSet<>();
                for (com.termux.app.assistant.PersonalAssistantManager.AssistantEngine engine : assistantManager.getAllEngines()) {
                    if (assistantManager.isEngineInstalled(engine)) {
                        ready.add(engine.id);
                    }
                }
                runOnUiThread(() -> assistantAdapter.refreshStates(ready));
            } catch (Exception ignored) {
            }
        }, "setup-assistant-states").start();
    }

    private void refreshDistroButtons() {
        paintDistro((TextView) distroUbuntu, "ubuntu".equals(selectedDistro), "Ubuntu ★");
        paintDistro((TextView) distroDebian, "debian".equals(selectedDistro), "Debian");
        paintDistro((TextView) distroAlpine, "alpine".equals(selectedDistro), "Alpine");
        paintDistro((TextView) distroArch, "archlinux".equals(selectedDistro), "Arch Linux");
        String detail;
        String badge;
        switch (selectedDistro) {
            case "debian":
                badge = "Debian 13 • Tap to change";
                detail = "Debian 13 • ~120MB • downloads on demand (needs internet once)";
                break;
            case "alpine":
                badge = "Alpine Linux • Tap to change";
                detail = "Alpine 3.x • ~5MB • downloads on demand (needs internet once)";
                break;
            case "archlinux":
                badge = "Arch Linux • Tap to change";
                detail = "Arch Linux • rolling release (pacman) • downloads on demand";
                break;
            case "ubuntu":
            default:
                boolean bundled = WorkshopBundleInstaller.hasBundle(this);
                badge = bundled ? "Ubuntu (Offline) • Tap to change" : "Ubuntu 24.04 • Tap to change";
                detail = bundled
                        ? "Ubuntu 24.04 • 29MB • inside the app (offline, instant)"
                        : "Ubuntu 24.04 • ~30MB • downloads on demand (this build has no bundle)";
                break;
        }
        String installed = CLIAgentManager.installedWorkshopDistro();
        if (selectedDistro.equals(installed)) {
            detail += " — already installed ✓";
        }
        final String text = detail;
        final String shortBadge = badge;
        runOnUiThread(() -> {
            if (tvDistroDetail != null) tvDistroDetail.setText(text);
            if (tvLinuxSelectedBadge != null) tvLinuxSelectedBadge.setText(shortBadge);
            adapter.refresh();
        });
        SetupStep distroStep = findStep(STEP_DISTRO);
        if (distroStep != null && distroStep.status == SetupStep.Status.PENDING) {
            distroStep.detail = "Selected: " + selectedDistro + ".";
        }
    }

    /** Build the visible coding-agent checklist (all available agents, bundled tags). */
    private void buildAgentRows() {
        java.util.Properties manifest = WorkshopBundleInstaller.loadManifest(this);
        String arch = WorkshopBundleInstaller.deviceBundleArch();
        List<SetupAgentAdapter.Row> rows = new ArrayList<>();
        for (CLIAgentManager.CLIAgent agent : cliManager.getAllAgents()) {
            if (agent.id.equals("custom")) continue;
            boolean bundled = WorkshopBundleInstaller.hasOfflinePackageForAgent(manifest, agent.id, arch);
            // Pre-tick bundled offline agents (none pre-ticked in lean builds) so a single tap
            // installs the complete offline suite; users can still uncheck anything they want.
            rows.add(new SetupAgentAdapter.Row(agent, bundled, bundled));
        }
        agentAdapter.setItems(rows);
        // Fill in already-installed ticks off the main thread (shell probe).
        new Thread(() -> {
            try {
                CLIAgentManager probe = new CLIAgentManager(this);
                java.util.Set<String> ready = new java.util.HashSet<>();
                for (CLIAgentManager.AgentStatus status : probe.getAgentStatuses()) {
                    if (status.installed) ready.add(status.agent.id);
                }
                runOnUiThread(() -> agentAdapter.refreshStates(ready));
            } catch (Exception ignored) {
            }
        }, "setup-agent-states").start();
    }

    private void paintDistro(TextView view, boolean selected, String label) {
        view.setText(selected ? label + " ✓" : label);
        view.setBackgroundResource(selected ? R.drawable.bg_btn_install_pill : R.drawable.bg_settings_row);
        view.setTextColor(selected ? 0xFFFFFFFF : 0xFFE5E7EB);
    }

    private SetupStep findStep(String id) {
        for (SetupStep step : steps) {
            if (step.id.equals(id)) return step;
        }
        return null;
    }

    private boolean allDone() {
        for (SetupStep step : steps) {
            if (step.status != SetupStep.Status.DONE) return false;
        }
        return true;
    }

    private void setStepStatus(SetupStep step, SetupStep.Status status, String detail) {
        step.status = status;
        if (detail != null) step.detail = detail;
        runOnUiThread(() -> adapter.refresh());
    }

    private void appendLog(final String line) {
        runOnUiThread(() -> {
            logBuffer.append(line).append('\n');
            if (logBuffer.length() > 6000) {
                logBuffer.delete(0, logBuffer.length() - 6000);
            }
            logView.setText(logBuffer.toString());
            if (logScroll != null) {
                logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
            }
        });
    }

    private void markRemainingSkipped() {
        for (SetupStep step : steps) {
            if (step.status == SetupStep.Status.PENDING
                    || step.status == SetupStep.Status.RUNNING
                    || step.status == SetupStep.Status.FAILED) {
                step.status = SetupStep.Status.SKIPPED;
            }
        }
        runOnUiThread(() -> adapter.refresh());
    }

    private volatile boolean wizardCompleted = false;

    private void completeWizard(boolean full) {
        wizardCompleted = true;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SETUP_DONE, true).apply();
        runOnUiThread(() -> {
            btnStart.setText(full ? "Start coding ✓" : "Finish");
            btnStart.setEnabled(true);
            btnSkip.setVisibility(View.GONE);
            Toast.makeText(this,
                    full ? "Setup complete — happy coding!" : "Setup skipped — you can install later from Coding Agents.",
                    Toast.LENGTH_LONG).show();
        });
    }

    // ------------------------------------------------------------------
    // Engine
    // ------------------------------------------------------------------

    private void startSetup() {
        running.set(true);
        cancelled.set(false);
        ensureHomeDir();
        runOnUiThread(() -> {
            btnStart.setText("Working…");
            btnStart.setEnabled(false);
            btnSkip.setText("Cancel");
        });
        appendLog("Starting setup…");
        new Thread(() -> {
            try {
                for (SetupStep step : steps) {
                    if (cancelled.get()) break;
                    if (step.status == SetupStep.Status.DONE) continue;
                    runStep(step);
                }
            } finally {
                running.set(false);
                boolean full = allDone();
                if (cancelled.get()) {
                    markRemainingSkipped();
                    completeWizard(false);
                } else if (full) {
                    completeWizard(true);
                } else {
                    runOnUiThread(() -> {
                        btnStart.setText("Retry");
                        btnStart.setEnabled(true);
                        btnSkip.setText("Finish anyway");
                    });
                    appendLog("Some steps failed — tap Retry, or Finish anyway.");
                }
            }
        }, "setup-wizard").start();
    }

    private void runStep(SetupStep step) {
        setStepStatus(step, SetupStep.Status.RUNNING, step.detail);
        boolean ok = false;
        try {
            switch (step.id) {
                case STEP_STORAGE:
                    ok = doStorageStep(step);
                    break;
                case STEP_BOOTSTRAP:
                    ok = doBootstrapStep(step);
                    break;
                case STEP_DISTRO:
                    ok = doDistroStep(step);
                    break;
                case STEP_AGENTS:
                    ok = doAgentsStep(step);
                    break;
                case STEP_ASSISTANTS:
                    ok = doAssistantsStep(step);
                    break;
                default:
                    ok = false;
                    break;
            }
        } catch (Exception e) {
            appendLog("Error: " + e.getMessage());
            ok = false;
        }
        if (cancelled.get()) {
            setStepStatus(step, SetupStep.Status.SKIPPED, step.detail);
        } else {
            setStepStatus(step, ok ? SetupStep.Status.DONE : SetupStep.Status.FAILED, step.detail);
        }
    }

    // ------------------------------------------------------------------
    // Steps
    // ------------------------------------------------------------------

    private boolean hasStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private boolean doStorageStep(SetupStep step) {
        if (hasStorageAccess()) {
            step.detail = "Already granted.";
            appendLog("Storage: already granted.");
            return true;
        }
        appendLog("Storage: opening system settings — grant All files access, then come back.");
        runOnUiThread(() -> {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Exception ignored) {
                }
            }
            Toast.makeText(this, "Grant All files access, then return here", Toast.LENGTH_LONG).show();
        });
        storageLatch = new CountDownLatch(1);
        waitingForStorage = true;
        try {
            if (!storageLatch.await(10, TimeUnit.MINUTES)) {
                waitingForStorage = false;
                step.detail = "Timed out waiting. Tap Retry.";
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (cancelled.get()) return false;
        if (hasStorageAccess()) {
            step.detail = "Granted.";
            appendLog("Storage: granted.");
            return true;
        }
        step.detail = "Not granted yet. Grant it or Skip.";
        appendLog("Storage: still not granted.");
        return false;
    }

    private boolean isBootstrapReady() {
        // A stale prefix directory can exist without a working shell (partial/old
        // install reusing the app data dir). The shell binary must really be there.
        File bash = new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/bash");
        File prefix = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH);
        String[] children = prefix.list();
        return bash.isFile() && bash.canExecute()
                && prefix.isDirectory() && children != null && children.length > 2;
    }

    /**
     * Create $HOME (and $PREFIX/tmp) when missing. Nothing in the installer flow
     * creates $HOME — TermuxActivity normally does it during its own startup, but
     * the wizard runs BEFORE TermuxActivity on first launch, and a partial/old
     * install can leave $HOME absent while a prefix exists. A missing $HOME is
     * fatal for every shell step: ProcessBuilder refuses to start bash with
     * error=2 ("No such file or directory") naming the *bash* path and the
     * missing "(in directory …/home)", even though bash itself is fine.
     */
    private boolean ensureHomeDir() {
        try {
            File home = new File(TermuxConstants.TERMUX_HOME_DIR_PATH);
            if (!home.isDirectory()) home.mkdirs();
            File tmp = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/tmp");
            if (!tmp.isDirectory()) tmp.mkdirs();
            return home.isDirectory();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Verify the shell by ACTUALLY executing it — a file-exists check is not
     * proof the shell can run (missing $HOME working dir, half-renamed prefix
     * from a concurrent installer, etc. all pass isFile() but fail execve).
     */
    private boolean shellActuallyRuns() {
        String bash = TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/bash";
        if (!new File(bash).isFile()) return false;
        ensureHomeDir();
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(bash, "-c", "echo xyzide-shell-ok");
            File home = new File(homePath());
            if (home.isDirectory()) pb.directory(home);
            pb.environment().put("PREFIX", TermuxConstants.TERMUX_PREFIX_DIR_PATH);
            pb.environment().put("HOME", TermuxConstants.TERMUX_HOME_DIR_PATH);
            pb.environment().put("PATH", TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/"
                    + ":" + TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/applets"
                    + ":/system/bin:/system/xbin");
            pb.environment().put("LD_LIBRARY_PATH", TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/lib");
            pb.environment().put("TMPDIR", TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/tmp");
            pb.redirectErrorStream(true);
            process = pb.start();
            final Process watchdogTarget = process;
            Thread watchdog = new Thread(() -> {
                try {
                    Thread.sleep(20000);
                    watchdogTarget.destroy();
                } catch (Exception ignored) {
                }
            }, "shell-probe-watchdog");
            watchdog.setDaemon(true);
            watchdog.start();
            StringBuilder out = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            return process.waitFor() == 0 && out.toString().contains("xyzide-shell-ok");
        } catch (Exception e) {
            return false;
        } finally {
            if (process != null) {
                try {
                    process.destroy();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** Ready = bash file present AND a real exec of it succeeds. */
    private boolean shellReady() {
        return isBootstrapReady() && shellActuallyRuns();
    }

    /**
     * Wipe a broken prefix (shell missing) and reinstall the bootstrap, then verify.
     * Safe: only wipes when the shell is actually unusable; never touches $HOME.
     */
    private boolean repairBootstrapIfBroken() {
        if (shellReady()) return true;
        appendLog("Base system is incomplete (shell missing) — wiping and reinstalling…");
        try {
            com.termux.shared.errors.Error wipeError = com.termux.shared.file.FileUtils.deleteFile(
                    "broken termux prefix", TermuxConstants.TERMUX_PREFIX_DIR_PATH, true);
            if (wipeError != null) appendLog("Wipe warning: " + wipeError.getMessage());
            com.termux.shared.errors.Error stagingError = com.termux.shared.file.FileUtils.deleteFile(
                    "broken termux staging prefix",
                    TermuxConstants.TERMUX_STAGING_PREFIX_DIR_PATH, true);
            if (stagingError != null) appendLog("Wipe warning: " + stagingError.getMessage());
        } catch (Exception e) {
            appendLog("Wipe failed: " + e.getMessage());
        }
        if (com.termux.shared.termux.file.TermuxFileUtils
                .isTermuxFilesDirectoryAccessible(this, true, true) != null) {
            appendLog("Base system: app files directory is not accessible.");
            return false;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean ok = new AtomicBoolean(false);
        runOnUiThread(() -> TermuxInstaller.setupBootstrapIfNeeded(this, () -> {
            ok.set(isBootstrapReady());
            latch.countDown();
        }));
        try {
            if (!latch.await(20, TimeUnit.MINUTES)) {
                appendLog("Base system reinstall timed out.");
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (cancelled.get()) return false;
        // "Verified" must mean the shell really executes — the old file-exists
        // check declared success and the very next step then died with
        // "Cannot run program …/bin/bash … error=2" (missing $HOME cwd).
        // Probe with retries: filesystem state can settle a moment after the
        // installer's rename of staging -> prefix.
        boolean ready = false;
        for (int attempt = 0; attempt < 10 && !cancelled.get(); attempt++) {
            if (shellReady()) {
                ready = true;
                break;
            }
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        appendLog(ready ? "Base system: repaired and verified."
                : "Base system reinstall failed — check internet and retry.");
        return ready;
    }

    private boolean doBootstrapStep(SetupStep step) {
        if (shellReady()) {
            step.detail = "Already installed.";
            appendLog("Base system: already installed.");
            return true;
        }
        appendLog("Base system: installing (~30MB, bundled in app)…");
        // Repair wipes a shell-less stale prefix first: TermuxInstaller on its own
        // trusts any non-empty prefix dir and would "succeed" without fixing it.
        if (repairBootstrapIfBroken()) {
            step.detail = "Installed.";
            return true;
        }
        step.detail = "Failed — check internet, then tap Retry.";
        return false;
    }

    private boolean doDistroStep(SetupStep step) {
        // The shell may have broken after the bootstrap step (or the wizard was
        // re-run) — never attempt shell work without a verified, executing shell.
        if (!repairBootstrapIfBroken()) {
            step.detail = "Base system is broken. Fix it above, then Retry.";
            return false;
        }
        String installed = CLIAgentManager.installedWorkshopDistro();
        if (selectedDistro.equals(installed)) {
            CLIAgentManager.setWorkshopDistro(this, selectedDistro);
            CLIAgentManager.ensureGuestShellProfile(selectedDistro);
            step.detail = selectedDistro + " is already installed.";
            appendLog("Linux system: " + selectedDistro + " already installed.");
            return true;
        }
        CLIAgentManager.setWorkshopDistro(this, selectedDistro);

        // 1. proot-distro package itself (small, needs network once).
        appendLog("Linux system: ensuring proot-distro…");
        ShellResult pkg = ensureProotDistro();
        if (pkg.exit != 0 || cancelled.get()) {
            step.detail = "Could not install proot-distro (network needed). Tap Retry.";
            appendLog("proot-distro package install failed. Check internet and retry.");
            return false;
        }

        // 2a. Bundled Ubuntu rootfs — fully offline. Installed through proot-distro
        // itself (local archive support, new v5+): its extractor handles the
        // hardlinks/symlinks a raw `tar -xpf` chokes on (Permission denied), and it
        // lands in the layout the app checks (containers/ or legacy). --name pins it.
        if ("ubuntu".equals(selectedDistro)) {
            File staged = WorkshopBundleInstaller.stageBundledRootfs(this, selectedDistro);
            if (staged != null) {
                appendLog("Linux system: installing bundled Ubuntu (offline)…");
                ShellResult local = execTermux("proot-distro install "
                        + WorkshopBundleInstaller.shellQuote(staged.getAbsolutePath())
                        + " --name " + selectedDistro, homePath());
                String nowInstalled = CLIAgentManager.installedWorkshopDistro();
                if (!cancelled.get() && local.exit == 0 && selectedDistro.equals(nowInstalled)) {
                    CLIAgentManager.ensureGuestShellProfile(selectedDistro);
                    step.detail = "Ubuntu installed from app bundle (offline).";
                    appendLog("Linux system: Ubuntu ready (bundled).");
                    return true;
                }
                appendLog("Bundled rootfs install failed — trying download instead.");
            } else {
                appendLog("No Ubuntu bundle for this device — downloading…");
            }
        }

        // 2b. Network install (any distro).
        appendLog("Linux system: downloading " + selectedDistro + " (one-time, ~30-100MB)…");
        ShellResult out = execTermux("proot-distro install " + selectedDistro, homePath());
        if (cancelled.get()) return false;
        installed = CLIAgentManager.installedWorkshopDistro();
        if (out.exit == 0 && selectedDistro.equals(installed)) {
            CLIAgentManager.ensureGuestShellProfile(selectedDistro);
            step.detail = selectedDistro + " installed.";
            appendLog("Linux system: " + selectedDistro + " ready.");
            return true;
        }
        step.detail = "Install failed. Check internet and tap Retry.";
        appendLog("Linux system install failed (exit " + out.exit + ").");
        return false;
    }

    /**
     * Install the proot-distro Termux package, working around the ncurses pin
     * that killed plain {@code pkg install -y proot-distro} on real devices:
     * an older ncurses-utils (left by an earlier partial install, or served by
     * a stale mirror) declares {@code Depends: ncurses (= 6.5.20240831-3)}
     * while the bootstrap/repo ncurses is a newer 6.6.x, so apt refuses with
     * "you have held broken packages". Naming ncurses + ncurses-utils in the
     * SAME install transaction makes apt move the pair to the repo's matching
     * versions together, which dissolves the pin. (A full {@code pkg upgrade}
     * would also work but downloads/upgrades everything — far more destructive
     * on a first setup.) Idempotent: when proot-distro is already present the
     * {@code command -v} guard short-circuits, and after a half-failed attempt
     * one repair pass ({@code dpkg --configure -a}) runs before retrying.
     *
     * <p>Second, deeper failure fixed in the same place: even with the pin
     * gone, dpkg could not unpack ANY repo .deb in this app — every upstream
     * .deb's tree starts with {@code ./data/data/com.termux/} and dpkg died
     * with "error creating directory './data/data/com.termux': Permission
     * denied" (this app is com.xyzide; Android will not let it create the
     * com.termux directory). {@link RepoCompatInstaller} installs the
     * translation layer (apt -&gt; dpkg wrapper) that rewrites .debs into the
     * com.xyzide tree before unpack; it must be in place before pkg runs.
     */
    private ShellResult ensureProotDistro() {
        RepoCompatInstaller.ensureInstalled();
        File prootDebTar = WorkshopBundleInstaller.stageBundledProotDebs(this);
        if (prootDebTar != null) {
            appendLog("Linux system: installing bundled proot-distro packages (offline)…");
            String offlineCmd = "command -v proot-distro >/dev/null 2>&1 || "
                    + WorkshopBundleInstaller.buildProotDebsInstallCommand(
                            prootDebTar.getAbsolutePath(),
                            TermuxConstants.TERMUX_PREFIX_DIR_PATH);
            ShellResult offline = execTermux(offlineCmd, homePath());
            if (offline.exit == 0 || cancelled.get()) return offline;
            appendLog("Bundled proot-distro install failed — trying network install…");
            RepoCompatInstaller.ensureInstalled();
        }
        String install = "command -v proot-distro >/dev/null 2>&1"
                + " || pkg install -y ncurses ncurses-utils proot-distro";
        ShellResult first = execTermux(install, homePath());
        if (first.exit == 0 || cancelled.get()) return first;
        appendLog("proot-distro install hit a package problem — repairing and retrying once…");
        RepoCompatInstaller.ensureInstalled();
        String repairAndInstall = "dpkg --configure -a >/dev/null 2>&1; "
                + install
                + " || { apt-get update -y && apt-get install -y ncurses ncurses-utils proot-distro; }";
        return execTermux(repairAndInstall, homePath());
    }

    private boolean doAgentsStep(SetupStep step) {
        if (!repairBootstrapIfBroken()) {
            step.detail = "Base system is broken. Fix it above, then Retry.";
            return false;
        }
        if (!CLIAgentManager.isWorkshopAvailable()) {
            step.detail = "Linux system is missing — finish that step first.";
            appendLog("Agents: no Linux system yet, skipping.");
            return false;
        }
        CLIAgentManager mgr = new CLIAgentManager(this);
        mgr.invalidateInstallCache();
        String distro = CLIAgentManager.installedWorkshopDistro();
        if (distro == null) distro = selectedDistro;

        // Only the agents ticked in the wizard checklist (unchecked = skipped).
        List<CLIAgentManager.CLIAgent> chosen = new ArrayList<>();
        for (SetupAgentAdapter.Row row : agentAdapter.getItems()) {
            if (row.checked) chosen.add(row.agent);
        }
        if (chosen.isEmpty()) {
            step.detail = "No agents selected — skipping step.";
            appendLog("Agents: nothing selected.");
            return true; // Mark as done since there is nothing to do.
        }

        int ready = 0;
        int total = chosen.size();
        List<String> failed = new ArrayList<>();
        File cachedNodeBundle = null;
        boolean nodeBundleChecked = false;
        for (CLIAgentManager.CLIAgent agent : chosen) {
            if (cancelled.get()) return false;
            if (mgr.isAgentInstalled(agent)) {
                ready++;
                appendLog(agent.name + ": already installed.");
                runOnUiThread(() -> agentAdapter.setInstalled(agent.id));
                continue;
            }
            appendLog(agent.name + ": installing…");
            String command = null;
            File staged = WorkshopBundleInstaller.stageBundledAgent(this, agent.id);
            if (staged != null) {
                // Kiro ships as a zip (minimal rootfs has no unzip): expand it with
                // Java into the shared staging dir and hand the DIR to the snippet.
                String stagedPath = staged.getAbsolutePath();
                if (agent.id.equals("kiro") && stagedPath.endsWith(".zip")) {
                    File expanded = new File(staged.getParentFile(), "kiro-extracted");
                    File marker = new File(expanded, "kirocli/install.sh");
                    if (!marker.isFile()) {
                        deleteRecursively(expanded);
                        if (!WorkshopBundleInstaller.unzipToDir(staged, expanded)) {
                            appendLog("Kiro bundle unzip failed — trying download instead.");
                            staged = null;
                        }
                    }
                    if (staged != null) stagedPath = expanded.getAbsolutePath();
                }
                if (staged != null) {
                    String snippet = WorkshopBundleInstaller.bundledAgentInstallSnippet(
                            agent.id, stagedPath);
                    if (snippet != null) {
                        command = CLIAgentManager.shellPrelude() + snippet;
                        appendLog(agent.name + ": using app bundle (offline).");
                    }
                }
            }
            if (command == null && WorkshopBundleInstaller.isNodeBundledAgent(agent.id)) {
                if (!nodeBundleChecked) {
                    cachedNodeBundle = WorkshopBundleInstaller.stageBundledNodeBundle(this);
                    nodeBundleChecked = true;
                }
                if (cachedNodeBundle != null) {
                    String snippet = WorkshopBundleInstaller.bundledNodeAgentInstallSnippet(
                            agent.id, cachedNodeBundle.getAbsolutePath());
                    if (snippet != null) {
                        command = CLIAgentManager.shellPrelude() + snippet;
                        appendLog(agent.name + ": using Node/npm app bundle (offline).");
                    }
                }
            }
            if (command == null) {
                command = mgr.buildInstallCommand(agent);
            }
            String wrapped = CLIAgentManager.wrapForWorkshop(command, distro);
            ShellResult out = execTermux(wrapped, homePath());
            if (cancelled.get()) return false;
            mgr.invalidateInstallCache();
            boolean installed = mgr.isAgentInstalled(agent);
            if (!installed && out.exit == 0) {
                try { Thread.sleep(200); } catch (InterruptedException ignored) {}
                mgr.invalidateInstallCache();
                installed = mgr.isAgentInstalled(agent);
            }
            if (installed) {
                ready++;
                appendLog(agent.name + ": installed ✓");
                runOnUiThread(() -> agentAdapter.setInstalled(agent.id));
            } else {
                failed.add(agent.name);
                appendLog(agent.name + ": FAILED (exit " + out.exit + ")");
            }
            runOnUiThread(() -> adapter.refresh());
        }
        step.detail = ready + "/" + total + " agents ready"
                + (failed.isEmpty() ? "." : ". Failed: " + String.join(", ", failed));
        appendLog("Agents: " + step.detail);
        return failed.isEmpty();
    }

    private boolean doAssistantsStep(SetupStep step) {
        if (!repairBootstrapIfBroken()) {
            step.detail = "Base system is broken. Fix it above, then Retry.";
            return false;
        }
        if (!CLIAgentManager.isWorkshopAvailable()) {
            step.detail = "Linux system is missing — finish that step first.";
            appendLog("Personal AI Assistant: no Linux system yet, skipping.");
            return false;
        }
        List<com.termux.app.assistant.PersonalAssistantManager.AssistantEngine> chosen = new ArrayList<>();
        if (assistantAdapter != null) {
            for (SetupAgentAdapter.Row row : assistantAdapter.getItems()) {
                if (!row.checked) continue;
                for (com.termux.app.assistant.PersonalAssistantManager.AssistantEngine eng : assistantManager.getAllEngines()) {
                    if (eng.id.equals(row.agent.id)) {
                        chosen.add(eng);
                        break;
                    }
                }
            }
        }
        if (chosen.isEmpty()) {
            step.detail = "None selected — skipping step.";
            appendLog("Personal AI Assistant: nothing selected.");
            return true;
        }

        String distro = CLIAgentManager.installedWorkshopDistro();
        if (distro == null) distro = selectedDistro;
        int ready = 0;
        List<String> failed = new ArrayList<>();
        File cachedNodeBundle = null;
        boolean nodeBundleChecked = false;
        boolean openclawReady = false;
        for (com.termux.app.assistant.PersonalAssistantManager.AssistantEngine engine : chosen) {
            if (cancelled.get()) return false;
            if (assistantManager.isEngineInstalled(engine)) {
                ready++;
                if ("openclaw".equals(engine.id)) openclawReady = true;
                assistantManager.setActiveEngine(engine.id);
                appendLog(engine.name + ": already installed.");
                runOnUiThread(() -> assistantAdapter.setInstalled(engine.id));
                continue;
            }
            appendLog(engine.name + ": installing…");
            String cmd = null;
            if ("hermes".equals(engine.id)) {
                File hermesTar = WorkshopBundleInstaller.stageBundledHermes(this);
                if (hermesTar != null) {
                    String snippet = WorkshopBundleInstaller.bundledHermesInstallSnippet(
                            hermesTar.getAbsolutePath());
                    if (snippet != null) {
                        cmd = CLIAgentManager.shellPrelude() + snippet;
                        appendLog(engine.name + ": using Hermes app bundle (offline).");
                    }
                }
            }
            if (cmd == null && WorkshopBundleInstaller.isNodeBundledAgent(engine.id)) {
                if (!nodeBundleChecked) {
                    cachedNodeBundle = WorkshopBundleInstaller.stageBundledNodeBundle(this);
                    nodeBundleChecked = true;
                }
                if (cachedNodeBundle != null) {
                    String snippet = WorkshopBundleInstaller.bundledNodeAgentInstallSnippet(
                            engine.id, cachedNodeBundle.getAbsolutePath());
                    if (snippet != null) {
                        cmd = CLIAgentManager.shellPrelude() + snippet;
                        appendLog(engine.name + ": using Node/npm app bundle (offline).");
                    }
                }
            }
            if (cmd == null) {
                cmd = CLIAgentManager.shellPrelude() + CLIAgentManager.prepareCustomInstallCommand(engine.installCommand);
            }
            String wrapped = CLIAgentManager.wrapForWorkshop(cmd, distro);
            ShellResult out = execTermux(wrapped, homePath());
            if (cancelled.get()) return false;
            // Some upstream bootstrap scripts can exit successfully after skipping
            // unsupported setup stages; only mark ready when the CLI is discoverable.
            boolean installed = assistantManager.isEngineInstalled(engine);
            if (installed) {
                ready++;
                if ("openclaw".equals(engine.id)) openclawReady = true;
                assistantManager.setActiveEngine(engine.id);
                appendLog(engine.name + ": installed ✓");
                runOnUiThread(() -> assistantAdapter.setInstalled(engine.id));
            } else {
                failed.add(engine.name);
                appendLog(engine.name + ": FAILED (exit " + out.exit
                        + (out.exit == 0 ? ", binary not found" : "") + ")");
            }
            runOnUiThread(() -> adapter.refresh());
        }
        if (openclawReady) {
            assistantManager.setActiveEngine("openclaw");
        }
        assistantManager.syncAssistantFilesOnDisk();
        new CLIAgentManager(this).syncAgentContextDocsForWorkspace(homePath());
        step.detail = ready + "/" + chosen.size() + " assistants ready"
                + (failed.isEmpty() ? "." : ". Failed: " + String.join(", ", failed));
        appendLog("Personal AI Assistant: " + step.detail);
        return failed.isEmpty();
    }

    // ------------------------------------------------------------------
    // Sync shell (worker thread only)
    // ------------------------------------------------------------------

    private static class ShellResult {
        int exit = -1;
        String output = "";
    }

    private String homePath() {
        return TermuxConstants.TERMUX_HOME_DIR_PATH;
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursively(child);
            }
        }
        try {
            file.delete();
        } catch (Exception ignored) {
        }
    }

    /** apt config that keeps existing conffiles without asking. Returns its path. */
    private String writeAptNoPromptConfig() {
        try {
            File conf = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH, "etc/apt-xyzide.conf");
            conf.getParentFile().mkdirs();
            try (java.io.FileWriter w = new java.io.FileWriter(conf)) {
                w.write("Dpkg::Options { \"--force-confold\"; }\n");
                w.write("APT::Get::Assume-Yes \"true\";\n");
            }
            return conf.getAbsolutePath();
        } catch (Exception e) {
            return "/dev/null";
        }
    }

    /** Run a command in native Termux bash and stream every line into the log box. */
    private ShellResult execTermux(String command, String cwd) {
        ShellResult result = new ShellResult();
        StringBuilder output = new StringBuilder();
        String bash = TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/bash";
        if (!new File(bash).exists()) {
            appendLog("Shell missing — base system step must repair it first. Tap Retry.");
            return result;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(bash, "-lc", command);
            // The working directory MUST exist or ProcessBuilder.start() throws
            // error=2 naming bash — the old fallback re-used the same (missing)
            // home path, so it never saved us. Create $HOME, and if that fails
            // fall back to a directory that really exists.
            ensureHomeDir();
            File dir = new File(cwd);
            if (!dir.isDirectory()) dir.mkdirs();
            if (!dir.isDirectory()) dir = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH);
            if (!dir.isDirectory()) dir = new File(homePath()).getParentFile();
            if (dir != null && dir.isDirectory()) pb.directory(dir);
            CLIAgentManager.applyTermuxHostEnv(pb.environment());
            pb.environment().put("PATH", TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/"
                    + ":" + TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH + "/applets"
                    + ":/system/bin:/system/xbin");
            pb.environment().put("LD_LIBRARY_PATH", TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/lib");
            pb.environment().put("TERM", "xterm-256color");
            pb.environment().put("LANG", "en_US.UTF-8");
            // Keep pkg on the bootstrap's default mirror (packages-cf.termux.dev,
            // Cloudflare anycast, already in etc/apt/sources.list). Without this,
            // pkg's select_mirror() tests EVERY mirror and picks one by weighted
            // lottery — on a real device it picked a Chinese university mirror
            // that served the Termux repo at 13.8 kB/s and with a stale index
            // (the ncurses breakage above). pkg skips re-selection entirely when
            // this is set and a current mirror exists (pkg script, termux-tools).
            pb.environment().put("TERMUX_PKG_NO_MIRROR_SELECT", "1");
            // Log box has no keyboard: never let apt/dpkg ask a question.
            // noninteractive + force-confold keeps existing config files
            // (e.g. openssl.cnf) instead of hanging on the Y/N prompt.
            pb.environment().put("DEBIAN_FRONTEND", "noninteractive");
            pb.environment().put("APT_CONFIG", writeAptNoPromptConfig());
            pb.redirectErrorStream(true);
            Process process = pb.start();
            currentProcess = process;
            // Close stdin: any prompt that still appears reads EOF and
            // takes its default instead of hanging forever.
            try { process.getOutputStream().close(); } catch (Exception ignored) {}
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                    String trimmed = line.trim();
                    if (!trimmed.isEmpty()) appendLog(trimmed);
                    if (cancelled.get()) {
                        process.destroy();
                        break;
                    }
                }
            }
            result.exit = process.waitFor();
            result.output = output.toString();
        } catch (Exception e) {
            appendLog("Shell error: " + e.getMessage());
            result.output = output.toString();
        } finally {
            currentProcess = null;
        }
        return result;
    }
}
