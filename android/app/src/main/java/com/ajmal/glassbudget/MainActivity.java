package com.ajmal.glassbudget;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Android shell for Fils. It runs the exact same app.html as iOS / web
 * (copied into assets at build time) and provides the native bridges
 * app.html already expects from the iOS shell:
 *   notify, haptic, backup, ammSave, ammShareImage, ammFaceID
 * plus notification automation (see Notifications.java) and a native
 * biometric lock for the app's Face ID toggle.
 */
public class MainActivity extends Activity {

    private static final int REQUEST_FILE = 1001;
    private static final int REQUEST_NOTIFICATIONS = 2001;

    // Injected into <head> before any app.html script runs, so the page
    // sees window.webkit.messageHandlers exactly as it does on iOS.
    private static final String SHIM =
            "<script>(function(){"
            + "function h(name){return{postMessage:function(m){try{"
            + "AndroidBridge[name](typeof m==='string'?m:JSON.stringify(m));"
            + "}catch(e){}}}}}"
            + "window.webkit={messageHandlers:{"
            + "notify:h('notify'),haptic:h('haptic'),backup:h('backup'),"
            + "ammSave:h('save'),glassBudgetSave:h('save'),"
            + "ammShareImage:h('shareImage'),ammFaceID:h('faceId')}};"
            + "window.__filsAndroid=true;"
            + "window.__filsSyncState=function(){try{"
            + "var s=localStorage.getItem('glassbudget.v1');"
            + "if(s)AndroidBridge.save(s);" 
            + "}catch(e){}};"
            + "document.addEventListener('visibilitychange',function(){"
            + "if(document.hidden)window.__filsSyncState();});"
            + "setTimeout(window.__filsSyncState,1500);"
            + "})();</script>";

    private WebView webView;
    private View lockView;
    private ValueCallback<Uri[]> fileCallback;
    private boolean unlocked;
    private boolean prompting;
    private boolean pendingAdd;
    private long pausedAt;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pendingAdd = isAddIntent(getIntent());

        FrameLayout root = new FrameLayout(this);
        webView = new WebView(this);
        root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        lockView = buildLockView();
        lockView.setVisibility(View.GONE);
        root.addView(lockView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);

        setupWebView();
        loadApp();

        Notifications.ensureChannel(this);
        Notifications.rescheduleAll(this);
        requestNotificationPermission();
        applyLockIfNeeded();
    }

    private void setupWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);       // app.html localStorage data
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);       // backup import picker
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setUserAgentString(settings.getUserAgentString() + " FilsAndroid/3.6");
        webView.setBackgroundColor(Color.rgb(11, 18, 32));
        webView.addJavascriptInterface(new Bridge(), "AndroidBridge");

        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(
                    WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                String scheme = url.getScheme() == null ? "" : url.getScheme();
                if (scheme.equals("fils") || scheme.equals("amm")) {
                    pendingAdd = true;
                    openAdd();
                    return true;
                }
                if (scheme.equals("mailto") || scheme.equals("tel")) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, url)); }
                    catch (Exception ignored) {}
                    return true;
                }
                return false;
            }

            @Override public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(
                        "window.__filsSyncState&&window.__filsSyncState()", null);
                if (pendingAdd) openAdd();
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(
                    WebView view, ValueCallback<Uri[]> callback,
                    FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    startActivityForResult(params.createIntent(), REQUEST_FILE);
                    return true;
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
            }
        });

        webView.setDownloadListener((url, userAgent, disposition, mime, length) -> {
            if (url != null && url.startsWith("data:")) {
                shareDataUrl(url, "fils-export");
            } else if (url != null) {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
                catch (Exception ignored) {}
            }
        });
    }

    private void loadApp() {
        try (InputStream in = getAssets().open("app.html")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            String html = out.toString(StandardCharsets.UTF_8.name());
            int head = html.toLowerCase().indexOf("<head");
            int headEnd = head >= 0 ? html.indexOf('>', head) : -1;
            if (headEnd >= 0) {
                html = html.substring(0, headEnd + 1) + SHIM + html.substring(headEnd + 1);
            } else {
                html = SHIM + html;
            }
            webView.loadDataWithBaseURL("file:///android_asset/", html,
                    "text/html", "UTF-8", null);
        } catch (Exception e) {
            Toast.makeText(this, "Could not load the app", Toast.LENGTH_LONG).show();
        }
    }

    private boolean isAddIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return false;
        Uri data = intent.getData();
        String host = data.getHost() == null ? "" : data.getHost();
        String path = data.getPath() == null ? "" : data.getPath();
        return host.contains("add") || path.contains("add");
    }

    private void openAdd() {
        if (webView == null) return;
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            pendingAdd = false;
            webView.evaluateJavascript(
                    "(function(){var b=document.getElementById('addBtn')"
                    + "||document.querySelector('[data-add]');if(b)b.click();})()",
                    null);
        }, 450);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (isAddIntent(intent)) {
            pendingAdd = true;
            openAdd();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_FILE && fileCallback != null) {
            fileCallback.onReceiveValue(
                    WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            fileCallback = null;
        }
    }

    @Override protected void onPause() {
        super.onPause();
        pausedAt = System.currentTimeMillis();
        if (webView != null) {
            webView.evaluateJavascript(
                    "window.__filsSyncState&&window.__filsSyncState()", null);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (!prompting && unlocked && faceLockEnabled() && pausedAt > 0
                && System.currentTimeMillis() - pausedAt > 30000) {
            unlocked = false;
        }
        applyLockIfNeeded();
        maybeAskExactAlarm();
    }

    @Override public void onBackPressed() {
        if (lockView.getVisibility() == View.VISIBLE) return;
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (webView != null) webView.destroy();
        super.onDestroy();
    }

    // ---- permissions ------------------------------------------------------

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(
                "android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{"android.permission.POST_NOTIFICATIONS"},
                    REQUEST_NOTIFICATIONS);
        }
    }

    private void maybeAskExactAlarm() {
        if (Build.VERSION.SDK_INT < 31) return;
        if (lockView.getVisibility() == View.VISIBLE) return;
        AlarmManager am = getSystemService(AlarmManager.class);
        if (am == null || am.canScheduleExactAlarms()) return;
        if (Notifications.prefs(this).getBoolean("askedExactAlarm", false)) return;
        Notifications.prefs(this).edit().putBoolean("askedExactAlarm", true).apply();
        new AlertDialog.Builder(this)
                .setTitle("On-time reminders")
                .setMessage("Allow exact alarms so your daily reminder and "
                        + "summary arrive at the time set in Fils settings, "
                        + "instead of a few minutes late.")
                .setPositiveButton("Allow", (dialog, which) -> {
                    try {
                        Intent intent = new Intent(
                                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(intent);
                    } catch (Exception ignored) {}
                })
                .setNegativeButton("Not now", null)
                .show();
    }

    // ---- biometric lock -----------------------------------------------------

    private View buildLockView() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        layout.setBackgroundColor(Color.rgb(11, 18, 32));
        layout.setPadding(64, 64, 64, 64);

        TextView title = new TextView(this);
        title.setText("fils.");
        title.setTextSize(44);
        title.setTextColor(Color.WHITE);
        title.setGravity(Gravity.CENTER);
        layout.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Locked \u00b7 every fils counts");
        subtitle.setTextSize(15);
        subtitle.setTextColor(Color.rgb(170, 185, 205));
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(0, 16, 0, 48);
        layout.addView(subtitle);

        Button unlock = new Button(this);
        unlock.setText("Unlock");
        unlock.setOnClickListener(v -> promptBiometric());
        layout.addView(unlock);
        return layout;
    }

    private boolean faceLockEnabled() {
        return Notifications.prefs(this).getBoolean("faceLock", false);
    }

    private boolean deviceSecure() {
        KeyguardManager km = getSystemService(KeyguardManager.class);
        return km != null && km.isDeviceSecure();
    }

    private void applyLockIfNeeded() {
        if (faceLockEnabled() && deviceSecure() && !unlocked) {
            lockView.setVisibility(View.VISIBLE);
            promptBiometric();
        } else {
            lockView.setVisibility(View.GONE);
        }
    }

    private void promptBiometric() {
        if (prompting || !deviceSecure()) return;
        prompting = true;
        BiometricPrompt.Builder builder = new BiometricPrompt.Builder(this)
                .setTitle("Unlock Fils")
                .setSubtitle("Use fingerprint, face, or your device PIN");
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK
                    | BiometricManager.Authenticators.DEVICE_CREDENTIAL);
        } else {
            builder.setDeviceCredentialAllowed(true);
        }
        builder.build().authenticate(new CancellationSignal(), getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(
                            BiometricPrompt.AuthenticationResult result) {
                        prompting = false;
                        unlocked = true;
                        lockView.setVisibility(View.GONE);
                    }

                    @Override public void onAuthenticationError(
                            int errorCode, CharSequence message) {
                        prompting = false;
                        if (errorCode != BiometricPrompt.ERROR_USER_CANCELED
                                && errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                                && errorCode != BiometricPrompt.ERROR_CANCELED) {
                            Toast.makeText(MainActivity.this, message,
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
    }

    // ---- sharing ------------------------------------------------------------

    private File writeSharedFile(String name, byte[] bytes) throws Exception {
        String safe = name.replaceAll("[^A-Za-z0-9._-]", "_");
        File dir = new File(getCacheDir(), "shared");
        if (!dir.exists()) dir.mkdirs();
        File file = new File(dir, safe);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
        return file;
    }

    private void shareFile(File file, String mime, String title) {
        runOnUiThread(() -> {
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(mime);
            intent.putExtra(Intent.EXTRA_STREAM, ShareProvider.uriFor(file.getName()));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, title));
        });
    }

    private void shareDataUrl(String dataUrl, String baseName) {
        try {
            String mime = "application/octet-stream";
            String payload = dataUrl;
            int comma = dataUrl.indexOf(',');
            if (comma > 0) {
                String header = dataUrl.substring(5, comma);
                if (header.contains(";")) mime = header.substring(0, header.indexOf(';'));
                else if (!header.isEmpty()) mime = header;
                payload = dataUrl.substring(comma + 1);
            }
            String ext = mime.contains("png") ? ".png"
                    : mime.contains("jpeg") ? ".jpg"
                    : mime.contains("json") ? ".json"
                    : mime.contains("csv") ? ".csv" : ".bin";
            byte[] bytes = Base64.decode(payload, Base64.DEFAULT);
            shareFile(writeSharedFile(baseName + ext, bytes), mime, "Share from Fils");
        } catch (Exception e) {
            runOnUiThread(() -> Toast.makeText(this,
                    "Could not share that file", Toast.LENGTH_LONG).show());
        }
    }

    // ---- JavaScript bridge ----------------------------------------------------

    public class Bridge {

        /** Full app state on every save: drives notification automation. */
        @JavascriptInterface public void save(String json) {
            Notifications.syncState(getApplicationContext(), json);
        }

        @JavascriptInterface public void notify(String json) {
            try {
                Notifications.scheduleCustomDaily(
                        getApplicationContext(), new JSONObject(json));
            } catch (Exception ignored) {}
        }

        @JavascriptInterface public void haptic(String json) {
            String type = json == null ? "" : json;
            try {
                JSONObject obj = new JSONObject(json);
                type = obj.optString("type", type);
            } catch (Exception ignored) {}
            long[] pattern;
            if (type.contains("success")) pattern = new long[]{0, 30, 60, 30};
            else if (type.contains("error") || type.contains("warning"))
                pattern = new long[]{0, 60, 60, 60};
            else if (type.contains("heavy")) pattern = new long[]{0, 45};
            else if (type.contains("medium")) pattern = new long[]{0, 25};
            else pattern = new long[]{0, 12};
            Vibrator vibrator = getSystemService(Vibrator.class);
            if (vibrator != null && vibrator.hasVibrator()) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1));
            }
        }

        @JavascriptInterface public void backup(String json) {
            try {
                String content = json;
                String name = "fils-backup.json";
                try {
                    JSONObject obj = new JSONObject(json);
                    if (obj.has("json")) content = obj.optString("json", json);
                    name = obj.optString("filename", obj.optString("name", name));
                } catch (Exception ignored) {}
                if (!name.endsWith(".json")) name += ".json";
                shareFile(writeSharedFile(name,
                        content.getBytes(StandardCharsets.UTF_8)),
                        "application/json", "Export Fils backup");
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "Could not export the backup", Toast.LENGTH_LONG).show());
            }
        }

        @JavascriptInterface public void shareImage(String json) {
            try {
                JSONObject obj = new JSONObject(json);
                String data = obj.optString("dataUrl",
                        obj.optString("image",
                                obj.optString("data", obj.optString("base64", ""))));
                if (data.startsWith("data:")) {
                    shareDataUrl(data, "fils-receipt");
                } else if (!data.isEmpty()) {
                    shareFile(writeSharedFile("fils-receipt.png",
                            Base64.decode(data, Base64.DEFAULT)),
                            "image/png", "Share receipt");
                }
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "Could not share that image", Toast.LENGTH_LONG).show());
            }
        }

        @JavascriptInterface public void faceId(String json) {
            try {
                JSONObject obj = new JSONObject(json);
                boolean enabled = obj.optBoolean("enabled",
                        obj.optBoolean("value", false));
                Notifications.prefs(MainActivity.this).edit()
                        .putBoolean("faceLock", enabled).apply();
                if (enabled && !deviceSecure()) {
                    runOnUiThread(() -> Toast.makeText(MainActivity.this,
                            "Set a device PIN or fingerprint to use biometric lock",
                            Toast.LENGTH_LONG).show());
                }
            } catch (Exception ignored) {}
        }
    }
}
