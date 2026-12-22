package com.termux.app.preferences;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.SwitchCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import com.termux.R;
import com.termux.app.ai.FreeAIProviderManager;
import com.termux.app.browser.BrowserActivity;
import com.termux.app.build.AndroidBuildManager;
import com.termux.app.build.BuildLogDialog;
import com.termux.shared.termux.TermuxConstants;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Easy mobile Settings card for configuring Free AI Providers (Groq, Gemini, OpenRouter :free,
 * Cerebras, NVIDIA NIM, GitHub Models, Mistral, OpenCode Free, Ollama) and managing the local
 * {@code 9router} proxy server (Install, Start/Stop, Open Dashboard, Route All Agents).
 */
public class FreeAIProvidersPreference extends Preference {

    private final FreeAIProviderManager manager;
    private boolean suppressSelectionInit = false;

    private TextView tvActiveBadge;
    private TextView tvHint;
    private TextView btnGetKey;
    private View configContainer;
    private EditText etKey;
    private EditText etBaseUrl;
    private EditText etModel;
    private LinearLayout modelChipsRow;
    private SwitchCompat swAgents;
    private SwitchCompat swAssistants;

    private TextView tv9RouterBadge;
    private TextView tv9RouterStatus;
    private Button btn9RouterInstall;
    private Button btn9RouterToggle;
    private Button btn9RouterDashboard;
    private Button btn9RouterUseEverywhere;

    public FreeAIProvidersPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        setLayoutResource(R.layout.preference_free_ai);
        manager = new FreeAIProviderManager(context);
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        holder.itemView.setClickable(false);

        tvActiveBadge = (TextView) holder.findViewById(R.id.tv_free_ai_active_badge);
        Spinner spinner = (Spinner) holder.findViewById(R.id.spinner_free_ai_provider);
        tvHint = (TextView) holder.findViewById(R.id.tv_free_ai_hint);
        btnGetKey = (TextView) holder.findViewById(R.id.btn_free_ai_get_key);
        configContainer = holder.findViewById(R.id.free_ai_config_container);
        etKey = (EditText) holder.findViewById(R.id.et_free_ai_key);
        etBaseUrl = (EditText) holder.findViewById(R.id.et_free_ai_base_url);
        etModel = (EditText) holder.findViewById(R.id.et_free_ai_model);
        modelChipsRow = (LinearLayout) holder.findViewById(R.id.free_ai_model_chips);
        swAgents = (SwitchCompat) holder.findViewById(R.id.sw_free_ai_agents);
        swAssistants = (SwitchCompat) holder.findViewById(R.id.sw_free_ai_assistants);
        Button btnSaveApply = (Button) holder.findViewById(R.id.btn_free_ai_save_apply);

        tv9RouterBadge = (TextView) holder.findViewById(R.id.tv_9router_badge);
        tv9RouterStatus = (TextView) holder.findViewById(R.id.tv_9router_status);
        btn9RouterInstall = (Button) holder.findViewById(R.id.btn_9router_install);
        btn9RouterToggle = (Button) holder.findViewById(R.id.btn_9router_toggle);
        btn9RouterDashboard = (Button) holder.findViewById(R.id.btn_9router_dashboard);
        btn9RouterUseEverywhere = (Button) holder.findViewById(R.id.btn_9router_use_everywhere);

        List<String> labels = new ArrayList<>();
        String activeId = manager.getActiveProviderId();
        int activePos = 0;
        for (int i = 0; i < FreeAIProviderManager.PRESETS.size(); i++) {
            FreeAIProviderManager.ProviderPreset p = FreeAIProviderManager.PRESETS.get(i);
            labels.add(p.label);
            if (p.id.equals(activeId)) activePos = i;
        }

        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                getContext(), R.layout.spinner_item_white, labels);
        adapter.setDropDownViewResource(R.layout.spinner_dropdown_item_white);
        spinner.setAdapter(adapter);

        suppressSelectionInit = true;
        spinner.setSelection(activePos);
        bindPresetFields(FreeAIProviderManager.findPreset(activeId));

        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= FreeAIProviderManager.PRESETS.size()) return;
                FreeAIProviderManager.ProviderPreset preset = FreeAIProviderManager.PRESETS.get(position);
                if (suppressSelectionInit) {
                    suppressSelectionInit = false;
                    bindPresetFields(preset);
                    return;
                }
                manager.setActiveProviderId(preset.id);
                bindPresetFields(preset);
                new Thread(manager::applyAndSyncAll, "free-ai-sync").start();
                refresh9RouterStatus();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        if (swAgents != null) {
            swAgents.setChecked(manager.isApplyToCodingAgents());
            swAgents.setOnCheckedChangeListener((b, checked) -> {
                manager.setApplyToCodingAgents(checked);
                new Thread(manager::applyAndSyncAll, "free-ai-sync").start();
            });
        }
        if (swAssistants != null) {
            swAssistants.setChecked(manager.isApplyToAssistants());
            swAssistants.setOnCheckedChangeListener((b, checked) -> {
                manager.setApplyToAssistants(checked);
                new Thread(manager::applyAndSyncAll, "free-ai-sync").start();
            });
        }

        if (btnSaveApply != null) {
            btnSaveApply.setOnClickListener(v -> {
                saveInputsAndApply();
                Toast.makeText(getContext(),
                        "Free AI Provider saved & synced to Agents + Assistants!",
                        Toast.LENGTH_SHORT).show();
            });
        }

        if (btn9RouterInstall != null) {
            btn9RouterInstall.setOnClickListener(v -> install9Router());
        }

        if (btn9RouterToggle != null) {
            btn9RouterToggle.setOnClickListener(v -> toggle9Router());
        }

        if (btn9RouterDashboard != null) {
            btn9RouterDashboard.setOnClickListener(v -> open9RouterDashboardSafely());
        }

        if (btn9RouterUseEverywhere != null) {
            btn9RouterUseEverywhere.setOnClickListener(v -> {
                manager.setActiveProviderId("9router");
                if (manager.getApiKey("9router").isEmpty()) {
                    manager.setApiKey("9router", FreeAIProviderManager.ROUTER_DEFAULT_KEY);
                }
                manager.setApplyToCodingAgents(true);
                manager.setApplyToAssistants(true);
                if (swAgents != null) swAgents.setChecked(true);
                if (swAssistants != null) swAssistants.setChecked(true);
                new Thread(manager::applyAndSyncAll, "free-ai-sync").start();
                for (int i = 0; i < FreeAIProviderManager.PRESETS.size(); i++) {
                    if ("9router".equals(FreeAIProviderManager.PRESETS.get(i).id)) {
                        if (spinner.getSelectedItemPosition() != i) {
                            suppressSelectionInit = true;
                            spinner.setSelection(i);
                        }
                        break;
                    }
                }
                bindPresetFields(FreeAIProviderManager.findPreset("9router"));
                Toast.makeText(getContext(),
                        "All Coding Agents & OpenClaw/Hermes routed via 9Router (127.0.0.1:"
                                + manager.getRouterPort() + "/v1)!",
                        Toast.LENGTH_LONG).show();
            });
        }

        refresh9RouterStatus();
    }

    private void bindPresetFields(FreeAIProviderManager.ProviderPreset preset) {
        if (tvActiveBadge != null) {
            boolean active = !"none".equals(preset.id);
            tvActiveBadge.setText(preset.badge);
            tvActiveBadge.setTextColor(active ? 0xFF4ADE80 : 0xFFFBBF24);
            tvActiveBadge.setBackgroundResource(active
                    ? R.drawable.bg_badge_installed : R.drawable.bg_badge_missing);
        }
        if (tvHint != null) {
            tvHint.setText(preset.description);
        }
        if (btnGetKey != null) {
            if (preset.keyHintUrl != null && !preset.keyHintUrl.isEmpty()) {
                btnGetKey.setVisibility(View.VISIBLE);
                btnGetKey.setText("9router".equals(preset.id) ? "Dashboard ↗" : "Get Key ↗");
                btnGetKey.setOnClickListener(v -> openUrlInAppBrowser(preset.keyHintUrl));
            } else {
                btnGetKey.setVisibility(View.GONE);
            }
        }
        if (configContainer != null) {
            configContainer.setVisibility("none".equals(preset.id) ? View.GONE : View.VISIBLE);
        }
        if (etKey != null) etKey.setText(manager.getApiKey(preset.id));
        if (etBaseUrl != null) etBaseUrl.setText(manager.getBaseUrl(preset.id));
        if (etModel != null) etModel.setText(manager.getModel(preset.id));

        renderModelChips(preset);
    }

    private void renderModelChips(FreeAIProviderManager.ProviderPreset preset) {
        if (modelChipsRow == null) return;
        modelChipsRow.removeAllViews();
        Context ctx = getContext();
        int padH = dp(ctx, 10);
        int padV = dp(ctx, 5);
        int marginEnd = dp(ctx, 6);
        for (String model : preset.suggestedModels) {
            TextView chip = new TextView(ctx);
            chip.setText(model);
            chip.setTextColor(0xFF38BDF8);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            chip.setBackgroundResource(R.drawable.bg_settings_row);
            chip.setPadding(padH, padV, padH, padV);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(marginEnd);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                if (etModel != null) etModel.setText(model);
            });
            modelChipsRow.addView(chip);
        }
    }

    private void saveInputsAndApply() {
        String id = manager.getActiveProviderId();
        if (etKey != null) manager.setApiKey(id, etKey.getText().toString());
        if (etBaseUrl != null) manager.setBaseUrl(id, etBaseUrl.getText().toString());
        if (etModel != null) manager.setModel(id, etModel.getText().toString());
        if (swAgents != null) manager.setApplyToCodingAgents(swAgents.isChecked());
        if (swAssistants != null) manager.setApplyToAssistants(swAssistants.isChecked());
        manager.applyAndSyncAll();
    }

    private void install9Router() {
        Activity activity = findActivity(getContext());
        if (activity == null) {
            Toast.makeText(getContext(), "Open Settings from the app to install 9Router.", Toast.LENGTH_SHORT).show();
            return;
        }
        AndroidBuildManager buildMgr = new AndroidBuildManager(activity);
        String cmd = FreeAIProviderManager.buildInstall9RouterCommand();
        BuildLogDialog.runShellProgressTask(
                activity,
                buildMgr,
                "Installing 9Router",
                "Installing 9Router in Ubuntu PRoot (Node + sql.js)...",
                "9Router installed & ready!",
                "9Router Ready! Tap Start Router now.",
                cmd,
                new File(TermuxConstants.TERMUX_HOME_DIR_PATH),
                this::refresh9RouterStatus);
    }

    private void open9RouterDashboardSafely() {
        int port = manager.getRouterPort();
        String url = FreeAIProviderManager.routerDashboardUrl(port);
        new Thread(() -> {
            if (FreeAIProviderManager.is9RouterRunning(port)) {
                Activity activity = findActivity(getContext());
                if (activity != null) {
                    activity.runOnUiThread(() -> openUrlInAppBrowser(url));
                }
                return;
            }
            if (!FreeAIProviderManager.is9RouterInstalled()) {
                Activity activity = findActivity(getContext());
                if (activity != null) {
                    activity.runOnUiThread(() -> {
                        Toast.makeText(activity, "Installing 9Router first...", Toast.LENGTH_SHORT).show();
                        install9Router();
                    });
                }
                return;
            }
            Activity activity = findActivity(getContext());
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Toast.makeText(activity, "Starting 9Router, opening dashboard...", Toast.LENGTH_SHORT).show();
                    startOrStop9Router(false, () -> openUrlInAppBrowser(url));
                });
            }
        }, "9router-open-dash").start();
    }

    private void toggle9Router() {
        startOrStop9Router(true, null);
    }

    private void startOrStop9Router(boolean allowStopWhenRunning, Runnable onStartedCallback) {
        Activity activity = findActivity(getContext());
        int port = manager.getRouterPort();
        if (btn9RouterToggle != null) {
            btn9RouterToggle.setEnabled(false);
            btn9RouterToggle.setText("Starting...");
        }
        new Thread(() -> {
            boolean running = FreeAIProviderManager.is9RouterRunning(port);
            if (running && !allowStopWhenRunning) {
                if (activity != null) {
                    activity.runOnUiThread(() -> {
                        if (btn9RouterToggle != null) btn9RouterToggle.setEnabled(true);
                        refresh9RouterStatus();
                        if (onStartedCallback != null) onStartedCallback.run();
                    });
                }
                return;
            }
            if (!running && !FreeAIProviderManager.is9RouterInstalled()) {
                if (activity != null) {
                    activity.runOnUiThread(() -> {
                        if (btn9RouterToggle != null) btn9RouterToggle.setEnabled(true);
                        refresh9RouterStatus();
                        install9Router();
                    });
                }
                return;
            }
            if (running && btn9RouterToggle != null && activity != null) {
                activity.runOnUiThread(() -> btn9RouterToggle.setText("Stopping..."));
            }
            String cmd = running
                    ? FreeAIProviderManager.buildStop9RouterCommand(port)
                    : FreeAIProviderManager.buildStart9RouterCommand(port);
            AndroidBuildManager buildMgr = activity != null ? new AndroidBuildManager(activity) : null;
            if (buildMgr != null) {
                buildMgr.runTermuxCommandAsync(
                        new File(TermuxConstants.TERMUX_HOME_DIR_PATH),
                        cmd,
                        running ? "Stop 9Router failed" : "Start 9Router failed",
                        new AndroidBuildManager.BuildListener() {
                            @Override
                            public void onLog(String line) {}

                            @Override
                            public void onSuccess(File ignored) {
                                activity.runOnUiThread(() -> {
                                    if (btn9RouterToggle != null) btn9RouterToggle.setEnabled(true);
                                    refresh9RouterStatus();
                                    Toast.makeText(activity,
                                            running ? "9Router stopped." : "9Router running on 127.0.0.1:" + port,
                                            Toast.LENGTH_SHORT).show();
                                    if (!running && onStartedCallback != null) {
                                        onStartedCallback.run();
                                    }
                                });
                            }

                            @Override
                            public void onError(String message) {
                                String tail = FreeAIProviderManager.readLast9RouterLogTail();
                                activity.runOnUiThread(() -> {
                                    if (btn9RouterToggle != null) btn9RouterToggle.setEnabled(true);
                                    refresh9RouterStatus();
                                    String fullMsg = tail.isEmpty() ? message : (message + "\n\n" + tail);
                                    new AlertDialog.Builder(activity)
                                            .setTitle("9Router Error")
                                            .setMessage(fullMsg)
                                            .setPositiveButton("OK", null)
                                            .show();
                                });
                            }
                        });
            }
        }, "9router-toggle").start();
    }

    private void refresh9RouterStatus() {
        int port = manager.getRouterPort();
        new Thread(() -> {
            boolean installed = FreeAIProviderManager.is9RouterInstalled();
            boolean running = FreeAIProviderManager.is9RouterRunning(port);
            Activity activity = findActivity(getContext());
            if (activity != null && !activity.isDestroyed()) {
                activity.runOnUiThread(() -> {
                    if (tv9RouterBadge != null) {
                        if (running) {
                            tv9RouterBadge.setText("● Running");
                            tv9RouterBadge.setTextColor(0xFF4ADE80);
                            tv9RouterBadge.setBackgroundResource(R.drawable.bg_badge_installed);
                        } else if (installed) {
                            tv9RouterBadge.setText("Installed");
                            tv9RouterBadge.setTextColor(0xFF38BDF8);
                            tv9RouterBadge.setBackgroundResource(R.drawable.bg_badge_installed);
                        } else {
                            tv9RouterBadge.setText("Not set");
                            tv9RouterBadge.setTextColor(0xFFFBBF24);
                            tv9RouterBadge.setBackgroundResource(R.drawable.bg_badge_missing);
                        }
                    }
                    if (tv9RouterStatus != null) {
                        if (running) {
                            tv9RouterStatus.setText("Active at http://127.0.0.1:" + port
                                    + "/v1 • Open Dashboard to connect Kiro Free, OpenCode Free, GitHub, etc.");
                        } else if (installed) {
                            tv9RouterStatus.setText("Installed in Ubuntu PRoot — tap Start Router to launch on port " + port);
                        } else {
                            tv9RouterStatus.setText("Not installed — tap Install 9Router (auto-sets Node 24 + sql.js mobile config)");
                        }
                    }
                    if (btn9RouterInstall != null) {
                        btn9RouterInstall.setText(installed ? "Reinstall" : "Install 9Router");
                    }
                    if (btn9RouterToggle != null) {
                        btn9RouterToggle.setText(running ? "Stop Router" : "Start Router");
                    }
                });
            }
        }, "9router-status").start();
    }

    private void openUrlInAppBrowser(String url) {
        if (url == null || url.trim().isEmpty()) return;
        Intent intent = new Intent(getContext(), BrowserActivity.class);
        intent.putExtra(BrowserActivity.EXTRA_URL, url.trim());
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(intent);
    }

    private static Activity findActivity(Context context) {
        Context cur = context;
        while (cur instanceof ContextWrapper) {
            if (cur instanceof Activity) return (Activity) cur;
            cur = ((ContextWrapper) cur).getBaseContext();
        }
        return null;
    }

    private static int dp(Context ctx, int dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics()));
    }
}
