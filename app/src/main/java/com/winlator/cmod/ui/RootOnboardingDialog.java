package com.winlator.cmod.ui;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.ContainerManager;
import com.winlator.cmod.core.RootThermalManager;

import java.util.List;
import java.util.concurrent.Executors;

/**
 * First-launch Root Performance Setup dialog.
 * Lets new users choose between:
 *  - Continuing WITH Root (verifies uid=0 via su; enables Smart Balanced Anti-Throttling & GPU Boost by default;
 *    if root isn't detected, explains clearly how to grant Superuser in Magisk / KernelSU / APatch and retry), or
 *  - Continuing WITHOUT Root (keeps root cleanly OFF with zero su calls, while explaining the major benefits
 *    so users know they can enable it anytime in container Settings).
 */
public final class RootOnboardingDialog {
    private static boolean showingInProcess = false;

    private RootOnboardingDialog() {}

    public static void showIfNeeded(Activity activity, ContainerManager containerManager) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (showingInProcess) return;
        if (RootThermalManager.isRootOnboardingComplete(activity)) return;

        showingInProcess = true;
        new Handler(Looper.getMainLooper()).post(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) {
                showingInProcess = false;
                return;
            }
            showInternal(activity, containerManager);
        });
    }

    private static void showInternal(Activity activity, ContainerManager containerManager) {
        final Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(false);
        dialog.setCanceledOnTouchOutside(false);

        final float density = activity.getResources().getDisplayMetrics().density;
        final int pad = dp(20, density);

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(pad, pad, pad, pad);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.parseColor("#141821"));
        cardBg.setCornerRadius(dp(18, density));
        cardBg.setStroke(dp(1, density), Color.parseColor("#2A3244"));
        card.setBackground(cardBg);

        // Top badge
        TextView badge = new TextView(activity);
        badge.setText("PERFORMANCE & COOLING SETUP");
        badge.setTextColor(Color.parseColor("#8AB4F8"));
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setLetterSpacing(0.08f);
        card.addView(badge);

        // Title
        TextView titleView = new TextView(activity);
        titleView.setText("Choose Your Performance Mode");
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = dp(6, density);
        card.addView(titleView, titleLp);

        // Main intro body
        TextView bodyView = new TextView(activity);
        bodyView.setText(
                "Winlator works great without root, and can unlock a major boost on rooted phones:\n\n"
                + "• Much higher FPS: Wakes up mobile GPUs that normally stay stuck at low clocks during PC emulation.\n"
                + "• Smoother, anti-throttling gameplay: Prevents sudden overheating FPS drops automatically.\n"
                + "• Cooler battery on charger: Supports Bypass Charging on compatible phones.\n"
                + "• 100% Safe (Zero Brick Risk): Temporary RAM-only tuning that restores when you close a game and resets on reboot."
        );
        bodyView.setTextColor(Color.parseColor("#D2D8E4"));
        bodyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        bodyView.setLineSpacing(dp(3, density), 1.0f);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = dp(12, density);
        card.addView(bodyView, bodyLp);

        // Root-not-detected help banner (hidden initially)
        LinearLayout helpBox = new LinearLayout(activity);
        helpBox.setOrientation(LinearLayout.VERTICAL);
        helpBox.setPadding(dp(14, density), dp(12, density), dp(14, density), dp(12, density));
        GradientDrawable helpBg = new GradientDrawable();
        helpBg.setColor(Color.parseColor("#2A1D1B"));
        helpBg.setCornerRadius(dp(12, density));
        helpBg.setStroke(dp(1, density), Color.parseColor("#6E3830"));
        helpBox.setBackground(helpBg);
        helpBox.setVisibility(View.GONE);

        TextView helpTitle = new TextView(activity);
        helpTitle.setText("Root permission wasn't detected yet");
        helpTitle.setTextColor(Color.parseColor("#F28B82"));
        helpTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        helpTitle.setTypeface(Typeface.DEFAULT_BOLD);
        helpBox.addView(helpTitle);

        TextView helpText = new TextView(activity);
        helpText.setText(
                "If your phone is rooted, please follow these quick steps:\n"
                + "1. Open your root manager app (Magisk, KernelSU, KernelSU Next, or APatch).\n"
                + "2. Find Winlator in the Superuser list and grant it Root permission (or activate temp-root first).\n"
                + "3. Return here and tap \"Try Again (Check Root)\".\n\n"
                + "Not rooted? Tap \"Continue Without Root\" below — you can still use NPU upscaling & core optimizations, and enable Root anytime later in Settings."
        );
        helpText.setTextColor(Color.parseColor("#F1D4D0"));
        helpText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        helpText.setLineSpacing(dp(2, density), 1.0f);
        LinearLayout.LayoutParams helpTextLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        helpTextLp.topMargin = dp(6, density);
        helpBox.addView(helpText, helpTextLp);

        LinearLayout.LayoutParams helpBoxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        helpBoxLp.topMargin = dp(14, density);
        card.addView(helpBox, helpBoxLp);

        // Progress row (hidden unless checking root)
        LinearLayout progressRow = new LinearLayout(activity);
        progressRow.setOrientation(LinearLayout.HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        progressRow.setVisibility(View.GONE);
        ProgressBar spinner = new ProgressBar(activity);
        LinearLayout.LayoutParams spinLp = new LinearLayout.LayoutParams(dp(20, density), dp(20, density));
        progressRow.addView(spinner, spinLp);

        TextView progressText = new TextView(activity);
        progressText.setText("Checking root permission (accept any Superuser popup)...");
        progressText.setTextColor(Color.parseColor("#9AA4B8"));
        progressText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ptLp.leftMargin = dp(10, density);
        progressRow.addView(progressText, ptLp);

        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = dp(12, density);
        card.addView(progressRow, prLp);

        // Primary CTA: Continue with Root
        TextView btnRoot = makeButton(activity,
                "Continue with Root (Recommended)",
                Color.parseColor("#3B82F6"),
                Color.WHITE,
                0,
                density);
        LinearLayout.LayoutParams btnRootLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnRootLp.topMargin = dp(18, density);
        card.addView(btnRoot, btnRootLp);

        // Secondary CTA: Continue without Root
        TextView btnNoRoot = makeButton(activity,
                "Continue without Root",
                Color.parseColor("#1E2432"),
                Color.parseColor("#D2D8E4"),
                Color.parseColor("#364156"),
                density);
        LinearLayout.LayoutParams btnNoRootLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnNoRootLp.topMargin = dp(10, density);
        card.addView(btnNoRoot, btnNoRootLp);

        // Subtle footer hint
        TextView footer = new TextView(activity);
        footer.setText("Without root, Winlator runs with standard Android limits (no GPU clock unlock or anti-throttling control). You can change this anytime in Container Settings.");
        footer.setTextColor(Color.parseColor("#8892A6"));
        footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        footer.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footerLp.topMargin = dp(10, density);
        card.addView(footer, footerLp);

        scroll.addView(card);
        dialog.setContentView(scroll);

        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int maxW = Math.min((int) (screenW * 0.92f), dp(460, density));
            window.setLayout(maxW, ViewGroup.LayoutParams.WRAP_CONTENT);
        }

        final Handler mainHandler = new Handler(Looper.getMainLooper());
        btnRoot.setOnClickListener(v -> {
            btnRoot.setEnabled(false);
            btnNoRoot.setEnabled(false);
            btnRoot.setAlpha(0.6f);
            btnNoRoot.setAlpha(0.6f);
            progressRow.setVisibility(View.VISIBLE);

            Executors.newSingleThreadExecutor().execute(() -> {
                RootThermalManager.RootProbeResult res = RootThermalManager.probeRoot(activity);
                if (res.granted) {
                    RootThermalManager.markRootOnboardingComplete(activity);
                    enableDefaultAntiThrottlingForExistingContainers(containerManager);
                } else {
                    RootThermalManager.setRootConfirmedByUser(activity, false, "");
                }
                mainHandler.post(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) {
                        showingInProcess = false;
                        return;
                    }
                    progressRow.setVisibility(View.GONE);
                    btnRoot.setEnabled(true);
                    btnNoRoot.setEnabled(true);
                    btnRoot.setAlpha(1f);
                    btnNoRoot.setAlpha(1f);

                    if (res.granted) {
                        showingInProcess = false;
                        dialog.dismiss();
                        Toast.makeText(
                                activity,
                                "Root enabled — Smart Anti-Throttling & GPU Boost are now active by default!",
                                Toast.LENGTH_LONG
                        ).show();
                    } else {
                        titleView.setText("Grant Root Permission");
                        helpBox.setVisibility(View.VISIBLE);
                        btnRoot.setText("Try Again (Check Root)");
                    }
                });
            });
        });

        btnNoRoot.setOnClickListener(v -> {
            RootThermalManager.setRootConfirmedByUser(activity, false, "");
            RootThermalManager.markRootOnboardingComplete(activity);
            showingInProcess = false;
            dialog.dismiss();
        });

        dialog.setOnDismissListener(d -> showingInProcess = false);
        dialog.show();
    }

    private static void enableDefaultAntiThrottlingForExistingContainers(ContainerManager manager) {
        if (manager == null) return;
        try {
            List<Container> containers = manager.getContainers();
            if (containers == null) return;
            for (Container c : containers) {
                if (c == null) continue;
                String existing = c.getExtra(RootThermalManager.EXTRA_MODE, null);
                if (existing == null || existing.trim().isEmpty()
                        || RootThermalManager.MODE_OFF.equalsIgnoreCase(existing.trim())) {
                    c.setRootThermalMode(RootThermalManager.MODE_BALANCED);
                    c.saveData();
                }
            }
        } catch (Throwable ignored) {}
    }

    private static TextView makeButton(Activity activity, String label, int bgColor, int textColor, int strokeColor, float density) {
        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(16, density), dp(13, density), dp(16, density), dp(13, density));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(12, density));
        if (strokeColor != 0) {
            bg.setStroke(dp(1, density), strokeColor);
        }
        tv.setBackground(bg);
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    private static int dp(int v, float density) {
        return Math.round(v * density);
    }
}
