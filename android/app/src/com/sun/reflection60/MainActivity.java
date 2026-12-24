package com.sun.reflection60;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

/** Reflection page (bundled WebView + localhost API) plus entry to the guard settings. */
public final class MainActivity extends Activity {
    private LocalWebServer server;
    private WebView webView;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF070B14);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(6), dp(10), dp(6));
        bar.setBackgroundColor(0xFF0B1220);

        TextView title = new TextView(this);
        title.setText("该干正事了");
        title.setTextColor(0xFFC6FF3D);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView settingsBtn = new TextView(this);
        settingsBtn.setText("专注设置");
        settingsBtn.setTextColor(0xFFC6FF3D);
        settingsBtn.setTextSize(13);
        settingsBtn.setTypeface(Typeface.DEFAULT_BOLD);
        settingsBtn.setGravity(Gravity.CENTER);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(0xFF111C33);
        gd.setCornerRadius(dp(10));
        gd.setStroke(dp(1), 0xFF3A4A1E);
        settingsBtn.setBackground(gd);
        settingsBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        settingsBtn.setOnClickListener(v -> startActivity(new Intent(MainActivity.this, SettingsActivity.class)));
        bar.addView(settingsBtn);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        webView = new WebView(this);
        webView.setBackgroundColor(0xFF070B14);
        // Token changes every launch; never restore an old URL/token from saved state.
        webView.setSaveEnabled(false);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setJavaScriptCanOpenWindowsAutomatically(false);
        ws.setUserAgentString(ws.getUserAgentString() + " Reflection60App/1.1");
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (server != null && url != null && url.startsWith("http://127.0.0.1:" + server.getPort())) {
                    return false;
                }
                if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                    } catch (Exception ignored) { }
                }
                return true;
            }
        });
        webView.setWebChromeClient(new android.webkit.WebChromeClient());
        webView.addJavascriptInterface(new ExportBridge(this), "ReflectExport");
        root.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        try {
            server = new LocalWebServer(this);
            server.start();
            webView.loadUrl("http://127.0.0.1:" + server.getPort() + "/#token=" + server.getToken());
        } catch (Exception e) {
            Toast.makeText(this, "本地网页服务启动失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
            TextView err = new TextView(this);
            err.setText("本地网页服务启动失败：" + e.getMessage());
            err.setTextColor(0xFFFCA5A5);
            err.setPadding(dp(20), dp(20), dp(20), dp(20));
            root.addView(err);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
        try {
            JSONObject cfg = GuardConfig.load(this);
            if (cfg.optBoolean("enabled", false)) {
                GuardService.start(this);
            }
        } catch (Exception ignored) { }
        if (webView != null) {
            webView.evaluateJavascript(
                    "(function(){try{window.dispatchEvent(new Event('focus'));}catch(e){}})();", null);
        }
    }

    @Override protected void onPause() {
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (server != null) server.stop();
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.destroy();
            } catch (Exception ignored) { }
        }
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
