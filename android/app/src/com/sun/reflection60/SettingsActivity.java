package com.sun.reflection60;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Native settings screen for permissions, quotas, focus/awake modes and reminders. */
public final class SettingsActivity extends Activity {
    private static final int REQ_NOTIFICATIONS = 101;
    private JSONObject cfg;
    private boolean suppressSave = false;

    private final Map<String, TextView> permStatus = new HashMap<>();
    private CheckBox enabledBox, focusAllowPositiveBox, awakeBox, enforceRestBox, earlySleepBox;
    private EditText focusMinutesEdit, ratioEdit, maxRewardEdit, resetHourEdit, sleepStartEdit, sleepEndEdit, remindersEdit;
    private TextView focusStatus, awakeStatus;
    private Spinner jumpSpinner;
    private boolean suppressJump = false;
    private List<AppInfo> launchable = new ArrayList<>();
    private List<String> jumpPackages = new ArrayList<>();
    private final List<AppEntry> appEntries = new ArrayList<>();
    private LinearLayout appsContainer;
    private EditText searchEdit;

    private static final class AppEntry {
        final String pkg, label;
        final boolean forced;
        boolean restricted, positive;
        String minutes;
        AppEntry(String pkg, String label, boolean forced, boolean restricted, String minutes, boolean positive) {
            this.pkg = pkg; this.label = label; this.forced = forced; this.restricted = restricted;
            this.minutes = minutes; this.positive = positive;
        }
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        suppressSave = true;
        cfg = GuardConfig.load(this);
        launchable = PackageUtils.launchableApps(this);
        Set<String> positive = GuardPolicy.positiveSet(cfg);
        JSONObject restricted = cfg.optJSONObject("restricted");
        if (restricted == null) restricted = new JSONObject();
        appEntries.clear();
        for (AppInfo ai : launchable) {
            boolean force = GuardPolicy.isProtectedApp(ai.pkg, ai.label, ai.game);
            boolean r = force || restricted.has(ai.pkg);
            boolean p = !r && !force && positive.contains(ai.pkg);
            long rawMins = restricted.optLong(ai.pkg, force ? GuardPolicy.PROTECTED_DEFAULT_MINUTES : 30);
            String mins = String.valueOf(force ? GuardPolicy.clampProtectedMinutes(rawMins) : rawMins);
            appEntries.add(new AppEntry(ai.pkg, ai.label, force, r, mins, p));
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0D0F13);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(8), dp(10), dp(8));
        bar.setBackgroundColor(0xFF10141B);
        TextView back = textBtn("← 反思", 0xFF9FB0C5, 0x00000000, 0);
        back.setOnClickListener(v -> finish());
        bar.addView(back, new LinearLayout.LayoutParams(dp(76), dp(38)));
        TextView title = new TextView(this);
        title.setText("专注设置");
        title.setTextColor(0xFFE8EBF0);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView save = textBtn("保存", 0xFFFFFFFF, 0xFF3B82F6, 0);
        save.setOnClickListener(v -> saveFromUi(true));
        bar.addView(save, new LinearLayout.LayoutParams(dp(76), dp(38)));
        root.addView(bar);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(12), dp(12), dp(32));
        sv.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        buildPermissionsCard(content);
        buildGuardCard(content);
        buildFocusCard(content);
        buildAwakeCard(content);
        buildAppsCard(content);
        buildRulesCard(content);
        buildRemindersCard(content);
        buildAboutCard(content);

        bindConfigToUi();
        suppressSave = false;
        updatePermissionStatuses();
        updateFocusStatus();
        updateAwakeStatus();
    }

    @Override protected void onResume() {
        super.onResume();
        cfg = GuardConfig.load(this);
        updatePermissionStatuses();
        updateFocusStatus();
        updateAwakeStatus();
    }

    @Override protected void onPause() {
        if (!suppressSave) saveFromUi(false);
        super.onPause();
    }

    private void bindConfigToUi() {
        suppressSave = true;
        enabledBox.setChecked(cfg.optBoolean("enabled", false));
        focusAllowPositiveBox.setChecked(cfg.optBoolean("focusAllowPositive", true));
        awakeBox.setChecked(cfg.optBoolean("awakeEnabled", false));
        enforceRestBox.setChecked(cfg.optBoolean("enforceRestWindow", false));
        earlySleepBox.setChecked(cfg.optBoolean("earlySleepEnabled", false));
        ratioEdit.setText(trimNumber(cfg.optDouble("rewardRatio", 0.5)));
        maxRewardEdit.setText(String.valueOf(cfg.optInt("maxRewardMinutes", 60)));
        resetHourEdit.setText(String.valueOf(cfg.optInt("resetHour", 3)));
        sleepStartEdit.setText(cfg.optString("earlySleepStart", "22:30"));
        sleepEndEdit.setText(cfg.optString("earlySleepEnd", "07:00"));
        remindersEdit.setText(cfg.optString("reminders", GuardConfig.DEFAULT_REMINDERS));
        List<String> labels = new ArrayList<>();
        jumpPackages.clear();
        labels.add("不自动跳转");
        jumpPackages.add("");
        int selected = 0;
        String currentJump = cfg.optString("autoJumpPackage", "");
        for (AppInfo ai : launchable) {
            labels.add(ai.label);
            jumpPackages.add(ai.pkg);
            if (ai.pkg.equals(currentJump)) selected = labels.size() - 1;
        }
        DarkSpinnerAdapter adapter = new DarkSpinnerAdapter(labels);
        jumpSpinner.setAdapter(adapter);
        jumpSpinner.setSelection(selected);
        suppressSave = false;
    }

    private String trimNumber(double d) {
        if (d == Math.rint(d)) return String.valueOf((long) d);
        return String.format(Locale.ROOT, "%.2f", d);
    }

    // ---------- cards ----------

    private void buildPermissionsCard(LinearLayout parent) {
        LinearLayout card = addCard(parent);
        addSection(card, "必要权限");
        addDesc(card, "普通 APK 的软拦截依赖这些权限；未开启时守护会在通知里提示。点右侧按钮跳到系统设置。");
        addPermRow(card, "usage", "使用情况访问（统计前台应用和时长）");
        addPermRow(card, "overlay", "显示在其他应用上层（全屏拦截页）");
        addPermRow(card, "notification", "通知权限（常驻守护与到点提醒）");
        addPermRow(card, "battery", "忽略电池优化（降低后台被清理）");
        addPermRow(card, "alarm", "精确闹钟（准点提醒）");
    }

    private void addPermRow(LinearLayout card, String key, String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(0xFFCBD5E1);
        tv.setTextSize(13);
        tv.setLineSpacing(dp(2), 1f);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView st = new TextView(this);
        st.setText("检查中");
        st.setTextSize(12);
        st.setPadding(dp(6), 0, dp(6), 0);
        permStatus.put(key, st);
        row.addView(st);
        TextView b = textBtn("设置", 0xFFBFDBFE, 0xFF1B2432, 0xFF33465F);
        b.setTextSize(12);
        b.setOnClickListener(v -> openPermission(key));
        row.addView(b, new LinearLayout.LayoutParams(dp(58), dp(34)));
        card.addView(row);
    }

    private void buildGuardCard(LinearLayout parent) {
        LinearLayout card = addCard(parent);
        addSection(card, "守护开关");
        enabledBox = addCheck(card, "启用专注守护（普通权限软拦截）", cfg.optBoolean("enabled", false));
        addDesc(card, "开启后常驻前台服务，按下面的规则用全屏悬浮层盖住受限应用。它不能真正冻结或强杀目标 App，用户强行停止本应用或撤销权限后拦截会失效。");
    }

    private void buildFocusCard(LinearLayout parent) {
        LinearLayout card = addCard(parent);
        addSection(card, "专注模式（离线计时）");
        addDesc(card, "开始后，除正向应用、电话、桌面和本应用外，其它应用都会被拦截；可以随时回来点「结束专注」。");
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(2));
        TextView lab = new TextView(this);
        lab.setText("专注时长（分钟）");
        lab.setTextColor(0xFFCBD5E1);
        lab.setTextSize(13);
        row.addView(lab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        focusMinutesEdit = edit("25", 70, InputType.TYPE_CLASS_NUMBER);
        row.addView(focusMinutesEdit, new LinearLayout.LayoutParams(dp(70), dp(42)));
        card.addView(row);
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(8), 0, 0);
        TextView start = textBtn("开始专注", 0xFFFFFFFF, 0xFF3B82F6, 0);
        start.setOnClickListener(v -> startFocus());
        btns.addView(start, new LinearLayout.LayoutParams(0, dp(44), 1f));
        TextView stop = textBtn("结束专注", 0xFFBFDBFE, 0xFF1B2432, 0xFF33465F);
        stop.setOnClickListener(v -> stopFocus());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        lp.leftMargin = dp(8);
        btns.addView(stop, lp);
        card.addView(btns);
        focusStatus = new TextView(this);
        focusStatus.setTextColor(0xFF93C5FD);
        focusStatus.setTextSize(13);
        focusStatus.setPadding(0, dp(8), 0, 0);
        card.addView(focusStatus);
        focusAllowPositiveBox = addCheck(card, "专注时允许使用正向应用", cfg.optBoolean("focusAllowPositive", true));
    }

    private void buildAwakeCard(LinearLayout parent) {
        LinearLayout card = addCard(parent);
        addSection(card, "清醒模式");
        awakeBox = addCheck(card, "开启清醒模式", cfg.optBoolean("awakeEnabled", false));
        addDesc(card, "开启后，每次打开非必要应用都要先写下「使用目的 + 时长」，到时间自动重新拦截。早睡锁定优先于清醒授权。");
        awakeStatus = new TextView(this);
        awakeStatus.setTextColor(0xFF93C5FD);
        awakeStatus.setTextSize(13);
        awakeStatus.setLineSpacing(dp(2), 1f);
        awakeStatus.setPadding(0, dp(6), 0, dp(6));
        card.addView(awakeStatus);
        TextView clear = textBtn("清除全部清醒授权", 0xFFBFDBFE, 0xFF1B2432, 0xFF33465F);
        clear.setOnClickListener(v -> {
            try {
                JSONObject fresh = GuardConfig.load(this);
                fresh.put("awakeGrants", new JSONObject());
                GuardConfig.save(this, fresh);
                cfg.put("awakeGrants", new JSONObject());
                updateAwakeStatus();
                Toast.makeText(this, "已清除全部清醒授权", Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) { }
        });
        card.addView(clear, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));
    }

    private void buildAppsCard(LinearLayout parent) {
        LinearLayout card = addCard(parent);
        addSection(card, "应用额度与正向兑换");
        addDesc(card, "勾选「受限」并填每日基础分钟数；勾选「正向」表示该应用使用时长可兑换奖励分钟。两者互斥。首次启动会预选已安装的常见娱乐应用。\n短视频/视频类（抖音、快手、B站等）、小说/短剧类（番茄免费小说等）、所有游戏类应用（含系统识别的新装游戏）为强制受限应用：不能取消受限，每日基础时长最多 " + GuardPolicy.PROTECTED_MAX_MINUTES + " 分钟。");
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(4));
        TextView l1 = new TextView(this);
        l1.setText("正向 1 分钟兑换");
        l1.setTextColor(0xFFCBD5E1);
        l1.setTextSize(13);
        row.addView(l1);
        ratioEdit = edit("0.5", 58, InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(58), dp(40));
        lp.leftMargin = dp(6);
        row.addView(ratioEdit, lp);
        TextView l2 = new TextView(this);
        l2.setText("分钟，每日上限");
        l2.setTextColor(0xFFCBD5E1);
        l2.setTextSize(13);
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        row.addView(l2, lp);
        maxRewardEdit = edit("60", 58, InputType.TYPE_CLASS_NUMBER);
        lp = new LinearLayout.LayoutParams(dp(58), dp(40));
        lp.leftMargin = dp(6);
        row.addView(maxRewardEdit, lp);
        TextView l3 = new TextView(this);
        l3.setText("分钟");
        l3.setTextColor(0xFFCBD5E1);
        l3.setTextSize(13);
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(4);
        row.addView(l3, lp);
        card.addView(row);

        searchEdit = edit("", ViewGroup.LayoutParams.MATCH_PARENT, InputType.TYPE_CLASS_TEXT);
        searchEdit.setHint("搜索应用名称或包名");
        searchEdit.setHintTextColor(0xFF64748B);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        slp.topMargin = dp(8);
        slp.bottomMargin = dp(6);
        card.addView(searchEdit, slp);
        searchEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { rebuildAppRows(); }
        });

        appsContainer = new LinearLayout(this);
        appsContainer.setOrientation(LinearLayout.VERTICAL);
        card.addView(appsContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rebuildAppRows();
    }

    private void rebuildAppRows() {
        if (appsContainer == null) return;
        String q = searchEdit == null ? "" : searchEdit.getText().toString().trim().toLowerCase(Locale.ROOT);
        appsContainer.removeAllViews();
        for (final AppEntry e : appEntries) {
            if (!q.isEmpty() && !e.label.toLowerCase(Locale.ROOT).contains(q)
                    && !e.pkg.toLowerCase(Locale.ROOT).contains(q)) continue;
            appsContainer.addView(buildAppRow(e));
        }
    }

    private View buildAppRow(final AppEntry e) {
        final boolean[] suppress = {false};
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(5), 0, dp(5));

        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(this);
        name.setText(e.label);
        name.setTextColor(0xFFE8EBF0);
        name.setTextSize(14);
        name.setSingleLine(true);
        names.addView(name);
        TextView pkg = new TextView(this);
        pkg.setText(e.pkg);
        pkg.setTextColor(0xFF7C8BA1);
        pkg.setTextSize(10);
        pkg.setSingleLine(true);
        names.addView(pkg);
        row.addView(names, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final CheckBox rBox = new CheckBox(this);
        rBox.setText(e.forced ? "强制受限" : "受限");
        rBox.setTextColor(e.forced ? 0xFFC6FF3D : 0xFFCBD5E1);
        rBox.setTextSize(12);
        rBox.setChecked(e.restricted);
        rBox.setEnabled(!e.forced);
        row.addView(rBox);

        final EditText quota = edit(e.minutes, 48, InputType.TYPE_CLASS_NUMBER);
        quota.setGravity(Gravity.CENTER);
        quota.setTextSize(13);
        quota.setEnabled(e.restricted);
        quota.setAlpha(e.restricted ? 1f : 0.35f);
        row.addView(quota, new LinearLayout.LayoutParams(dp(48), dp(38)));

        final CheckBox pBox = new CheckBox(this);
        pBox.setText("正向");
        pBox.setTextColor(0xFFCBD5E1);
        pBox.setTextSize(12);
        pBox.setChecked(e.positive && !e.forced);
        pBox.setEnabled(!e.forced);
        if (e.forced) pBox.setAlpha(0.35f);
        row.addView(pBox);

        rBox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppress[0]) return;
            if (e.forced) {
                e.restricted = true;
                suppress[0] = true;
                rBox.setChecked(true);
                suppress[0] = false;
                return;
            }
            e.restricted = isChecked;
            if (isChecked) {
                e.positive = false;
                suppress[0] = true;
                pBox.setChecked(false);
                suppress[0] = false;
            }
            quota.setEnabled(isChecked);
            quota.setAlpha(isChecked ? 1f : 0.35f);
            if (isChecked && quota.getText().toString().trim().isEmpty()) {
                quota.setText("30");
                e.minutes = "30";
            }
        });
        pBox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppress[0]) return;
            if (e.forced) {
                e.positive = false;
                suppress[0] = true;
                pBox.setChecked(false);
                suppress[0] = false;
                return;
            }
            e.positive = isChecked;
            if (isChecked) {
                e.restricted = false;
                suppress[0] = true;
                rBox.setChecked(false);
                suppress[0] = false;
                quota.setEnabled(false);
                quota.setAlpha(0.35f);
            }
        });
        quota.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
            @Override public void afterTextChanged(Editable s) { e.minutes = s.toString(); }
        });
        return row;
    }

    private void buildRulesCard(LinearLayout parent) {
        LinearLayout card = addCard(parent);
        addSection(card, "额外规则");
        enforceRestBox = addCheck(card, "同时按 14 天反思计划的休息时间窗限制", cfg.optBoolean("enforceRestWindow", false));
        addDesc(card, "开启后，即使还有额度，只有当天计划里写了「休息 / 午休 / 放松」的时间段才能使用受限应用；没写休息时段就全天不可用。");

        TextView jumpLab = new TextView(this);
        jumpLab.setText("额度用完后自动跳转到");
        jumpLab.setTextColor(0xFFCBD5E1);
        jumpLab.setTextSize(13);
        jumpLab.setPadding(0, dp(12), 0, dp(4));
        card.addView(jumpLab);
        jumpSpinner = new Spinner(this);
        jumpSpinner.setBackground(rounded(0xFF1B2430, dp(10), dp(1), 0xFF334155));
        jumpSpinner.setPadding(dp(8), dp(2), dp(8), dp(2));
        card.addView(jumpSpinner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)));

        earlySleepBox = addCheck(card, "开启早睡锁定", cfg.optBoolean("earlySleepEnabled", false));
        LinearLayout sleepRow = new LinearLayout(this);
        sleepRow.setOrientation(LinearLayout.HORIZONTAL);
        sleepRow.setGravity(Gravity.CENTER_VERTICAL);
        sleepRow.setPadding(0, dp(4), 0, dp(2));
        TextView sl = new TextView(this);
        sl.setText("早睡开始");
        sl.setTextColor(0xFFCBD5E1);
        sl.setTextSize(13);
        sleepRow.addView(sl);
        sleepStartEdit = edit("22:30", 76, InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(76), dp(42));
        lp.leftMargin = dp(8);
        sleepRow.addView(sleepStartEdit, lp);
        TextView sl2 = new TextView(this);
        sl2.setText("结束");
        sl2.setTextColor(0xFFCBD5E1);
        sl2.setTextSize(13);
        lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(14);
        sleepRow.addView(sl2, lp);
        sleepEndEdit = edit("07:00", 76, InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
        lp = new LinearLayout.LayoutParams(dp(76), dp(42));
        lp.leftMargin = dp(8);
        sleepRow.addView(sleepEndEdit, lp);
        card.addView(sleepRow);
        addDesc(card, "早睡时段内受限应用会被拦截，支持跨午夜（例如 22:30–07:00）。");

        LinearLayout resetRow = new LinearLayout(this);
        resetRow.setOrientation(LinearLayout.HORIZONTAL);
        resetRow.setGravity(Gravity.CENTER_VERTICAL);
        resetRow.setPadding(0, dp(8), 0, dp(2));
        TextView rl = new TextView(this);
        rl.setText("每日额度重置时间（小时，0–23）");
        rl.setTextColor(0xFFCBD5E1);
        rl.setTextSize(13);
        resetRow.addView(rl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        resetHourEdit = edit("3", 60, InputType.TYPE_CLASS_NUMBER);
        resetRow.addView(resetHourEdit, new LinearLayout.LayoutParams(dp(60), dp(42)));
        card.addView(resetRow);
    }

    private void buildRemindersCard(LinearLayout parent) {
        LinearLayout card = addCard(parent);
        addSection(card, "定时提醒（精确闹钟）");
        addDesc(card, "每行一条：HH:MM 提醒内容。保存后重新安排闹钟；未授予精确闹钟权限时会退回非精确提醒。");
        remindersEdit = edit("", ViewGroup.LayoutParams.MATCH_PARENT,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        remindersEdit.setMinLines(3);
        remindersEdit.setGravity(Gravity.TOP | Gravity.START);
        remindersEdit.setTextSize(14);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        card.addView(remindersEdit, lp);
    }

    private void buildAboutCard(LinearLayout parent) {
        LinearLayout card = addCard(parent);
        addSection(card, "边界与隐私");
        addDesc(card, "• 需要：使用情况访问 + 悬浮窗 + 通知；建议关闭电池优化并允许自启动。\n"
                + "• 普通 APK 软拦截不是系统冻结：强行停止本应用、撤销权限或卸载后拦截失效；分身/多用户可能统计不到；部分系统弹窗可能被误盖。\n"
                + "• 14 天反思数据只保存在本应用私有目录，不联网、不上传；本机 HTTP 服务只监听 127.0.0.1。\n"
                + "• 桌面 Obsidian 同步本版未实现。");
    }

    // ---------- actions ----------

    private void openPermission(String key) {
        try {
            if ("usage".equals(key)) {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            } else if ("overlay".equals(key)) {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                try { startActivity(i); }
                catch (Exception e) { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); }
            } else if ("notification".equals(key)) {
                if (Build.VERSION.SDK_INT >= 33
                        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
                } else {
                    Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                    i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                    startActivity(i);
                }
            } else if ("battery".equals(key)) {
                try {
                    Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception e) {
                    startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                }
            } else if ("alarm".equals(key)) {
                if (Build.VERSION.SDK_INT >= 31) {
                    try {
                        Intent i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Exception e) {
                        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())));
                    }
                }
            }
        } catch (Exception e) {
            Toast.makeText(this, "无法打开系统设置，请手动到系统设置里授权。", Toast.LENGTH_LONG).show();
        }
    }

    private boolean usageAccessGranted() {
        try {
            android.app.AppOpsManager ops = (android.app.AppOpsManager)
                    getSystemService(APP_OPS_SERVICE);
            int mode = ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(), getPackageName());
            return mode == android.app.AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    private void updatePermissionStatuses() {
        setPerm("usage", usageAccessGranted());
        setPerm("overlay", Settings.canDrawOverlays(this));
        boolean notifications;
        if (Build.VERSION.SDK_INT >= 33) {
            notifications = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        } else {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            notifications = nm == null || nm.areNotificationsEnabled();
        }
        setPerm("notification", notifications);
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        setPerm("battery", pm != null && pm.isIgnoringBatteryOptimizations(getPackageName()));
        boolean alarm = true;
        if (Build.VERSION.SDK_INT >= 31) {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            alarm = am != null && am.canScheduleExactAlarms();
        }
        setPerm("alarm", alarm);
    }

    private void setPerm(String key, boolean ok) {
        TextView tv = permStatus.get(key);
        if (tv == null) return;
        tv.setText(ok ? "已开启" : "未开启");
        tv.setTextColor(ok ? 0xFF4ADE80 : 0xFFFCA5A5);
    }

    private void updateFocusStatus() {
        if (focusStatus == null) return;
        long until = cfg.optLong("focusUntil", 0);
        long now = System.currentTimeMillis();
        if (until > now) {
            long mins = (until - now + 59999) / 60000;
            focusStatus.setText("专注进行中，还剩约 " + mins + " 分钟");
            focusStatus.setTextColor(0xFF4ADE80);
        } else {
            focusStatus.setText("当前未在专注");
            focusStatus.setTextColor(0xFF7C8BA1);
        }
    }

    private void startFocus() {
        saveFromUi(false);
        int minutes;
        try { minutes = Integer.parseInt(focusMinutesEdit.getText().toString().trim()); }
        catch (Exception e) { minutes = 25; }
        if (minutes < 1 || minutes > 600) {
            Toast.makeText(this, "专注时长请填 1–600 分钟", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            JSONObject fresh = GuardConfig.load(this);
            fresh.put("focusUntil", System.currentTimeMillis() + minutes * 60000L);
            fresh.put("enabled", true);
            GuardConfig.save(this, fresh);
            cfg = fresh;
            suppressSave = true;
            enabledBox.setChecked(true);
            suppressSave = false;
            updateFocusStatus();
            updateAwakeStatus();
            GuardService.start(this);
            Toast.makeText(this, "专注模式已开始：" + minutes + " 分钟", Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) { }
    }

    private void stopFocus() {
        try {
            JSONObject fresh = GuardConfig.load(this);
            fresh.put("focusUntil", 0L);
            GuardConfig.save(this, fresh);
            cfg.put("focusUntil", 0L);
            updateFocusStatus();
            Toast.makeText(this, "已结束专注", Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) { }
    }

    private void updateAwakeStatus() {
        if (awakeStatus == null) return;
        JSONObject grants = cfg.optJSONObject("awakeGrants");
        long now = System.currentTimeMillis();
        List<String> lines = new ArrayList<>();
        if (grants != null) {
            Iterator<String> it = grants.keys();
            while (it.hasNext()) {
                String pkg = it.next();
                JSONObject g = grants.optJSONObject(pkg);
                if (g == null) continue;
                long until = g.optLong("until", 0);
                if (until <= now) continue;
                long mins = (until - now + 59999) / 60000;
                lines.add(PackageUtils.label(this, pkg) + "：" + g.optString("purpose", "")
                        + "（剩 " + mins + " 分钟）");
            }
        }
        if (lines.isEmpty()) {
            awakeStatus.setText("当前没有生效的清醒授权");
            awakeStatus.setTextColor(0xFF7C8BA1);
        } else {
            StringBuilder sb = new StringBuilder("生效中：\n");
            for (String l : lines) sb.append("• ").append(l).append('\n');
            awakeStatus.setText(sb.toString().trim());
            awakeStatus.setTextColor(0xFF93C5FD);
        }
    }

    private void saveFromUi(boolean toast) {
        if (suppressSave) return;
        try {
            JSONObject fresh = GuardConfig.load(this);
            fresh.put("enabled", enabledBox.isChecked());
            fresh.put("focusAllowPositive", focusAllowPositiveBox.isChecked());
            fresh.put("awakeEnabled", awakeBox.isChecked());
            fresh.put("enforceRestWindow", enforceRestBox.isChecked());
            fresh.put("earlySleepEnabled", earlySleepBox.isChecked());
            String s1 = sleepStartEdit.getText().toString().trim();
            String s2 = sleepEndEdit.getText().toString().trim();
            if (RestWindows.parseHm(s1) != null && RestWindows.parseHm(s2) != null) {
                fresh.put("earlySleepStart", s1);
                fresh.put("earlySleepEnd", s2);
            }
            double ratio;
            try { ratio = Double.parseDouble(ratioEdit.getText().toString().trim()); }
            catch (Exception e) { ratio = 0.5; }
            if (Double.isNaN(ratio) || ratio < 0 || ratio > 10) ratio = 0.5;
            fresh.put("rewardRatio", ratio);
            int maxReward;
            try { maxReward = Integer.parseInt(maxRewardEdit.getText().toString().trim()); }
            catch (Exception e) { maxReward = 60; }
            fresh.put("maxRewardMinutes", Math.max(0, Math.min(1440, maxReward)));
            int resetHour;
            try { resetHour = Integer.parseInt(resetHourEdit.getText().toString().trim()); }
            catch (Exception e) { resetHour = 3; }
            fresh.put("resetHour", Math.max(0, Math.min(23, resetHour)));
            fresh.put("reminders", remindersEdit.getText().toString());

            JSONObject oldRestricted = fresh.optJSONObject("restricted");
            if (oldRestricted == null) oldRestricted = new JSONObject();
            Set<String> inUi = new HashSet<>();
            JSONObject restricted = new JSONObject();
            JSONArray positive = new JSONArray();
            Set<String> positiveSeen = new HashSet<>();
            for (AppEntry e : appEntries) {
                inUi.add(e.pkg);
                boolean force = e.forced || GuardPolicy.isProtectedRestricted(e.pkg);
                if (force || e.restricted) {
                    int mins;
                    try { mins = Integer.parseInt(e.minutes.trim()); }
                    catch (Exception ex) { mins = 30; }
                    if (force) mins = GuardPolicy.clampProtectedMinutes(mins);
                    else mins = Math.max(0, Math.min(1440, mins));
                    restricted.put(e.pkg, mins);
                } else if (e.positive && !force) {
                    if (positiveSeen.add(e.pkg)) positive.put(e.pkg);
                }
            }
            // preserve configured packages that are not currently launchable (e.g. temporarily disabled)
            Iterator<String> oldIt = oldRestricted.keys();
            while (oldIt.hasNext()) {
                String k = oldIt.next();
                if (!inUi.contains(k)) restricted.put(k, oldRestricted.optLong(k, 30));
            }
            JSONArray oldPositive = fresh.optJSONArray("positive");
            if (oldPositive != null) {
                for (int i = 0; i < oldPositive.length(); i++) {
                    String p = oldPositive.optString(i, "");
                    if (!p.isEmpty() && !inUi.contains(p) && positiveSeen.add(p)) positive.put(p);
                }
            }
            fresh.put("restricted", restricted);
            fresh.put("positive", positive);
            GuardPolicy.enforceProtected(fresh);
            int jumpIdx = jumpSpinner.getSelectedItemPosition();
            String jumpPkg = (jumpIdx >= 0 && jumpIdx < jumpPackages.size()) ? jumpPackages.get(jumpIdx) : "";
            fresh.put("autoJumpPackage", jumpPkg);
            GuardConfig.save(this, fresh);
            cfg = fresh;
            if (fresh.optBoolean("enabled", false)) GuardService.start(this);
            else GuardService.stop(this);
            ReminderScheduler.scheduleAll(this);
            updateFocusStatus();
            updateAwakeStatus();
            if (toast) Toast.makeText(this, "已保存设置", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            if (toast) Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        updatePermissionStatuses();
    }

    // ---------- view helpers ----------

    private LinearLayout addCard(LinearLayout parent) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(0xFF151920, dp(16), dp(1), 0xFF2A3240));
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        parent.addView(card, lp);
        return card;
    }

    private void addSection(LinearLayout card, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFFE8EBF0);
        tv.setTextSize(16);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, 0, 0, dp(6));
        card.addView(tv);
    }

    private void addDesc(LinearLayout card, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFF8E99AA);
        tv.setTextSize(12);
        tv.setLineSpacing(dp(3), 1f);
        tv.setPadding(0, dp(4), 0, dp(8));
        card.addView(tv);
    }

    private CheckBox addCheck(LinearLayout card, String text, boolean checked) {
        CheckBox cb = new CheckBox(this);
        cb.setText(text);
        cb.setTextColor(0xFFE8EBF0);
        cb.setTextSize(14);
        cb.setChecked(checked);
        cb.setPadding(0, dp(6), 0, dp(6));
        card.addView(cb);
        return cb;
    }

    private EditText edit(String text, int width, int inputType) {
        EditText et = new EditText(this);
        et.setText(text);
        et.setTextColor(0xFFE8EBF0);
        et.setTextSize(14);
        et.setInputType(inputType);
        et.setBackground(rounded(0xFF1B2430, dp(10), dp(1), 0xFF334155));
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
        if (width > 0) {
            et.setLayoutParams(new LinearLayout.LayoutParams(dp(width), dp(42)));
        }
        return et;
    }

    private TextView textBtn(String text, int fg, int bg, int stroke) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setBackground(rounded(bg, dp(10), stroke == 0 ? 0 : dp(1), stroke));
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
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private final class DarkSpinnerAdapter extends ArrayAdapter<String> {
        DarkSpinnerAdapter(List<String> items) {
            super(SettingsActivity.this, android.R.layout.simple_spinner_item, items);
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        }
        @Override public View getView(int position, View convertView, ViewGroup parent) {
            View v = super.getView(position, convertView, parent);
            if (v instanceof TextView) {
                TextView tv = (TextView) v;
                tv.setTextColor(0xFFE8EBF0);
                tv.setTextSize(14);
                tv.setPadding(dp(6), dp(4), dp(6), dp(4));
            }
            return v;
        }
        @Override public View getDropDownView(int position, View convertView, ViewGroup parent) {
            View v = super.getDropDownView(position, convertView, parent);
            if (v instanceof TextView) {
                TextView tv = (TextView) v;
                tv.setTextColor(0xFFE8EBF0);
                tv.setBackgroundColor(0xFF1B2430);
                tv.setTextSize(14);
                tv.setPadding(dp(12), dp(10), dp(12), dp(10));
            }
            return v;
        }
    }
}
