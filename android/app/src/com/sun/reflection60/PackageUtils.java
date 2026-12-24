package com.sun.reflection60;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class PackageUtils {
    private PackageUtils() {}

    public static List<AppInfo> launchableApps(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> list = pm.queryIntentActivities(intent, 0);
        Map<String, AppInfo> map = new LinkedHashMap<>();
        String self = ctx.getPackageName();
        for (ResolveInfo ri : list) {
            if (ri.activityInfo == null || ri.activityInfo.applicationInfo == null) continue;
            ApplicationInfo ai = ri.activityInfo.applicationInfo;
            String pkg = ai.packageName;
            if (pkg == null || pkg.equals(self) || map.containsKey(pkg)) continue;
            CharSequence label = ai.loadLabel(pm);
            String text = label == null ? pkg : label.toString().trim();
            if (text.isEmpty()) text = pkg;
            boolean game = ai.category == ApplicationInfo.CATEGORY_GAME;
            map.put(pkg, new AppInfo(pkg, text, game));
        }
        List<AppInfo> out = new ArrayList<>(map.values());
        final Collator collator = Collator.getInstance(Locale.CHINA);
        Collections.sort(out, new Comparator<AppInfo>() {
            @Override public int compare(AppInfo a, AppInfo b) {
                int c = collator.compare(a.label, b.label);
                return c != 0 ? c : a.pkg.compareTo(b.pkg);
            }
        });
        return out;
    }

    public static String label(Context ctx, String pkg) {
        if (pkg == null) return "";
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = ai.loadLabel(pm);
            if (cs != null && cs.length() > 0) return cs.toString();
        } catch (Exception ignored) { }
        return pkg;
    }

    /** 强制受限：静态名单、系统游戏分类，或名称命中娱乐关键词。 */
    public static boolean isProtectedApp(Context ctx, String pkg) {
        if (pkg == null) return false;
        if (GuardPolicy.isProtectedRestricted(pkg)) return true;
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if (ai.category == ApplicationInfo.CATEGORY_GAME) return true;
            CharSequence cs = ai.loadLabel(pm);
            return cs != null && GuardPolicy.isProtectedByLabel(cs.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isInstalled(Context ctx, String pkg) {
        try {
            ctx.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static Set<String> essentialPackages(Context ctx) {
        Set<String> out = new HashSet<>();
        out.add(ctx.getPackageName());
        out.add("com.android.systemui");
        out.add("com.android.settings");
        out.add("com.android.permissioncontroller");
        out.add("com.google.android.permissioncontroller");
        out.add("com.android.packageinstaller");
        out.add("com.google.android.packageinstaller");
        out.add("com.android.phone");
        out.add("com.android.server.telecom");
        out.add("com.android.dialer");
        out.add("com.google.android.dialer");
        // Dialer / in-call screens and alarm clock across common OEMs.
        out.add("com.android.incallui");
        out.add("com.android.emergency");
        out.add("com.android.deskclock");
        out.add("com.google.android.deskclock");
        out.add("com.android.contacts");
        PackageManager pm = ctx.getPackageManager();
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                out.add(ri.activityInfo.packageName);
            }
            Intent settings = new Intent(android.provider.Settings.ACTION_SETTINGS);
            ResolveInfo sr = pm.resolveActivity(settings, PackageManager.MATCH_DEFAULT_ONLY);
            if (sr != null && sr.activityInfo != null && sr.activityInfo.packageName != null) {
                out.add(sr.activityInfo.packageName);
            }
            List<ResolveInfo> homes = pm.queryIntentActivities(home, PackageManager.MATCH_DEFAULT_ONLY);
            for (ResolveInfo h : homes) {
                if (h.activityInfo != null && h.activityInfo.packageName != null) {
                    out.add(h.activityInfo.packageName);
                }
            }
            Intent dial = new Intent(Intent.ACTION_DIAL);
            ResolveInfo d = pm.resolveActivity(dial, PackageManager.MATCH_DEFAULT_ONLY);
            if (d != null && d.activityInfo != null && d.activityInfo.packageName != null) {
                out.add(d.activityInfo.packageName);
            }
        } catch (Exception ignored) { }
        return out;
    }
}
