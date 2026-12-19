package com.piyasbot.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;
import java.net.InetSocketAddress;
import java.net.Socket;

public class MainActivity extends AppCompatActivity {
    private static final int REQ_POST_NOTIFICATIONS = 101;
    private static final int REQ_BATTERY_OPT = 102;
    private WebView webView;
    private LinearLayout loadingOverlay;
    private TextView statusText;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile boolean serverReady = false;
    private volatile String pyError = "";
    private boolean engineStarted = false;

    private final BroadcastReceiver stopReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            finishAndRemoveTask();
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        IntentFilter filter = new IntentFilter(BotForegroundService.ACTION_APP_STOPPED);
        ContextCompat.registerReceiver(this, stopReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0B1120"));

        webView = new WebView(this);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (!url.startsWith("http://127.0.0.1") && !url.startsWith("http://localhost")) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                    } catch (Exception ignored) {}
                    return true;
                }
                return false;
            }
        });
        webView.setVisibility(View.INVISIBLE);
        root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        loadingOverlay = new LinearLayout(this);
        loadingOverlay.setOrientation(LinearLayout.VERTICAL);
        loadingOverlay.setGravity(Gravity.CENTER);
        loadingOverlay.setBackgroundColor(Color.parseColor("#0B1120"));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.app_logo);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(260, 260);
        lp.bottomMargin = 32;
        loadingOverlay.addView(logo, lp);

        ProgressBar pb = new ProgressBar(this);
        loadingOverlay.addView(pb);

        statusText = new TextView(this);
        statusText.setText("Checking permissions...");
        statusText.setTextColor(Color.parseColor("#38BDF8"));
        statusText.setTextSize(14f);
        statusText.setPadding(36, 32, 36, 0);
        statusText.setGravity(Gravity.CENTER);
        loadingOverlay.addView(statusText);

        root.addView(loadingOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        setContentView(root);

        checkNotificationPermissionThenBattery();
    }

    private void checkNotificationPermissionThenBattery() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(
                        this,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        REQ_POST_NOTIFICATIONS
                );
                return;
            }
        }
        checkBatteryOptimizationPermission();
    }

    @SuppressLint("BatteryLife")
    private void checkBatteryOptimizationPermission() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
            try {
                Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivityForResult(intent, REQ_BATTERY_OPT);
                return;
            } catch (Exception e) {
                startAppEngine();
                return;
            }
        }
        startAppEngine();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                checkBatteryOptimizationPermission();
            } else {
                closeAppWithoutPermission("Notification permission is required to run in background.");
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_BATTERY_OPT) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
                startAppEngine();
            } else {
                closeAppWithoutPermission("Background running permission is required.");
            }
        }
    }

    private void closeAppWithoutPermission(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        finishAndRemoveTask();
    }

    private void startAppEngine() {
        if (engineStarted) {
            return;
        }
        engineStarted = true;
        statusText.setText("Starting PIYASBOT Engine...");
        Intent serviceIntent = new Intent(this, BotForegroundService.class);
        ContextCompat.startForegroundService(this, serviceIntent);
        waitForPythonBackend();
    }

    private void waitForPythonBackend() {
        final String filesDir = getFilesDir().getAbsolutePath();
        new Thread(() -> {
            try {
                if (!Python.isStarted()) {
                    Python.start(new AndroidPlatform(getApplicationContext()));
                }
                Python py = Python.getInstance();
                PyObject runner = py.getModule("server_runner");
                runner.callAttr("start_in_thread", filesDir);

                for (int i = 0; i < 90; i++) {
                    String err = runner.callAttr("get_last_error").toString();
                    if (err != null && !err.isEmpty()) {
                        pyError = err;
                        break;
                    }
                    try (Socket s = new Socket()) {
                        s.connect(new InetSocketAddress("127.0.0.1", 20002), 300);
                        serverReady = true;
                        break;
                    } catch (Exception ignored) {
                        Thread.sleep(500);
                    }
                }
            } catch (Exception e) {
                pyError = "Init Error: " + e.toString();
            }

            handler.post(() -> {
                if (serverReady) {
                    loadingOverlay.setVisibility(View.GONE);
                    webView.setVisibility(View.VISIBLE);
                    webView.loadUrl("http://127.0.0.1:20002/");
                } else if (!pyError.isEmpty()) {
                    statusText.setText(pyError);
                } else {
                    statusText.setText("Server startup timed out. Please restart app.");
                }
            });
        }).start();
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        try {
            unregisterReceiver(stopReceiver);
        } catch (Exception ignored) {}
        super.onDestroy();
    }
}
