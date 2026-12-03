package com.hassan.pageshub;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.view.View;
import android.view.WindowInsetsController;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends Activity {

    private static final String APP_HOST = "appassets.androidplatform.net";
    private static final String APP_ORIGIN = "https://" + APP_HOST;
    private static final String APP_HOME = APP_ORIGIN + "/index.html";
    private static final String MIGRATE_HOME = "file:///android_asset/migrate.html";

    private static final String PREFS_NAME = "hotpages_prefs";
    private static final String KEY_TOKEN = "gh_token";
    private static final String KEY_MIGRATED = "origin_migrated_v1";

    private WebView web;
    private SharedPreferences prefs;
    private String pendingMigrationJson = "";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        applyStatusBarColor("#0b2e2b");

        web = new WebView(this);
        setContentView(web);

        // Allow cookies, localStorage, and IndexedDB inside cross-origin GitHub Pages iframes
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);

        // Native bridge for browser launching, cache clearing, status bar, and secure token storage
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void openBrowser(final String url) {
                if (url != null && !url.isEmpty()) {
                    runOnUiThread(() -> openExternal(Uri.parse(url)));
                }
            }

            @JavascriptInterface
            public void clearCache() {
                runOnUiThread(() -> {
                    web.clearCache(true);
                    CookieManager.getInstance().flush();
                });
            }

            @JavascriptInterface
            public void setStatusBar(final String hexColor) {
                if (hexColor != null && !hexColor.isEmpty()) {
                    runOnUiThread(() -> applyStatusBarColor(hexColor));
                }
            }

            @JavascriptInterface
            public String getToken() {
                return prefs.getString(KEY_TOKEN, "");
            }

            @JavascriptInterface
            public void setToken(final String tok) {
                prefs.edit().putString(KEY_TOKEN, tok == null ? "" : tok.trim()).apply();
            }

            @JavascriptInterface
            public void finishMigration(final String jsonData) {
                if (jsonData != null && !jsonData.equals("{}")) {
                    pendingMigrationJson = jsonData;
                }
                prefs.edit().putBoolean(KEY_MIGRATED, true).apply();
                runOnUiThread(() -> web.loadUrl(APP_HOME));
            }

            @JavascriptInterface
            public String consumeMigrationData() {
                String data = pendingMigrationJson;
                pendingMigrationJson = "";
                return data != null ? data : "";
            }
        }, "Android");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (u != null && "https".equals(u.getScheme()) && APP_HOST.equals(u.getHost())) {
                    String rawPath = u.getPath();
                    if (rawPath == null || rawPath.equals("/")) rawPath = "/index.html";
                    String assetPath = rawPath.startsWith("/") ? rawPath.substring(1) : rawPath;
                    if (assetPath.contains("..")) return null;
                    try {
                        InputStream is = getAssets().open(assetPath);
                        Map<String, String> headers = new HashMap<>();
                        headers.put("Cache-Control", "no-store");
                        return new WebResourceResponse(guessMime(assetPath), "UTF-8", 200, "OK", headers, is);
                    } catch (IOException e) {
                        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", null,
                            new ByteArrayInputStream(new byte[0]));
                    }
                }
                return super.shouldInterceptRequest(v, r);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (r.isForMainFrame()) {
                    String url = r.getUrl().toString();
                    if (url.startsWith(APP_ORIGIN + "/")
                            || url.equals(MIGRATE_HOME)
                            || url.startsWith("about:")
                            || url.startsWith("data:")
                            || url.startsWith("blob:")) {
                        return false;
                    }
                    openExternal(r.getUrl());
                    return true;
                }
                return false;
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError err) {
                if (!r.isForMainFrame() && r.getUrl() != null) {
                    final String url = r.getUrl().toString();
                    final String desc = err.getDescription() != null
                        ? err.getDescription().toString()
                        : "Page failed to load";
                    final String js = "window.phOnFrameError && window.phOnFrameError("
                        + JSONObject.quote(url) + ", " + JSONObject.quote(desc) + ");";
                    v.post(() -> v.evaluateJavascript(js, null));
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onCreateWindow(WebView v, boolean dialog, boolean gesture, Message msg) {
                final WebView popup = new WebView(MainActivity.this);
                final boolean[] handled = {false};
                final Runnable cleanup = () -> popup.post(() -> {
                    try {
                        popup.stopLoading();
                        popup.destroy();
                    } catch (Exception ignored) {
                    }
                });
                popup.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v2, WebResourceRequest r) {
                        if (!handled[0]) {
                            handled[0] = true;
                            openExternal(r.getUrl());
                            cleanup.run();
                        }
                        return true;
                    }

                    @Override
                    public void onPageStarted(WebView v2, String url, Bitmap icon) {
                        if (!handled[0] && url != null && !url.equals("about:blank")) {
                            handled[0] = true;
                            openExternal(Uri.parse(url));
                            cleanup.run();
                        }
                    }
                });
                popup.postDelayed(cleanup, 5000);
                WebView.WebViewTransport t = (WebView.WebViewTransport) msg.obj;
                t.setWebView(popup);
                msg.sendToTarget();
                return true;
            }
        });

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                this::handleBackPress
            );
        }

        if (prefs.getBoolean(KEY_MIGRATED, false)) {
            web.loadUrl(APP_HOME);
        } else {
            web.loadUrl(MIGRATE_HOME);
        }
    }

    private void applyStatusBarColor(String hexColor) {
        try {
            int color = Color.parseColor(hexColor);
            getWindow().setStatusBarColor(color);
            double lum = (0.299 * Color.red(color)
                + 0.587 * Color.green(color)
                + 0.114 * Color.blue(color)) / 255.0;
            boolean isLightBg = lum > 0.55;
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController wic = getWindow().getInsetsController();
                if (wic != null) {
                    int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS;
                    wic.setSystemBarsAppearance(isLightBg ? mask : 0, mask);
                }
            } else {
                View decor = getWindow().getDecorView();
                int flags = decor.getSystemUiVisibility();
                if (isLightBg) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                decor.setSystemUiVisibility(flags);
            }
        } catch (Exception ignored) {
        }
    }

    private static String guessMime(String path) {
        String lower = path.toLowerCase();
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html";
        if (lower.endsWith(".js")) return "application/javascript";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        return "application/octet-stream";
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Flush WebView storage and cookies to disk so progress is never lost
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    private void openExternal(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException ignored) {
        }
    }

    private void handleBackPress() {
        if (web == null) {
            finish();
            return;
        }
        web.evaluateJavascript("window.phBack?window.phBack():false", value -> {
            if (!"true".equals(value)) {
                finish();
            }
        });
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBackPress();
    }
}
