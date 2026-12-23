package com.sun.reflection60;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Full-screen overlay used for soft blocking and awake-mode purpose prompts. */
public final class OverlayController {
    public interface OnAwakeGrant {
        void onGrant(String pkg, String purpose, int minutes);
    }

    private final Context ctx;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private View currentView;
    private String currentMode = "";
    private String currentPkg = "";

    private TextView blockReason, blockStats, blockJump;
    private Runnable blockOnHome, blockOnJump;
    private EditText awakePurpose, awakeDuration;
    private TextView awakeError;
    private OnAwakeGrant awakeCallback;
    private Runnable awakeOnHome;

    public OverlayController(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.wm = (WindowManager) this.ctx.getSystemService(Context.WINDOW_SERVICE);
    }

    public boolean canDraw() {
        return Settings.canDrawOverlays(ctx);
    }

    /** Package currently covered by a block/awake overlay, or "" when hidden. */
    public String showingPackage() {
        return (currentView != null && !currentMode.isEmpty()) ? currentPkg : "";
    }

    public void showBlock(String pkg, String appLabel, GuardPolicy.Decision d,
                          String jumpLabel, Runnable onHome, Runnable onJump) {
        if (main.getLooper().getThread() != Thread.currentThread()) {
            main.post(() -> showBlockNow(pkg, appLabel, d, jumpLabel, onHome, onJump));
        } else {
            showBlockNow(pkg, appLabel, d, jumpLabel, onHome, onJump);
        }
    }

    private void showBlockNow(String pkg, String appLabel, GuardPolicy.Decision d,
                              String jumpLabel, Runnable onHome, Runnable onJump) {
        if (!canDraw()) return;
        if ("block".equals(currentMode) && pkg.equals(currentPkg) && currentView != null) {
            blockOnHome = onHome;
            blockOnJump = onJump;
            if (blockReason != null) blockReason.setText(d.title == null ? "先停一下" : d.title);
            if (blockStats != null) blockStats.setText(d.detail == null ? "" : d.detail);
            if (blockJump != null) {
                if (jumpLabel != null && !jumpLabel.isEmpty()) {
                    blockJump.setVisibility(View.VISIBLE);
                    blockJump.setText("去「" + jumpLabel + "」");
                } else {
                    blockJump.setVisibility(View.GONE);
                }
            }
            return;
        }
        removeNow();
        currentMode = "block";
        currentPkg = pkg == null ? "" : pkg;

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        scroll.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF111827, 0xFF0B0E13, 0xFF111827}));
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(28), dp(56), dp(28), dp(40));
        scroll.addView(box, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView pill = new TextView(ctx);
        pill.setText("正在打开：" + (appLabel == null ? pkg : appLabel));
        pill.setTextColor(0xFF93C5FD);
        pill.setTextSize(13);
        pill.setBackground(rounded(0x332563EB, dp(20), dp(1), 0x663B82F6));
        pill.setPadding(dp(14), dp(7), dp(14), dp(7));
        box.addView(pill);

        TextView kicker = new TextView(ctx);
        kicker.setText("先停一下");
        kicker.setTextColor(0xFFF8FAFC);
        kicker.setTextSize(34);
        kicker.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(22);
        box.addView(kicker, lp);

        blockReason = new TextView(ctx);
        blockReason.setText(d.title == null ? "现在不能使用" : d.title);
        blockReason.setTextColor(0xFFFCA5A5);
        blockReason.setTextSize(21);
        blockReason.setTypeface(Typeface.DEFAULT_BOLD);
        blockReason.setGravity(Gravity.CENTER);
        lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        box.addView(blockReason, lp);

        blockStats = new TextView(ctx);
        blockStats.setText(d.detail == null ? "" : d.detail);
        blockStats.setTextColor(0xFFCBD5E1);
        blockStats.setTextSize(15);
        blockStats.setLineSpacing(dp(4), 1f);
        blockStats.setGravity(Gravity.CENTER);
        lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        box.addView(blockStats, lp);

        TextView hint = new TextView(ctx);
        hint.setText("这是普通权限的软拦截，不是系统冻结。按返回键不会关闭，点下面按钮回到桌面或打开 60 天反思。");
        hint.setTextColor(0xFF7C8BA1);
        hint.setTextSize(12);
        hint.setLineSpacing(dp(3), 1f);
        hint.setGravity(Gravity.CENTER);
        lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(24);
        box.addView(hint, lp);

        blockOnHome = onHome;
        blockOnJump = onJump;
        TextView homeBtn = textButton("返回桌面", 0xFF3B82F6, Color.WHITE, 0);
        homeBtn.setOnClickListener(v -> {
            Runnable r = blockOnHome;
            hideNow();
            if (r != null) r.run();
        });
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.topMargin = dp(26);
        box.addView(homeBtn, lp);

        blockJump = textButton("去学习应用", 0xFF1B2430, 0xFFBFDBFE, 0xFF33465F);
        blockJump.setOnClickListener(v -> {
            Runnable r = blockOnJump;
            hideNow();
            if (r != null) r.run();
        });
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        lp.topMargin = dp(12);
        box.addView(blockJump, lp);
        if (jumpLabel != null && !jumpLabel.isEmpty()) {
            blockJump.setVisibility(View.VISIBLE);
            blockJump.setText("去「" + jumpLabel + "」");
        } else {
            blockJump.setVisibility(View.GONE);
        }

        TextView reflectBtn = textButton("打开 60 天反思", 0x00000000, 0xFF93C5FD, 0xFF33465F);
        reflectBtn.setOnClickListener(v -> {
            hideNow();
            try {
                android.content.Intent i = new android.content.Intent(ctx, MainActivity.class);
                i.setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
                ctx.startActivity(i);
            } catch (Exception ignored) { }
        });
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.topMargin = dp(10);
        box.addView(reflectBtn, lp);

        currentView = scroll;
        if (!addOverlay(scroll)) {
            currentView = null;
            currentMode = "";
            currentPkg = "";
        }
    }

    public void showAwakePrompt(String pkg, String appLabel, OnAwakeGrant onGrant, Runnable onHome) {
        if (main.getLooper().getThread() != Thread.currentThread()) {
            main.post(() -> showAwakePromptNow(pkg, appLabel, onGrant, onHome));
        } else {
            showAwakePromptNow(pkg, appLabel, onGrant, onHome);
        }
    }

    private void showAwakePromptNow(String pkg, String appLabel, OnAwakeGrant onGrant, Runnable onHome) {
        if (!canDraw()) return;
        if ("awake".equals(currentMode) && pkg.equals(currentPkg) && currentView != null) {
            awakeCallback = onGrant;
            awakeOnHome = onHome;
            return;
        }
        removeNow();
        currentMode = "awake";
        currentPkg = pkg == null ? "" : pkg;
        awakeCallback = onGrant;
        awakeOnHome = onHome;

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        scroll.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF111827, 0xFF0B0E13, 0xFF111827}));
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(44), dp(24), dp(36));
        scroll.addView(box, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView pill = new TextView(ctx);
        pill.setText("准备打开：" + (appLabel == null ? pkg : appLabel));
        pill.setTextColor(0xFF93C5FD);
        pill.setTextSize(13);
        pill.setBackground(rounded(0x332563EB, dp(20), dp(1), 0x663B82F6));
        pill.setPadding(dp(14), dp(7), dp(14), dp(7));
        box.addView(pill);

        TextView title = new TextView(ctx);
        title.setText("清醒模式");
        title.setTextColor(0xFFF8FAFC);
        title.setTextSize(30);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(18);
        box.addView(title, lp);

        TextView sub = new TextView(ctx);
        sub.setText("打开前先写下目的和时长，到时间自动重新锁上。");
        sub.setTextColor(0xFF9FB0C5);
        sub.setTextSize(14);
        sub.setLineSpacing(dp(3), 1f);
        lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        box.addView(sub, lp);

        TextView purposeLabel = new TextView(ctx);
        purposeLabel.setText("使用目的");
        purposeLabel.setTextColor(0xFFCBD5E1);
        purposeLabel.setTextSize(13);
        lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(20);
        box.addView(purposeLabel, lp);

        awakePurpose = new EditText(ctx);
        awakePurpose.setHint("例如：回一条必要消息 / 查资料");
        awakePurpose.setHintTextColor(0xFF64748B);
        awakePurpose.setTextColor(0xFFF8FAFC);
        awakePurpose.setTextSize(16);
        awakePurpose.setSingleLine(true);
        awakePurpose.setInputType(InputType.TYPE_CLASS_TEXT);
        awakePurpose.setBackground(rounded(0xFF1B2430, dp(12), dp(1), 0xFF334155));
        awakePurpose.setPadding(dp(14), dp(12), dp(14), dp(12));
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.topMargin = dp(8);
        box.addView(awakePurpose, lp);

        TextView durLabel = new TextView(ctx);
        durLabel.setText("使用时长（分钟，1–180）");
        durLabel.setTextColor(0xFFCBD5E1);
        durLabel.setTextSize(13);
        lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(16);
        box.addView(durLabel, lp);

        awakeDuration = new EditText(ctx);
        awakeDuration.setText("15");
        awakeDuration.setTextColor(0xFFF8FAFC);
        awakeDuration.setTextSize(16);
        awakeDuration.setSingleLine(true);
        awakeDuration.setInputType(InputType.TYPE_CLASS_NUMBER);
        awakeDuration.setBackground(rounded(0xFF1B2430, dp(12), dp(1), 0xFF334155));
        awakeDuration.setPadding(dp(14), dp(12), dp(14), dp(12));
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.topMargin = dp(8);
        box.addView(awakeDuration, lp);

        LinearLayout quick = new LinearLayout(ctx);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        int[] quickMins = {5, 10, 15, 30, 60};
        for (int m : quickMins) {
            TextView b = textButton(String.valueOf(m), 0xFF1B2430, 0xFFBFDBFE, 0xFF33465F);
            b.setTextSize(13);
            b.setOnClickListener(v -> awakeDuration.setText(String.valueOf(m)));
            LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(0, dp(40), 1f);
            if (m != quickMins[0]) qlp.leftMargin = dp(6);
            quick.addView(b, qlp);
        }
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        box.addView(quick, lp);

        awakeError = new TextView(ctx);
        awakeError.setTextColor(0xFFFCA5A5);
        awakeError.setTextSize(13);
        awakeError.setVisibility(View.GONE);
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        box.addView(awakeError, lp);

        TextView startBtn = textButton("开始使用", 0xFF3B82F6, Color.WHITE, 0);
        startBtn.setOnClickListener(v -> {
            String purpose = awakePurpose == null ? "" : awakePurpose.getText().toString().trim();
            if (purpose.isEmpty()) {
                showAwakeError("先写下你要用这个应用做什么。");
                return;
            }
            if (purpose.length() > 100) purpose = purpose.substring(0, 100);
            int minutes;
            try {
                minutes = Integer.parseInt(awakeDuration.getText().toString().trim());
            } catch (Exception e) {
                minutes = -1;
            }
            if (minutes < 1 || minutes > 180) {
                showAwakeError("时长请填 1–180 分钟。");
                return;
            }
            OnAwakeGrant cb = awakeCallback;
            hideNow();
            if (cb != null) cb.onGrant(pkg, purpose, minutes);
        });
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.topMargin = dp(16);
        box.addView(startBtn, lp);

        TextView homeBtn = textButton("返回桌面", 0x00000000, 0xFF9FB0C5, 0xFF334155);
        homeBtn.setOnClickListener(v -> {
            Runnable r = awakeOnHome;
            hideNow();
            if (r != null) r.run();
        });
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.topMargin = dp(10);
        box.addView(homeBtn, lp);

        currentView = scroll;
        if (!addOverlay(scroll)) {
            currentView = null;
            currentMode = "";
            currentPkg = "";
        } else {
            final EditText focusTarget = awakePurpose;
            main.postDelayed(() -> {
                if (!"awake".equals(currentMode) || currentView == null) return;
                focusTarget.requestFocus();
                InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(focusTarget, InputMethodManager.SHOW_IMPLICIT);
            }, 150);
        }
    }

    private void showAwakeError(String msg) {
        if (awakeError == null) return;
        awakeError.setText(msg);
        awakeError.setVisibility(View.VISIBLE);
    }

    public void hide() {
        if (main.getLooper().getThread() != Thread.currentThread()) {
            main.post(this::hideNow);
        } else {
            hideNow();
        }
    }

    private void hideNow() {
        removeNow();
        currentMode = "";
        currentPkg = "";
        blockReason = blockStats = blockJump = null;
        awakePurpose = null;
        awakeDuration = null;
        awakeError = null;
        awakeCallback = null;
        awakeOnHome = null;
        blockOnHome = blockOnJump = null;
    }

    private void removeNow() {
        if (currentView != null) {
            try { wm.removeView(currentView); } catch (Exception ignored) { }
            currentView = null;
        }
    }

    private boolean addOverlay(View view) {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE;
        view.setFocusableInTouchMode(true);
        view.requestFocus();
        view.setOnKeyListener((v, keyCode, event) -> keyCode == KeyEvent.KEYCODE_BACK);
        try {
            wm.addView(view, params);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private TextView textButton(String text, int bg, int fg, int stroke) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(16);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setBackground(rounded(bg, dp(14), stroke == 0 ? 0 : dp(1), stroke));
        return tv;
    }

    private GradientDrawable rounded(int color, int radius, int strokeWidth, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radius);
        if (strokeWidth > 0) gd.setStroke(strokeWidth, strokeColor);
        return gd;
    }

    private int dp(int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }
}
