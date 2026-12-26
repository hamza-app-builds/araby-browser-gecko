package com.hamza.kemet.browser.gecko;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.PowerManager;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.ContentBlocking;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.StorageController;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebExtensionController;
import org.mozilla.geckoview.WebResponse;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 3araby Gecko Pro — Standalone World-Class Browser powered by Mozilla GeckoView 162!
 *  - Real Firefox Add-ons (.xpi) + On-Device Chrome Web Store & Microsoft Edge (.crx) Auto-Converter!
 *  - Dual Security Lock: PIN + Screen Fingerprint/Biometric for App Launch AND Private Hidden Vault!
 *  - Built-in Free Unlimited Anti-DPI + Encrypted DoH Unblock VPN!
 *  - First-Launch Permissions Wizard (1-Tap System Battery Exemption, Notifications, Storage, VPN)
 *  - IDM 16-Thread Segmented Downloader + Snaptube 4K–180p Media Extractor + Native MediaMuxer
 *  - Background Audio Playback (Screen Off!) + Picture-in-Picture + Smart Trace Eraser + 8 Themes!
 */
public final class GeckoBrowserActivity extends Activity {
    private static final int REQ_VPN = 6101;
    private static final int REQ_NOTIF = 6102;
    private static final int REQ_STORAGE = 6103;
    private static final String VAULT_HOST = "araby.gecko.vault";

    private static volatile GeckoRuntime sRuntime;

    private static final class GeckoTab {
        final String id = UUID.randomUUID().toString().substring(0, 8);
        final boolean incognito;
        final GeckoSession session;
        final Set<String> sniffedMedia = Collections.synchronizedSet(new LinkedHashSet<>());
        String title = "صفحة البداية";
        String url = "about:home";
        boolean showingHome = true;
        boolean canBack = false;
        boolean canFwd = false;
        boolean mediaPlaying = false;

        GeckoTab(GeckoSession s, boolean incog) { this.session = s; this.incognito = incog; }
    }

    private GeckoPrefs prefs;
    private IdmDownloadManager idm;
    private PrivateVaultManager vault;
    private final ExecutorService bgExec = Executors.newFixedThreadPool(3);
    private TextToSpeech tts;
    private boolean ttsReady = false;

    private GeckoView geckoView;
    private WebExtension.Port nativeBridgePort;
    private final Map<String, WebExtension> liveExtensions = new ConcurrentHashMap<>();

    private final List<GeckoTab> tabs = new ArrayList<>();
    private int currentTabIdx = -1;

    // Native Chrome UI
    private LinearLayout rootCol;
    private FrameLayout contentFrame;
    private WebView panelWebView;
    private LinearLayout addressBarWrap, bottomNav;
    private EditText urlInput;
    private TextView lockIcon, vpnTopBtn, reloadBtn;
    private ProgressBar progressBar;
    private TextView btnBack, btnFwd, btnHome, btnAdBlock, btnDataSaver, btnMediaFab, btnTabs, btnMenu;

    private boolean panelVisible = true;
    private boolean appUnlockedThisSession = false;
    private boolean vaultUnlockedThisSession = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = GeckoPrefs.get(this);
        idm = IdmDownloadManager.get(this);
        vault = PrivateVaultManager.get(this);
        idm.setListener(() -> runOnUiThread(this::notifyPanelDownloads));

        initGeckoRuntime();
        initTts();
        buildNativeLayout();
        applyBrowserTheme();
        createNewTab(false, null);

        // Request runtime notifications/storage cleanly on launch
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, REQ_NOTIF);
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.WRITE_EXTERNAL_STORAGE }, REQ_STORAGE);
        }

        // Check App Lock (PIN + Fingerprint) on startup!
        if (prefs.hasAppLock() && !appUnlockedThisSession) {
            openPanelSection("app_lock");
            if (prefs.appBiometricEnabled) {
                panelWebView.postDelayed(() -> promptBiometricUnlock("app"), 400);
            }
            return;
        }

        String incoming = extractIncomingUrl(getIntent());
        if (incoming != null && !incoming.isEmpty()) {
            loadUrlInCurrentTab(incoming);
        } else {
            openPanelSection("home");
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String incoming = extractIncomingUrl(intent);
        if (incoming != null && !incoming.isEmpty()) {
            loadUrlInCurrentTab(incoming);
        }
    }

    private String extractIncomingUrl(Intent i) {
        if (i == null) return null;
        String extra = i.getStringExtra("url");
        if (extra != null && !extra.trim().isEmpty()) return extra.trim();
        Uri d = i.getData();
        return d != null ? d.toString() : null;
    }

    /** Initializes shared Mozilla GeckoRuntime 162 with DoH, Strict Tracking Protection & WebExtensions enabled! */
    private void initGeckoRuntime() {
        if (sRuntime == null) {
            synchronized (GeckoBrowserActivity.class) {
                if (sRuntime == null) {
                    File cfg = writeGeckoConfigYaml();
                    ContentBlocking.Settings cb = new ContentBlocking.Settings.Builder()
                            .antiTracking(ContentBlocking.AntiTracking.DEFAULT | ContentBlocking.AntiTracking.STP | ContentBlocking.AntiTracking.AD)
                            .safeBrowsing(ContentBlocking.SafeBrowsing.DEFAULT)
                            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
                            .enhancedTrackingProtectionLevel(prefs.strictTrackingProtection
                                    ? ContentBlocking.EtpLevel.STRICT : ContentBlocking.EtpLevel.DEFAULT)
                            .strictSocialTrackingProtection(true)
                            .cookiePurging(true)
                            .queryParameterStrippingEnabled(true)
                            .build();

                    GeckoRuntimeSettings.Builder rb = new GeckoRuntimeSettings.Builder()
                            .contentBlocking(cb)
                            .extensionsProcessEnabled(true)
                            .extensionsWebAPIEnabled(true)
                            .aboutConfigEnabled(true)
                            .consoleOutput(false);
                    if (cfg != null) rb.configFilePath(cfg.getAbsolutePath());

                    sRuntime = GeckoRuntime.create(getApplicationContext(), rb.build());
                }
            }
        }
        setupWebExtensionController();
    }

    private File writeGeckoConfigYaml() {
        try {
            File f = new File(getFilesDir(), "geckoview-config.yaml");
            String yaml = "prefs:\n"
                    + "  xpinstall.signatures.required: false\n"
                    + "  network.trr.mode: 2\n"
                    + "  network.trr.uri: \"" + prefs.getDohUrl() + "\"\n"
                    + "  media.block-autoplay-until-in-foreground: false\n"
                    + "  dom.disable_open_during_load: true\n"
                    + "  browser.tabs.warnOnClose: false\n";
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(yaml.getBytes(StandardCharsets.UTF_8));
            }
            return f;
        } catch (Throwable ignored) { return null; }
    }

    private void setupWebExtensionController() {
        WebExtensionController ctl = sRuntime.getWebExtensionController();
        ctl.setPromptDelegate(new WebExtensionController.PromptDelegate() {
            @Override
            public GeckoResult<WebExtension.PermissionPromptResponse> onInstallPromptRequest(
                    WebExtension extension, String[] permissions, String[] origins, String[] dataCollectionPermissions) {
                // Auto-confirm extension installation initiated explicitly by user from our Store!
                return GeckoResult.fromValue(new WebExtension.PermissionPromptResponse(true, true, false));
            }
        });

        // 1) Install our built-in native bridge WebExtension (YouTube Ad Shield, BgAudio, Sniffer, Dark Reader, Reader Mode!)
        ctl.ensureBuiltIn("resource://android/assets/extensions/araby_bridge/", "araby-bridge@araby.gecko")
                .accept(ext -> {
                    if (ext != null) {
                        ext.setMessageDelegate(new WebExtension.MessageDelegate() {
                            @Override
                            public void onConnect(WebExtension.Port port) {
                                nativeBridgePort = port;
                                port.setDelegate(new WebExtension.PortDelegate() {
                                    @Override
                                    public void onPortMessage(Object message, WebExtension.Port p) {
                                        handleBridgeMessage(message);
                                    }
                                });
                                pushConfigToBridgeExtension();
                            }
                        }, "araby_bridge");
                    }
                }, err -> {});

        // 2) Reload any previously installed Chrome/Edge converted extensions!
        try {
            JSONArray saved = new JSONArray(prefs.getInstalledConvertedExtsJson());
            for (int i = 0; i < saved.length(); i++) {
                JSONObject o = saved.optJSONObject(i);
                if (o != null && o.optBoolean("enabled", true)) {
                    String uri = o.optString("uri", "");
                    String id = o.optString("id", "");
                    if (!uri.isEmpty() && !id.isEmpty()) {
                        ctl.ensureBuiltIn(uri, id).accept(ext -> {
                            if (ext != null) liveExtensions.put(ext.id, ext);
                        }, err -> {});
                    }
                }
            }
        } catch (Exception ignored) {}

        refreshInstalledExtensionsList();
    }

    private void refreshInstalledExtensionsList() {
        sRuntime.getWebExtensionController().list().accept(list -> {
            liveExtensions.clear();
            if (list != null) {
                for (WebExtension e : list) {
                    if (!"araby-bridge@araby.gecko".equals(e.id)) {
                        liveExtensions.put(e.id, e);
                    }
                }
            }
            runOnUiThread(() -> {
                if (panelWebView != null) {
                    panelWebView.evaluateJavascript("window.__onExtsUpdated && window.__onExtsUpdated()", null);
                }
            });
        }, err -> {});
    }

    private void pushConfigToBridgeExtension() {
        if (nativeBridgePort == null) return;
        try {
            JSONObject msg = new JSONObject();
            msg.put("type", "config");
            JSONObject d = new JSONObject();
            d.put("adBlock", prefs.adBlockEnabled);
            d.put("bgAudio", prefs.backgroundAudioEnabled);
            d.put("darkWeb", prefs.darkWebEnabled);
            d.put("dataSaver", prefs.dataSaverEnabled);
            d.put("sniffer", prefs.mediaSnifferEnabled);
            d.put("popupBlock", prefs.popupBlockEnabled);
            msg.put("data", d);
            nativeBridgePort.postMessage(msg);
        } catch (Throwable ignored) {}
    }

    private void sendCmdToBridge(String action, String query) {
        if (nativeBridgePort == null) return;
        try {
            JSONObject msg = new JSONObject();
            msg.put("type", "cmd");
            msg.put("action", action);
            if (query != null) msg.put("query", query);
            nativeBridgePort.postMessage(msg);
        } catch (Throwable ignored) {}
    }

    private void handleBridgeMessage(Object message) {
        try {
            JSONObject j = (message instanceof JSONObject) ? (JSONObject) message : new JSONObject(String.valueOf(message));
            String type = j.optString("type", "");
            if ("mediaFound".equals(type)) {
                JSONArray urls = j.optJSONArray("urls");
                GeckoTab cur = getCurrentTab();
                if (urls != null && cur != null) {
                    boolean added = false;
                    for (int i = 0; i < urls.length(); i++) {
                        String u = urls.optString(i, "");
                        if (u.startsWith("http") && cur.sniffedMedia.add(u)) added = true;
                    }
                    if (added) runOnUiThread(this::updateChromeButtons);
                }
            } else if ("batchFound".equals(type)) {
                JSONArray items = j.optJSONArray("items");
                final String payload = items != null ? items.toString() : "[]";
                runOnUiThread(() -> {
                    openPanelSection("batch");
                    panelWebView.evaluateJavascript("window.__onBatchReady && window.__onBatchReady(" + payload + ")", null);
                });
            } else if ("speakText".equals(type)) {
                final String txt = j.optString("text", "");
                runOnUiThread(() -> {
                    if (ttsReady && !txt.isEmpty()) {
                        tts.speak(txt, TextToSpeech.QUEUE_FLUSH, null, "gecko_tts");
                        Toast.makeText(this, "🔊 جاري قراءة الصفحة بصوت عربي...", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        } catch (Throwable ignored) {}
    }

    private void initTts() {
        try {
            tts = new TextToSpeech(this, status -> {
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true;
                    try { tts.setLanguage(new Locale("ar", "EG")); } catch (Exception ignored) {}
                }
            });
        } catch (Throwable ignored) {}
    }

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    @SuppressLint("SetJavaScriptEnabled")
    private void buildNativeLayout() {
        rootCol = new LinearLayout(this);
        rootCol.setOrientation(LinearLayout.VERTICAL);
        rootCol.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 1) Address Bar
        addressBarWrap = new LinearLayout(this);
        addressBarWrap.setOrientation(LinearLayout.HORIZONTAL);
        addressBarWrap.setGravity(Gravity.CENTER_VERTICAL);
        addressBarWrap.setPadding(dp(6), dp(6), dp(6), dp(6));

        lockIcon = makeIcon("🔒", 15, v -> openPanelSection("security"));
        addressBarWrap.addView(lockIcon);

        urlInput = new EditText(this);
        urlInput.setSingleLine(true);
        urlInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        urlInput.setHint("ابحث أو اكتب رابط موقع أو يوتيوب...");
        urlInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        urlInput.setPadding(dp(12), dp(7), dp(12), dp(7));
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        ulp.setMargins(dp(4), 0, dp(4), 0);
        urlInput.setLayoutParams(ulp);
        urlInput.setOnEditorActionListener((v, actId, ev) -> {
            if (actId == EditorInfo.IME_ACTION_GO || actId == EditorInfo.IME_ACTION_SEARCH
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER && ev.getAction() == KeyEvent.ACTION_DOWN)) {
                hideKeyboard();
                loadUrlInCurrentTab(urlInput.getText().toString());
                return true;
            }
            return false;
        });
        addressBarWrap.addView(urlInput);

        vpnTopBtn = makeIcon("🌐", 16, v -> toggleBuiltInVpn());
        addressBarWrap.addView(vpnTopBtn);

        reloadBtn = makeIcon("↻", 18, v -> {
            GeckoTab t = getCurrentTab();
            if (t != null && !t.showingHome) t.session.reload();
            else openPanelSection("home");
        });
        addressBarWrap.addView(reloadBtn);

        // 2) Progress Strip
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        progressBar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        // 3) Main Content: Real Mozilla GeckoView + Rich Panel Overlay
        contentFrame = new FrameLayout(this);
        contentFrame.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        geckoView = new GeckoView(this);
        geckoView.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentFrame.addView(geckoView);

        panelWebView = new WebView(this);
        panelWebView.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings pws = panelWebView.getSettings();
        pws.setJavaScriptEnabled(true);
        pws.setDomStorageEnabled(true);
        pws.setAllowFileAccess(true);
        pws.setMediaPlaybackRequiresUserGesture(false);
        pws.setUseWideViewPort(false);
        pws.setLoadWithOverviewMode(false);
        panelWebView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (u != null && VAULT_HOST.equals(u.getHost())) {
                    return serveVaultMediaStream(u, request.getRequestHeaders());
                }
                return super.shouldInterceptRequest(view, request);
            }
        });
        panelWebView.addJavascriptInterface(new GeckoUiBridge(), "ArabyGeckoUI");
        panelWebView.loadUrl("file:///android_asset/www/gecko_panel.html");
        contentFrame.addView(panelWebView);

        // 4) Bottom Action Bar
        bottomNav = new LinearLayout(this);
        bottomNav.setOrientation(LinearLayout.HORIZONTAL);
        bottomNav.setGravity(Gravity.CENTER_VERTICAL);
        bottomNav.setPadding(dp(4), dp(4), dp(4), dp(4));
        bottomNav.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));

        btnBack = makeNav("◀", v -> {
            GeckoTab t = getCurrentTab();
            if (panelVisible && t != null && !t.showingHome) { hidePanel(); return; }
            if (t != null && !t.showingHome && t.canBack) t.session.goBack();
            else openPanelSection("home");
        });
        btnFwd = makeNav("▶", v -> { GeckoTab t = getCurrentTab(); if (t != null && !t.showingHome && t.canFwd) t.session.goForward(); });
        btnHome = makeNav("🏠", v -> openPanelSection("home"));
        btnAdBlock = makeNav("🛡️", v -> {
            prefs.adBlockEnabled = !prefs.adBlockEnabled;
            prefs.save();
            pushConfigToBridgeExtension();
            updateChromeButtons();
            Toast.makeText(this, prefs.adBlockEnabled ? "🛡️ مانع إعلانات يوتيوب والويب: شغال ✅" : "🛡️ مانع الإعلانات: متوقف", Toast.LENGTH_SHORT).show();
        });
        btnDataSaver = makeNav("💧", v -> {
            prefs.dataSaverEnabled = !prefs.dataSaverEnabled;
            prefs.save();
            pushConfigToBridgeExtension();
            updateChromeButtons();
            Toast.makeText(this, prefs.dataSaverEnabled ? "💧 وضع توفير البيانات: شغال ✅" : "💧 توفير البيانات: متوقف", Toast.LENGTH_SHORT).show();
        });
        btnMediaFab = makeNav("⬇️", v -> openSnaptubeForCurrent());
        btnTabs = makeNav("[1]", v -> openPanelSection("tabs"));
        btnMenu = makeNav("☰", v -> openPanelSection("menu"));

        for (View b : new View[] { btnBack, btnFwd, btnHome, btnAdBlock, btnDataSaver, btnMediaFab, btnTabs, btnMenu }) {
            bottomNav.addView(b);
        }

        assembleChromeOrder();
        setContentView(rootCol);
    }

    private void assembleChromeOrder() {
        rootCol.removeAllViews();
        if (prefs.bottomBarMode) {
            rootCol.addView(progressBar);
            rootCol.addView(contentFrame);
            rootCol.addView(addressBarWrap);
            rootCol.addView(bottomNav);
        } else {
            rootCol.addView(addressBarWrap);
            rootCol.addView(progressBar);
            rootCol.addView(contentFrame);
            rootCol.addView(bottomNav);
        }
    }

    private TextView makeIcon(String txt, float sp, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(txt); tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setGravity(Gravity.CENTER); tv.setPadding(dp(7), dp(6), dp(7), dp(6));
        tv.setOnClickListener(l);
        return tv;
    }

    private TextView makeNav(String txt, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(txt); tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setTypeface(Typeface.DEFAULT_BOLD); tv.setGravity(Gravity.CENTER);
        tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        tv.setOnClickListener(l);
        return tv;
    }

    /* ==================== BIOMETRIC FINGERPRINT / FACE UNLOCK ==================== */
    private void promptBiometricUnlock(String target) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            Toast.makeText(this, "أدخل الرقم السري لفتح القفل", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            BiometricPrompt.Builder b = new BiometricPrompt.Builder(this)
                    .setTitle("app".equals(target) ? "🔐 فتح متصفح 3araby Gecko Pro" : "🔒 فتح المجلد الآمن المخفي")
                    .setSubtitle("ضع بصمة إصبعك أو استخدم بصمة الوجه")
                    .setNegativeButton("استخدام الرقم السري", getMainExecutor(), (d, w) -> {});
            b.build().authenticate(new CancellationSignal(), getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    runOnUiThread(() -> {
                        if ("app".equals(target)) {
                            appUnlockedThisSession = true;
                            openPanelSection("home");
                        } else {
                            vaultUnlockedThisSession = true;
                            openPanelSection("vault");
                        }
                        Toast.makeText(GeckoBrowserActivity.this, "🔓 تم الفتح بالبصمة بنجاح!", Toast.LENGTH_SHORT).show();
                    });
                }
                @Override
                public void onAuthenticationError(int errorCode, CharSequence errString) {
                    // Fallback gracefully to PIN box already visible on screen!
                }
            });
        } catch (Throwable ignored) {}
    }

    /* ==================== BUILT-IN FREE UNBLOCK VPN ==================== */
    private void toggleBuiltInVpn() {
        if (GeckoUnblockVpnService.isRunning) {
            startService(new Intent(this, GeckoUnblockVpnService.class).setAction(GeckoUnblockVpnService.ACTION_STOP));
            Toast.makeText(this, "🌐 تم إيقاف الـ VPN المدمج", Toast.LENGTH_SHORT).show();
            panelWebView.postDelayed(() -> { updateChromeButtons(); notifyPanelState(); }, 350);
            return;
        }
        Intent prep = VpnService.prepare(this);
        if (prep != null) {
            startActivityForResult(prep, REQ_VPN);
        } else {
            launchBuiltInVpn();
        }
    }

    private void launchBuiltInVpn() {
        Intent i = new Intent(this, GeckoUnblockVpnService.class).setAction(GeckoUnblockVpnService.ACTION_START);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
        else startService(i);
        Toast.makeText(this, "🌐 تم تشغيل VPN تخطي الحجب المجاني (DoH + Anti-DPI)!", Toast.LENGTH_SHORT).show();
        panelWebView.postDelayed(() -> { updateChromeButtons(); notifyPanelState(); }, 400);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN && resultCode == RESULT_OK) {
            launchBuiltInVpn();
        }
    }

    /* ==================== GECKOSESSION TAB ENGINE ==================== */
    private GeckoTab createNewTab(boolean incognito, String initialUrl) {
        GeckoTab tab = createTabInternal(incognito, true);
        if (initialUrl != null && !initialUrl.isEmpty()) loadUrlInCurrentTab(initialUrl);
        return tab;
    }

    /**
     * Creates a configured GeckoTab.
     * CRITICAL GeckoView rule: when called from NavigationDelegate.onNewSession(), `openNow` MUST be false!
     * GeckoView opens the returned session internally; calling session.open() beforehand throws IllegalStateException!
     */
    private GeckoTab createTabInternal(boolean incognito, boolean openNow) {
        GeckoSessionSettings settings = new GeckoSessionSettings.Builder()
                .usePrivateMode(incognito)
                .useTrackingProtection(prefs.strictTrackingProtection)
                .userAgentMode(prefs.desktopMode ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP : GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .suspendMediaWhenInactive(!prefs.backgroundAudioEnabled)
                .build();

        GeckoSession session = new GeckoSession(settings);
        final GeckoTab tab = new GeckoTab(session, incognito);
        if (!openNow) tab.showingHome = false;

        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override
            public void onLocationChange(GeckoSession s, String url, List<GeckoSession.PermissionDelegate.ContentPermission> perms, Boolean hasUserGesture) {
                if (url != null && !url.startsWith("about:")) {
                    tab.url = url;
                    tab.showingHome = false;
                    if (!tab.incognito) prefs.addHistory(tab.title, url);
                }
                runOnUiThread(() -> {
                    if (tab == getCurrentTab() && !tab.showingHome) {
                        urlInput.setText(tab.url);
                        lockIcon.setText(tab.incognito ? "🕵️" : (tab.url.startsWith("https://") ? "🔒" : "⚠️"));
                        updateChromeButtons();
                    }
                });
            }

            @Override public void onCanGoBack(GeckoSession s, boolean can) { tab.canBack = can; runOnUiThread(GeckoBrowserActivity.this::updateChromeButtons); }
            @Override public void onCanGoForward(GeckoSession s, boolean can) { tab.canFwd = can; runOnUiThread(GeckoBrowserActivity.this::updateChromeButtons); }

            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s, LoadRequest req) {
                try {
                    if (req != null && req.uri != null && prefs.adBlockEnabled && GeckoPacketUtil.isAdDomain(extractHost(req.uri))) {
                        prefs.adsBlockedCount++;
                        return GeckoResult.fromValue(AllowOrDeny.DENY);
                    }
                } catch (Throwable ignored) {}
                return GeckoResult.fromValue(AllowOrDeny.ALLOW);
            }

            @Override
            public GeckoResult<GeckoSession> onNewSession(GeckoSession s, String uri) {
                try {
                    if (prefs.popupBlockEnabled && uri != null && GeckoPacketUtil.isAdDomain(extractHost(uri))) {
                        prefs.adsBlockedCount++;
                        return GeckoResult.fromValue(null);
                    }
                    // MUST return an UNOPENED GeckoSession — GeckoView opens it internally!
                    GeckoTab nt = createTabInternal(tab.incognito, false);
                    if (uri != null && !uri.isEmpty()) nt.url = uri;
                    final int newIdx = tabs.indexOf(nt);
                    runOnUiThread(() -> geckoView.postDelayed(() -> {
                        if (newIdx >= 0 && newIdx < tabs.size()) switchToTab(newIdx);
                    }, 80));
                    return GeckoResult.fromValue(nt.session);
                } catch (Throwable t) {
                    return GeckoResult.fromValue(null);
                }
            }
        });

        session.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override public void onPageStart(GeckoSession s, String url) {
                tab.sniffedMedia.clear();
                runOnUiThread(() -> { if (tab == getCurrentTab() && !panelVisible) { progressBar.setVisibility(View.VISIBLE); progressBar.setProgress(15); } });
            }
            @Override public void onProgressChange(GeckoSession s, int progress) {
                runOnUiThread(() -> { if (tab == getCurrentTab() && !panelVisible) { progressBar.setProgress(progress); progressBar.setVisibility(progress >= 100 ? View.GONE : View.VISIBLE); } });
            }
            @Override public void onPageStop(GeckoSession s, boolean success) {
                runOnUiThread(() -> { if (tab == getCurrentTab()) { progressBar.setVisibility(View.GONE); updateChromeButtons(); } });
            }
        });

        session.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override public void onTitleChange(GeckoSession s, String title) { if (title != null && !title.isEmpty()) tab.title = title; }
            @Override public void onFullScreen(GeckoSession s, boolean fullScreen) {
                runOnUiThread(() -> {
                    addressBarWrap.setVisibility(fullScreen ? View.GONE : View.VISIBLE);
                    bottomNav.setVisibility(fullScreen ? View.GONE : View.VISIBLE);
                });
            }
            @Override public void onCrash(GeckoSession s) {
                runOnUiThread(() -> {
                    try {
                        if (!s.isOpen()) s.open(sRuntime);
                        if (tab.url != null && tab.url.startsWith("http")) s.loadUri(tab.url);
                    } catch (Throwable ignored) {}
                });
            }
            @Override public void onKill(GeckoSession s) {
                onCrash(s);
            }
            @Override public void onExternalResponse(GeckoSession s, WebResponse resp) {
                if (resp == null || resp.uri == null || resp.uri.isEmpty()) return;
                try {
                    String cd = getHeaderIgnoreCase(resp.headers, "content-disposition");
                    String ct = getHeaderIgnoreCase(resp.headers, "content-type");
                    if (ct == null || ct.isEmpty()) ct = "application/octet-stream";
                    if (ct.contains(";")) ct = ct.substring(0, ct.indexOf(';')).trim();
                    long len = -1L;
                    String cl = getHeaderIgnoreCase(resp.headers, "content-length");
                    if (cl != null) { try { len = Long.parseLong(cl.trim()); } catch (Exception ignored) {} }
                    final String fname = safeGuessFileName(resp.uri, cd, ct);
                    final String dlUrl = resp.uri;
                    final String mime = ct;
                    final long size = len;
                    final String ref = (tab.url != null && tab.url.startsWith("http")) ? tab.url : "";
                    // Close Gecko response body cleanly on background thread so network stream never leaks!
                    if (resp.body != null) {
                        final java.io.InputStream bodyStream = resp.body;
                        bgExec.execute(() -> { try { bodyStream.close(); } catch (Throwable ignored) {} });
                    }
                    runOnUiThread(() -> openDirectDownloadPrompt(dlUrl, "", fname, mime, size, ref));
                } catch (Throwable ignored) {}
            }
        });

        tabs.add(tab);
        if (openNow) {
            session.open(sRuntime);
            switchToTab(tabs.size() - 1);
        }
        return tab;
    }

    private static String getHeaderIgnoreCase(Map<String, String> headers, String name) {
        if (headers == null || name == null) return null;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }

    private static String safeGuessFileName(String url, String cd, String mime) {
        try {
            String n = URLUtil.guessFileName(url, cd, mime);
            if (n != null && !n.trim().isEmpty()) return n;
        } catch (Throwable ignored) {}
        return "video_" + System.currentTimeMillis() + ".mp4";
    }

    private String extractHost(String uri) {
        try { Uri u = Uri.parse(uri); return u.getHost() != null ? u.getHost() : ""; }
        catch (Exception e) { return ""; }
    }

    private GeckoTab getCurrentTab() { return (currentTabIdx >= 0 && currentTabIdx < tabs.size()) ? tabs.get(currentTabIdx) : null; }

    private void switchToTab(int idx) {
        if (idx < 0 || idx >= tabs.size()) return;
        currentTabIdx = idx;
        GeckoTab t = tabs.get(idx);
        try {
            if (!t.session.isOpen()) t.session.open(sRuntime);
            if (geckoView.getSession() != t.session) {
                geckoView.releaseSession();
                geckoView.setSession(t.session);
            }
            sRuntime.getWebExtensionController().setTabActive(t.session, true);
        } catch (Throwable ignored) {}
        if (t.showingHome) {
            urlInput.setText("");
            lockIcon.setText(t.incognito ? "🕵️" : "🦊");
            openPanelSection("home");
        } else {
            urlInput.setText(t.url);
            lockIcon.setText(t.incognito ? "🕵️" : (t.url.startsWith("https://") ? "🔒" : "⚠️"));
            hidePanel();
        }
        updateChromeButtons();
    }

    private void closeTabAt(int idx) {
        if (idx < 0 || idx >= tabs.size()) return;
        GeckoTab rem = tabs.remove(idx);
        try {
            if (geckoView.getSession() == rem.session) geckoView.releaseSession();
            rem.session.close();
        } catch (Exception ignored) {}
        if (tabs.isEmpty()) createNewTab(false, null);
        else switchToTab(Math.min(idx, tabs.size() - 1));
        updateChromeButtons();
    }

    private void loadUrlInCurrentTab(String rawInput) {
        GeckoTab t = getCurrentTab();
        if (t == null) t = createNewTab(false, null);
        String url = prefs.buildSearchUrl(rawInput);
        if ("about:blank".equals(url)) return;
        t.showingHome = false;
        t.url = url;
        urlInput.setText(url);
        hidePanel();
        try {
            if (!t.session.isOpen()) t.session.open(sRuntime);
            t.session.loadUri(url);
        } catch (Throwable ignored) {}
        updateChromeButtons();
    }

    private void openPanelSection(String sec) {
        panelVisible = true;
        panelWebView.setVisibility(View.VISIBLE);
        progressBar.setVisibility(View.GONE);
        panelWebView.evaluateJavascript("window.__openSection && window.__openSection('" + sec.replace("'", "") + "')", null);
        updateChromeButtons();
    }

    private void hidePanel() {
        panelVisible = false;
        panelWebView.setVisibility(View.GONE);
        updateChromeButtons();
    }

    private void notifyPanelState() {
        if (panelWebView != null) panelWebView.evaluateJavascript("window.refreshState && refreshState()", null);
    }

    private void notifyPanelDownloads() {
        if (panelWebView != null) panelWebView.evaluateJavascript("window.__onDownloadsUpdated && window.__onDownloadsUpdated()", null);
    }

    private void openSnaptubeForCurrent() {
        openPanelSection("snaptube");
        GeckoTab t = getCurrentTab();
        if (t != null && !t.showingHome && !t.url.isEmpty()) {
            triggerExtractAsync(t.url, t.title, new ArrayList<>(t.sniffedMedia));
        }
    }

    private void triggerExtractAsync(String url, String title, List<String> sniffed) {
        panelWebView.evaluateJavascript("window.__setSnaptubeLoading && window.__setSnaptubeLoading(" + JSONObject.quote(url) + ")", null);
        bgExec.execute(() -> {
            JSONObject res = MediaExtractorHelper.extractMediaOptions(url, title, sniffed);
            final String js = res.toString();
            runOnUiThread(() -> panelWebView.evaluateJavascript("window.__onSnaptubeExtracted && window.__onSnaptubeExtracted(" + js + ")", null));
        });
    }

    private void openDirectDownloadPrompt(String url, String audioUrl, String fileName, String mime, long size, String referer) {
        try {
            JSONObject j = new JSONObject();
            j.put("url", url); j.put("audioUrl", audioUrl); j.put("fileName", fileName);
            j.put("mime", mime); j.put("size", size); j.put("referer", referer != null ? referer : "");
            openPanelSection("snaptube");
            panelWebView.evaluateJavascript("window.__openDirectDownloadPrompt && window.__openDirectDownloadPrompt(" + j.toString() + ")", null);
        } catch (Exception ignored) {}
    }

    /** Serves hidden Vault media files with HTTP Range seeking so Vault player plays smoothly without exposing to Gallery! */
    private WebResourceResponse serveVaultMediaStream(Uri u, Map<String, String> reqHeaders) {
        try {
            List<String> segs = u.getPathSegments();
            if (segs == null || segs.size() < 2) return null;
            String id = segs.get(1);
            File f = vault.getVaultFile(id);
            JSONObject meta = vault.getVaultMeta(id);
            if (f == null || !f.exists()) return null;
            String mime = meta != null ? meta.optString("mime", "video/mp4") : "video/mp4";
            long len = f.length();
            String range = reqHeaders != null ? (reqHeaders.get("Range") != null ? reqHeaders.get("Range") : reqHeaders.get("range")) : null;
            Map<String, String> h = new HashMap<>();
            h.put("Accept-Ranges", "bytes");
            h.put("Access-Control-Allow-Origin", "*");
            if (range != null && range.startsWith("bytes=")) {
                String[] parts = range.substring(6).trim().split("-");
                long start = parts.length > 0 && !parts[0].isEmpty() ? Long.parseLong(parts[0]) : 0L;
                long end = (parts.length > 1 && !parts[1].isEmpty()) ? Long.parseLong(parts[1]) : (len - 1L);
                if (end >= len) end = len - 1L;
                FileInputStream fis = new FileInputStream(f);
                fis.skip(start);
                h.put("Content-Range", "bytes " + start + "-" + end + "/" + len);
                h.put("Content-Length", String.valueOf(Math.max(0L, end - start + 1L)));
                return new WebResourceResponse(mime, "UTF-8", 206, "Partial Content", h, fis);
            }
            h.put("Content-Length", String.valueOf(len));
            return new WebResourceResponse(mime, "UTF-8", 200, "OK", h, new FileInputStream(f));
        } catch (Throwable ignored) { return null; }
    }

    private void updateChromeButtons() {
        GeckoTab t = getCurrentTab();
        btnTabs.setText("[" + tabs.size() + "]");
        int mc = t != null ? t.sniffedMedia.size() : 0;
        boolean hasYt = t != null && !t.showingHome && !MediaExtractorHelper.extractYouTubeId(t.url).isEmpty();
        if (mc > 0 || hasYt) {
            btnMediaFab.setText("⬇️" + Math.max(1, mc));
            btnMediaFab.setTextColor(0xFFEF4444);
        } else {
            btnMediaFab.setText("⬇️");
            btnMediaFab.setTextColor(getThemeTextColor());
        }
        vpnTopBtn.setText(GeckoUnblockVpnService.isRunning ? "🛡️" : "🌐");
        vpnTopBtn.setAlpha(GeckoUnblockVpnService.isRunning ? 1.0f : 0.65f);
        btnAdBlock.setAlpha(prefs.adBlockEnabled ? 1.0f : 0.4f);
        btnDataSaver.setAlpha(prefs.dataSaverEnabled ? 1.0f : 0.4f);
        btnBack.setAlpha((t != null && t.canBack) || (panelVisible && t != null && !t.showingHome) ? 1.0f : 0.45f);
        btnFwd.setAlpha((t != null && t.canFwd) ? 1.0f : 0.45f);
    }

    private int getThemeTextColor() {
        String th = prefs.themeId != null ? prefs.themeId : "blue_light";
        return ("blue_light".equals(th) || "emerald_light".equals(th) || "paper_sepia".equals(th)) ? 0xFF0F172A : 0xFFF8FAFC;
    }

    private void applyBrowserTheme() {
        String th = prefs.themeId != null ? prefs.themeId : "blue_light";
        int barBg = 0xFFFFFFFF, inpBg = 0xFFEFF6FF, stBg = 0xFF1D4ED8, tc = 0xFF0F172A;
        switch (th) {
            case "royal_dark":    barBg = 0xFF0D182D; inpBg = 0xFF1E293B; stBg = 0xFF070D19; tc = 0xFFF8FAFC; break;
            case "amoled_black":  barBg = 0xFF000000; inpBg = 0xFF141414; stBg = 0xFF000000; tc = 0xFFFFFFFF; break;
            case "emerald_light": barBg = 0xFFFFFFFF; inpBg = 0xFFECFDF5; stBg = 0xFF047857; tc = 0xFF064E3B; break;
            case "violet_dark":   barBg = 0xFF1E1145; inpBg = 0xFF2E1065; stBg = 0xFF130B2E; tc = 0xFFF5F3FF; break;
            case "opera_crimson": barBg = 0xFF1C0C14; inpBg = 0xFF311221; stBg = 0xFFBE123C; tc = 0xFFFFF1F2; break;
            case "brave_orange":  barBg = 0xFF1B1310; inpBg = 0xFF2C1E17; stBg = 0xFFEA580C; tc = 0xFFFFF7ED; break;
            case "paper_sepia":   barBg = 0xFFFBF6EA; inpBg = 0xFFF1E7D2; stBg = 0xFF92400E; tc = 0xFF292524; break;
            default:              barBg = 0xFFFFFFFF; inpBg = 0xFFEFF6FF; stBg = 0xFF1D4ED8; tc = 0xFF0F172A; break;
        }
        addressBarWrap.setBackgroundColor(barBg);
        bottomNav.setBackgroundColor(barBg);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(inpBg); gd.setCornerRadius(dp(20));
        urlInput.setBackground(gd); urlInput.setTextColor(tc); urlInput.setHintTextColor(0xFF94A3B8);
        for (TextView tv : new TextView[] { lockIcon, vpnTopBtn, reloadBtn, btnBack, btnFwd, btnHome, btnAdBlock, btnDataSaver, btnTabs, btnMenu }) tv.setTextColor(tc);
        try { Window w = getWindow(); w.setStatusBarColor(stBg); w.setNavigationBarColor(barBg); } catch (Throwable ignored) {}
        if (panelWebView != null) panelWebView.evaluateJavascript("window.__applyTheme && window.__applyTheme('" + th + "')", null);
        updateChromeButtons();
    }

    private void hideKeyboard() {
        try { InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE); if (imm != null) imm.hideSoftInputFromWindow(urlInput.getWindowToken(), 0); } catch (Exception ignored) {}
    }

    private boolean isBatteryExempt() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
            }
            return true;
        } catch (Throwable ignored) { return false; }
    }

    private boolean hasNotifPerm() {
        return Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    /** Executes Smart Trace Eraser (native GeckoView StorageController.clearData + history + tabs) — NEVER deletes Private Vault! */
    private void executeTraceEraser(boolean hist, boolean cookies, boolean cache, boolean closeTabs, boolean exitAfter) {
        if (hist) prefs.clearHistory();
        long flags = 0L;
        if (cookies) flags |= StorageController.ClearFlags.COOKIES | StorageController.ClearFlags.SITE_DATA | StorageController.ClearFlags.DOM_STORAGES;
        if (cache) flags |= StorageController.ClearFlags.ALL_CACHES;
        if (flags != 0L && sRuntime != null) {
            try { sRuntime.getStorageController().clearData(flags); } catch (Throwable ignored) {}
        }
        if (closeTabs) {
            for (GeckoTab t : new ArrayList<>(tabs)) try { t.session.close(); } catch (Exception ignored) {}
            tabs.clear();
            currentTabIdx = -1;
            if (!exitAfter) createNewTab(false, null);
        }
        vaultUnlockedThisSession = false;
        Toast.makeText(this, "🧹 تم مسح الأثر بالكامل من محرك Gecko (المجلد الآمن محفوظ 🔒)", Toast.LENGTH_SHORT).show();
        if (exitAfter) {
            try { stopService(new Intent(this, GeckoBgAudioService.class)); } catch (Exception ignored) {}
            finish();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        GeckoTab t = getCurrentTab();
        if (prefs.backgroundAudioEnabled && t != null && !t.showingHome) {
            Intent i = new Intent(this, GeckoBgAudioService.class).setAction(GeckoBgAudioService.ACTION_START);
            i.putExtra(GeckoBgAudioService.EXTRA_TITLE, t.title);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
                else startService(i);
            } catch (Throwable ignored) {}
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (GeckoBgAudioService.isActive) {
            try { stopService(new Intent(this, GeckoBgAudioService.class)); } catch (Exception ignored) {}
        }
        notifyPanelState();
    }

    @Override
    public void onBackPressed() {
        if (prefs.hasAppLock() && !appUnlockedThisSession) { finish(); return; }
        GeckoTab t = getCurrentTab();
        if (panelVisible && t != null && !t.showingHome) { hidePanel(); return; }
        if (!panelVisible && t != null && t.canBack) { t.session.goBack(); return; }
        if (!panelVisible) { openPanelSection("home"); return; }

        if ("auto".equals(prefs.traceEraseMode)) {
            executeTraceEraser(prefs.eraseHistory, prefs.eraseCookies, prefs.eraseCache, prefs.eraseTabs, true);
        } else if ("ask".equals(prefs.traceEraseMode)) {
            openPanelSection("exit_eraser");
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        prefs.save();
        if (tts != null) try { tts.stop(); tts.shutdown(); } catch (Exception ignored) {}
        bgExec.shutdownNow();
        super.onDestroy();
    }

    /* ==================== GECKO PANEL HTML BRIDGE ==================== */
    private final class GeckoUiBridge {
        @JavascriptInterface
        public String getStateJson() {
            JSONObject r = new JSONObject();
            try {
                r.put("prefs", prefs.toJson());
                r.put("vpnRunning", GeckoUnblockVpnService.isRunning);
                r.put("isBatteryExempt", isBatteryExempt());
                r.put("hasNotifPerm", hasNotifPerm());
                r.put("appUnlocked", !prefs.hasAppLock() || appUnlockedThisSession);
                r.put("vaultUnlocked", !prefs.hasVaultLock() || vaultUnlockedThisSession);
                r.put("biometricAvailable", Build.VERSION.SDK_INT >= Build.VERSION_CODES.P);
                GeckoTab cur = getCurrentTab();
                r.put("currentUrl", cur != null && !cur.showingHome ? cur.url : "");
                r.put("currentTitle", cur != null ? cur.title : "");
                r.put("sniffedCount", cur != null ? cur.sniffedMedia.size() : 0);

                JSONArray ta = new JSONArray();
                for (int i = 0; i < tabs.size(); i++) {
                    GeckoTab t = tabs.get(i);
                    JSONObject tj = new JSONObject();
                    tj.put("index", i); tj.put("id", t.id); tj.put("title", t.title);
                    tj.put("url", t.url); tj.put("incognito", t.incognito); tj.put("active", i == currentTabIdx);
                    ta.put(tj);
                }
                r.put("tabs", ta);
            } catch (Exception ignored) {}
            return r.toString();
        }

        @JavascriptInterface public String getBookmarksJson() { return prefs.getBookmarksJson(); }
        @JavascriptInterface public void addBookmark(String title, String url) { prefs.addBookmark(title, url); }
        @JavascriptInterface public String getHistoryJson() { return prefs.getHistoryJson(); }
        @JavascriptInterface public void clearHistoryNow() { prefs.clearHistory(); }

        @JavascriptInterface public void navigate(String input) { runOnUiThread(() -> loadUrlInCurrentTab(input)); }
        @JavascriptInterface public void closePanel() { runOnUiThread(() -> { GeckoTab t = getCurrentTab(); if (t != null && !t.showingHome) hidePanel(); }); }
        @JavascriptInterface public void newTab(boolean incog, String url) { runOnUiThread(() -> createNewTab(incog, url)); }
        @JavascriptInterface public void selectTab(int idx) { runOnUiThread(() -> switchToTab(idx)); }
        @JavascriptInterface public void closeTab(int idx) { runOnUiThread(() -> closeTabAt(idx)); }

        /* ----- Security: PIN + Biometric Fingerprint Lock ----- */
        @JavascriptInterface public void triggerBiometric(String target) { runOnUiThread(() -> promptBiometricUnlock(target)); }
        @JavascriptInterface public boolean unlockAppWithPin(String pin) {
            if (prefs.verifyAppPin(pin)) { appUnlockedThisSession = true; runOnUiThread(() -> openPanelSection("home")); return true; }
            return false;
        }
        @JavascriptInterface public boolean setAppPin(String newPin, String oldPin) {
            if (!prefs.verifyAppPin(oldPin)) return false;
            if (newPin == null || newPin.trim().length() < 4) return false;
            prefs.appPinHash = GeckoPrefs.hashPin(newPin);
            prefs.appLockEnabled = true;
            prefs.save();
            appUnlockedThisSession = true;
            return true;
        }
        @JavascriptInterface public boolean clearAppLock(String oldPin) {
            if (!prefs.verifyAppPin(oldPin)) return false;
            prefs.appPinHash = ""; prefs.appLockEnabled = false; prefs.save();
            return true;
        }
        @JavascriptInterface public boolean unlockVaultWithPin(String pin) {
            if (prefs.verifyVaultPin(pin)) { vaultUnlockedThisSession = true; return true; }
            return false;
        }
        @JavascriptInterface public boolean setVaultPin(String newPin, String oldPin) {
            if (!prefs.verifyVaultPin(oldPin)) return false;
            if (newPin == null || newPin.trim().length() < 4) return false;
            prefs.vaultPinHash = GeckoPrefs.hashPin(newPin); prefs.save(); vaultUnlockedThisSession = true;
            return true;
        }
        @JavascriptInterface public boolean clearVaultPin(String oldPin) {
            if (!prefs.verifyVaultPin(oldPin)) return false;
            prefs.vaultPinHash = ""; prefs.save(); vaultUnlockedThisSession = true;
            return true;
        }

        /* ----- Built-in Free Anti-DPI + DoH VPN ----- */
        @JavascriptInterface public void toggleVpnNow() { runOnUiThread(GeckoBrowserActivity.this::toggleBuiltInVpn); }

        /* ----- Permissions Wizard ----- */
        @JavascriptInterface
        public void requestBatteryExemption() {
            runOnUiThread(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        Intent d = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                        d.setData(Uri.parse("package:" + getPackageName()));
                        startActivity(d); return;
                    }
                } catch (Throwable ignored) {}
                try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); } catch (Exception ignored) {}
            });
        }
        @JavascriptInterface
        public void requestNotifPerm() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, REQ_NOTIF);
            });
        }

        /* ----- REAL WebExtensions Store (Firefox .xpi + Chrome Web Store & Edge .crx Auto-Converter!) ----- */
        @JavascriptInterface
        public String getInstalledExtensionsJson() {
            JSONArray arr = new JSONArray();
            for (WebExtension e : liveExtensions.values()) {
                JSONObject o = new JSONObject();
                try {
                    o.put("id", e.id);
                    o.put("name", (e.metaData != null && e.metaData.name != null) ? e.metaData.name : e.id);
                    o.put("version", (e.metaData != null && e.metaData.version != null) ? e.metaData.version : "");
                    o.put("enabled", e.metaData == null || e.metaData.enabled);
                    o.put("builtIn", e.isBuiltIn);
                    arr.put(o);
                } catch (Exception ignored) {}
            }
            return arr.toString();
        }

        /** Installs ANY Firefox .xpi URL OR Chrome Web Store / Microsoft Edge Add-on URL / .crx file! */
        @JavascriptInterface
        public void installExtensionFromUrl(String rawUrl) {
            runOnUiThread(() -> Toast.makeText(GeckoBrowserActivity.this, "⏳ جاري تحميل وتجهيز الإضافة لمحرك Gecko...", Toast.LENGTH_SHORT).show());
            bgExec.execute(() -> {
                CrxToXpiConverter.ConvertResult res = CrxToXpiConverter.prepareExtension(GeckoBrowserActivity.this, rawUrl);
                if (!res.ok) {
                    runOnUiThread(() -> notifyExtInstallResult(false, res.error));
                    return;
                }
                runOnUiThread(() -> {
                    WebExtensionController ctl = sRuntime.getWebExtensionController();
                    if (res.isBuiltInDir) {
                        ctl.installBuiltIn(res.installUri).accept(ext -> {
                            if (ext != null) {
                                liveExtensions.put(ext.id, ext);
                                saveConvertedExtMeta(res.geckoId, res.name, res.installUri, res.sourceType);
                            }
                            refreshInstalledExtensionsList();
                            notifyExtInstallResult(true, "✅ تم تحويل وتثبيت إضافة " + res.sourceType.toUpperCase(Locale.US) + ": " + res.name);
                        }, err -> notifyExtInstallResult(false, "تعذر تشغيل الإضافة: " + (err != null ? err.getMessage() : "")));
                    } else {
                        ctl.install(res.installUri).accept(ext -> {
                            if (ext != null) liveExtensions.put(ext.id, ext);
                            refreshInstalledExtensionsList();
                            String nm = (ext != null && ext.metaData != null && ext.metaData.name != null) ? ext.metaData.name : res.name;
                            notifyExtInstallResult(true, "✅ تم تثبيت إضافة Firefox الرسمية: " + nm);
                        }, err -> notifyExtInstallResult(false, "تعذر تثبيت XPI: " + (err != null ? err.getMessage() : "")));
                    }
                });
            });
        }

        private void saveConvertedExtMeta(String id, String name, String uri, String src) {
            try {
                JSONArray arr = new JSONArray(prefs.getInstalledConvertedExtsJson());
                JSONArray next = new JSONArray();
                JSONObject o = new JSONObject();
                o.put("id", id); o.put("name", name); o.put("uri", uri); o.put("src", src); o.put("enabled", true);
                next.put(o);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject prev = arr.optJSONObject(i);
                    if (prev != null && !id.equals(prev.optString("id"))) next.put(prev);
                }
                prefs.saveInstalledConvertedExtsJson(next.toString());
            } catch (Exception ignored) {}
        }

        private void notifyExtInstallResult(boolean ok, String msg) {
            Toast.makeText(GeckoBrowserActivity.this, msg, Toast.LENGTH_LONG).show();
            if (panelWebView != null) {
                panelWebView.evaluateJavascript("window.__onExtInstallResult && window.__onExtInstallResult(" + ok + "," + JSONObject.quote(msg) + ")", null);
            }
        }

        @JavascriptInterface
        public void setExtensionEnabled(String id, boolean enabled) {
            WebExtension ext = liveExtensions.get(id);
            if (ext == null) return;
            runOnUiThread(() -> {
                WebExtensionController ctl = sRuntime.getWebExtensionController();
                GeckoResult<WebExtension> r = enabled
                        ? ctl.enable(ext, WebExtensionController.EnableSource.USER)
                        : ctl.disable(ext, WebExtensionController.EnableSource.USER);
                r.accept(updated -> refreshInstalledExtensionsList(), err -> {});
            });
        }

        @JavascriptInterface
        public void uninstallExtension(String id) {
            WebExtension ext = liveExtensions.get(id);
            if (ext == null) return;
            runOnUiThread(() -> sRuntime.getWebExtensionController().uninstall(ext).accept(v -> {
                liveExtensions.remove(id);
                refreshInstalledExtensionsList();
                Toast.makeText(GeckoBrowserActivity.this, "🗑️ تم حذف الإضافة", Toast.LENGTH_SHORT).show();
            }, err -> {}));
        }

        /* ----- Preferences Update ----- */
        @JavascriptInterface
        public void updatePrefs(String jsonStr) {
            try {
                JSONObject j = new JSONObject(jsonStr);
                boolean barChanged = false;
                if (j.has("themeId")) prefs.themeId = j.optString("themeId", "blue_light");
                if (j.has("bottomBarMode")) { boolean n = j.optBoolean("bottomBarMode", true); if (n != prefs.bottomBarMode) { prefs.bottomBarMode = n; barChanged = true; } }
                if (j.has("searchEngine")) prefs.searchEngine = j.optString("searchEngine", "google");
                if (j.has("adBlockEnabled")) prefs.adBlockEnabled = j.optBoolean("adBlockEnabled", true);
                if (j.has("dataSaverEnabled")) prefs.dataSaverEnabled = j.optBoolean("dataSaverEnabled", false);
                if (j.has("backgroundAudioEnabled")) prefs.backgroundAudioEnabled = j.optBoolean("backgroundAudioEnabled", true);
                if (j.has("desktopMode")) prefs.desktopMode = j.optBoolean("desktopMode", false);
                if (j.has("popupBlockEnabled")) prefs.popupBlockEnabled = j.optBoolean("popupBlockEnabled", true);
                if (j.has("darkWebEnabled")) prefs.darkWebEnabled = j.optBoolean("darkWebEnabled", false);
                if (j.has("strictTrackingProtection")) prefs.strictTrackingProtection = j.optBoolean("strictTrackingProtection", true);
                if (j.has("appLockEnabled")) prefs.appLockEnabled = j.optBoolean("appLockEnabled", false);
                if (j.has("appBiometricEnabled")) prefs.appBiometricEnabled = j.optBoolean("appBiometricEnabled", true);
                if (j.has("vaultBiometricEnabled")) prefs.vaultBiometricEnabled = j.optBoolean("vaultBiometricEnabled", true);
                if (j.has("vpnDnsProvider")) prefs.vpnDnsProvider = j.optString("vpnDnsProvider", "cloudflare");
                if (j.has("vpnAntiDpiSplit")) prefs.vpnAntiDpiSplit = j.optBoolean("vpnAntiDpiSplit", true);
                if (j.has("vpnAdBlockDns")) prefs.vpnAdBlockDns = j.optBoolean("vpnAdBlockDns", true);
                if (j.has("traceEraseMode")) prefs.traceEraseMode = j.optString("traceEraseMode", "ask");
                if (j.has("eraseHistory")) prefs.eraseHistory = j.optBoolean("eraseHistory", true);
                if (j.has("eraseCookies")) prefs.eraseCookies = j.optBoolean("eraseCookies", true);
                if (j.has("eraseCache")) prefs.eraseCache = j.optBoolean("eraseCache", true);
                if (j.has("eraseTabs")) prefs.eraseTabs = j.optBoolean("eraseTabs", true);
                if (j.has("idmThreads")) prefs.idmThreads = Math.max(1, Math.min(16, j.optInt("idmThreads", 8)));
                if (j.has("customSubfolder")) prefs.customSubfolder = j.optString("customSubfolder", "3arabyGeckoDownloads");
                prefs.save();
                final boolean reBar = barChanged;
                runOnUiThread(() -> {
                    if (reBar) assembleChromeOrder();
                    for (GeckoTab t : tabs) {
                        t.session.getSettings().setUserAgentMode(prefs.desktopMode ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP : GeckoSessionSettings.USER_AGENT_MODE_MOBILE);
                        t.session.getSettings().setSuspendMediaWhenInactive(!prefs.backgroundAudioEnabled);
                    }
                    pushConfigToBridgeExtension();
                    applyBrowserTheme();
                });
            } catch (Exception ignored) {}
        }

        /* ----- Snaptube Extractor & IDM Multi-Thread Downloads ----- */
        @JavascriptInterface public void extractMediaUrl(String rawUrl) {
            runOnUiThread(() -> {
                GeckoTab t = getCurrentTab();
                List<String> sn = (t != null && rawUrl != null && rawUrl.equals(t.url)) ? new ArrayList<>(t.sniffedMedia) : Collections.emptyList();
                triggerExtractAsync(rawUrl, t != null ? t.title : "3araby_video", sn);
            });
        }
        @JavascriptInterface public String startIdmDownload(String url, String audioUrl, String fileName, String mime, String target, String quality, int threads) {
            String realT = "custom".equals(target) ? prefs.customSubfolder : target;
            GeckoTab cur = getCurrentTab();
            String ref = (cur != null && cur.url != null && cur.url.startsWith("http")) ? cur.url : "";
            IdmDownloadManager.DownloadTask t = idm.enqueue(url, audioUrl, fileName, mime, realT, quality, threads > 0 ? threads : prefs.idmThreads, ref);
            runOnUiThread(() -> Toast.makeText(GeckoBrowserActivity.this,
                    "vault".equals(realT) ? "🔒 بدأ التحميل إلى المجلد الآمن المخفي!" : "⬇️ بدأ التحميل المقسّم IDM (" + t.threads + " أجزاء)!", Toast.LENGTH_SHORT).show());
            return t.id;
        }
        @JavascriptInterface public String getDownloadsJson() { return idm.getTasksJson(); }
        @JavascriptInterface public void pauseDownload(String id) { idm.pause(id); }
        @JavascriptInterface public void resumeDownload(String id) { idm.resume(id); }
        @JavascriptInterface public void removeDownload(String id) { idm.removeTask(id); }

        /* ----- Private Hidden Vault ----- */
        @JavascriptInterface public String getVaultItemsJson() { return (prefs.hasVaultLock() && !vaultUnlockedThisSession) ? "[]" : vault.listVaultItemsJson(); }
        @JavascriptInterface public String getVaultMediaUrl(String id) { return "https://" + VAULT_HOST + "/file/" + id; }
        @JavascriptInterface public boolean deleteVaultItem(String id) { return (!prefs.hasVaultLock() || vaultUnlockedThisSession) && vault.deleteVaultItem(id); }
        @JavascriptInterface public String exportVaultItem(String id) { return (!prefs.hasVaultLock() || vaultUnlockedThisSession) ? vault.exportToPublicDownloads(id) : ""; }

        /* ----- World-Class Tools (PiP, Reader, Find-in-Page, Batch Grabber, TTS, Translate, Trace Eraser, Panic!) ----- */
        @JavascriptInterface public void enterPiPNow() {
            runOnUiThread(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        hidePanel();
                        enterPictureInPictureMode(new android.app.PictureInPictureParams.Builder().build());
                    }
                } catch (Throwable ignored) {}
            });
        }
        @JavascriptInterface public void runReaderMode() { runOnUiThread(() -> { hidePanel(); sendCmdToBridge("reader", null); }); }
        @JavascriptInterface public void runBatchGrabber() { runOnUiThread(() -> sendCmdToBridge("batch", null)); }
        @JavascriptInterface public void findInPage(String q) { runOnUiThread(() -> { hidePanel(); sendCmdToBridge("find", q); }); }
        @JavascriptInterface public void speakPage() {
            runOnUiThread(() -> {
                if (tts != null && tts.isSpeaking()) { tts.stop(); Toast.makeText(GeckoBrowserActivity.this, "🔇 تم الإيقاف", Toast.LENGTH_SHORT).show(); return; }
                sendCmdToBridge("speak", null);
            });
        }
        @JavascriptInterface public void translatePage() {
            runOnUiThread(() -> {
                GeckoTab t = getCurrentTab();
                if (t != null && !t.showingHome && t.url.startsWith("http")) {
                    try { loadUrlInCurrentTab("https://translate.google.com/translate?sl=auto&tl=ar&u=" + java.net.URLEncoder.encode(t.url, "UTF-8")); }
                    catch (Exception ignored) {}
                }
            });
        }
        @JavascriptInterface public void runTraceEraserNow(boolean h, boolean c, boolean ca, boolean tabsC, boolean exitApp) {
            runOnUiThread(() -> executeTraceEraser(h, c, ca, tabsC, exitApp));
        }
        @JavascriptInterface public void exitWithoutErase() { runOnUiThread(() -> finish()); }
        @JavascriptInterface public void panicShred() {
            runOnUiThread(() -> { executeTraceEraser(true, true, true, true, false); loadUrlInCurrentTab("https://www.google.com"); });
        }
    }
}
