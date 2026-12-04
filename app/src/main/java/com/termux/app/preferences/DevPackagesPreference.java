package com.termux.app.preferences;

import android.content.Context;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import com.termux.R;

import java.util.Locale;

/**
 * Settings card under "Dev Packages & Tools" previewing 10 upcoming trending developer &amp; AI tools.
 */
public class DevPackagesPreference extends Preference {

    public static final String[] UPCOMING_TOOLS = {
            "REA (Reverse Engineer Anything)",
            "Craft Anything",
            "Context7 MCP",
            "Repomix",
            "GitHub Spec Kit",
            "AST-Grep",
            "Firecrawl MCP",
            "RTK (Rust Token Killer)",
            "Biome",
            "uv + Ruff"
    };

    public DevPackagesPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        setLayoutResource(R.layout.preference_dev_packages);
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        holder.itemView.setClickable(false);

        LinearLayout listContainer = (LinearLayout) holder.findViewById(R.id.ll_dev_packages_list);
        if (listContainer == null) return;

        listContainer.removeAllViews();
        Context ctx = getContext();
        int padH = dp(ctx, 12);
        int padV = dp(ctx, 9);
        int gap = dp(ctx, 6);
        int badgePadH = dp(ctx, 8);
        int badgePadV = dp(ctx, 3);

        for (int i = 0; i < UPCOMING_TOOLS.length; i++) {
            String toolName = UPCOMING_TOOLS[i];

            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.bg_settings_row);
            row.setPadding(padH, padV, padH, padV);

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i < UPCOMING_TOOLS.length - 1) {
                rowLp.bottomMargin = gap;
            }
            row.setLayoutParams(rowLp);

            TextView tvIndex = new TextView(ctx);
            tvIndex.setText(String.format(Locale.US, "%02d", i + 1));
            tvIndex.setTextColor(0xFF38BDF8);
            tvIndex.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tvIndex.setPadding(0, 0, dp(ctx, 10), 0);
            row.addView(tvIndex);

            TextView tvName = new TextView(ctx);
            tvName.setText(toolName);
            tvName.setTextColor(0xFFF3F4F6);
            tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            tvName.setLayoutParams(nameLp);
            row.addView(tvName);

            TextView tvBadge = new TextView(ctx);
            tvBadge.setText("Upcoming");
            tvBadge.setTextColor(0xFFFBBF24);
            tvBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            tvBadge.setBackgroundResource(R.drawable.bg_badge_missing);
            tvBadge.setPadding(badgePadH, badgePadV, badgePadH, badgePadV);
            row.addView(tvBadge);

            row.setOnClickListener(v -> Toast.makeText(
                    ctx,
                    toolName + " — Coming soon in an upcoming update!",
                    Toast.LENGTH_SHORT).show());

            listContainer.addView(row);
        }
    }

    private static int dp(Context ctx, int dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, dp, ctx.getResources().getDisplayMetrics()));
    }
}
