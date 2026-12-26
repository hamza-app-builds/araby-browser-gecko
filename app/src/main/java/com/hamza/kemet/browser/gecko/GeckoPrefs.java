package com.hamza.kemet.browser.gecko;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.security.MessageDigest;

/**
 * 3araby Gecko Pro — Persistent Preferences, App & Vault PIN/Biometric Lock,
 * Built-in Anti-DPI VPN Settings, Speed Dial, History, Trace Eraser & Extensions Metadata.
 */
public final class GeckoPrefs {
    private static final String PREFS = "araby_gecko_pro_v1";
    private static volatile GeckoPrefs instance;
    private final SharedPreferences sp;

    // 8 World-Class Themes
    public volatile String themeId = "blue_light";
    public volatile boolean bottomBarMode = true;
    public volatile String searchEngine = "google";

    // Core Browser Toggles
    public volatile boolean adBlockEnabled = true;
    public volatile boolean dataSaverEnabled = false;
    public volatile boolean backgroundAudioEnabled = true;
    public volatile boolean desktopMode = false;
    public volatile boolean popupBlockEnabled = true;
    public volatile boolean darkWebEnabled = false;
    public volatile boolean strictTrackingProtection = true;
    public volatile boolean mediaSnifferEnabled = true;

    // App Lock & Private Vault Lock (BOTH PIN + Biometric Fingerprint/Face!)
    public volatile boolean appLockEnabled = false;
    public volatile String appPinHash = "";
    public volatile boolean appBiometricEnabled = true;
    public volatile String vaultPinHash = "";
    public volatile boolean vaultBiometricEnabled = true;

    // Built-in Free Unlimited Unblock VPN (Encrypted DoH + Anti-DPI TLS Fragmentation)
    public volatile boolean vpnAutoUnblock = false;
    public volatile String vpnDnsProvider = "cloudflare"; // cloudflare | adguard | quad9 | google
    public volatile boolean vpnAntiDpiSplit = true;       // TLS ClientHello SNI fragmentation (ByeDPI/Intra style!)
    public volatile boolean vpnAdBlockDns = true;
    public volatile String customSocksProxy = "";         // optional user SOCKS5 host:port for foreign IP

    // Smart Trace Eraser on Exit ("ask" | "auto" | "off")
    public volatile String traceEraseMode = "ask";
    public volatile boolean eraseHistory = true;
    public volatile boolean eraseCookies = true;
    public volatile boolean eraseCache = true;
    public volatile boolean eraseTabs = true;

    // IDM Multi-Thread Downloader Defaults
    public volatile int idmThreads = 8;
    public volatile String customSubfolder = "3arabyGeckoDownloads";

    // Counters
    public volatile long adsBlockedCount = 0L;
    public volatile long dpiUnblockedCount = 0L;
    public volatile long dohResolvedCount = 0L;

    private GeckoPrefs(Context ctx) {
        this.sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        load();
    }

    public static GeckoPrefs get(Context ctx) {
        if (instance == null) {
            synchronized (GeckoPrefs.class) {
                if (instance == null) instance = new GeckoPrefs(ctx);
            }
        }
        return instance;
    }

    public static String hashPin(String pin) {
        if (pin == null || pin.trim().isEmpty()) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(("araby_gecko_pin:" + pin.trim()).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : dig) sb.append(String.format("%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(("araby_gecko_pin:" + pin.trim()).hashCode());
        }
    }

    private synchronized void load() {
        themeId = sp.getString("themeId", "blue_light");
        bottomBarMode = sp.getBoolean("bottomBarMode", true);
        searchEngine = sp.getString("searchEngine", "google");
        adBlockEnabled = sp.getBoolean("adBlockEnabled", true);
        dataSaverEnabled = sp.getBoolean("dataSaverEnabled", false);
        backgroundAudioEnabled = sp.getBoolean("backgroundAudioEnabled", true);
        desktopMode = sp.getBoolean("desktopMode", false);
        popupBlockEnabled = sp.getBoolean("popupBlockEnabled", true);
        darkWebEnabled = sp.getBoolean("darkWebEnabled", false);
        strictTrackingProtection = sp.getBoolean("strictTrackingProtection", true);
        mediaSnifferEnabled = sp.getBoolean("mediaSnifferEnabled", true);

        appLockEnabled = sp.getBoolean("appLockEnabled", false);
        appPinHash = sp.getString("appPinHash", "");
        appBiometricEnabled = sp.getBoolean("appBiometricEnabled", true);
        vaultPinHash = sp.getString("vaultPinHash", "");
        vaultBiometricEnabled = sp.getBoolean("vaultBiometricEnabled", true);

        vpnAutoUnblock = sp.getBoolean("vpnAutoUnblock", false);
        vpnDnsProvider = sp.getString("vpnDnsProvider", "cloudflare");
        vpnAntiDpiSplit = sp.getBoolean("vpnAntiDpiSplit", true);
        vpnAdBlockDns = sp.getBoolean("vpnAdBlockDns", true);
        customSocksProxy = sp.getString("customSocksProxy", "");

        traceEraseMode = sp.getString("traceEraseMode", "ask");
        eraseHistory = sp.getBoolean("eraseHistory", true);
        eraseCookies = sp.getBoolean("eraseCookies", true);
        eraseCache = sp.getBoolean("eraseCache", true);
        eraseTabs = sp.getBoolean("eraseTabs", true);
        idmThreads = Math.max(1, Math.min(16, sp.getInt("idmThreads", 8)));
        customSubfolder = sp.getString("customSubfolder", "3arabyGeckoDownloads");

        adsBlockedCount = sp.getLong("adsBlockedCount", 0L);
        dpiUnblockedCount = sp.getLong("dpiUnblockedCount", 0L);
        dohResolvedCount = sp.getLong("dohResolvedCount", 0L);
    }

    public synchronized void save() {
        sp.edit()
            .putString("themeId", themeId)
            .putBoolean("bottomBarMode", bottomBarMode)
            .putString("searchEngine", searchEngine)
            .putBoolean("adBlockEnabled", adBlockEnabled)
            .putBoolean("dataSaverEnabled", dataSaverEnabled)
            .putBoolean("backgroundAudioEnabled", backgroundAudioEnabled)
            .putBoolean("desktopMode", desktopMode)
            .putBoolean("popupBlockEnabled", popupBlockEnabled)
            .putBoolean("darkWebEnabled", darkWebEnabled)
            .putBoolean("strictTrackingProtection", strictTrackingProtection)
            .putBoolean("mediaSnifferEnabled", mediaSnifferEnabled)
            .putBoolean("appLockEnabled", appLockEnabled)
            .putString("appPinHash", appPinHash)
            .putBoolean("appBiometricEnabled", appBiometricEnabled)
            .putString("vaultPinHash", vaultPinHash)
            .putBoolean("vaultBiometricEnabled", vaultBiometricEnabled)
            .putBoolean("vpnAutoUnblock", vpnAutoUnblock)
            .putString("vpnDnsProvider", vpnDnsProvider)
            .putBoolean("vpnAntiDpiSplit", vpnAntiDpiSplit)
            .putBoolean("vpnAdBlockDns", vpnAdBlockDns)
            .putString("customSocksProxy", customSocksProxy)
            .putString("traceEraseMode", traceEraseMode)
            .putBoolean("eraseHistory", eraseHistory)
            .putBoolean("eraseCookies", eraseCookies)
            .putBoolean("eraseCache", eraseCache)
            .putBoolean("eraseTabs", eraseTabs)
            .putInt("idmThreads", Math.max(1, Math.min(16, idmThreads)))
            .putString("customSubfolder", customSubfolder)
            .putLong("adsBlockedCount", adsBlockedCount)
            .putLong("dpiUnblockedCount", dpiUnblockedCount)
            .putLong("dohResolvedCount", dohResolvedCount)
            .apply();
    }

    public boolean hasAppLock() { return appLockEnabled && ((appPinHash != null && !appPinHash.isEmpty()) || appBiometricEnabled); }
    public boolean verifyAppPin(String pin) { return appPinHash == null || appPinHash.isEmpty() || hashPin(pin).equals(appPinHash); }
    public boolean hasVaultLock() { return (vaultPinHash != null && !vaultPinHash.isEmpty()); }
    public boolean verifyVaultPin(String pin) { return !hasVaultLock() || hashPin(pin).equals(vaultPinHash); }

    public String getDohUrl() {
        switch (vpnDnsProvider != null ? vpnDnsProvider : "cloudflare") {
            case "adguard": return "https://94.140.14.14/dns-query";
            case "quad9":   return "https://9.9.9.9/dns-query";
            case "google":  return "https://8.8.8.8/dns-query";
            default:        return "https://1.1.1.1/dns-query";
        }
    }

    public String[] getDnsServers() {
        switch (vpnDnsProvider != null ? vpnDnsProvider : "cloudflare") {
            case "adguard": return new String[] { "94.140.14.14", "94.140.15.15" };
            case "quad9":   return new String[] { "9.9.9.9", "149.112.112.112" };
            case "google":  return new String[] { "8.8.8.8", "8.8.4.4" };
            default:        return new String[] { "1.1.1.1", "1.0.0.1" };
        }
    }

    public int getPrimaryDnsInt() {
        String[] p = getDnsServers()[0].split("\\.");
        return ((Integer.parseInt(p[0]) & 0xFF) << 24)
             | ((Integer.parseInt(p[1]) & 0xFF) << 16)
             | ((Integer.parseInt(p[2]) & 0xFF) << 8)
             | (Integer.parseInt(p[3]) & 0xFF);
    }

    public synchronized void addHistory(String title, String url) {
        if (url == null || url.isEmpty() || url.startsWith("about:") || url.startsWith("file:")) return;
        try {
            JSONArray arr = new JSONArray(sp.getString("history_json", "[]"));
            JSONArray next = new JSONArray();
            JSONObject item = new JSONObject();
            item.put("title", title != null && !title.isEmpty() ? title : url);
            item.put("url", url);
            item.put("t", System.currentTimeMillis());
            next.put(item);
            for (int i = 0; i < arr.length() && next.length() < 100; i++) {
                JSONObject prev = arr.optJSONObject(i);
                if (prev != null && !url.equals(prev.optString("url"))) next.put(prev);
            }
            sp.edit().putString("history_json", next.toString()).apply();
        } catch (Exception ignored) {}
    }

    public String getHistoryJson() { return sp.getString("history_json", "[]"); }
    public synchronized void clearHistory() { sp.edit().putString("history_json", "[]").apply(); }

    public String getBookmarksJson() {
        String raw = sp.getString("bookmarks_json", "");
        if (raw != null && raw.length() > 2) return raw;
        return "["
            + "{\"title\":\"يوتيوب\",\"url\":\"https://m.youtube.com\",\"icon\":\"▶️\"},"
            + "{\"title\":\"جوجل\",\"url\":\"https://www.google.com\",\"icon\":\"🔍\"},"
            + "{\"title\":\"فيسبوك\",\"url\":\"https://m.facebook.com\",\"icon\":\"📘\"},"
            + "{\"title\":\"إنستجرام\",\"url\":\"https://www.instagram.com\",\"icon\":\"📸\"},"
            + "{\"title\":\"تيك توك\",\"url\":\"https://www.tiktok.com\",\"icon\":\"🎵\"},"
            + "{\"title\":\"إضافات كروم\",\"url\":\"https://chromewebstore.google.com\",\"icon\":\"🧩\"},"
            + "{\"title\":\"إضافات إيدج\",\"url\":\"https://microsoftedge.microsoft.com/addons\",\"icon\":\"🌐\"},"
            + "{\"title\":\"إضافات فايرفوكس\",\"url\":\"https://addons.mozilla.org/en-US/android/\",\"icon\":\"🦊\"}"
            + "]";
    }

    public synchronized void addBookmark(String title, String url) {
        if (url == null || url.trim().isEmpty()) return;
        try {
            JSONArray arr = new JSONArray(getBookmarksJson());
            JSONObject obj = new JSONObject();
            obj.put("title", title != null && !title.trim().isEmpty() ? title.trim() : url);
            obj.put("url", url.trim());
            obj.put("icon", "⭐");
            arr.put(obj);
            sp.edit().putString("bookmarks_json", arr.toString()).apply();
        } catch (Exception ignored) {}
    }

    public String getInstalledConvertedExtsJson() { return sp.getString("converted_exts_json", "[]"); }
    public synchronized void saveInstalledConvertedExtsJson(String json) {
        sp.edit().putString("converted_exts_json", json != null ? json : "[]").apply();
    }

    public String buildSearchUrl(String input) {
        String q = input != null ? input.trim() : "";
        if (q.isEmpty()) return "about:blank";
        if (q.startsWith("http://") || q.startsWith("https://") || q.startsWith("about:")) return q;
        if (!q.contains(" ") && q.contains(".") && !q.startsWith(".")) return "https://" + q;
        String enc;
        try { enc = java.net.URLEncoder.encode(q, "UTF-8"); } catch (Exception e) { enc = q; }
        switch (searchEngine != null ? searchEngine : "google") {
            case "duckduckgo": return "https://duckduckgo.com/?q=" + enc;
            case "bing":       return "https://www.bing.com/search?q=" + enc;
            case "brave":      return "https://search.brave.com/search?q=" + enc;
            default:           return "https://www.google.com/search?q=" + enc;
        }
    }

    public JSONObject toJson() {
        JSONObject j = new JSONObject();
        try {
            j.put("themeId", themeId);
            j.put("bottomBarMode", bottomBarMode);
            j.put("searchEngine", searchEngine);
            j.put("adBlockEnabled", adBlockEnabled);
            j.put("dataSaverEnabled", dataSaverEnabled);
            j.put("backgroundAudioEnabled", backgroundAudioEnabled);
            j.put("desktopMode", desktopMode);
            j.put("popupBlockEnabled", popupBlockEnabled);
            j.put("darkWebEnabled", darkWebEnabled);
            j.put("strictTrackingProtection", strictTrackingProtection);
            j.put("mediaSnifferEnabled", mediaSnifferEnabled);
            j.put("appLockEnabled", appLockEnabled);
            j.put("hasAppPin", appPinHash != null && !appPinHash.isEmpty());
            j.put("appBiometricEnabled", appBiometricEnabled);
            j.put("hasVaultLock", hasVaultLock());
            j.put("vaultBiometricEnabled", vaultBiometricEnabled);
            j.put("vpnAutoUnblock", vpnAutoUnblock);
            j.put("vpnDnsProvider", vpnDnsProvider);
            j.put("vpnAntiDpiSplit", vpnAntiDpiSplit);
            j.put("vpnAdBlockDns", vpnAdBlockDns);
            j.put("customSocksProxy", customSocksProxy);
            j.put("traceEraseMode", traceEraseMode);
            j.put("eraseHistory", eraseHistory);
            j.put("eraseCookies", eraseCookies);
            j.put("eraseCache", eraseCache);
            j.put("eraseTabs", eraseTabs);
            j.put("idmThreads", idmThreads);
            j.put("customSubfolder", customSubfolder);
            j.put("adsBlockedCount", adsBlockedCount);
            j.put("dpiUnblockedCount", dpiUnblockedCount);
            j.put("dohResolvedCount", dohResolvedCount);
        } catch (Exception ignored) {}
        return j;
    }
}
