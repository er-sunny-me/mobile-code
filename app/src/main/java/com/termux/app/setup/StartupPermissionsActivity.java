package com.termux.app.setup;

import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.termux.R;
import com.termux.app.assistant.AssistantPermissionManager;

/**
 * First-launch Permissions Screen: asks for all permissions needed by Coding Agents,
 * Personal AI Assistant, file read/write, local app launching, Notifications, and Accessibility.
 *
 * <p>Users can explicitly Allow or Deny each permission, and can always proceed via "Next →"
 * even if some permissions were skipped/denied (those actions stay restricted accordingly).</p>
 */
public class StartupPermissionsActivity extends AppCompatActivity {

    public static final String EXTRA_CHAIN_SETUP = "chain_setup_wizard";
    private static final String PREFS = "ZeroCodePrefs";
    private static final String KEY_GATE_DONE = "permissions_onboarded_v1";

    private static final int REQ_RUNTIME_PERM = 5101;

    private AssistantPermissionManager permManager;
    private LinearLayout llRequired;
    private LinearLayout llOptional;
    private LinearLayout llCapabilities;
    private TextView tvStatusHint;
    private TextView btnAllowMissing;
    private TextView btnContinue;
    private TextView btnPresetPower, btnPresetBalanced, btnPresetSafe;
    private boolean chainSetup;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_startup_permissions);

        permManager = new AssistantPermissionManager(this);
        chainSetup = getIntent() != null && getIntent().getBooleanExtra(EXTRA_CHAIN_SETUP, false);

        llRequired = findViewById(R.id.ll_gate_required_perms);
        llOptional = findViewById(R.id.ll_gate_optional_perms);
        llCapabilities = findViewById(R.id.ll_gate_capabilities);
        tvStatusHint = findViewById(R.id.tv_gate_status_hint);
        btnAllowMissing = findViewById(R.id.btn_gate_allow_missing);
        btnContinue = findViewById(R.id.btn_gate_continue);
        btnPresetPower = findViewById(R.id.btn_gate_preset_power);
        btnPresetBalanced = findViewById(R.id.btn_gate_preset_balanced);
        btnPresetSafe = findViewById(R.id.btn_gate_preset_safe);

        btnPresetPower.setOnClickListener(v -> {
            permManager.applyPreset(AssistantPermissionManager.AccessPreset.POWER_USER);
            renderAll();
        });
        btnPresetBalanced.setOnClickListener(v -> {
            permManager.applyPreset(AssistantPermissionManager.AccessPreset.BALANCED);
            renderAll();
        });
        btnPresetSafe.setOnClickListener(v -> {
            permManager.applyPreset(AssistantPermissionManager.AccessPreset.SAFE);
            renderAll();
        });

        btnAllowMissing.setOnClickListener(v -> {
            AssistantPermissionManager.OsPermission next = nextUngrantedPermission();
            if (next != null) {
                permManager.setOptionalDeclined(next, false);
                permManager.launchOsPermissionGrant(this, next, REQ_RUNTIME_PERM, false);
            } else {
                Toast.makeText(this, "All device permissions are already allowed ✓", Toast.LENGTH_SHORT).show();
            }
        });

        btnContinue.setOnClickListener(v -> proceedNext());
        renderAll();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (permManager.isOsPermissionGranted(AssistantPermissionManager.OsPermission.ACCESSIBILITY)
                && !permManager.isOptionalDeclined(AssistantPermissionManager.OsPermission.ACCESSIBILITY)) {
            permManager.setMode(AssistantPermissionManager.CapabilityScope.ACCESSIBILITY,
                    AssistantPermissionManager.AccessMode.ALLOW);
        }
        renderAll();
    }

    @Override
    public void onBackPressed() {
        proceedNext();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RUNTIME_PERM && permissions.length > 0
                && android.Manifest.permission.POST_NOTIFICATIONS.equals(permissions[0])
                && !permManager.isOsPermissionGranted(AssistantPermissionManager.OsPermission.NOTIFICATIONS)) {
            // If Android's runtime dialog was denied or suppressed, open App Notifications Settings panel directly.
            permManager.launchOsPermissionGrant(
                    this, AssistantPermissionManager.OsPermission.NOTIFICATIONS, REQ_RUNTIME_PERM, true);
        }
        renderAll();
    }

    public static boolean hasCompletedPermissionGate(Context context) {
        return context.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_GATE_DONE, false);
    }

    private void proceedNext() {
        // Keep agent capabilities synced with any denied OS permissions
        if (!permManager.isOsPermissionGranted(AssistantPermissionManager.OsPermission.ACCESSIBILITY)) {
            permManager.setOptionalDeclined(AssistantPermissionManager.OsPermission.ACCESSIBILITY, true);
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_GATE_DONE, true).apply();
        if (chainSetup && !SetupWizardActivity.isSetupCompleted(this)) {
            startActivity(new Intent(this, SetupWizardActivity.class));
        }
        finish();
    }

    private AssistantPermissionManager.OsPermission nextUngrantedPermission() {
        for (AssistantPermissionManager.OsPermission p : AssistantPermissionManager.OsPermission.values()) {
            if (p.required && !permManager.isOsPermissionGranted(p)) return p;
        }
        for (AssistantPermissionManager.OsPermission p : AssistantPermissionManager.OsPermission.values()) {
            if (!p.required && !permManager.isOsPermissionGranted(p) && !permManager.isOptionalDeclined(p)) {
                return p;
            }
        }
        return null;
    }

    private void renderAll() {
        llRequired.removeAllViews();
        llOptional.removeAllViews();
        for (AssistantPermissionManager.OsPermission p : AssistantPermissionManager.OsPermission.values()) {
            addPermissionRow(p.required ? llRequired : llOptional, p);
        }
        renderCapabilities();
        paintPresetButtons();

        int grantedCount = 0;
        int total = AssistantPermissionManager.OsPermission.values().length;
        for (AssistantPermissionManager.OsPermission p : AssistantPermissionManager.OsPermission.values()) {
            if (permManager.isOsPermissionGranted(p)) grantedCount++;
        }
        boolean hasAllRequired = permManager.areRequiredOsPermissionsGranted();
        btnAllowMissing.setVisibility(nextUngrantedPermission() != null ? View.VISIBLE : View.GONE);
        if (hasAllRequired) {
            tvStatusHint.setText(grantedCount + "/" + total + " permissions allowed. Tap Next to continue.");
            tvStatusHint.setTextColor(0xFF4ADE80);
        } else {
            tvStatusHint.setText(grantedCount + "/" + total + " allowed. Denied features stay off — tap Allow or Next →");
            tvStatusHint.setTextColor(0xFFFBBF24);
        }
        btnContinue.setText(chainSetup ? "Next → Setup" : "Next →");
    }

    private void renderCapabilities() {
        llCapabilities.removeAllViews();
        for (AssistantPermissionManager.CapabilityScope scope : AssistantPermissionManager.CapabilityScope.values()) {
            AssistantPermissionManager.AccessMode mode = permManager.getMode(scope);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(5), 0, dp(5));

            TextView label = new TextView(this);
            label.setText(scope.icon + " " + scope.title);
            label.setTextColor(0xFFE5E7EB);
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
            label.setLayoutParams(lp);
            row.addView(label);

            TextView btnToggle = new TextView(this);
            btnToggle.setText(mode.label);
            btnToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            btnToggle.setTypeface(null, Typeface.BOLD);
            btnToggle.setPadding(dp(10), dp(4), dp(10), dp(4));
            btnToggle.setBackgroundResource(R.drawable.bg_settings_row);
            int color = mode == AssistantPermissionManager.AccessMode.ALLOW ? 0xFF4ADE80
                    : (mode == AssistantPermissionManager.AccessMode.ASK ? 0xFFFBBF24 : 0xFFF87171);
            btnToggle.setTextColor(color);
            btnToggle.setOnClickListener(v -> {
                AssistantPermissionManager.AccessMode nextMode =
                        mode == AssistantPermissionManager.AccessMode.ALLOW
                                ? AssistantPermissionManager.AccessMode.DENY
                                : (mode == AssistantPermissionManager.AccessMode.DENY
                                        ? AssistantPermissionManager.AccessMode.ASK
                                        : AssistantPermissionManager.AccessMode.ALLOW);
                permManager.setMode(scope, nextMode);
                renderAll();
            });
            row.addView(btnToggle);
            llCapabilities.addView(row);
        }
    }

    private void addPermissionRow(LinearLayout container, AssistantPermissionManager.OsPermission perm) {
        boolean granted = permManager.isOsPermissionGranted(perm);
        boolean declined = !granted && permManager.isOptionalDeclined(perm);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_settings_row);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(8);
        card.setLayoutParams(cardLp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText(perm.title);
        title.setTextColor(0xFFF3F4F6);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        title.setTypeface(null, Typeface.BOLD);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f));
        top.addView(title);

        TextView badge = new TextView(this);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setPadding(dp(8), dp(3), dp(8), dp(3));
        if (granted) {
            badge.setText("✓ ALLOWED");
            badge.setTextColor(0xFF4ADE80);
            badge.setBackgroundResource(R.drawable.bg_badge_installed);
        } else if (declined) {
            badge.setText("DENIED");
            badge.setTextColor(0xFFF87171);
            badge.setBackgroundResource(R.drawable.bg_badge_missing);
        } else if (perm.required) {
            badge.setText("RECOMMENDED");
            badge.setTextColor(0xFFFBBF24);
            badge.setBackgroundResource(R.drawable.bg_badge_missing);
        } else {
            badge.setText("OPTIONAL");
            badge.setTextColor(0xFF9CA3AF);
            badge.setBackgroundResource(R.drawable.bg_badge_missing);
        }
        top.addView(badge);
        card.addView(top);

        TextView desc = new TextView(this);
        desc.setText(perm.description);
        desc.setTextColor(0xFF9CA3AF);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        desc.setPadding(0, dp(3), 0, dp(8));
        card.addView(desc);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        TextView btnAllow = new TextView(this);
        btnAllow.setText(granted ? "✓ Allowed" : "Allow");
        btnAllow.setGravity(Gravity.CENTER);
        btnAllow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnAllow.setTypeface(null, Typeface.BOLD);
        btnAllow.setPadding(dp(10), dp(7), dp(10), dp(7));
        btnAllow.setTextColor(granted ? 0xFF4ADE80 : 0xFFFFFFFF);
        btnAllow.setBackgroundResource(granted ? R.drawable.bg_fab_dark : R.drawable.bg_btn_install_pill);
        btnAllow.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f));
        btnAllow.setOnClickListener(v -> {
            permManager.setOptionalDeclined(perm, false);
            permManager.launchOsPermissionGrant(this, perm, REQ_RUNTIME_PERM, false);
        });
        actions.addView(btnAllow);

        TextView btnDeny = new TextView(this);
        btnDeny.setText("Deny");
        btnDeny.setGravity(Gravity.CENTER);
        btnDeny.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        btnDeny.setTypeface(null, Typeface.BOLD);
        btnDeny.setPadding(dp(10), dp(7), dp(10), dp(7));
        btnDeny.setTextColor(declined ? 0xFFF87171 : 0xFFD1D5DB);
        btnDeny.setBackgroundResource(R.drawable.bg_fab_dark);
        LinearLayout.LayoutParams denyLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
        denyLp.leftMargin = dp(8);
        btnDeny.setLayoutParams(denyLp);
        btnDeny.setOnClickListener(v -> {
            permManager.setOptionalDeclined(perm, true);
            if (perm == AssistantPermissionManager.OsPermission.NOTIFICATIONS) {
                permManager.setMode(AssistantPermissionManager.CapabilityScope.NOTIFICATIONS,
                        AssistantPermissionManager.AccessMode.DENY);
            } else if (perm == AssistantPermissionManager.OsPermission.ACCESSIBILITY) {
                permManager.setMode(AssistantPermissionManager.CapabilityScope.ACCESSIBILITY,
                        AssistantPermissionManager.AccessMode.DENY);
            } else if (perm == AssistantPermissionManager.OsPermission.ALL_FILES) {
                permManager.setMode(AssistantPermissionManager.CapabilityScope.FILES,
                        AssistantPermissionManager.AccessMode.DENY);
            }
            renderAll();
        });
        actions.addView(btnDeny);

        card.addView(actions);
        container.addView(card);
    }

    private void paintPresetButtons() {
        AssistantPermissionManager.AccessPreset p = permManager.getActivePreset();
        btnPresetPower.setBackgroundResource(
                p == AssistantPermissionManager.AccessPreset.POWER_USER ? R.drawable.bg_btn_install_pill : R.drawable.bg_settings_row);
        btnPresetBalanced.setBackgroundResource(
                p == AssistantPermissionManager.AccessPreset.BALANCED ? R.drawable.bg_btn_install_pill : R.drawable.bg_settings_row);
        btnPresetSafe.setBackgroundResource(
                p == AssistantPermissionManager.AccessPreset.SAFE ? R.drawable.bg_btn_install_pill : R.drawable.bg_settings_row);
    }

    private int dp(int dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics()));
    }
}
