package com.hamza.kemet.browser.gecko;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 3araby Gecko Pro — On-Device Chrome Web Store & Microsoft Edge Add-ons (.crx) -> GeckoView WebExtension Converter!
 *  - Accepts Chrome Web Store URL, Edge Add-ons URL, 32-char Extension ID, or direct .crx / .xpi URL!
 *  - Automatically downloads the CRX3 package, strips the CRX3 binary header (finds PK\x03\x04 ZIP header),
 *    unpacks into app-private Gecko extensions directory, patches manifest.json with `browser_specific_settings.gecko.id`,
 *    converts compatible MV3/MV2 fields cleanly, and returns a `file://.../` URI installable directly via
 *    GeckoView's `WebExtensionController.installBuiltIn(...)` (no signing barrier)!
 */
public final class CrxToXpiConverter {
    private static final Pattern CHROME_ID_PAT = Pattern.compile("(?:chromewebstore\\.google\\.com|chrome\\.google\\.com/webstore)/detail/[^/]+/([a-p]{32})", Pattern.CASE_INSENSITIVE);
    private static final Pattern EDGE_ID_PAT = Pattern.compile("microsoftedge\\.microsoft\\.com/addons/detail/[^/]+/([a-p]{32})", Pattern.CASE_INSENSITIVE);
    private static final Pattern BARE_ID_PAT = Pattern.compile("^[a-p]{32}$");

    public static final class ConvertResult {
        public final boolean ok;
        public final String geckoId;
        public final String name;
        public final String version;
        public final String installUri; // "file:///.../" for installBuiltIn OR direct https .xpi URL for install()
        public final boolean isBuiltInDir;
        public final String sourceType; // "chrome" | "edge" | "firefox" | "crx"
        public final String error;

        private ConvertResult(boolean ok, String id, String name, String ver, String uri, boolean builtIn, String src, String err) {
            this.ok = ok; this.geckoId = id; this.name = name; this.version = ver;
            this.installUri = uri; this.isBuiltInDir = builtIn; this.sourceType = src; this.error = err;
        }

        public static ConvertResult fail(String msg) { return new ConvertResult(false, "", "", "", "", false, "", msg); }
        public static ConvertResult okXpi(String uri, String name) { return new ConvertResult(true, "", name, "", uri, false, "firefox", ""); }
        public static ConvertResult okConverted(String id, String name, String ver, String dirUri, String src) {
            return new ConvertResult(true, id, name, ver, dirUri, true, src, "");
        }
    }

    private CrxToXpiConverter() {}

    /** Resolves Chrome/Edge/Firefox store links or .crx/.xpi URLs into a GeckoView-installable URI. */
    public static ConvertResult prepareExtension(Context ctx, String rawInput) {
        if (rawInput == null || rawInput.trim().isEmpty()) {
            return ConvertResult.fail("أدخل رابط إضافة كروم أو إيدج أو فايرفوكس أولاً");
        }
        String input = rawInput.trim();
        String low = input.toLowerCase(Locale.US);

        // 1) Official Firefox Add-on (.xpi) -> install natively via GeckoView!
        if (low.endsWith(".xpi") || low.contains("addons.mozilla.org/firefox/downloads/")) {
            return ConvertResult.okXpi(input, "Firefox Add-on");
        }

        // 2) Detect Chrome Web Store or Microsoft Edge Add-ons URL / 32-char ID
        String downloadUrl = input;
        String extId = "";
        String srcType = "crx";

        Matcher cm = CHROME_ID_PAT.matcher(input);
        Matcher em = EDGE_ID_PAT.matcher(input);
        if (cm.find()) {
            extId = cm.group(1).toLowerCase(Locale.US);
            srcType = "chrome";
            downloadUrl = "https://clients2.google.com/service/update2/crx?response=redirect&prodversion=130.0.0.0&acceptformat=crx2,crx3&x=id%3D" + extId + "%26uc";
        } else if (em.find()) {
            extId = em.group(1).toLowerCase(Locale.US);
            srcType = "edge";
            downloadUrl = "https://edge.microsoft.com/extensionwebstorebase/v1/crx?response=redirect&prod=chromiumcrx&prodchannel=&x=id%3D" + extId + "%26installsource%3Dondemand%26uc";
        } else if (BARE_ID_PAT.matcher(low).matches()) {
            extId = low;
            srcType = "chrome";
            downloadUrl = "https://clients2.google.com/service/update2/crx?response=redirect&prodversion=130.0.0.0&acceptformat=crx2,crx3&x=id%3D" + extId + "%26uc";
        } else if (!low.startsWith("http://") && !low.startsWith("https://")) {
            return ConvertResult.fail("الرابط غير معروف — الصق رابط من متجر Chrome أو Edge أو Firefox (.xpi)");
        }

        try {
            byte[] crxBytes = downloadBytes(downloadUrl, 25 * 1024 * 1024);
            if (crxBytes == null || crxBytes.length < 32) {
                return ConvertResult.fail("تعذر تحميل ملف الإضافة (.crx) — تأكد من الرابط والإنترنت");
            }
            return convertCrxBytesToGeckoDir(ctx, crxBytes, extId, srcType);
        } catch (Throwable t) {
            return ConvertResult.fail("خطأ أثناء تحويل الإضافة: " + (t.getMessage() != null ? t.getMessage() : "فشل الاتصال"));
        }
    }

    /** Strips CRX2/CRX3 header, unpacks ZIP, patches manifest.json for GeckoView compatibility. */
    public static ConvertResult convertCrxBytesToGeckoDir(Context ctx, byte[] crxBytes, String extId, String srcType) throws Exception {
        int zipOffset = findZipHeaderOffset(crxBytes);
        if (zipOffset < 0) {
            return ConvertResult.fail("الملف ليس حزمة CRX/ZIP صالحة");
        }

        String safeId = (extId != null && !extId.isEmpty()) ? extId : ("crx_" + System.currentTimeMillis());
        File baseDir = new File(ctx.getFilesDir(), "gecko_converted_exts");
        File outDir = new File(baseDir, safeId);
        deleteRecursive(outDir);
        outDir.mkdirs();

        String canonicalBase = outDir.getCanonicalPath() + File.separator;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(crxBytes, zipOffset, crxBytes.length - zipOffset))) {
            ZipEntry entry;
            byte[] buf = new byte[16384];
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName();
                if (name == null || name.isEmpty() || name.contains("..")) continue;
                File target = new File(outDir, name);
                if (!target.getCanonicalPath().startsWith(canonicalBase)) continue;
                if (entry.isDirectory()) {
                    target.mkdirs();
                } else {
                    File parent = target.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(target)) {
                        int r;
                        while ((r = zis.read(buf)) > 0) fos.write(buf, 0, r);
                    }
                }
                zis.closeEntry();
            }
        }

        File manifestFile = new File(outDir, "manifest.json");
        if (!manifestFile.exists()) {
            return ConvertResult.fail("الحزمة لا تحتوي على manifest.json");
        }

        String manifestText = readFileText(manifestFile);
        JSONObject manifest = new JSONObject(manifestText);
        String geckoId = safeId + "@araby.gecko";

        // Patch manifest.json for seamless GeckoView WebExtension execution!
        manifest.remove("key");
        manifest.remove("update_url");
        manifest.remove("minimum_chrome_version");

        JSONObject bss = manifest.optJSONObject("browser_specific_settings");
        if (bss == null) bss = new JSONObject();
        JSONObject gecko = bss.optJSONObject("gecko");
        if (gecko == null) gecko = new JSONObject();
        gecko.put("id", geckoId);
        gecko.put("strict_min_version", "109.0");
        bss.put("gecko", gecko);
        manifest.put("browser_specific_settings", bss);

        // Adapt MV3 service_worker -> Gecko scripts array fallback if scripts not already set
        JSONObject bg = manifest.optJSONObject("background");
        if (bg != null && bg.has("service_worker") && !bg.has("scripts")) {
            String sw = bg.optString("service_worker", "");
            if (!sw.isEmpty()) {
                JSONArray scripts = new JSONArray();
                scripts.put(sw);
                bg.put("scripts", scripts);
                manifest.put("background", bg);
            }
        }

        try (FileOutputStream fos = new FileOutputStream(manifestFile)) {
            fos.write(manifest.toString(2).getBytes(StandardCharsets.UTF_8));
        }

        String extName = manifest.optString("name", safeId);
        if (extName.startsWith("__MSG_")) extName = safeId;
        String extVer = manifest.optString("version", "1.0");
        String dirUri = "file://" + outDir.getAbsolutePath() + "/";
        return ConvertResult.okConverted(geckoId, extName, extVer, dirUri, srcType);
    }

    /** Finds standard ZIP local file header magic `PK\x03\x04` inside a CRX2/CRX3/ZIP byte array. */
    public static int findZipHeaderOffset(byte[] data) {
        if (data == null || data.length < 4) return -1;
        int limit = Math.min(data.length - 4, 65536);
        for (int i = 0; i <= limit; i++) {
            if (data[i] == 0x50 && data[i + 1] == 0x4B && data[i + 2] == 0x03 && data[i + 3] == 0x04) {
                return i;
            }
        }
        return -1;
    }

    private static byte[] downloadBytes(String rawUrl, int maxBytes) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(rawUrl).openConnection();
            conn.setConnectTimeout(12_000);
            conn.setReadTimeout(20_000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            try (InputStream is = conn.getInputStream()) {
                int r;
                while ((r = is.read(buf)) > 0 && baos.size() < maxBytes) baos.write(buf, 0, r);
            }
            return baos.toByteArray();
        } finally {
            if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
        }
    }

    private static String readFileText(File f) throws Exception {
        byte[] b = new byte[(int) Math.min(2_000_000L, f.length())];
        try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
            int n = fis.read(b);
            return new String(b, 0, Math.max(0, n), StandardCharsets.UTF_8);
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        f.delete();
    }
}
