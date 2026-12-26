package com.farewise.app;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.io.IOException;
import java.util.Map;
import org.json.JSONObject;

/** Shows the Farewise page that is packed inside the app. Every link opens in the phone's own apps. */
public class MainActivity extends Activity {
    // Android reserves this domain for pages inside apps: it never reaches the internet.
    private static final String HOST = "appassets.androidplatform.net";
    private static final Map<String, String> TYPES = Map.of("html", "text/html", "js", "text/javascript", "css", "text/css");
    private WebView web;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(getColor(R.color.green)); // behind the status bar
        frame.addView(web);
        frame.setOnApplyWindowInsetsListener(MainActivity::keepClearOfBars);
        setContentView(frame);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true); // remembers your car and last places
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setUserAgentString(s.getUserAgentString() + " Farewise/1.0");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return HOST.equals(r.getUrl().getHost()) ? packed(r.getUrl().getPath()) : null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (HOST.equals(r.getUrl().getHost())) {
                    if (!"/check-for-updates".equals(r.getUrl().getPath())) return false;
                    checkNow();
                    return true;
                }
                open(r.getUrl());
                return true;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                showVersion();
            }
        });
        if (state == null || web.restoreState(state) == null) web.loadUrl("https://" + HOST + "/index.html");

        AppUpdate.schedule(this);
        if (Build.VERSION.SDK_INT >= 33 && !AppUpdate.askedToNotify(this)
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 1); // asked once only
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (AppUpdate.due(this)) new Thread(() -> { AppUpdate.check(getApplicationContext()); runOnUiThread(this::showVersion); }).start();
    }

    /** Tells the page which version this is, and whether to show its "new version" bar. */
    private void showVersion() {
        if (isDestroyed()) return;
        web.evaluateJavascript("window.farewiseApp && farewiseApp(" + JSONObject.quote(BuildConfig.VERSION_NAME) + "," + AppUpdate.newer(this) + ")", null);
    }

    private void checkNow() {
        Toast.makeText(this, "Checking\u2026", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            boolean ok = AppUpdate.check(getApplicationContext());
            runOnUiThread(() -> {
                showVersion();
                Toast.makeText(this, !ok ? "Could not check. Try again later." : AppUpdate.newer(this) ? "A new version is ready: see the top of the page" : "You have the latest version", Toast.LENGTH_LONG).show();
                if (ok && AppUpdate.newer(this) && !isDestroyed()) web.evaluateJavascript("scrollTo(0,0)", null);
            });
        }).start();
    }

    private WebResourceResponse packed(String path) {
        try {
            String type = TYPES.getOrDefault(path.substring(path.lastIndexOf('.') + 1), "application/octet-stream");
            return new WebResourceResponse(type, "utf-8", getAssets().open("web" + path));
        } catch (IOException e) {
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, null);
        }
    }

    private void open(Uri link) {
        if (!"https".equals(link.getScheme())) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, link));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "No app on this phone can open that link", Toast.LENGTH_LONG).show();
        }
    }

    @SuppressWarnings("deprecation")
    private static WindowInsets keepClearOfBars(View v, WindowInsets in) {
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(i.left, i.top, i.right, i.bottom);
        } else {
            v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(), in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
        }
        return in;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }
}
