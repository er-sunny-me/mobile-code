package com.termux.app.assistant;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.browser.BrowserActivity;
import com.termux.app.gui.AgentRunner;
import com.termux.app.terminal.CLIAgentManager;
import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * Unified Personal AI Assistant hub:
 * <ul>
 *   <li><b>Launch &amp; Engines:</b> Install, configure, and launch OpenClaw, Hermes Agent, or custom personal assistants.</li>
 *   <li><b>Easy Setup:</b> 1-screen setup for Name, AI Provider, Model, API Key, Language &amp; Style.</li>
 *   <li><b>Permissions Manager:</b> Safe / Balanced / Power User presets, Allow/Ask/Deny per capability, OS permission checks, and live Audit Log.</li>
 *   <li><b>Advanced:</b> Custom system prompt (SOUL.md), Base URL, Temperature/Tokens/Steps, Gateway port, Heartbeat, CLI Flags, Extra Env, Memory notes.</li>
 * </ul>
 */
public class PersonalAssistantActivity extends AppCompatActivity {

    public static final String EXTRA_INITIAL_TAB = "initial_tab";
    private static final int REQ_POST_NOTIFICATIONS = 4201;

    private static final int[] HEARTBEAT_VALUES = {0, 15, 30, 60};
    private static final String[] HEARTBEAT_LABELS = {
            "Off (Manual only)", "Every 15 min", "Every 30 min", "Every 60 min"
    };

    private PersonalAssistantManager paManager;
    private AssistantPermissionManager permManager;
    private AgentRunner installRunner;
    private AgentRunner installFixRunner;

    // Tabs & panels
    private TextView tabEngines, tabEasy, tabPermissions, tabAdvanced;
    private View panelEngines, panelEasy, panelPermissions, panelAdvanced;
    private TextView tvBridgeBadge;

    // Install banner
    private View installBanner;
    private TextView tvInstallStatus;

    // Engines panel
    private TextView tvHeroTitle, tvHeroStatus, tvHeroSubtitle;
    private EditText etQuickPrompt;
    private LinearLayout llEnginesContainer;

    // Easy setup panel
    private EditText etDisplayName, etModel, etApiKey;
    private Spinner spinnerLanguage, spinnerTone, spinnerProvider;
    private LinearLayout llModelChips;
    private SwitchCompat swMemoryEnabled;
    private boolean suppressProviderInit = true;

    // Permissions panel
    private TextView btnPresetSafe, btnPresetBalanced, btnPresetPower, tvPresetSummary, tvAuditLog;
    private LinearLayout llScopeRows, llOsPermRows;

    // Advanced panel
    private EditText etSystemPrompt, etBaseUrl, etTemp, etMaxTokens, etMaxSteps;
    private EditText etGatewayPort, etWorkspace, etExtraFlags, etExtraEnv, etMemoryNotes;
    private Spinner spinnerHeartbeat;
    private SwitchCompat swConfirmRisky, swBgDaemon, swWakeLock;

    private int activeTabIndex = 0;

    // Inline card download/install progress state
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean probingEngines = false;
    private String installingEngineId = null;
    private int installingProgress = 0;
    private String installingStageMsg = "";
    private final Runnable progressPulseRunnable = new Runnable() {
        @Override
        public void run() {
            if (installingEngineId == null || isFinishing() || isDestroyed()) return;
            if (installingProgress < 88) {
                installingProgress = Math.min(88, installingProgress + 2);
                updateActiveInstallCardUi();
            }
            mainHandler.postDelayed(this, 1100);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_personal_assistant);

        paManager = new PersonalAssistantManager(this);
        permManager = new AssistantPermissionManager(this);
        installRunner = new AgentRunner();
        installFixRunner = new AgentRunner();

        AssistantBridgeServer.ensureStarted(this);
        paManager.syncAssistantFilesOnDisk();

        bindViews();
        setupSpinners();
        setupActions();
        loadConfigIntoForms();

        int initialTab = getIntent() != null ? getIntent().getIntExtra(EXTRA_INITIAL_TAB, 0) : 0;
        selectTab(initialTab);
        refreshAllDynamicViews();
    }

    @Override
    protected void onResume() {
        super.onResume();
        AssistantBridgeServer.ensureStarted(this);
        refreshBridgeBadge();
        renderPermissionManager();
        refreshEngineListAsync();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacks(progressPulseRunnable);
        if (installRunner != null) installRunner.cancel();
        if (installFixRunner != null) installFixRunner.cancel();
    }

    private void bindViews() {
        tvBridgeBadge = findViewById(R.id.tv_pa_bridge_badge);

        tabEngines = findViewById(R.id.tab_pa_engines);
        tabEasy = findViewById(R.id.tab_pa_easy);
        tabPermissions = findViewById(R.id.tab_pa_permissions);
        tabAdvanced = findViewById(R.id.tab_pa_advanced);

        panelEngines = findViewById(R.id.panel_pa_engines);
        panelEasy = findViewById(R.id.panel_pa_easy);
        panelPermissions = findViewById(R.id.panel_pa_permissions);
        panelAdvanced = findViewById(R.id.panel_pa_advanced);

        installBanner = findViewById(R.id.pa_install_banner);
        tvInstallStatus = findViewById(R.id.tv_pa_install_status);

        tvHeroTitle = findViewById(R.id.tv_pa_hero_title);
        tvHeroStatus = findViewById(R.id.tv_pa_hero_status);
        tvHeroSubtitle = findViewById(R.id.tv_pa_hero_subtitle);
        etQuickPrompt = findViewById(R.id.et_pa_quick_prompt);
        llEnginesContainer = findViewById(R.id.ll_pa_engines_container);

        etDisplayName = findViewById(R.id.et_pa_display_name);
        spinnerLanguage = findViewById(R.id.spinner_pa_language);
        spinnerTone = findViewById(R.id.spinner_pa_tone);
        spinnerProvider = findViewById(R.id.spinner_pa_provider);
        llModelChips = findViewById(R.id.ll_pa_model_chips);
        etModel = findViewById(R.id.et_pa_model);
        etApiKey = findViewById(R.id.et_pa_api_key);
        swMemoryEnabled = findViewById(R.id.sw_pa_memory_enabled);

        btnPresetSafe = findViewById(R.id.btn_preset_safe);
        btnPresetBalanced = findViewById(R.id.btn_preset_balanced);
        btnPresetPower = findViewById(R.id.btn_preset_power);
        tvPresetSummary = findViewById(R.id.tv_pa_preset_summary);
        llScopeRows = findViewById(R.id.ll_pa_scope_rows);
        llOsPermRows = findViewById(R.id.ll_pa_os_perm_rows);
        tvAuditLog = findViewById(R.id.tv_pa_audit_log);

        etSystemPrompt = findViewById(R.id.et_pa_system_prompt);
        etBaseUrl = findViewById(R.id.et_pa_base_url);
        etTemp = findViewById(R.id.et_pa_temperature);
        etMaxTokens = findViewById(R.id.et_pa_max_tokens);
        etMaxSteps = findViewById(R.id.et_pa_max_steps);
        etGatewayPort = findViewById(R.id.et_pa_gateway_port);
        spinnerHeartbeat = findViewById(R.id.spinner_pa_heartbeat);
        swConfirmRisky = findViewById(R.id.sw_pa_confirm_risky);
        swBgDaemon = findViewById(R.id.sw_pa_bg_daemon);
        swWakeLock = findViewById(R.id.sw_pa_wake_lock);
        etWorkspace = findViewById(R.id.et_pa_workspace);
        etExtraFlags = findViewById(R.id.et_pa_extra_flags);
        etExtraEnv = findViewById(R.id.et_pa_extra_env);
        etMemoryNotes = findViewById(R.id.et_pa_memory_notes);
    }

    private void setupSpinners() {
        ArrayAdapter<String> langAdapter = new ArrayAdapter<>(
                this, R.layout.spinner_item_white, PersonalAssistantManager.LANGUAGE_LABELS);
        langAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item_white);
        spinnerLanguage.setAdapter(langAdapter);

        ArrayAdapter<String> toneAdapter = new ArrayAdapter<>(
                this, R.layout.spinner_item_white, PersonalAssistantManager.TONE_LABELS);
        toneAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item_white);
        spinnerTone.setAdapter(toneAdapter);

        ArrayAdapter<String> providerAdapter = new ArrayAdapter<>(
                this, R.layout.spinner_item_white, PersonalAssistantManager.PROVIDER_LABELS);
        providerAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item_white);
        spinnerProvider.setAdapter(providerAdapter);

        ArrayAdapter<String> hbAdapter = new ArrayAdapter<>(
                this, R.layout.spinner_item_white, HEARTBEAT_LABELS);
        hbAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item_white);
        spinnerHeartbeat.setAdapter(hbAdapter);

        spinnerProvider.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                String providerId = PersonalAssistantManager.PROVIDER_IDS[pos];
                renderModelSuggestionChips(providerId);
                if (suppressProviderInit) {
                    suppressProviderInit = false;
                    return;
                }
                etModel.setText(PersonalAssistantManager.defaultModelForProvider(providerId));
                String defaultUrl = PersonalAssistantManager.defaultBaseUrlForProvider(providerId);
                if (!defaultUrl.isEmpty()) {
                    etBaseUrl.setText(defaultUrl);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    private void setupActions() {
        findViewById(R.id.btn_pa_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_pa_add_custom).setOnClickListener(v -> showCustomAssistantDialog(null));
        findViewById(R.id.btn_pa_refresh).setOnClickListener(v -> {
            paManager.syncAssistantFilesOnDisk();
            refreshAllDynamicViews();
            Toast.makeText(this, "Assistant status refreshed", Toast.LENGTH_SHORT).show();
        });

        tabEngines.setOnClickListener(v -> selectTab(0));
        tabEasy.setOnClickListener(v -> selectTab(1));
        tabPermissions.setOnClickListener(v -> selectTab(2));
        tabAdvanced.setOnClickListener(v -> selectTab(3));

        findViewById(R.id.btn_pa_cancel_install).setOnClickListener(v -> {
            if (installRunner != null) installRunner.cancel();
            stopInstallProgress();
            installBanner.setVisibility(View.GONE);
            refreshAllDynamicViews();
        });

        findViewById(R.id.btn_pa_quick_ask).setOnClickListener(v -> {
            String prompt = etQuickPrompt.getText().toString().trim();
            launchDefaultOrInstallFirst(prompt, false);
        });
        findViewById(R.id.btn_pa_launch_tui).setOnClickListener(v ->
                launchDefaultOrInstallFirst("", false));
        findViewById(R.id.btn_pa_start_gateway).setOnClickListener(v ->
                launchDefaultOrInstallFirst("", true));
        findViewById(R.id.btn_pa_open_gateway_browser).setOnClickListener(v -> {
            int port = paManager.getConfig().gatewayPort;
            new Thread(() -> {
                boolean up = false;
                try (java.net.Socket s = new java.net.Socket()) {
                    s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 600);
                    up = true;
                } catch (Exception ignored) {
                }
                final boolean gatewayUp = up;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (gatewayUp) {
                        Intent intent = new Intent(this, BrowserActivity.class);
                        intent.putExtra(BrowserActivity.EXTRA_URL, "http://127.0.0.1:" + port);
                        startActivity(intent);
                    } else {
                        Toast.makeText(this,
                                "Gateway not listening on port " + port + " yet — starting Gateway…",
                                Toast.LENGTH_LONG).show();
                        launchDefaultOrInstallFirst("", true);
                    }
                });
            }, "pa-gw-probe").start();
        });

        findViewById(R.id.btn_pa_save_easy).setOnClickListener(v -> saveEasyAndAdvanced(true));
        findViewById(R.id.btn_pa_save_advanced).setOnClickListener(v -> saveEasyAndAdvanced(false));

        findViewById(R.id.btn_pa_sync_cli).setOnClickListener(v -> {
            paManager.syncAssistantFilesOnDisk();
            paManager.syncTerminalRegistrationIfEnabled();
            Toast.makeText(this, "Synced SOUL.md, permissions & xyzide-assist CLI", Toast.LENGTH_SHORT).show();
        });
        findViewById(R.id.btn_pa_reset_defaults).setOnClickListener(v ->
                new AlertDialog.Builder(this)
                        .setTitle("Reset Assistant Defaults?")
                        .setMessage("Resets assistant settings (API key stays safe). Continue?")
                        .setPositiveButton("Reset", (d, w) -> {
                            paManager.resetDefaults();
                            loadConfigIntoForms();
                            refreshAllDynamicViews();
                            Toast.makeText(this, "Reset to defaults", Toast.LENGTH_SHORT).show();
                        })
                        .setNegativeButton("Cancel", null)
                        .show());
        findViewById(R.id.btn_pa_clear_memory).setOnClickListener(v -> {
            paManager.writeMemoryText("");
            etMemoryNotes.setText("");
            Toast.makeText(this, "Personal memory cleared", Toast.LENGTH_SHORT).show();
        });

        btnPresetSafe.setOnClickListener(v -> {
            permManager.applyPreset(AssistantPermissionManager.AccessPreset.SAFE);
            renderPermissionManager();
        });
        btnPresetBalanced.setOnClickListener(v -> {
            permManager.applyPreset(AssistantPermissionManager.AccessPreset.BALANCED);
            renderPermissionManager();
        });
        btnPresetPower.setOnClickListener(v -> {
            permManager.applyPreset(AssistantPermissionManager.AccessPreset.POWER_USER);
            renderPermissionManager();
        });

        findViewById(R.id.btn_pa_audit_refresh).setOnClickListener(v ->
                tvAuditLog.setText(permManager.getAuditLogPreview()));
        findViewById(R.id.btn_pa_audit_clear).setOnClickListener(v -> {
            permManager.clearAuditLog();
            tvAuditLog.setText(permManager.getAuditLogPreview());
        });
    }

    private void selectTab(int index) {
        activeTabIndex = Math.max(0, Math.min(3, index));
        panelEngines.setVisibility(activeTabIndex == 0 ? View.VISIBLE : View.GONE);
        panelEasy.setVisibility(activeTabIndex == 1 ? View.VISIBLE : View.GONE);
        panelPermissions.setVisibility(activeTabIndex == 2 ? View.VISIBLE : View.GONE);
        panelAdvanced.setVisibility(activeTabIndex == 3 ? View.VISIBLE : View.GONE);

        styleTab(tabEngines, activeTabIndex == 0);
        styleTab(tabEasy, activeTabIndex == 1);
        styleTab(tabPermissions, activeTabIndex == 2);
        styleTab(tabAdvanced, activeTabIndex == 3);

        if (activeTabIndex == 2) renderPermissionManager();
    }

    private static void styleTab(TextView tab, boolean selected) {
        tab.setBackgroundResource(selected ? R.drawable.bg_btn_install_pill : R.drawable.bg_settings_row);
        tab.setTextColor(selected ? 0xFFFFFFFF : 0xFFD1D5DB);
    }

    private void refreshAllDynamicViews() {
        refreshBridgeBadge();
        refreshHeroCard(null);
        refreshEngineListAsync();
        renderPermissionManager();
    }

    private void refreshBridgeBadge() {
        int port = AssistantBridgeServer.getActivePort();
        if (port > 0) {
            tvBridgeBadge.setText("● Bridge live on 127.0.0.1:" + port);
            tvBridgeBadge.setTextColor(0xFF4ADE80);
        } else {
            tvBridgeBadge.setText("○ Bridge starting…");
            tvBridgeBadge.setTextColor(0xFFFBBF24);
        }
    }

    private void loadConfigIntoForms() {
        PersonalAssistantManager.AssistantConfig cfg = paManager.getConfig();
        suppressProviderInit = true;
        etDisplayName.setText(cfg.displayName);
        spinnerLanguage.setSelection(indexOf(PersonalAssistantManager.LANGUAGE_IDS, cfg.language));
        spinnerTone.setSelection(indexOf(PersonalAssistantManager.TONE_IDS, cfg.tone));

        int provIdx = indexOf(PersonalAssistantManager.PROVIDER_IDS, cfg.provider);
        spinnerProvider.setSelection(provIdx);
        renderModelSuggestionChips(cfg.provider);
        etModel.setText(cfg.modelName);
        etApiKey.setText(cfg.apiKey);
        swMemoryEnabled.setChecked(cfg.memoryEnabled);

        etSystemPrompt.setText(cfg.systemPrompt);
        etBaseUrl.setText(cfg.customBaseUrl);
        etTemp.setText(String.format(Locale.US, "%.2f", cfg.temperature));
        etMaxTokens.setText(String.valueOf(cfg.maxTokens));
        etMaxSteps.setText(String.valueOf(cfg.maxToolSteps));
        etGatewayPort.setText(String.valueOf(cfg.gatewayPort));
        swConfirmRisky.setChecked(cfg.confirmRiskyActions);
        swBgDaemon.setChecked(cfg.backgroundDaemon);
        swWakeLock.setChecked(cfg.wakeLock);
        etWorkspace.setText(cfg.workspacePath);
        etExtraFlags.setText(cfg.extraFlags);
        etExtraEnv.setText(cfg.extraEnvVars);
        etMemoryNotes.setText(paManager.readMemoryText());

        int hbIdx = 0;
        for (int i = 0; i < HEARTBEAT_VALUES.length; i++) {
            if (HEARTBEAT_VALUES[i] == cfg.heartbeatMinutes) {
                hbIdx = i;
                break;
            }
        }
        spinnerHeartbeat.setSelection(hbIdx);
    }

    private void saveEasyAndAdvanced(boolean fromEasyTab) {
        PersonalAssistantManager.AssistantConfig cfg = paManager.getConfig();
        cfg.displayName = etDisplayName.getText().toString().trim();
        cfg.language = PersonalAssistantManager.LANGUAGE_IDS[spinnerLanguage.getSelectedItemPosition()];
        cfg.tone = PersonalAssistantManager.TONE_IDS[spinnerTone.getSelectedItemPosition()];
        cfg.provider = PersonalAssistantManager.PROVIDER_IDS[spinnerProvider.getSelectedItemPosition()];
        cfg.modelName = etModel.getText().toString().trim();
        cfg.apiKey = etApiKey.getText().toString().trim();
        cfg.memoryEnabled = swMemoryEnabled.isChecked();
        cfg.showInTerminalSelector = false;

        if (!fromEasyTab) {
            cfg.systemPrompt = etSystemPrompt.getText().toString().trim();
            cfg.customBaseUrl = etBaseUrl.getText().toString().trim();
            cfg.temperature = parseFloatOrDefault(etTemp.getText().toString(), 0.7f);
            cfg.maxTokens = parseIntOrDefault(etMaxTokens.getText().toString(), 4096);
            cfg.maxToolSteps = parseIntOrDefault(etMaxSteps.getText().toString(), 15);
            cfg.gatewayPort = parseIntOrDefault(etGatewayPort.getText().toString(), 18789);
            cfg.confirmRiskyActions = swConfirmRisky.isChecked();
            cfg.backgroundDaemon = swBgDaemon.isChecked();
            cfg.wakeLock = swWakeLock.isChecked();
            cfg.heartbeatMinutes = HEARTBEAT_VALUES[spinnerHeartbeat.getSelectedItemPosition()];
            cfg.workspacePath = etWorkspace.getText().toString().trim();
            cfg.extraFlags = etExtraFlags.getText().toString().trim();
            cfg.extraEnvVars = etExtraEnv.getText().toString().trim();
            paManager.writeMemoryText(etMemoryNotes.getText().toString());
        }

        paManager.saveConfig(cfg);
        refreshHeroCard(null);
        Toast.makeText(this,
                fromEasyTab ? "Easy config saved & synced" : "Advanced config saved & synced",
                Toast.LENGTH_SHORT).show();
    }

    private void renderModelSuggestionChips(String providerId) {
        llModelChips.removeAllViews();
        String[] models = PersonalAssistantManager.suggestedModelsForProvider(providerId);
        for (String model : models) {
            TextView chip = new TextView(this);
            chip.setText(model);
            chip.setTextColor(0xFF93C5FD);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            chip.setBackgroundResource(R.drawable.bg_fab_dark);
            chip.setPadding(dp(12), dp(6), dp(12), dp(6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(6));
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> etModel.setText(model));
            llModelChips.addView(chip);
        }
    }

    private void refreshHeroCard(Boolean knownInstalled) {
        PersonalAssistantManager.AssistantEngine engine = paManager.getActiveEngine();
        PersonalAssistantManager.AssistantConfig cfg = paManager.getConfig();
        tvHeroTitle.setText(engine.emoji + " " + cfg.displayName + " · " + engine.name + " ★ Default");
        String provLabel = PersonalAssistantManager.PROVIDER_LABELS[indexOf(PersonalAssistantManager.PROVIDER_IDS, cfg.provider)];
        tvHeroSubtitle.setText(provLabel + " (" + cfg.modelName + ") · Policy: " + permManager.getActivePreset().label);
        Button btnLaunchTui = findViewById(R.id.btn_pa_launch_tui);
        if (btnLaunchTui != null) {
            btnLaunchTui.setText("Start " + engine.name);
        }

        if (knownInstalled != null) {
            applyStatusPill(tvHeroStatus, knownInstalled);
        }
    }

    private void launchDefaultOrInstallFirst(String prompt, boolean gatewayMode) {
        final PersonalAssistantManager.AssistantEngine active = paManager.getActiveEngine();
        new Thread(() -> {
            boolean installed = paManager.isEngineInstalled(active);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!installed) {
                    Toast.makeText(this, active.name + " (Default) is not installed yet — installing now…",
                            Toast.LENGTH_LONG).show();
                    installEngine(active);
                } else {
                    launchAssistantInTerminal(active, prompt, gatewayMode);
                }
            });
        }, "pa-default-check").start();
    }

    private void refreshEngineListAsync() {
        if (probingEngines || installingEngineId != null) return;
        probingEngines = true;
        new Thread(() -> {
            try {
                List<PersonalAssistantManager.AssistantEngine> engines = paManager.getAllEngines();
                boolean[] installedFlags = paManager.getInstalledFlagsBatch(engines);
                PersonalAssistantManager.AssistantEngine active = paManager.getActiveEngine();
                boolean activeInstalled = false;
                for (int i = 0; i < engines.size(); i++) {
                    if (engines.get(i).id.equals(active.id)) {
                        activeInstalled = installedFlags[i];
                        break;
                    }
                }
                final boolean finalActiveInstalled = activeInstalled;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    refreshHeroCard(finalActiveInstalled);
                    if (installingEngineId == null) {
                        renderEngineCards(engines, installedFlags);
                    }
                });
            } finally {
                probingEngines = false;
            }
        }, "pa-engine-probe").start();
    }

    private void renderEngineCards(List<PersonalAssistantManager.AssistantEngine> engines, boolean[] installedFlags) {
        llEnginesContainer.removeAllViews();
        String activeId = paManager.getActiveEngine().id;
        LayoutInflater inflater = LayoutInflater.from(this);

        for (int i = 0; i < engines.size(); i++) {
            PersonalAssistantManager.AssistantEngine engine = engines.get(i);
            boolean installed = installedFlags[i];
            boolean isActive = engine.id.equals(activeId);

            View card = inflater.inflate(R.layout.item_assistant_engine, llEnginesContainer, false);
            card.setTag(engine.id);
            TextView tvTitle = card.findViewById(R.id.tv_engine_title);
            TextView tvBadge = card.findViewById(R.id.tv_engine_badge);
            TextView tvDesc = card.findViewById(R.id.tv_engine_desc);
            TextView btnInstall = card.findViewById(R.id.btn_engine_install);
            TextView btnSelect = card.findViewById(R.id.btn_engine_select);
            TextView btnLaunch = card.findViewById(R.id.btn_engine_launch);
            TextView btnDelete = card.findViewById(R.id.btn_engine_delete);

            tvTitle.setText(engine.emoji + " " + engine.name + (isActive ? "  ★ Default" : ""));
            tvDesc.setText(engine.description);
            applyStatusPill(tvBadge, installed);

            boolean thisInstalling = engine.id.equals(installingEngineId);
            if (installed && !thisInstalling) {
                // Once installed, hide the Install button completely as requested.
                btnInstall.setVisibility(View.GONE);
            } else {
                btnInstall.setVisibility(View.VISIBLE);
                btnInstall.setText(thisInstalling ? "Installing…" : "Install");
                btnInstall.setEnabled(!thisInstalling);
                btnInstall.setAlpha(thisInstalling ? 0.65f : 1.0f);
                btnInstall.setOnClickListener(v -> installEngine(engine));
            }

            btnSelect.setText(isActive ? "Default ★" : "Set Default");
            btnSelect.setTextColor(isActive ? 0xFF4ADE80 : 0xFFE5E7EB);
            btnSelect.setOnClickListener(v -> {
                paManager.setActiveEngine(engine.id, true);
                refreshAllDynamicViews();
                Toast.makeText(this, engine.name + " set as Default Assistant", Toast.LENGTH_SHORT).show();
            });

            btnLaunch.setOnClickListener(v -> {
                if (!installed) {
                    Toast.makeText(this, engine.name + " is not installed yet. Installing it now…",
                            Toast.LENGTH_LONG).show();
                    installEngine(engine);
                    return;
                }
                launchAssistantInTerminal(engine, "", false);
            });

            if (engine.isCustom) {
                btnDelete.setVisibility(View.VISIBLE);
                btnDelete.setOnClickListener(v -> new AlertDialog.Builder(this)
                        .setTitle("Delete " + engine.name + "?")
                        .setMessage("Remove this custom assistant profile?")
                        .setPositiveButton("Delete", (d, w) -> {
                            paManager.deleteCustomEngine(engine.id);
                            refreshAllDynamicViews();
                        })
                        .setNegativeButton("Cancel", null)
                        .show());
                card.setOnLongClickListener(v -> {
                    showCustomAssistantDialog(engine);
                    return true;
                });
            }

            bindCardInstallProgress(card, engine.id);
            llEnginesContainer.addView(card);
        }
    }

    private void bindCardInstallProgress(View card, String engineId) {
        View progressBox = card.findViewById(R.id.ll_engine_progress);
        if (progressBox == null) return;
        boolean show = engineId != null && engineId.equals(installingEngineId);
        progressBox.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        TextView tvMsg = card.findViewById(R.id.tv_engine_progress_msg);
        TextView tvPct = card.findViewById(R.id.tv_engine_progress_pct);
        ProgressBar pb = card.findViewById(R.id.pb_engine_install);
        if (pb != null) pb.setProgress(installingProgress);
        if (tvPct != null) tvPct.setText(installingProgress + "%");
        if (tvMsg != null) {
            tvMsg.setText(TextUtils.isEmpty(installingStageMsg) ? "Downloading & installing…" : installingStageMsg);
        }
    }

    private void updateActiveInstallCardUi() {
        if (llEnginesContainer == null || installingEngineId == null) return;
        for (int i = 0; i < llEnginesContainer.getChildCount(); i++) {
            View card = llEnginesContainer.getChildAt(i);
            Object tag = card.getTag();
            if (installingEngineId.equals(tag)) {
                TextView btnInstall = card.findViewById(R.id.btn_engine_install);
                if (btnInstall != null) {
                    btnInstall.setVisibility(View.VISIBLE);
                    btnInstall.setText(installingProgress >= 100 ? "Installed ✓" : "Installing…");
                    btnInstall.setEnabled(false);
                    btnInstall.setAlpha(0.75f);
                }
                bindCardInstallProgress(card, installingEngineId);
                break;
            }
        }
    }

    private void stopInstallProgress() {
        mainHandler.removeCallbacks(progressPulseRunnable);
        installingEngineId = null;
        installingProgress = 0;
        installingStageMsg = "";
    }

    private void installEngine(PersonalAssistantManager.AssistantEngine engine) {
        if (engine == null) return;
        if (TextUtils.isEmpty(engine.installCommand)) {
            Toast.makeText(this, "No install command configured for " + engine.name, Toast.LENGTH_SHORT).show();
            return;
        }
        if (installRunner.isRunning()) {
            Toast.makeText(this, "Another install is already running.", Toast.LENGTH_SHORT).show();
            return;
        }
        installingEngineId = engine.id;
        installingProgress = 5;
        installingStageMsg = "Preparing Linux environment…";
        installBanner.setVisibility(View.VISIBLE);
        tvInstallStatus.setText("Installing " + engine.name + " (5%)…");
        updateActiveInstallCardUi();
        mainHandler.removeCallbacks(progressPulseRunnable);
        mainHandler.postDelayed(progressPulseRunnable, 1100);

        String cmd = paManager.buildInstallCommand(engine);
        final StringBuilder lastOutput = new StringBuilder();
        installRunner.run(TermuxConstants.TERMUX_HOME_DIR_PATH, cmd, new AgentRunner.Listener() {
            @Override
            public void onStarted(String command) {
                installingProgress = Math.max(installingProgress, 8);
                installingStageMsg = "Downloading & running installer…";
                tvInstallStatus.setText("Installing " + engine.name + " (" + installingProgress + "%)…");
                updateActiveInstallCardUi();
            }

            @Override
            public void onOutput(String line) {
                if (!TextUtils.isEmpty(line)) {
                    String trimmed = line.trim();
                    installingProgress = PersonalAssistantManager.estimateInstallProgress(trimmed, installingProgress);
                    installingStageMsg = trimmed;
                    tvInstallStatus.setText(engine.name + " (" + installingProgress + "%): " + trimmed);
                    updateActiveInstallCardUi();
                    if (lastOutput.length() > 1200) lastOutput.delete(0, 600);
                    lastOutput.append(trimmed).append('\n');
                }
            }

            @Override
            public void onFinished(int exitCode) {
                mainHandler.removeCallbacks(progressPulseRunnable);
                new Thread(() -> {
                    boolean installed = exitCode == 0 && paManager.isEngineInstalled(engine);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (installed) {
                            installingProgress = 100;
                            installingStageMsg = engine.name + " installed! (100%)";
                            tvInstallStatus.setText(engine.name + " installed! (100%)");
                            updateActiveInstallCardUi();
                            paManager.ensureDefaultIfUnset(engine.id);
                            Toast.makeText(PersonalAssistantActivity.this,
                                    engine.name + " installed (100%)! Ready to launch.",
                                    Toast.LENGTH_LONG).show();
                            mainHandler.postDelayed(() -> {
                                stopInstallProgress();
                                installBanner.setVisibility(View.GONE);
                                refreshAllDynamicViews();
                            }, 650);
                        } else {
                            stopInstallProgress();
                            installBanner.setVisibility(View.GONE);
                            CLIAgentManager cli = new CLIAgentManager(PersonalAssistantActivity.this);
                            CLIAgentManager.CLIAgent fixer = cli.getSelectedAgent();
                            boolean canAutoFix = fixer != null && cli.isAgentInstalled(fixer);
                            AlertDialog.Builder dlg = new AlertDialog.Builder(PersonalAssistantActivity.this)
                                    .setTitle(engine.name + " install failed (exit " + exitCode + ")")
                                    .setMessage((lastOutput.length() > 0 ? lastOutput.toString() : "Command exited with " + exitCode)
                                            + (exitCode == 0 ? "\nInstaller exited successfully, but '" + engine.binaryName
                                                    + "' was not found in the Linux environment." : "")
                                            + "\nTip: You can run it interactively in Terminal or let your coding agent fix it.")
                                    .setPositiveButton("Run in Terminal", (d, w) -> {
                                        Intent intent = new Intent(PersonalAssistantActivity.this, TermuxActivity.class);
                                        intent.putExtra("com.xyzide.execute.cwd", TermuxConstants.TERMUX_HOME_DIR_PATH);
                                        intent.putExtra("com.xyzide.execute.command", cmd);
                                        intent.putExtra("com.xyzide.execute.new_tab", true);
                                        intent.putExtra("com.xyzide.execute.is_assistant", true);
                                        intent.putExtra("com.xyzide.execute.tab_title", "Install " + engine.name);
                                        startActivity(intent);
                                    })
                                    .setNegativeButton("Close", null);
                            if (canAutoFix) {
                                dlg.setNeutralButton("Auto-Fix (" + fixer.name + ")", (d, w) ->
                                        startAutomaticInstallFix(engine, exitCode, lastOutput.toString(), cmd));
                            }
                            dlg.show();
                            refreshAllDynamicViews();
                        }
                    });
                }, "pa-verify-install").start();
            }

            @Override
            public void onFailure(String message) {
                stopInstallProgress();
                installBanner.setVisibility(View.GONE);
                new AlertDialog.Builder(PersonalAssistantActivity.this)
                        .setTitle(engine.name + " could not start")
                        .setMessage(message + "\n\nTip: Make sure Termux & Ubuntu setup completed, or click Run in Terminal.")
                        .setPositiveButton("Run in Terminal", (d, w) -> {
                            Intent intent = new Intent(PersonalAssistantActivity.this, TermuxActivity.class);
                            intent.putExtra("com.xyzide.execute.cwd", TermuxConstants.TERMUX_HOME_DIR_PATH);
                            intent.putExtra("com.xyzide.execute.command", cmd);
                            intent.putExtra("com.xyzide.execute.new_tab", true);
                            intent.putExtra("com.xyzide.execute.is_assistant", true);
                            intent.putExtra("com.xyzide.execute.tab_title", "Install " + engine.name);
                            startActivity(intent);
                        })
                        .setNegativeButton("Close", null)
                        .show();
                refreshAllDynamicViews();
            }
        });
    }

    /** Send a failed assistant install and its captured log to the selected coding agent. */
    private boolean startAutomaticInstallFix(PersonalAssistantManager.AssistantEngine engine,
                                             int exitCode, String installLog, String retryCommand) {
        if (installFixRunner == null || installFixRunner.isRunning()) return false;
        CLIAgentManager codingAgents = new CLIAgentManager(this);
        CLIAgentManager.CLIAgent agent = codingAgents.getSelectedAgent();
        if (agent == null || !codingAgents.isAgentInstalled(agent)) return false;

        PersonalAssistantManager.AssistantConfig cfg = paManager.getConfig();
        String workspace = !TextUtils.isEmpty(cfg.workspacePath)
                ? cfg.workspacePath : paManager.getDefaultWorkspaceDir().getAbsolutePath();
        if (!new File(workspace).isDirectory()) new File(workspace).mkdirs();
        String log = installLog == null || installLog.trim().isEmpty()
                ? "(installer produced no output)" : installLog.trim();
        String prompt = "The Xyz.IDE Personal AI Assistant installer failed for " + engine.name
                + " (binary: " + engine.binaryName + ", exit code: " + exitCode + ").\n\n"
                + "Captured installer output:\n```text\n" + log + "\n```\n\n"
                + "Diagnose and repair the install in this Linux workspace. Inspect the actual environment and error first; "
                + "make the smallest safe change, rerun the install if needed, then verify the binary with `command -v "
                + engine.binaryName + "` and its version command. Do not claim success unless verification passes. "
                + "If the failure is caused by Xyz.IDE's generated installer command, explain the exact source fix needed.\n\n"
                + "Installer command for reference:\n```bash\n" + retryCommand + "\n```";
        String command = codingAgents.buildGuiPromptCommand(agent, prompt, workspace);
        if (TextUtils.isEmpty(command)) return false;
        command = CLIAgentManager.shellPrelude() + command;

        installBanner.setVisibility(View.VISIBLE);
        tvInstallStatus.setText("Install failed. " + agent.name + " is diagnosing and attempting a fix…");
        final StringBuilder fixOutput = new StringBuilder();
        installFixRunner.run(workspace, command, new AgentRunner.Listener() {
            @Override public void onStarted(String ignored) { }

            @Override
            public void onOutput(String line) {
                if (TextUtils.isEmpty(line)) return;
                String trimmed = line.trim();
                tvInstallStatus.setText(agent.name + ": " + trimmed);
                if (fixOutput.length() > 5000) fixOutput.delete(0, 2500);
                fixOutput.append(trimmed).append('\n');
            }

            @Override
            public void onFinished(int fixExitCode) {
                installBanner.setVisibility(View.GONE);
                boolean repaired = paManager.isEngineInstalled(engine);
                if (repaired) {
                    paManager.setActiveEngine(engine.id);
                    Toast.makeText(PersonalAssistantActivity.this,
                            engine.name + " install fixed and verified by " + agent.name,
                            Toast.LENGTH_LONG).show();
                }
                String title = repaired ? "Install fixed" : "Automatic fix finished";
                String detail = (fixOutput.length() == 0 ? "No coding-agent output captured.\n" : fixOutput.toString())
                        + "\nCoding agent exit code: " + fixExitCode
                        + "\nAssistant installed: " + (repaired ? "yes" : "no");
                new AlertDialog.Builder(PersonalAssistantActivity.this)
                        .setTitle(title)
                        .setMessage(detail)
                        .setPositiveButton("Close", null)
                        .setNeutralButton(repaired ? "Launch" : "Run installer in Terminal", (d, which) -> {
                            if (repaired) launchAssistantInTerminal(engine, "", false);
                            else {
                                Intent intent = new Intent(PersonalAssistantActivity.this, TermuxActivity.class);
                                intent.putExtra("com.xyzide.execute.cwd", workspace);
                                intent.putExtra("com.xyzide.execute.command", retryCommand);
                                intent.putExtra("com.xyzide.execute.new_tab", true);
                                intent.putExtra("com.xyzide.execute.is_assistant", true);
                                intent.putExtra("com.xyzide.execute.tab_title", "Install " + engine.name);
                                startActivity(intent);
                            }
                        })
                        .show();
                refreshAllDynamicViews();
            }

            @Override
            public void onFailure(String message) {
                installBanner.setVisibility(View.GONE);
                Toast.makeText(PersonalAssistantActivity.this,
                        agent.name + " could not start: " + message, Toast.LENGTH_LONG).show();
                refreshAllDynamicViews();
            }
        });
        return true;
    }

    private void launchAssistantInTerminal(PersonalAssistantManager.AssistantEngine engine,
                                           String prompt, boolean gatewayMode) {
        if (engine == null) return;
        String cmd = paManager.buildLaunchCommand(engine, prompt, gatewayMode);
        PersonalAssistantManager.AssistantConfig cfg = paManager.getConfig();
        Intent intent = new Intent(this, TermuxActivity.class);
        intent.putExtra("com.xyzide.execute.cwd", cfg.workspacePath);
        intent.putExtra("com.xyzide.execute.command", cmd);
        intent.putExtra("com.xyzide.execute.new_tab", true);
        intent.putExtra("com.xyzide.execute.is_assistant", true);
        intent.putExtra("com.xyzide.execute.tab_title", cfg.displayName);
        startActivity(intent);
    }

    // ------------------------------------------------------------------
    // Permission Manager Rendering
    // ------------------------------------------------------------------

    private void renderPermissionManager() {
        AssistantPermissionManager.AccessPreset activePreset = permManager.getActivePreset();
        String rawProfile = getSharedPreferences(AssistantPermissionManager.PREFS_NAME, MODE_PRIVATE)
                .getString("access_profile", AssistantPermissionManager.AccessPreset.BALANCED.wire);
        tvPresetSummary.setText("Current profile: " + ("custom".equals(rawProfile) ? "Custom" : activePreset.label)
                + " · Enforced live by xyzide-assist & SOUL.md");

        btnPresetSafe.setBackgroundResource("safe".equals(rawProfile) ? R.drawable.bg_btn_install_pill : R.drawable.bg_settings_row);
        btnPresetBalanced.setBackgroundResource("balanced".equals(rawProfile) ? R.drawable.bg_btn_install_pill : R.drawable.bg_settings_row);
        btnPresetPower.setBackgroundResource("power".equals(rawProfile) ? R.drawable.bg_btn_install_pill : R.drawable.bg_settings_row);

        // Capability rows
        llScopeRows.removeAllViews();
        for (AssistantPermissionManager.CapabilityScope scope : AssistantPermissionManager.CapabilityScope.values()) {
            AssistantPermissionManager.AccessMode mode = permManager.getMode(scope);

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackgroundResource(R.drawable.bg_settings_row);
            card.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            cardLp.bottomMargin = dp(8);
            card.setLayoutParams(cardLp);

            TextView title = new TextView(this);
            title.setText(scope.icon + "  " + scope.title);
            title.setTextColor(0xFFFFFFFF);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            title.setTypeface(null, Typeface.BOLD);
            card.addView(title);

            TextView desc = new TextView(this);
            desc.setText(scope.description);
            desc.setTextColor(0xFF9CA3AF);
            desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            desc.setPadding(0, dp(2), 0, dp(8));
            card.addView(desc);

            LinearLayout pills = new LinearLayout(this);
            pills.setOrientation(LinearLayout.HORIZONTAL);
            for (AssistantPermissionManager.AccessMode candidate : AssistantPermissionManager.AccessMode.values()) {
                TextView pill = new TextView(this);
                pill.setText(candidate.label);
                pill.setGravity(Gravity.CENTER);
                pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                pill.setTypeface(null, Typeface.BOLD);
                pill.setPadding(dp(12), dp(6), dp(12), dp(6));

                boolean isSelected = candidate == mode;
                if (isSelected) {
                    int color = candidate == AssistantPermissionManager.AccessMode.ALLOW ? 0xFF4ADE80
                            : (candidate == AssistantPermissionManager.AccessMode.ASK ? 0xFFFBBF24 : 0xFFF87171);
                    pill.setTextColor(color);
                    pill.setBackgroundResource(R.drawable.bg_fab_dark);
                } else {
                    pill.setTextColor(0xFF6B7280);
                    pill.setBackgroundResource(R.drawable.bg_settings_row);
                }
                LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
                if (candidate != AssistantPermissionManager.AccessMode.ALLOW) pillLp.leftMargin = dp(6);
                pill.setLayoutParams(pillLp);
                pill.setOnClickListener(v -> {
                    permManager.setMode(scope, candidate);
                    paManager.syncAssistantFilesOnDisk();
                    renderPermissionManager();
                    refreshHeroCard(null);
                });
                pills.addView(pill);
            }
            card.addView(pills);
            llScopeRows.addView(card);
        }

        // Android OS permissions
        llOsPermRows.removeAllViews();
        for (AssistantPermissionManager.OsPermissionStatus st : permManager.checkOsPermissions()) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.bg_settings_row);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(8);
            row.setLayoutParams(rowLp);

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
            colLp.rightMargin = dp(8);
            col.setLayoutParams(colLp);

            TextView t = new TextView(this);
            t.setText(st.permission.title);
            t.setTextColor(0xFFFFFFFF);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            t.setTypeface(null, Typeface.BOLD);
            col.addView(t);

            TextView d = new TextView(this);
            d.setText(st.permission.description);
            d.setTextColor(0xFF9CA3AF);
            d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            col.addView(d);
            row.addView(col);

            TextView action = new TextView(this);
            action.setPadding(dp(10), dp(6), dp(10), dp(6));
            action.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            action.setTypeface(null, Typeface.BOLD);
            if (st.granted) {
                action.setText("✓ Granted");
                action.setTextColor(0xFF4ADE80);
                action.setBackgroundResource(R.drawable.bg_badge_installed);
            } else {
                action.setText("Grant →");
                action.setTextColor(0xFFFFFFFF);
                action.setBackgroundResource(R.drawable.bg_btn_install_pill);
                action.setOnClickListener(v -> requestOsPermission(st.permission));
            }
            row.addView(action);
            llOsPermRows.addView(row);
        }

        tvAuditLog.setText(permManager.getAuditLogPreview());
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_POST_NOTIFICATIONS
                && !permManager.isOsPermissionGranted(AssistantPermissionManager.OsPermission.NOTIFICATIONS)) {
            permManager.launchOsPermissionGrant(
                    this, AssistantPermissionManager.OsPermission.NOTIFICATIONS, REQ_POST_NOTIFICATIONS, true);
        }
        renderPermissionManager();
    }

    private void requestOsPermission(AssistantPermissionManager.OsPermission perm) {
        permManager.launchOsPermissionGrant(this, perm, REQ_POST_NOTIFICATIONS, false);
    }

    // ------------------------------------------------------------------
    // Custom Assistant Dialog
    // ------------------------------------------------------------------

    private void showCustomAssistantDialog(PersonalAssistantManager.AssistantEngine existing) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_custom_assistant, null);
        TextView tvTitle = view.findViewById(R.id.tv_custom_pa_title);
        EditText etName = view.findViewById(R.id.et_custom_pa_name);
        EditText etInstall = view.findViewById(R.id.et_custom_pa_install);
        EditText etStart = view.findViewById(R.id.et_custom_pa_start);
        EditText etBin = view.findViewById(R.id.et_custom_pa_bin);
        EditText etDesc = view.findViewById(R.id.et_custom_pa_desc);

        if (existing != null) {
            tvTitle.setText("Edit Personal Assistant");
            etName.setText(existing.name);
            etInstall.setText(existing.installCommand);
            etStart.setText(existing.startCommand);
            etBin.setText(existing.binaryName);
            etDesc.setText(existing.description);
        }

        view.findViewById(R.id.chip_pa_curl).setOnClickListener(v -> {
            etInstall.setText("curl -fsSL https://example.com/install.sh | bash");
            etInstall.requestFocus();
        });
        view.findViewById(R.id.chip_pa_npm).setOnClickListener(v -> {
            etInstall.setText("npm install -g <package>");
            etInstall.requestFocus();
        });
        view.findViewById(R.id.chip_pa_sudo_npm).setOnClickListener(v -> {
            etInstall.setText("sudo npm install -g <package>");
            etInstall.requestFocus();
        });
        view.findViewById(R.id.chip_pa_pip).setOnClickListener(v -> {
            etInstall.setText("pip install --upgrade <package>");
            etInstall.requestFocus();
        });
        view.findViewById(R.id.chip_pa_brew).setOnClickListener(v -> {
            etInstall.setText("brew install <formula>");
            etInstall.requestFocus();
        });

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(view)
                .setPositiveButton("Save", null)
                .setNegativeButton("Cancel", null)
                .create();

        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = etName.getText().toString().trim();
            String start = etStart.getText().toString().trim();
            if (name.isEmpty()) {
                etName.setError("Name required");
                return;
            }
            if (start.isEmpty()) {
                etStart.setError("Start command required");
                return;
            }
            paManager.saveCustomEngine(
                    existing == null ? null : existing.id,
                    name,
                    etInstall.getText().toString().trim(),
                    start,
                    etBin.getText().toString().trim(),
                    etDesc.getText().toString().trim(),
                    existing == null ? "🤖" : existing.emoji
            );
            dialog.dismiss();
            refreshAllDynamicViews();
            Toast.makeText(this, "Saved custom assistant: " + name, Toast.LENGTH_SHORT).show();
        }));
        dialog.show();
    }

    private static void applyStatusPill(TextView pill, boolean installed) {
        if (installed) {
            pill.setText("✓ Installed");
            pill.setTextColor(0xFF4ADE80);
            pill.setBackgroundResource(R.drawable.bg_badge_installed);
        } else {
            pill.setText("Not Installed");
            pill.setTextColor(0xFFFFC107);
            pill.setBackgroundResource(R.drawable.bg_badge_missing);
        }
    }

    private static int indexOf(String[] arr, String val) {
        if (val != null) {
            for (int i = 0; i < arr.length; i++) {
                if (arr[i].equals(val)) return i;
            }
        }
        return 0;
    }

    private static float parseFloatOrDefault(String s, float def) {
        try {
            return Float.parseFloat(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static int parseIntOrDefault(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private int dp(int dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics()));
    }
}
