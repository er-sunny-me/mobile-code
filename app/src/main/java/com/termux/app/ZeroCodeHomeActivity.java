package com.termux.app;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.FileObserver;
import android.view.View;
import android.widget.Toast;
import android.widget.TextView;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.app.AlertDialog;
import android.widget.PopupMenu;
import android.view.MenuItem;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.termux.R;
import com.termux.app.activities.SettingsActivity;
import com.termux.app.git.GitFile;
import com.termux.app.git.GitFileAdapter;
import com.termux.app.git.GitManager;
import com.termux.shared.activity.ActivityUtils;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.List;

public class ZeroCodeHomeActivity extends AppCompatActivity {

    private DrawerLayout drawerLayout;
    private File workspaceDir;
    private File currentWorkspaceDir;
    private RecyclerView recyclerWorkspace;
    private FileAdapter fileAdapter;
    private View emptyStateContainer;
    private View editorContainer;
    private TextView tvAppTitle;
    private LineNumberEditText etHomeCode;
    private File currentEditingFile;
    private FileObserver workspaceObserver;
    private boolean initialPermissionsRequested;

    private final Handler workspaceHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService fileReader = Executors.newSingleThreadExecutor();
    private final AtomicBoolean refreshScheduled = new AtomicBoolean();
    private final Runnable refreshWorkspace = () -> {
        refreshScheduled.set(false);
        loadFiles();
    };
    private boolean workspaceVisible;
    private File observedDirectory;
    private boolean listingInProgress;
    private boolean listingRequested;

    private void observeDirectory(File directory) {
        if (java.util.Objects.equals(observedDirectory, directory)) return;
        observedDirectory = directory;
        if (fileAdapter != null) fileAdapter.setFiles(new ArrayList<>());
        if (workspaceObserver != null) {
            workspaceObserver.stopWatching();
            workspaceObserver = null;
        }
        if (directory != null) {
            workspaceObserver = new FileObserver(directory.getAbsolutePath(), FileObserver.CREATE | FileObserver.DELETE | FileObserver.MOVED_TO | FileObserver.MOVED_FROM) {
                @Override
                public void onEvent(int event, String path) {
                    if (path != null && refreshScheduled.compareAndSet(false, true)) {
                        workspaceHandler.postDelayed(refreshWorkspace, 200);
                    }
                }
            };
            workspaceObserver.startWatching();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        workspaceVisible = true;
        loadFiles();
        checkPendingCrashReport();
        if (!initialPermissionsRequested
                && com.termux.app.setup.StartupPermissionsActivity.hasCompletedPermissionGate(this)
                && com.termux.app.setup.SetupWizardActivity.isSetupCompleted(this)) {
            initialPermissionsRequested = true;
            requestManageExternalStorageIfNeeded();
            requestPostNotificationsIfNeeded();
        }
    }

    private void checkPendingCrashReport() {
        android.content.SharedPreferences prefs = getSharedPreferences("ZeroCodePrefs", MODE_PRIVATE);
        String pkg = prefs.getString(com.termux.app.build.CrashReportReceiver.PREF_PENDING_CRASH_PKG, null);
        if (pkg == null) return;
        String err = prefs.getString(com.termux.app.build.CrashReportReceiver.PREF_PENDING_CRASH_ERR, "App crashed");
        String ws = prefs.getString(com.termux.app.build.CrashReportReceiver.PREF_PENDING_CRASH_WS, null);
        prefs.edit()
                .remove(com.termux.app.build.CrashReportReceiver.PREF_PENDING_CRASH_PKG)
                .remove(com.termux.app.build.CrashReportReceiver.PREF_PENDING_CRASH_ERR)
                .remove(com.termux.app.build.CrashReportReceiver.PREF_PENDING_CRASH_WS)
                .apply();

        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Debug Crash Captured")
                .setMessage("Package: " + pkg + "\n" + err + "\n\nFull stacktrace & logcat saved to CRASH_REPORT.md. Send to AI agent?")
                .setPositiveButton("Fix with AI Agent", (d, w) -> {
                    Intent fixIntent = new Intent(this, TermuxActivity.class);
                    fixIntent.setAction(com.termux.app.build.DebugCrashReporterConfig.ACTION_FIX_CRASH);
                    fixIntent.putExtra("crash_package", pkg);
                    fixIntent.putExtra("workspace", ws);
                    startActivity(fixIntent);
                })
                .setNeutralButton("Open CRASH_REPORT.md", (d, w) -> {
                    File base = ws != null ? new File(ws) : workspaceDir;
                    if (base != null) {
                        File report = new File(base, com.termux.app.build.DebugCrashReporterConfig.REPORT_FILE_NAME);
                        if (report.isFile()) {
                            launchCodeEditor(report);
                        }
                    }
                })
                .setNegativeButton("Dismiss", null)
                .show();
    }

    @Override
    protected void onPause() {
        workspaceVisible = false;
        observeDirectory(null);
        workspaceHandler.removeCallbacks(refreshWorkspace);
        refreshScheduled.set(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        fileReader.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);

        // First launch: enforce essential permissions gate (Coding Agents, Personal AI Assistant,
        // Storage, Notifications, Battery/APK) first, then chain cleanly into SetupWizardActivity.
        boolean gateOk = com.termux.app.setup.StartupPermissionsActivity.hasCompletedPermissionGate(this);
        boolean setupDone = com.termux.app.setup.SetupWizardActivity.isSetupCompleted(this);
        if (!gateOk) {
            initialPermissionsRequested = true;
            Intent permIntent = new Intent(this, com.termux.app.setup.StartupPermissionsActivity.class);
            permIntent.putExtra(com.termux.app.setup.StartupPermissionsActivity.EXTRA_CHAIN_SETUP, !setupDone);
            startActivity(permIntent);
        } else if (!setupDone) {
            startActivity(new Intent(this, com.termux.app.setup.SetupWizardActivity.class));
        } else {
            initialPermissionsRequested = true;
            requestManageExternalStorageIfNeeded();
            requestPostNotificationsIfNeeded();
        }

        android.content.SharedPreferences prefs = getSharedPreferences("ZeroCodePrefs", MODE_PRIVATE);
        String savedWorkspace = prefs.getString("workspace_path", null);
        
        if (savedWorkspace != null) {
            workspaceDir = new File(savedWorkspace);
            if (!workspaceDir.exists()) {
                workspaceDir.mkdirs();
            }
        } else {
            workspaceDir = null;
        }

        drawerLayout = findViewById(R.id.drawer_layout);
        emptyStateContainer = findViewById(R.id.empty_state_container);
        editorContainer = findViewById(R.id.editor_container);
        tvAppTitle = findViewById(R.id.tv_app_title);
        etHomeCode = findViewById(R.id.et_home_code);
        tabContainer = findViewById(R.id.tab_container);

        btnHomeEditorRun = findViewById(R.id.btn_home_editor_run);
        if (btnHomeEditorRun != null) btnHomeEditorRun.setOnClickListener(v -> runCurrentCode());

        btnHomeEditorSave = findViewById(R.id.btn_home_editor_save);
        if (btnHomeEditorSave != null) btnHomeEditorSave.setOnClickListener(v -> saveCurrentFile());

        btnHomeEditorClose = findViewById(R.id.btn_home_editor_close);
        if (btnHomeEditorClose != null) btnHomeEditorClose.setOnClickListener(v -> closeTab(currentEditingFile));

        btnSettings = findViewById(R.id.btn_settings);
        
        setupActions();
        setupWorkspaceDrawer();
        
        if (savedWorkspace != null && new File(savedWorkspace).exists()) {
            View btnMain = findViewById(R.id.btn_open_folder_main);
            if (btnMain != null) btnMain.setVisibility(View.GONE);
            
            TextView tvEmptyText = findViewById(R.id.tv_empty_state_text);
            if (tvEmptyText != null) {
                tvEmptyText.setText("Workspace: " + workspaceDir.getName());
            }
        }
        updateStatusBarWorkspace();
    }

    private void requestManageExternalStorageIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            if (!android.os.Environment.isExternalStorageManager()) {
                try {
                    Intent intent = new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                    intent.addCategory("android.intent.category.DEFAULT");
                    intent.setData(android.net.Uri.parse(String.format("package:%s", getApplicationContext().getPackageName())));
                    startActivity(intent);
                    Toast.makeText(this, "Please grant All Files Access to use Workspaces", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Intent intent = new Intent();
                    intent.setAction(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                    startActivity(intent);
                }
            }
        }
    }

    private void requestPostNotificationsIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1002);
            }
        }
    }

    private static final int REQUEST_CODE_OPEN_DIRECTORY = 1001;

    private void setupActions() {
        View btnMenu = findViewById(R.id.btn_menu);
        if (btnMenu != null) {
            btnMenu.setOnClickListener(v -> openDrawer());
        }

        View btnSettings = findViewById(R.id.btn_settings);
        if (btnSettings != null) {
            btnSettings.setOnClickListener(v -> ActivityUtils.startActivity(this, new Intent(this, SettingsActivity.class)));
        }

        View.OnClickListener openBrowserListener = v ->
                startActivity(new Intent(this, com.termux.app.browser.BrowserActivity.class));
        View btnBrowser = findViewById(R.id.btn_browser);
        if (btnBrowser != null) btnBrowser.setOnClickListener(openBrowserListener);
        View btnStatusBrowser = findViewById(R.id.btn_statusbar_browser);
        if (btnStatusBrowser != null) btnStatusBrowser.setOnClickListener(openBrowserListener);

        View btnOpenFolderMain = findViewById(R.id.btn_open_folder_main);
        if (btnOpenFolderMain != null) {
            btnOpenFolderMain.setOnClickListener(v -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                startActivityForResult(intent, REQUEST_CODE_OPEN_DIRECTORY);
            });
        }

        View btnOpenFolderDrawer = findViewById(R.id.btn_open_folder);
        if (btnOpenFolderDrawer != null) {
            btnOpenFolderDrawer.setOnClickListener(v -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                startActivityForResult(intent, REQUEST_CODE_OPEN_DIRECTORY);
            });
        }

        View btnTerminalFab = findViewById(R.id.btn_terminal_fab);
        if (btnTerminalFab != null) {
            btnTerminalFab.setOnClickListener(v -> launchTerminal());
        }

        View btnWelcomeTerminal = findViewById(R.id.btn_welcome_terminal);
        if (btnWelcomeTerminal != null) {
            btnWelcomeTerminal.setOnClickListener(v -> launchTerminal());
        }

        View btnStatusbarTerminal = findViewById(R.id.btn_statusbar_terminal);
        if (btnStatusbarTerminal != null) {
            btnStatusbarTerminal.setOnClickListener(v -> launchTerminal());
        }

        View btnStatusbarBuild = findViewById(R.id.btn_statusbar_build);
        if (btnStatusbarBuild != null) {
            btnStatusbarBuild.setOnClickListener(v -> startOneTapAndroidBuild());
        }

        View btnWelcomeNewAndroid = findViewById(R.id.btn_welcome_new_android);
        if (btnWelcomeNewAndroid != null) {
            btnWelcomeNewAndroid.setOnClickListener(v -> createAndroidTemplatePrompt());
        }

        View tvStatusWs = findViewById(R.id.tv_statusbar_workspace);
        if (tvStatusWs != null) {
            tvStatusWs.setOnClickListener(v -> openDrawer());
        }

        View btnBuildApk = findViewById(R.id.btn_build_install_apk);
        if (btnBuildApk != null) {
            btnBuildApk.setOnClickListener(v -> startOneTapAndroidBuild());
        }

        View.OnClickListener openAssistantListener = v -> {
            if (drawerLayout != null && drawerLayout.isDrawerOpen(GravityCompat.START)) {
                drawerLayout.closeDrawer(GravityCompat.START);
            }
            startActivity(new Intent(this, com.termux.app.assistant.PersonalAssistantActivity.class));
        };
        View btnWelcomeAssistant = findViewById(R.id.btn_welcome_assistant);
        if (btnWelcomeAssistant != null) btnWelcomeAssistant.setOnClickListener(openAssistantListener);
        View btnDrawerAssistant = findViewById(R.id.btn_drawer_assistant);
        if (btnDrawerAssistant != null) btnDrawerAssistant.setOnClickListener(openAssistantListener);

        View.OnClickListener openCodingAgentsListener = v -> {
            if (drawerLayout != null && drawerLayout.isDrawerOpen(GravityCompat.START)) {
                drawerLayout.closeDrawer(GravityCompat.START);
            }
            startActivity(new Intent(this, com.termux.app.gui.AgentDashboardActivity.class));
        };
        View btnWelcomeCodingAgents = findViewById(R.id.btn_welcome_coding_agents);
        if (btnWelcomeCodingAgents != null) btnWelcomeCodingAgents.setOnClickListener(openCodingAgentsListener);
        View btnDrawerCodingAgents = findViewById(R.id.btn_drawer_coding_agents);
        if (btnDrawerCodingAgents != null) btnDrawerCodingAgents.setOnClickListener(openCodingAgentsListener);

    }

    private void updateStatusBarWorkspace() {
        TextView tvStatusWs = findViewById(R.id.tv_statusbar_workspace);
        if (tvStatusWs == null) return;
        if (workspaceDir != null && workspaceDir.exists()) {
            tvStatusWs.setText("📁 " + workspaceDir.getName());
        } else {
            tvStatusWs.setText("📁 No Workspace");
        }
    }

    private void createAndroidTemplatePrompt() {
        File base = (workspaceDir != null && workspaceDir.isDirectory())
                ? workspaceDir
                : new File(com.termux.shared.termux.TermuxConstants.TERMUX_HOME_DIR_PATH, "MyAndroidApp");
        EditText input = new EditText(this);
        input.setText(base.getAbsolutePath());
        input.setTextColor(0xFFFFFFFF);
        input.setPadding(40, 24, 40, 24);
        new AlertDialog.Builder(this)
                .setTitle("New Android App Template")
                .setMessage("Creates compileSdk 34 + AndroidX + ARM64 + Cloud Build project in:")
                .setView(input)
                .setPositiveButton("Create", (d, w) -> {
                    File target = new File(input.getText().toString().trim());
                    try {
                        String name = target.getName().isEmpty() ? "MyAndroidApp" : target.getName();
                        String pkg = "com.example." + name.toLowerCase().replaceAll("[^a-z0-9]", "");
                        if (pkg.endsWith(".")) pkg = pkg + "app";
                        com.termux.app.build.AndroidBuildConfig.createPreconfiguredTemplate(
                                target, name, pkg,
                                com.termux.shared.termux.TermuxConstants.TERMUX_PREFIX_DIR_PATH);
                        workspaceDir = target;
                        currentWorkspaceDir = target;
                        getSharedPreferences("ZeroCodePrefs", MODE_PRIVATE).edit()
                                .putString("workspace_path", target.getAbsolutePath()).apply();
                        loadFiles();
                        updateStatusBarWorkspace();
                        openDrawer();
                        Toast.makeText(this, "Android App template created!", Toast.LENGTH_LONG).show();
                    } catch (Exception e) {
                        Toast.makeText(this, "Failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void startOneTapAndroidBuild() {
        saveCurrentFile(false);
        closeDrawer();
        if (workspaceDir == null || !workspaceDir.isDirectory()) {
            Toast.makeText(this, "Open a workspace folder first.", Toast.LENGTH_SHORT).show();
            return;
        }
        com.termux.app.build.AndroidBuildManager buildManager = new com.termux.app.build.AndroidBuildManager(this);
        if (!com.termux.app.build.AndroidBuildConfig.isAndroidProject(workspaceDir)) {
            new AlertDialog.Builder(this)
                    .setTitle("No Android Project Detected")
                    .setMessage("Create a pre-configured Android App template (compileSdk 34, AndroidX, ARM64 + Cloud Build) in " + workspaceDir.getName() + "?")
                    .setPositiveButton("Create Template", (d, w) -> {
                        try {
                            String name = workspaceDir.getName().isEmpty() ? "MyAndroidApp" : workspaceDir.getName();
                            String pkg = "com.example." + name.toLowerCase().replaceAll("[^a-z0-9]", "");
                            if (pkg.endsWith(".")) pkg = pkg + "app";
                            com.termux.app.build.AndroidBuildConfig.createPreconfiguredTemplate(
                                    workspaceDir, name, pkg,
                                    com.termux.shared.termux.TermuxConstants.TERMUX_PREFIX_DIR_PATH);
                            loadFiles();
                            Toast.makeText(this, "Template created! Tap Build & Install APK again.", Toast.LENGTH_LONG).show();
                        } catch (Exception e) {
                            Toast.makeText(this, "Template error: " + e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }

        boolean heavy = com.termux.app.build.AndroidBuildConfig.isHeavyAndroidProject(workspaceDir);
        String preferred = buildManager.getBuildMode();
        String effective = com.termux.app.build.AndroidBuildConfig.resolveEffectiveMode(
                preferred, buildManager.isCloudConfigured(), heavy);

        if (heavy && com.termux.app.build.AndroidBuildConfig.MODE_LOCAL.equals(effective)) {
            new AlertDialog.Builder(this)
                    .setTitle("Compose / NDK Project Detected")
                    .setMessage("This project uses Compose or NDK. Local ARM64 build may be heavy — build locally or use Cloud Build?")
                    .setPositiveButton("Build Locally (ARM64)", (d, w) ->
                            com.termux.app.build.BuildLogDialog.runProjectBuild(
                                    this, buildManager, workspaceDir, com.termux.app.build.AndroidBuildConfig.MODE_LOCAL))
                    .setNeutralButton(buildManager.isCloudConfigured() ? "Use Cloud Build" : "Configure Cloud", (d, w) -> {
                        if (buildManager.isCloudConfigured()) {
                            com.termux.app.build.BuildLogDialog.runProjectBuild(
                                    this, buildManager, workspaceDir, com.termux.app.build.AndroidBuildConfig.MODE_CLOUD);
                        } else {
                            ActivityUtils.startActivity(this, new Intent(this, SettingsActivity.class));
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }

        com.termux.app.build.BuildLogDialog.runProjectBuild(this, buildManager, workspaceDir, effective);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CODE_OPEN_DIRECTORY && resultCode == RESULT_OK) {
            if (data != null && data.getData() != null) {
                String path = UriToPathUtils.getPathFromTreeUri(data.getData());
                if (path != null) {
                    workspaceDir = new File(path);
                    currentWorkspaceDir = workspaceDir;
                    
                    getSharedPreferences("ZeroCodePrefs", MODE_PRIVATE)
                            .edit()
                            .putString("workspace_path", workspaceDir.getAbsolutePath())
                            .apply();

                    new Thread(() -> {
                        com.termux.app.build.AndroidBuildManager bm = new com.termux.app.build.AndroidBuildManager(this);
                        com.termux.app.build.AndroidBuildConfig.syncWorkspaceAgentDocs(
                                workspaceDir,
                                com.termux.shared.termux.TermuxConstants.TERMUX_PREFIX_DIR_PATH,
                                bm.getBuildMode(),
                                bm.checkLocalToolchain().isReady(),
                                bm.getCloudSummary());
                    }, "sync-ws-md").start();
                            
                    loadFiles();
                    updateStatusBarWorkspace();
                    openDrawer();
                    Toast.makeText(this, "Workspace Opened: " + path, Toast.LENGTH_SHORT).show();
                    

                    
                    // Update Empty State UI to show Workspace is opened
                    View btnMain = findViewById(R.id.btn_open_folder_main);
                    if (btnMain != null) btnMain.setVisibility(View.GONE);
                    
                    TextView tvEmptyText = findViewById(R.id.tv_empty_state_text);
                    if (tvEmptyText != null) {
                        tvEmptyText.setText("Workspace: " + workspaceDir.getName());
                    }
                    
                    TextView tvEmptySubtext = findViewById(R.id.tv_empty_state_subtext);
                    if (tvEmptySubtext != null) {
                        tvEmptySubtext.setText("Workspace loaded successfully.\nSwipe right or click top-left menu to browse files.");
                    }
                } else {
                    Toast.makeText(this, "Could not resolve folder path. Using default Workspace.", Toast.LENGTH_SHORT).show();
                }
            }
        }
    }

    private void openDrawer() {
        if (drawerLayout != null) {
            drawerLayout.openDrawer(GravityCompat.START);
        }
    }

    private void closeDrawer() {
        if (drawerLayout != null) {
            drawerLayout.closeDrawer(GravityCompat.START);
        }
    }

    @Override
    public void onBackPressed() {
        if (drawerLayout != null && drawerLayout.isDrawerOpen(GravityCompat.START)) {
            drawerLayout.closeDrawer(GravityCompat.START);
        } else if (editorContainer != null && editorContainer.getVisibility() == View.VISIBLE) {
            if (currentEditingFile != null) {
                closeTab(currentEditingFile);
            } else {
                closeCodeEditor();
            }
        } else {
            super.onBackPressed();
        }
    }

    private void launchTerminal() {
        Intent intent = new Intent(this, TermuxActivity.class);
        if (workspaceDir != null && workspaceDir.exists()) {
            intent.putExtra("com.xyzide.execute.cwd", workspaceDir.getAbsolutePath());
        }
        startActivity(intent);
        overridePendingTransition(R.anim.slide_up, R.anim.stay);
    }

    private View btnHomeEditorSave;
    private View btnHomeEditorClose;
    private View btnHomeEditorRun;
    private View btnSettings;
    
    private LinearLayout tabContainer;
    private java.util.LinkedHashMap<File, String> openFiles = new java.util.LinkedHashMap<>();

    private void launchCodeEditor(File fileToOpen) {
        if (fileToOpen == null || !fileToOpen.exists()) return;

        if (openFiles.containsKey(fileToOpen)) {
            switchTab(fileToOpen);
            closeDrawer();
            return;
        }

        StringBuilder text = new StringBuilder();
        try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(fileToOpen))) {
            String line;
            while ((line = br.readLine()) != null) {
                text.append(line).append('\n');
            }
            openFiles.put(fileToOpen, text.toString());
        } catch (Exception e) {
            Toast.makeText(this, "Error opening file: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }

        switchTab(fileToOpen);
        closeDrawer();
    }

    private void switchTab(File fileToOpen) {
        if (currentEditingFile != null && openFiles.containsKey(currentEditingFile)) {
            openFiles.put(currentEditingFile, etHomeCode.getText().toString());
        }

        currentEditingFile = fileToOpen;
        if (tvAppTitle != null) {
            tvAppTitle.setText(fileToOpen.getName());
        }
        
        etHomeCode.setText(openFiles.get(fileToOpen));

        emptyStateContainer.setVisibility(View.GONE);
        editorContainer.setVisibility(View.VISIBLE);
        
        if (btnHomeEditorSave != null) btnHomeEditorSave.setVisibility(View.VISIBLE);
        if (btnHomeEditorClose != null) btnHomeEditorClose.setVisibility(View.VISIBLE);
        if (btnHomeEditorRun != null) btnHomeEditorRun.setVisibility(View.VISIBLE);
        if (btnSettings != null) btnSettings.setVisibility(View.GONE);

        renderTabs();
    }

    private void renderTabs() {
        if (tabContainer == null) return;
        tabContainer.removeAllViews();

        for (File file : openFiles.keySet()) {
            View tabView = getLayoutInflater().inflate(R.layout.item_editor_tab, tabContainer, false);
            TextView tvTabName = tabView.findViewById(R.id.tv_tab_filename);
            View btnTabClose = tabView.findViewById(R.id.btn_tab_close);

            tvTabName.setText(file.getName());

            if (file.equals(currentEditingFile)) {
                tabView.setBackgroundColor(getResources().getColor(R.color.zc_bg_card));
                tvTabName.setTextColor(getResources().getColor(R.color.zc_text_primary));
            } else {
                tabView.setBackgroundColor(getResources().getColor(R.color.zc_bg_dark));
                tvTabName.setTextColor(getResources().getColor(R.color.zc_text_secondary));
            }

            tabView.setOnClickListener(v -> switchTab(file));
            btnTabClose.setOnClickListener(v -> closeTab(file));

            tabContainer.addView(tabView);
        }
    }

    private void closeTab(File file) {
        java.util.List<File> order = new java.util.ArrayList<>(openFiles.keySet());
        int closedIndex = order.indexOf(file);
        openFiles.remove(file);

        if (openFiles.isEmpty()) {
            closeCodeEditor();
            return;
        }

        if (file.equals(currentEditingFile)) {
            // Focus whichever tab slid into the closed tab's slot, else the previous one.
            java.util.List<File> remaining = new java.util.ArrayList<>(openFiles.keySet());
            int nextIndex = Math.min(Math.max(closedIndex, 0), remaining.size() - 1);
            switchTab(remaining.get(nextIndex));
        } else {
            renderTabs();
        }
    }

    private void closeCodeEditor() {
        emptyStateContainer.setVisibility(View.VISIBLE);
        editorContainer.setVisibility(View.GONE);
        currentEditingFile = null;
        if (tvAppTitle != null) {
            tvAppTitle.setText(getString(R.string.app_name));
        }
        
        if (btnHomeEditorSave != null) btnHomeEditorSave.setVisibility(View.GONE);
        if (btnHomeEditorClose != null) btnHomeEditorClose.setVisibility(View.GONE);
        if (btnHomeEditorRun != null) btnHomeEditorRun.setVisibility(View.GONE);
        if (btnSettings != null) btnSettings.setVisibility(View.VISIBLE);
    }

    private void saveCurrentFile() {
        saveCurrentFile(true);
    }

    private void saveCurrentFile(boolean showToast) {
        if (currentEditingFile != null) {
            try (java.io.FileWriter fw = new java.io.FileWriter(currentEditingFile)) {
                fw.write(etHomeCode.getText().toString());
                openFiles.put(currentEditingFile, etHomeCode.getText().toString());
                if (showToast) {
                    Toast.makeText(this, "File saved successfully", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                if (showToast) {
                    Toast.makeText(this, "Failed to save file", Toast.LENGTH_SHORT).show();
                }
            }
        }
    }
    
    private void runCurrentCode() {
        if (currentEditingFile == null) return;
        saveCurrentFile();
        
        Intent intent = new Intent(this, TermuxActivity.class);
        intent.putExtra("com.xyzide.execute.cwd", currentEditingFile.getParent());
        intent.putExtra("com.xyzide.execute.file_to_run", currentEditingFile.getAbsolutePath());
        startActivity(intent);
        overridePendingTransition(R.anim.slide_up, R.anim.stay);
    }

    // -----------------------------------------------------
    // Workspace Drawer Logic
    // -----------------------------------------------------

    private View layoutGitWorkspace;
    private RecyclerView recyclerGitFiles;
    private GitFileAdapter gitFileAdapter;
    private EditText etGitCommitMessage;
    private View btnGitCommit;
    private View btnGitRefresh;
    private TextView tvTabFiles;
    private TextView tvTabGit;

    private void setupWorkspaceDrawer() {
        recyclerWorkspace = findViewById(R.id.recycler_workspace);
        if (recyclerWorkspace != null) {
            recyclerWorkspace.setLayoutManager(new LinearLayoutManager(this));
            fileAdapter = new FileAdapter();
            recyclerWorkspace.setAdapter(fileAdapter);
        }

        // Git Setup
        layoutGitWorkspace = findViewById(R.id.layout_git_workspace);
        recyclerGitFiles = findViewById(R.id.recycler_git_files);
        if (recyclerGitFiles != null) {
            recyclerGitFiles.setLayoutManager(new LinearLayoutManager(this));
            gitFileAdapter = new GitFileAdapter();
            recyclerGitFiles.setAdapter(gitFileAdapter);
        }

        tvTabFiles = findViewById(R.id.tab_files);
        tvTabGit = findViewById(R.id.tab_git);
        if (tvTabFiles != null && tvTabGit != null) {
            tvTabFiles.setOnClickListener(v -> showWorkspaceTab(true));
            tvTabGit.setOnClickListener(v -> showWorkspaceTab(false));
        }

        etGitCommitMessage = findViewById(R.id.et_git_commit_message);
        btnGitCommit = findViewById(R.id.btn_git_commit);
        if (btnGitCommit != null) {
            btnGitCommit.setOnClickListener(v -> {
                String message = etGitCommitMessage.getText().toString().trim();
                if (message.isEmpty()) {
                    Toast.makeText(this, "Please enter a commit message", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (workspaceDir == null) return;
                Toast.makeText(this, "Committing and pushing...", Toast.LENGTH_SHORT).show();
                GitManager.commitAndPush(workspaceDir.getAbsolutePath(), message, new GitManager.GitCommandCallback() {
                    @Override
                    public void onSuccess(String output) {
                        Toast.makeText(ZeroCodeHomeActivity.this, "Successfully Pushed!", Toast.LENGTH_LONG).show();
                        etGitCommitMessage.setText("");
                        refreshGitStatus();
                    }

                    @Override
                    public void onError(String error) {
                        Toast.makeText(ZeroCodeHomeActivity.this, "Git Error: " + error, Toast.LENGTH_LONG).show();
                    }
                });
            });
        }

        btnGitRefresh = findViewById(R.id.btn_git_refresh);
        if (btnGitRefresh != null) {
            btnGitRefresh.setOnClickListener(v -> refreshGitStatus());
        }

        View btnExit = findViewById(R.id.btn_workspace_exit);
        if (btnExit != null) {
            btnExit.setOnClickListener(v -> {
                workspaceDir = null;
                currentWorkspaceDir = null;
                observeDirectory(null);
                getSharedPreferences("ZeroCodePrefs", MODE_PRIVATE).edit().remove("workspace_path").apply();
                
                View btnMain = findViewById(R.id.btn_open_folder_main);
                if (btnMain != null) btnMain.setVisibility(View.VISIBLE);
                
                TextView tvEmptyText = findViewById(R.id.tv_empty_state_text);
                if (tvEmptyText != null) tvEmptyText.setText(getString(R.string.app_name));
                
                TextView tvEmptySubtext = findViewById(R.id.tv_empty_state_subtext);
                if (tvEmptySubtext != null) tvEmptySubtext.setText("Swipe right or tap the top-left menu to browse your workspace.");
                
                if (fileAdapter != null) fileAdapter.setFiles(new java.util.ArrayList<>());
                updateStatusBarWorkspace();
                closeDrawer();
                Toast.makeText(this, "Workspace Closed", Toast.LENGTH_SHORT).show();
            });
        }

        View btnNewFolder = findViewById(R.id.btn_workspace_new_folder);
        if (btnNewFolder != null) {
            btnNewFolder.setOnClickListener(v -> showCreateDialog(true));
        }

        View btnNewFile = findViewById(R.id.btn_workspace_new_file);
        if (btnNewFile != null) {
            btnNewFile.setOnClickListener(v -> showCreateDialog(false));
        }

        View btnProjectMap = findViewById(R.id.btn_workspace_project_map);
        if (btnProjectMap != null) {
            btnProjectMap.setOnClickListener(v -> {
                if (workspaceDir != null && workspaceDir.exists()) {
                    android.content.Intent intent = new android.content.Intent(this, ProjectMapActivity.class);
                    intent.putExtra("workspace_path", workspaceDir.getAbsolutePath());
                    startActivity(intent);
                } else {
                    Toast.makeText(this, "No workspace opened", Toast.LENGTH_SHORT).show();
                }
            });
        }

        currentWorkspaceDir = workspaceDir;
        loadFiles();
        refreshGitStatus();
    }

    private void showWorkspaceTab(boolean showFiles) {
        if (showFiles) {
            tvTabFiles.setBackgroundColor(0xFF333333); // Highlight
            tvTabFiles.setTextColor(0xFFE0E0E0);
            tvTabGit.setBackgroundColor(0x00000000); // Transparent
            tvTabGit.setTextColor(0xFF808080);
            
            recyclerWorkspace.setVisibility(View.VISIBLE);
            layoutGitWorkspace.setVisibility(View.GONE);
            findViewById(R.id.btn_workspace_new_folder).setVisibility(View.VISIBLE);
            findViewById(R.id.btn_workspace_new_file).setVisibility(View.VISIBLE);
            findViewById(R.id.btn_workspace_project_map).setVisibility(View.VISIBLE);
        } else {
            tvTabGit.setBackgroundColor(0xFF333333); // Highlight
            tvTabGit.setTextColor(0xFFE0E0E0);
            tvTabFiles.setBackgroundColor(0x00000000); // Transparent
            tvTabFiles.setTextColor(0xFF808080);
            
            recyclerWorkspace.setVisibility(View.GONE);
            layoutGitWorkspace.setVisibility(View.VISIBLE);
            findViewById(R.id.btn_workspace_new_folder).setVisibility(View.GONE);
            findViewById(R.id.btn_workspace_new_file).setVisibility(View.GONE);
            findViewById(R.id.btn_workspace_project_map).setVisibility(View.GONE);
            
            refreshGitStatus();
        }
    }

    private void refreshGitStatus() {
        if (workspaceDir != null && workspaceDir.exists()) {
            GitManager.getStatus(workspaceDir.getAbsolutePath(), new GitManager.GitStatusCallback() {
                @Override
                public void onStatusResult(List<GitFile> files) {
                    if (gitFileAdapter != null) {
                        gitFileAdapter.setFiles(files);
                    }
                    TextView tvCount = findViewById(R.id.tv_git_changes_count);
                    if (tvCount != null) {
                        tvCount.setText("CHANGES (" + files.size() + ")");
                    }
                }

                @Override
                public void onError(String error) {
                    // Ignore or show subtle error if not a git repo
                }
            });
        }
    }

    private void loadFiles() {
        if (!workspaceVisible || fileAdapter == null) return;
        File directory = currentWorkspaceDir;
        File root = workspaceDir;
        observeDirectory(directory);
        if (directory == null) return;
        if (listingInProgress) {
            listingRequested = true;
            return;
        }

        listingInProgress = true;
        fileReader.execute(() -> {
            List<File> files = new ArrayList<>();
            try {
                File[] children = directory.listFiles();
                if (children != null) {
                    java.util.Collections.addAll(files, children);
                    Set<File> folders = new HashSet<>();
                    for (File child : children) {
                        if (child.isDirectory()) folders.add(child);
                    }
                    files.sort((left, right) -> {
                        int byType = Boolean.compare(folders.contains(right), folders.contains(left));
                        return byType != 0 ? byType : left.getName().compareToIgnoreCase(right.getName());
                    });
                }
            } catch (SecurityException ignored) {
                // Access may be revoked while a shared-storage directory is open.
            }
            if (root != null && !directory.equals(root)) files.add(0, new File(directory, ".."));
            workspaceHandler.post(() -> {
                listingInProgress = false;
                if (workspaceVisible && directory.equals(currentWorkspaceDir)
                        && java.util.Objects.equals(root, workspaceDir)) {
                    fileAdapter.setFiles(files);
                    TextView title = findViewById(R.id.tv_empty_state_text);
                    if (title != null) title.setText("Workspace: " + directory.getName());
                }
                if (listingRequested) {
                    listingRequested = false;
                    loadFiles();
                }
            });
        });
    }

    private void showCreateDialog(boolean isFolder) {
        if (currentWorkspaceDir == null) {
            Toast.makeText(this, "Please open a workspace folder first", Toast.LENGTH_SHORT).show();
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(isFolder ? "New Folder" : "New File");

        final EditText input = new EditText(this);
        input.setHint("Name");
        builder.setView(input);

        builder.setPositiveButton("Create", (dialog, which) -> {
            String name = input.getText().toString().trim();
            if (!isSafeFileName(name)) {
                Toast.makeText(this, "Invalid name (no /, \\, or ..)", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!name.isEmpty()) {
                File newFile = new File(currentWorkspaceDir, name);
                try {
                    boolean success = false;
                    if (isFolder) {
                        success = newFile.mkdir();
                    } else {
                        success = newFile.createNewFile();
                    }
                    if (success) {
                        loadFiles();
                    } else {
                        Toast.makeText(this, "Failed to create", Toast.LENGTH_SHORT).show();
                    }
                } catch (IOException e) {
                    Toast.makeText(this, "Error: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            }
        });
        builder.setNegativeButton("Cancel", (dialog, which) -> dialog.cancel());
        builder.show();
    }

    private void showRenameDialog(File file) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle("Rename");

        final EditText input = new EditText(this);
        input.setText(file.getName());
        builder.setView(input);

        builder.setPositiveButton("Rename", (dialog, which) -> {
            String newName = input.getText().toString().trim();
            if (!isSafeFileName(newName)) {
                Toast.makeText(this, "Invalid name (no /, \\, or ..)", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!newName.isEmpty() && !newName.equals(file.getName())) {
                File renamedFile = new File(file.getParentFile(), newName);
                if (file.renameTo(renamedFile)) {
                    loadFiles();
                } else {
                    Toast.makeText(this, "Failed to rename", Toast.LENGTH_SHORT).show();
                }
            }
        });
        builder.setNegativeButton("Cancel", (dialog, which) -> dialog.cancel());
        builder.show();
    }

    private static boolean isSafeFileName(String name) {
        if (name == null || name.isEmpty()) return false;
        if (".".equals(name) || "..".equals(name)) return false;
        return !name.contains("/") && !name.contains("\\") && !name.contains("\0");
    }

    private void deleteFileOrFolder(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteFileOrFolder(child);
                }
            }
        }
        file.delete();
    }

    // -----------------------------------------------------
    // RecyclerView Adapter for Files
    // -----------------------------------------------------

    private class FileAdapter extends RecyclerView.Adapter<FileAdapter.FileViewHolder> {

        private List<File> files = new ArrayList<>();

        public void setFiles(List<File> newFiles) {
            this.files = newFiles;
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public FileViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_file, parent, false);
            return new FileViewHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull FileViewHolder holder, int position) {
            File file = files.get(position);
            holder.itemName.setText(file.getName());

            FileExplorerAdapter.bindFileIcon(holder.itemIcon, file);

            holder.itemView.setOnClickListener(v -> {
                if (file.getName().equals("..")) {
                    currentWorkspaceDir = currentWorkspaceDir.getParentFile();
                    loadFiles();
                } else if (file.isDirectory()) {
                    currentWorkspaceDir = file;
                    loadFiles();
                } else if (file.getName().endsWith(".db") || file.getName().endsWith(".sqlite") || file.getName().endsWith(".db3")) {
                    Toast.makeText(ZeroCodeHomeActivity.this, "Opening Database Viewer...", Toast.LENGTH_SHORT).show();
                    Intent intent = new Intent(ZeroCodeHomeActivity.this, com.termux.app.database.DatabaseViewerActivity.class);
                    intent.putExtra("db_path", file.getAbsolutePath());
                    startActivity(intent);
                } else {
                    Toast.makeText(ZeroCodeHomeActivity.this, "Opening file in editor...", Toast.LENGTH_SHORT).show();
                    launchCodeEditor(file);
                }
            });

            holder.itemMenu.setOnClickListener(v -> {
                PopupMenu popup = new PopupMenu(ZeroCodeHomeActivity.this, holder.itemMenu);
                popup.getMenu().add(0, 1, 0, "Rename");
                popup.getMenu().add(0, 2, 1, "Delete");
                popup.setOnMenuItemClickListener(item -> {
                    switch (item.getItemId()) {
                        case 1:
                            showRenameDialog(file);
                            return true;
                        case 2:
                            new AlertDialog.Builder(ZeroCodeHomeActivity.this)
                                    .setTitle("Delete " + file.getName() + "?")
                                    .setPositiveButton("Delete", (d, w) -> {
                                        deleteFileOrFolder(file);
                                        loadFiles();
                                        
                                    })
                                    .setNegativeButton("Cancel", null)
                                    .show();
                            return true;
                        default:
                            return false;
                    }
                });
                popup.show();
            });
        }

        @Override
        public int getItemCount() {
            return files.size();
        }

        class FileViewHolder extends RecyclerView.ViewHolder {
            ImageView itemIcon;
            TextView itemName;
            View itemMenu;

            public FileViewHolder(@NonNull View itemView) {
                super(itemView);
                itemIcon = itemView.findViewById(R.id.item_icon);
                itemName = itemView.findViewById(R.id.item_name);
                itemMenu = itemView.findViewById(R.id.item_menu);
            }
        }
    }
}
