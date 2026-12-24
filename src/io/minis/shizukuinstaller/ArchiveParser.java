package io.minis.shizukuinstaller;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 解析 APK / APKS / XAPK / 普通 ZIP，生成安装计划。
 * 拆分策略参考 InstallerX：APKS/XAPK 里所有 split 都写入同一个安装会话（base 放最前），
 * 由系统 PackageManager 在 commit 时自行选择设备匹配的配置。
 */
public class ArchiveParser {

    public static Plan buildPlan(Context ctx, File archive, String displayName) throws Exception {
        String lower = displayName == null ? "" : displayName.toLowerCase(Locale.ROOT);
        Plan plan = new Plan();
        plan.fileName = displayName;
        plan.fileSize = archive.length();

        ZipFile zip;
        try {
            zip = new ZipFile(archive);
        } catch (IOException e) {
            throw new Exception("不是有效的 APK / APKS / XAPK 文件");
        }
        try {
            // 单个 APK：根目录有 AndroidManifest.xml，且没有 APKS/XAPK 标记
            ZipEntry rootManifest = zip.getEntry("AndroidManifest.xml");
            if (rootManifest != null && zip.getEntry("toc.pb") == null && zip.getEntry("manifest.json") == null) {
                return planSingleApk(ctx, archive, plan);
            }

            List<ZipEntry> allApks = new ArrayList<>();
            ZipEntry xapkManifestEntry = null;
            ZipEntry tocEntry = null;
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String n = e.getName();
                if (n.equals("manifest.json")) xapkManifestEntry = e;
                else if (n.equals("toc.pb")) tocEntry = e;
                else if (n.toLowerCase(Locale.ROOT).endsWith(".apk")) allApks.add(e);
            }

            // ---------- XAPK ----------
            JSONObject xm = null;
            if (xapkManifestEntry != null) {
                try {
                    JSONObject j = new JSONObject(readText(zip, xapkManifestEntry));
                    if (j.has("split_apks") || j.has("package_name")) xm = j;
                } catch (Throwable ignore) { }
            }
            if (xm != null) {
                return planXapk(ctx, zip, xm, allApks, plan);
            }

            // ---------- APKS ----------
            if (tocEntry != null || lower.endsWith(".apks")) {
                plan.type = Plan.TYPE_APKS;
                plan.typeLabel = "APKS";
                selectApks(zip, allApks, plan);
                if (plan.splits.isEmpty()) throw new Exception("APKS 里没有找到可安装的 APK");
                sortBaseFirst(plan);
                ZipEntry base = findBaseEntry(zip, plan);
                if (base != null) peekIntoPlan(ctx, zip, base, plan);
                finishName(plan);
                return plan;
            }

            // ---------- 普通 ZIP ----------
            plan.type = Plan.TYPE_ZIP;
            plan.typeLabel = "ZIP";
            if (allApks.isEmpty()) throw new Exception("压缩包里没有 APK 文件（这不是 APK / APKS / XAPK 安装包）");
            for (ZipEntry ze : allApks) addSplit(zip, plan, ze, null);
            sortBaseFirst(plan);
            ZipEntry base = findBaseEntry(zip, plan);
            if (base != null) peekIntoPlan(ctx, zip, base, plan);
            plan.notes.add("普通 ZIP：安装包内全部 " + plan.splits.size() + " 个 APK");
            finishName(plan);
            return plan;
        } finally {
            try { zip.close(); } catch (Throwable ignore) { }
        }
    }

    // ------------------------------------------------------------------ APK

    private static Plan planSingleApk(Context ctx, File archive, Plan plan) {
        plan.type = Plan.TYPE_APK;
        plan.typeLabel = "APK";
        Plan.Split s = new Plan.Split();
        s.filePath = archive.getAbsolutePath();
        s.name = "base.apk";
        s.label = "base";
        s.size = archive.length();
        plan.splits.add(s);
        peekApk(ctx, archive, plan);
        finishName(plan);
        return plan;
    }

    // ------------------------------------------------------------------ XAPK

    private static Plan planXapk(Context ctx, ZipFile zip, JSONObject xm, List<ZipEntry> allApks, Plan plan) throws Exception {
        plan.type = Plan.TYPE_XAPK;
        plan.typeLabel = "XAPK";
        plan.appName = optString(xm, "name");
        plan.packageName = optString(xm, "package_name");
        plan.versionName = optString(xm, "version_name");
        plan.versionCode = parseLong(optString(xm, "version_code"), -1);

        String iconEntry = optString(xm, "icon");
        if (iconEntry != null) {
            ZipEntry ie = zip.getEntry(iconEntry);
            if (ie != null) {
                try {
                    plan.iconBitmap = android.graphics.BitmapFactory.decodeStream(zip.getInputStream(ie));
                } catch (Throwable ignore) { }
            }
        }

        Set<String> seen = new HashSet<>();
        JSONArray arr = xm.optJSONArray("split_apks");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String file = optString(o, "file");
                if (file == null) continue;
                ZipEntry ze = zip.getEntry(file);
                if (ze == null) ze = findEntryByBaseName(allApks, file);
                if (ze == null) {
                    plan.notes.add("XAPK 中缺少条目：" + file);
                    continue;
                }
                if (!ze.getName().toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
                if (!seen.add(ze.getName())) continue;
                String id = optString(o, "id");
                addSplit(zip, plan, ze, id);
            }
        }
        if (plan.splits.isEmpty()) {
            // manifest 没有 split_apks 或条目对不上时，回退到根目录所有 APK
            for (ZipEntry ze : allApks) {
                if (ze.getName().indexOf('/') >= 0) continue;
                if (!seen.add(ze.getName())) continue;
                addSplit(zip, plan, ze, null);
            }
        }
        if (plan.splits.isEmpty()) throw new Exception("XAPK 里没有找到可安装的 APK");
        sortBaseFirst(plan);

        JSONArray ex = xm.optJSONArray("expansions");
        if (ex != null) {
            for (int i = 0; i < ex.length(); i++) {
                Object o = ex.opt(i);
                String f = null;
                if (o instanceof JSONObject) f = optString((JSONObject) o, "file");
                else if (o instanceof String) f = (String) o;
                if (f != null) plan.expansions.add(f);
            }
        }

        if (plan.packageName == null || plan.versionName == null) {
            ZipEntry base = findBaseEntry(zip, plan);
            if (base != null) peekIntoPlan(ctx, zip, base, plan);
        }
        finishName(plan);
        return plan;
    }

    // ------------------------------------------------------------------ GamesToday 解包目录

    /** 由 Shizuku shell 提供的远程文件探测 / 读取能力。 */
    public interface RemoteProbe {
        boolean exists(String absPath);
        long size(String absPath) throws Exception;
        String readText(String absPath) throws Exception;
        byte[] readBytes(String absPath) throws Exception;
    }

    /**
     * GamesToday（com.hotplaygames.gt）把 XAPK 解包到
     * /sdcard/Android/obb/com.hotplaygames.gt/xapk/&lt;包名&gt;/，但「打开」时传的是不存在的 &lt;包名&gt;.zip。
     * 这里直接从它的解包目录构建安装计划。
     */
    public static Plan buildGamesTodayPlan(String packageName, String dir, RemoteProbe probe) throws Exception {
        String json = probe.readText(dir + "/manifest.json");
        JSONObject xm = new JSONObject(json);
        Plan plan = new Plan();
        plan.type = Plan.TYPE_XAPK;
        plan.typeLabel = "XAPK";
        plan.fileName = packageName + ".xapk";
        plan.appName = optString(xm, "name");
        plan.packageName = optString(xm, "package_name");
        if (isBlank(plan.packageName)) plan.packageName = packageName;
        plan.versionName = optString(xm, "version_name");
        plan.versionCode = parseLong(optString(xm, "version_code"), -1);

        String iconEntry = optString(xm, "icon");
        if (iconEntry != null) {
            try {
                byte[] b = probe.readBytes(dir + "/" + iconEntry);
                plan.iconBitmap = android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length);
            } catch (Throwable ignore) { }
        }

        JSONArray arr = xm.optJSONArray("split_apks");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String file = optString(o, "file");
                if (file == null) continue;
                if (!file.toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
                String p = dir + "/" + file;
                if (!probe.exists(p)) {
                    plan.notes.add("GamesToday 目录中缺少：" + file);
                    continue;
                }
                Plan.Split s = new Plan.Split();
                s.remotePath = p;
                s.name = uniqueName(plan, sanitizeName(file));
                String id = optString(o, "id");
                s.label = id != null ? id : baseLabel(file);
                s.size = probe.size(p);
                plan.splits.add(s);
            }
        }
        if (plan.splits.isEmpty()) throw new Exception("GamesToday 下载目录里没有可安装的 APK");
        sortBaseFirst(plan);

        JSONArray ex = xm.optJSONArray("expansions");
        if (ex != null) {
            for (int i = 0; i < ex.length(); i++) {
                Object o = ex.opt(i);
                String f = null;
                if (o instanceof JSONObject) f = optString((JSONObject) o, "file");
                else if (o instanceof String) f = (String) o;
                if (f != null) plan.expansions.add(f);
            }
        }
        plan.fileSize = plan.totalSize();
        plan.notes.add("GamesToday 下载目录（XAPK 已解包）");
        finishName(plan);
        return plan;
    }

    // ------------------------------------------------------------------ APKS

    private static void selectApks(ZipFile zip, List<ZipEntry> allApks, Plan plan) {
        ZipEntry universal = null;
        List<ZipEntry> splits = new ArrayList<>();
        List<ZipEntry> standalone = new ArrayList<>();
        for (ZipEntry ze : allApks) {
            String n = ze.getName();
            String ln = n.toLowerCase(Locale.ROOT);
            String base = baseName(n).toLowerCase(Locale.ROOT);
            if (base.equals("universal.apk")) {
                if (universal == null) universal = ze;
            } else if (ln.startsWith("standalone/") || ln.contains("/standalone/")) {
                standalone.add(ze);
            } else if (ln.startsWith("system/") || ln.startsWith("apex/") || ln.startsWith("instant/")) {
                // 不安装 system / instant 专用包
            } else if (base.startsWith("base-master_")) {
                // 重复的 base-master_2.apk 之类，跳过
            } else {
                splits.add(ze);
            }
        }
        if (universal != null) {
            addSplit(zip, plan, universal, "universal");
            plan.notes.add("APKS 含 universal.apk，只安装这一个通用包");
            return;
        }
        if (!splits.isEmpty()) {
            for (ZipEntry ze : splits) addSplit(zip, plan, ze, null);
            return;
        }
        if (!standalone.isEmpty()) {
            String abi = primaryAbi();
            ZipEntry pick = null;
            for (ZipEntry ze : standalone) {
                if (baseName(ze.getName()).toLowerCase(Locale.ROOT).contains(abi)) { pick = ze; break; }
            }
            if (pick == null) pick = standalone.get(0);
            addSplit(zip, plan, pick, "standalone");
            plan.notes.add("APKS 只有 standalone 包，已选择 " + baseName(pick.getName()));
        }
    }

    // ------------------------------------------------------------------ 公共工具

    private static void addSplit(ZipFile zip, Plan plan, ZipEntry ze, String labelOverride) {
        Plan.Split s = new Plan.Split();
        s.entry = ze.getName();
        s.name = uniqueName(plan, sanitizeName(ze.getName()));
        s.label = (labelOverride != null && !labelOverride.isEmpty()) ? labelOverride : baseLabel(ze.getName());
        long sz = ze.getSize();
        if (sz < 0) {
            try { sz = countStream(zip.getInputStream(ze)); } catch (Throwable ignore) { sz = 0; }
        }
        s.size = sz;
        plan.splits.add(s);
    }

    private static void sortBaseFirst(Plan plan) {
        int idx = -1;
        for (int i = 0; i < plan.splits.size(); i++) {
            Plan.Split s = plan.splits.get(i);
            String b;
            if (s.entry != null) b = baseName(s.entry).toLowerCase(Locale.ROOT);
            else if (s.remotePath != null) b = baseName(s.remotePath).toLowerCase(Locale.ROOT);
            else b = "";
            if ("base".equalsIgnoreCase(s.label) || "base.apk".equalsIgnoreCase(s.label)
                    || b.equals("base.apk") || b.equals("base-master.apk")) {
                idx = i;
                break;
            }
        }
        if (idx > 0) plan.splits.add(0, plan.splits.remove(idx));
    }

    private static ZipEntry findBaseEntry(ZipFile zip, Plan plan) {
        for (Plan.Split s : plan.splits) {
            if ("base".equalsIgnoreCase(s.label) && s.entry != null) return zip.getEntry(s.entry);
        }
        for (Plan.Split s : plan.splits) {
            if (s.entry == null) continue;
            String b = baseName(s.entry).toLowerCase(Locale.ROOT);
            if (b.equals("base.apk") || b.equals("base-master.apk")) return zip.getEntry(s.entry);
        }
        Plan.Split first = plan.splits.get(0);
        return first.entry != null ? zip.getEntry(first.entry) : null;
    }

    private static ZipEntry findEntryByBaseName(List<ZipEntry> all, String file) {
        String want = baseName(file);
        for (ZipEntry ze : all) {
            if (baseName(ze.getName()).equals(want)) return ze;
        }
        return null;
    }

    private static void peekIntoPlan(Context ctx, ZipFile zip, ZipEntry base, Plan plan) {
        File tmp = new File(ctx.getCacheDir(), "peek-" + System.nanoTime() + ".apk");
        InputStream in = null;
        FileOutputStream out = null;
        try {
            in = zip.getInputStream(base);
            out = new FileOutputStream(tmp);
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            out.close();
            out = null;
            in.close();
            in = null;
            peekApk(ctx, tmp, plan);
        } catch (Throwable ignore) {
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignore) { }
            if (out != null) try { out.close(); } catch (Throwable ignore) { }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    private static void peekApk(Context ctx, File apk, Plan plan) {
        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo pi = pm.getPackageArchiveInfo(apk.getAbsolutePath(), 0);
            if (pi == null) return;
            if (isBlank(plan.packageName)) plan.packageName = pi.packageName;
            if (isBlank(plan.versionName)) plan.versionName = pi.versionName;
            if (plan.versionCode < 0) plan.versionCode = pi.getLongVersionCode();
            ApplicationInfo ai = pi.applicationInfo;
            if (ai == null) return;

            Resources res = null;
            try { res = pm.getResourcesForApplication(ai); } catch (Throwable ignore) { }

            if (isBlank(plan.appName)) {
                CharSequence l = null;
                try { l = ai.loadLabel(pm); } catch (Throwable ignore) { }
                String label = l == null ? null : l.toString();
                if ((label == null || label.equals(pi.packageName)) && res != null && ai.labelRes != 0) {
                    try { label = res.getString(ai.labelRes); } catch (Throwable ignore) { }
                }
                if (!isBlank(label)) plan.appName = label;
            }

            if (plan.iconBitmap == null) {
                try {
                    Drawable d = null;
                    if (res != null && ai.icon != 0) {
                        try { d = res.getDrawable(ai.icon, null); } catch (Throwable ignore) { }
                    }
                    if (d == null) d = ai.loadIcon(pm);
                    if (d != null) plan.iconBitmap = drawableToBitmap(d, 144);
                } catch (Throwable ignore) { }
            }
        } catch (Throwable ignore) { }
    }

    private static Bitmap drawableToBitmap(Drawable d, int size) {
        try {
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            d.setBounds(0, 0, size, size);
            d.draw(c);
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void finishName(Plan plan) {
        if (isBlank(plan.appName)) {
            plan.appName = !isBlank(plan.packageName) ? plan.packageName : stripExt(plan.fileName);
        }
        if (plan.versionName == null) plan.versionName = "";
    }

    private static String primaryAbi() {
        try {
            if (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) {
                return Build.SUPPORTED_ABIS[0].toLowerCase(Locale.ROOT).replace('-', '_');
            }
        } catch (Throwable ignore) { }
        return "arm64_v8a";
    }

    private static String readText(ZipFile zip, ZipEntry e) throws IOException {
        InputStream in = zip.getInputStream(e);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        } finally {
            try { in.close(); } catch (Throwable ignore) { }
        }
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    private static long countStream(InputStream in) throws IOException {
        try {
            byte[] buf = new byte[64 * 1024];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) total += n;
            return total;
        } finally {
            try { in.close(); } catch (Throwable ignore) { }
        }
    }

    private static String sanitizeName(String entry) {
        String b = baseName(entry);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < b.length(); i++) {
            char c = b.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            sb.append(ok ? c : '_');
        }
        String s = sb.toString();
        if (!s.toLowerCase(Locale.ROOT).endsWith(".apk")) s = s + ".apk";
        return s;
    }

    private static String uniqueName(Plan plan, String base) {
        String cand = base;
        int n = 2;
        while (true) {
            boolean exists = false;
            for (Plan.Split s : plan.splits) {
                if (cand.equals(s.name)) { exists = true; break; }
            }
            if (!exists) return cand;
            int dot = base.lastIndexOf('.');
            String stem = dot > 0 ? base.substring(0, dot) : base;
            String ext = dot > 0 ? base.substring(dot) : "";
            cand = stem + "-" + (n++) + ext;
        }
    }

    private static String baseName(String path) {
        if (path == null) return "";
        int i = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return i >= 0 ? path.substring(i + 1) : path;
    }

    private static String baseLabel(String entry) {
        String b = baseName(entry);
        if (b.toLowerCase(Locale.ROOT).endsWith(".apk")) b = b.substring(0, b.length() - 4);
        return b;
    }

    private static String stripExt(String name) {
        if (name == null) return "未知应用";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String optString(JSONObject o, String key) {
        if (o == null || !o.has(key) || o.isNull(key)) return null;
        String s = o.optString(key, null);
        return s == null || s.isEmpty() ? null : s;
    }

    private static long parseLong(String s, long def) {
        if (s == null) return def;
        try { return Long.parseLong(s.trim()); } catch (Throwable t) { return def; }
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
