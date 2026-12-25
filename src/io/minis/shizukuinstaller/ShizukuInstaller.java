package io.minis.shizukuinstaller;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuRemoteProcess;

/**
 * 通过 Shizuku.newProcess 以 shell 身份运行 pm install-create / install-write / install-commit。
 * 大文件通过 stdin 管道直接流进 pm，不需要先解压到公共目录。
 */
public class ShizukuInstaller {

    public interface Callback {
        void onLog(String line);
        void onProgress(double fraction, String stage);
    }

    private interface ProgressPipe {
        void onBytes(long written);
    }

    public static class Result {
        public boolean ok;
        public String message;
        public String raw = "";
        public long sessionId = -1;
    }

    private static class ProcOut {
        int code;
        String out = "";
        String err = "";

        String all() {
            String o = out == null ? "" : out.trim();
            String e = err == null ? "" : err.trim();
            if (o.isEmpty()) return e;
            if (e.isEmpty()) return o;
            return o + "\n" + e;
        }
    }

    private static final Pattern SESSION_PATTERN = Pattern.compile("\\[(\\d+)\\]");

    public static Result install(Context ctx, File archive, Plan plan, boolean replace, boolean allowDowngrade, Callback cb) {
        Result r = new Result();
        long sid = -1;
        try {
            if (!Shizuku.pingBinder()) {
                r.message = "Shizuku 服务未运行";
                return r;
            }
            if (Shizuku.checkSelfPermission() != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                r.message = "尚未获得 Shizuku 授权";
                return r;
            }
            if (plan == null || plan.splits.isEmpty()) {
                r.message = "没有可安装的 APK";
                return r;
            }

            long totalSize = plan.totalSize();
            int userId;
            try {
                userId = android.os.Process.myUid() / 100000;
            } catch (Throwable t) {
                userId = 0;
            }

            // 1. 创建安装会话
            StringBuilder cmd = new StringBuilder("pm install-create --user ").append(userId);
            if (replace) cmd.append(" -r");
            if (allowDowngrade) cmd.append(" -d");
            if (totalSize > 0) cmd.append(" -S ").append(totalSize);
            cb.onLog("$ " + cmd);
            ProcOut create = run(new String[]{"sh", "-c", cmd.toString()}, 120000);
            String createOut = create.all();
            if (!createOut.isEmpty()) cb.onLog(trimForLog(createOut));
            long sessionId = parseSessionId(createOut);
            if (sessionId < 0) {
                r.message = "创建安装会话失败：" + cleanPmError(createOut);
                r.raw = createOut;
                return r;
            }
            sid = sessionId;
            r.sessionId = sessionId;
            cb.onLog("会话 " + sessionId + " · " + plan.splits.size() + " 个组件 · 共 " + humanSize(totalSize));
            cb.onProgress(0.04, "创建安装会话");

            // 2. 逐个写入 split
            ZipFile zip = null;
            try {
                boolean needZip = false;
                for (Plan.Split s : plan.splits) {
                    if (s.entry != null) { needZip = true; break; }
                }
                if (needZip) zip = new ZipFile(archive);

                long doneBytes = 0;
                for (int i = 0; i < plan.splits.size(); i++) {
                    final Plan.Split s = plan.splits.get(i);
                    final int idx = i;
                    final long baseDone = doneBytes;
                    final long total = Math.max(1, totalSize);
                    final String label = s.label == null ? s.name : s.label;
                    long sz = s.size;

                    cb.onLog("→ 写入 " + label + "（" + humanSize(sz) + "）");
                    cb.onProgress(0.05 + 0.80 * (baseDone / (double) total),
                            "写入 " + label + " (" + (i + 1) + "/" + plan.splits.size() + ")");

                    ProcOut w;
                    if (s.remotePath != null) {
                        // 远程路径（GamesToday 解包目录）：由 shell 自己 cat | pm，数据不经过本 App
                        String wcmd = "cat " + shellQuote(s.remotePath)
                                + " | pm install-write -S " + sz + " " + sid + " " + shellQuote(s.name) + " -";
                        w = run(new String[]{"sh", "-c", wcmd}, 600000);
                    } else {
                        InputStream rawIn;
                        if (s.filePath != null) {
                            rawIn = new FileInputStream(s.filePath);
                        } else {
                            ZipEntry ze = zip.getEntry(s.entry);
                            if (ze == null) {
                                r.message = "压缩包中找不到 " + s.entry;
                                abandon(sid, cb);
                                sid = -1;
                                return r;
                            }
                            if (sz <= 0) {
                                sz = ze.getSize();
                                if (sz <= 0) { sz = countStream(zip.getInputStream(ze)); }
                            }
                            rawIn = zip.getInputStream(ze);
                        }
                        BufferedInputStream in = new BufferedInputStream(rawIn, 256 * 1024);
                        try {
                            String wcmd = "pm install-write -S " + sz + " " + sid + " " + shellQuote(s.name) + " -";
                            w = streamToCommand(wcmd, in, sz, new ProgressPipe() {
                                @Override
                                public void onBytes(long written) {
                                    double f = 0.05 + 0.80 * ((baseDone + written) / (double) total);
                                    cb.onProgress(f, "写入 " + label + " (" + (idx + 1) + "/" + plan.splits.size() + ")");
                                }
                            }, 600000);
                        } finally {
                            try { in.close(); } catch (Throwable ignore) { }
                        }
                    }
                    String wout = w.all();
                    String wlow = wout.toLowerCase(Locale.ROOT);
                    if (w.code != 0 || !wlow.contains("success")) {
                        cb.onLog(trimForLog(wout));
                        r.message = "写入 " + label + " 失败：" + cleanPmError(wout);
                        r.raw = wout;
                        abandon(sid, cb);
                        sid = -1;
                        return r;
                    }
                    doneBytes += sz;
                    cb.onLog("✓ " + label + " 已写入");
                    cb.onProgress(0.05 + 0.80 * (doneBytes / (double) total),
                            "已写入 " + (i + 1) + "/" + plan.splits.size());
                }
            } finally {
                if (zip != null) try { zip.close(); } catch (Throwable ignore) { }
            }

            // 3. 提交
            cb.onProgress(0.88, "提交安装（系统正在校验与优化）…");
            cb.onLog("$ pm install-commit " + sid);
            ProcOut commit = run(new String[]{"sh", "-c", "pm install-commit " + sid}, 900000);
            String cout = commit.all();
            if (!cout.isEmpty()) cb.onLog(trimForLog(cout));
            String clow = cout.toLowerCase(Locale.ROOT);
            // Android 17 的 pm install-commit 在 dexopt 有警告时会输出 "Completed with warning(s)"
            // （退出码 0，包其实已经装上）；不能因为不含 "success" 就当失败。只认 Failure / 非零退出码为失败。
            boolean commitOk = commit.code == 0 && !cout.contains("Failure")
                    && (clow.contains("success") || clow.contains("completed with warning"));
            if (!commitOk) {
                r.message = "安装失败：" + cleanPmError(cout);
                r.raw = cout;
                // commit 失败后系统已结束该会话，再 abandon 会报 SecurityException，不必再调
                sid = -1;
                return r;
            }
            if (!clow.contains("success")) {
                cb.onLog("✓ commit 带 dexopt 警告但包已安装成功");
            }

            sid = -1;
            r.ok = true;
            r.message = "安装成功";
            cb.onProgress(1.0, "安装完成");
            return r;
        } catch (Throwable t) {
            r.message = "安装出错：" + t;
            if (sid >= 0) abandon(sid, cb);
            return r;
        }
    }

    // ------------------------------------------------------------ OBB 部署

    public static void deployExpansions(File archive, Plan plan, Callback cb) {
        if (plan == null || plan.expansions.isEmpty()) return;
        if (plan.isRemote()) {
            String rp = plan.splits.get(0).remotePath;
            int slash = rp.lastIndexOf('/');
            String baseDir = slash > 0 ? rp.substring(0, slash) : rp;
            for (String f : plan.expansions) {
                String src = baseDir + "/" + f;
                String dest = expansionDest(f, plan.packageName);
                String dir = dest.substring(0, Math.max(0, dest.lastIndexOf('/')));
                cb.onLog("写入 OBB：" + dest);
                try {
                    String cmd = "mkdir -p " + shellQuote(dir) + " && cat " + shellQuote(src)
                            + " > " + shellQuote(dest) + " && chmod 644 " + shellQuote(dest);
                    ProcOut o = run(new String[]{"sh", "-c", cmd}, 900000);
                    if (o.code == 0) cb.onLog("✓ OBB 已写入：" + dest);
                    else cb.onLog("⚠ 写入 OBB 失败：" + cleanPmError(o.all()));
                } catch (Throwable t) {
                    cb.onLog("⚠ 写入 OBB 失败：" + t);
                }
            }
            return;
        }
        ZipFile zip = null;
        try {
            zip = new ZipFile(archive);
            for (String f : plan.expansions) {
                ZipEntry ze = zip.getEntry(f);
                String entryName = f;
                if (ze == null) {
                    String want = baseName(f);
                    Enumeration<? extends ZipEntry> en = zip.entries();
                    while (en.hasMoreElements()) {
                        ZipEntry e = en.nextElement();
                        if (!e.isDirectory() && baseName(e.getName()).equals(want)) {
                            ze = e;
                            entryName = e.getName();
                            break;
                        }
                    }
                }
                if (ze == null) {
                    cb.onLog("⚠ OBB 文件不在压缩包里：" + f);
                    continue;
                }
                String dest = expansionDest(entryName, plan.packageName);
                String dir = dest.substring(0, Math.max(0, dest.lastIndexOf('/')));
                long sz = ze.getSize();
                cb.onLog("写入 OBB：" + dest + (sz > 0 ? "（" + humanSize(sz) + "）" : ""));
                String cmd = "mkdir -p " + shellQuote(dir) + " && cat > " + shellQuote(dest)
                        + " && chmod 644 " + shellQuote(dest);
                InputStream in = zip.getInputStream(ze);
                ProcOut o;
                try {
                    o = streamToCommand(cmd, in, sz, null, 900000);
                } finally {
                    try { in.close(); } catch (Throwable ignore) { }
                }
                if (o.code == 0) cb.onLog("✓ OBB 已写入：" + dest);
                else cb.onLog("⚠ 写入 OBB 失败：" + cleanPmError(o.all()));
            }
        } catch (Throwable t) {
            cb.onLog("⚠ 部署 OBB 失败：" + t);
        } finally {
            if (zip != null) try { zip.close(); } catch (Throwable ignore) { }
        }
    }

    private static String expansionDest(String entry, String pkg) {
        String f = entry.replace('\\', '/');
        if (f.startsWith("/sdcard/")) return f;
        if (f.startsWith("Android/") || f.startsWith("android/")) return "/sdcard/" + f;
        if (f.indexOf('/') >= 0) return "/sdcard/" + f;
        if (pkg != null && !pkg.isEmpty()) return "/sdcard/Android/obb/" + pkg + "/" + f;
        return "/sdcard/" + f;
    }

    // ------------------------------------------------------------ 进程与输出

    private static ProcOut run(String[] cmd, long timeoutMs) throws Exception {
        Process p = Shizuku.newProcess(cmd, null, null);
        final StringBuilder out = new StringBuilder();
        final StringBuilder err = new StringBuilder();
        Thread tOut = drain(p.getInputStream(), out);
        Thread tErr = drain(p.getErrorStream(), err);
        tOut.start();
        tErr.start();
        try { p.getOutputStream().close(); } catch (Throwable ignore) { }
        int code = waitForProcess(p, timeoutMs);
        joinQuietly(tOut, 1500);
        joinQuietly(tErr, 1500);
        ProcOut o = new ProcOut();
        o.code = code;
        o.out = out.toString().trim();
        o.err = err.toString().trim();
        return o;
    }

    /** 运行一个命令，并把 in 的字节通过 stdin 管道送入该进程。 */
    private static ProcOut streamToCommand(String cmd, InputStream in, long expectedSize,
                                           ProgressPipe pipe, long timeoutMs) throws Exception {
        Process p = Shizuku.newProcess(new String[]{"sh", "-c", cmd}, null, null);
        final StringBuilder out = new StringBuilder();
        final StringBuilder err = new StringBuilder();
        Thread tOut = drain(p.getInputStream(), out);
        Thread tErr = drain(p.getErrorStream(), err);
        tOut.start();
        tErr.start();
        try {
            OutputStream os = p.getOutputStream();
            byte[] buf = new byte[128 * 1024];
            long written = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
                written += n;
                if (pipe != null) pipe.onBytes(written);
            }
            os.flush();
            os.close();
        } catch (IOException ioe) {
            // 进程可能提前退出（会话失效等），后面的输出会给出原因
        }
        int code = waitForProcess(p, timeoutMs);
        joinQuietly(tOut, 1500);
        joinQuietly(tErr, 1500);
        ProcOut o = new ProcOut();
        o.code = code;
        o.out = out.toString().trim();
        o.err = err.toString().trim();
        return o;
    }

    private static int waitForProcess(Process p, long timeoutMs) throws InterruptedException {
        if (p instanceof ShizukuRemoteProcess) {
            ShizukuRemoteProcess sp = (ShizukuRemoteProcess) p;
            boolean done = sp.waitForTimeout(timeoutMs, TimeUnit.MILLISECONDS);
            if (!done) {
                try { sp.destroy(); } catch (Throwable ignore) { }
                return -998; // 超时
            }
            try { return sp.exitValue(); } catch (Throwable t) { return -997; }
        }
        return p.waitFor();
    }

    private static Thread drain(final InputStream in, final StringBuilder sb) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] b = new byte[4096];
                    int n;
                    while ((n = in.read(b)) > 0) {
                        if (sb.length() < 16000) {
                            sb.append(new String(b, 0, n, "UTF-8"));
                        }
                    }
                } catch (Throwable ignore) { }
            }
        });
        t.setDaemon(true);
        return t;
    }

    private static void joinQuietly(Thread t, long ms) {
        try { t.join(ms); } catch (Throwable ignore) { }
    }

    private static long parseSessionId(String out) {
        if (out == null) return -1;
        Matcher m = SESSION_PATTERN.matcher(out);
        if (m.find()) {
            try { return Long.parseLong(m.group(1)); } catch (Throwable ignore) { }
        }
        return -1;
    }

    private static void abandon(long sid, Callback cb) {
        try {
            ProcOut o = run(new String[]{"sh", "-c", "pm install-abandon " + sid}, 30000);
            String text = o.all();
            if (o.code == 0) {
                if (cb != null) cb.onLog("已取消会话 " + sid);
            } else if (text.contains("SecurityException") || text.contains("no access")) {
                if (cb != null) cb.onLog("会话 " + sid + " 已结束");
            } else if (cb != null && !text.isEmpty()) {
                cb.onLog("取消会话失败：" + cleanPmError(text));
            }
        } catch (Throwable ignore) { }
    }

    // ------------------------------------------------------------ 远程文件（GamesToday 解包目录）

    /** 通过 Shizuku shell 探测 / 读取远程文件（本 App 自己无权访问 /sdcard/Android/obb/其它包/）。 */
    public static class ShellProbe implements ArchiveParser.RemoteProbe {
        @Override
        public boolean exists(String absPath) {
            try {
                ProcOut o = run(new String[]{"sh", "-c", "test -f " + shellQuote(absPath) + " && echo 1"}, 15000);
                return o.all().contains("1");
            } catch (Throwable t) {
                return false;
            }
        }

        @Override
        public long size(String absPath) throws Exception {
            ProcOut o = run(new String[]{"sh", "-c", "stat -c %s " + shellQuote(absPath)}, 15000);
            if (o.code != 0) throw new Exception(o.all());
            String s = o.out.trim();
            int nl = s.indexOf('\n');
            if (nl > 0) s = s.substring(0, nl);
            return Long.parseLong(s.trim());
        }

        @Override
        public String readText(String absPath) throws Exception {
            ProcOut o = run(new String[]{"sh", "-c", "cat " + shellQuote(absPath)}, 30000);
            if (o.code != 0) throw new Exception(o.all());
            return o.out;
        }

        @Override
        public byte[] readBytes(String absPath) throws Exception {
            return runShellBytes("cat " + shellQuote(absPath));
        }
    }

    public static byte[] runShellBytes(String cmd) throws Exception {
        Process p = Shizuku.newProcess(new String[]{"sh", "-c", cmd}, null, null);
        final StringBuilder err = new StringBuilder();
        Thread tErr = drain(p.getErrorStream(), err);
        tErr.start();
        try { p.getOutputStream().close(); } catch (Throwable ignore) { }
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        InputStream in = p.getInputStream();
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            bo.write(buf, 0, n);
            if (bo.size() > 4 * 1024 * 1024) break; // 只用于图标等小文件
        }
        int code = waitForProcess(p, 60000);
        joinQuietly(tErr, 1000);
        if (code != 0) throw new Exception("命令失败(" + code + ")：" + err.toString().trim());
        return bo.toByteArray();
    }

    // ------------------------------------------------------------ 文本工具

    public static String humanSize(long bytes) {
        if (bytes <= 0) return "未知大小";
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    private static String trimForLog(String s) {
        if (s == null) return "";
        String t = s.replace('\r', '\n').trim();
        if (t.length() > 1200) t = t.substring(0, 1200) + " …";
        return t;
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String baseName(String path) {
        if (path == null) return "";
        int i = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return i >= 0 ? path.substring(i + 1) : path;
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

    public static String cleanPmError(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "未知错误";
        String s = raw.replace('\r', '\n');
        String code = null;
        String detail = null;
        int i = s.indexOf("Failure [");
        if (i >= 0) {
            int start = i + 9;
            int end = s.indexOf(']', start);
            String inside = end > start ? s.substring(start, end) : s.substring(start);
            int colon = inside.indexOf(':');
            code = (colon > 0 ? inside.substring(0, colon) : inside).trim();
            if (colon > 0) detail = inside.substring(colon + 1).trim();
            if (code.isEmpty()) code = null;
        }
        if (code == null) {
            for (String tok : s.split("[^A-Z_]+")) {
                if (tok.startsWith("INSTALL_") || tok.startsWith("DELETE_")) {
                    code = tok;
                    break;
                }
            }
        }
        if (code != null) {
            String hint = codeHint(code);
            StringBuilder sb = new StringBuilder(code);
            if (hint != null) sb.append("（").append(hint).append("）");
            if (detail != null && !detail.isEmpty()) {
                if (detail.length() > 140) detail = detail.substring(0, 140) + "…";
                sb.append("：").append(detail);
            }
            return sb.toString();
        }
        String[] lines = s.split("\n");
        String last = "";
        for (String l : lines) {
            if (!l.trim().isEmpty()) last = l.trim();
        }
        return last.isEmpty() ? "未知错误" : last;
    }

    private static String codeHint(String code) {
        if (code.contains("UPDATE_INCOMPATIBLE") || code.contains("INCONSISTENT_CERTIFICATES")
                || code.contains("SIGNATURE")) {
            return "已安装版本的签名不一致，需要先卸载旧版";
        }
        if (code.contains("VERSION_DOWNGRADE")) return "版本降级，请勾选「允许降级」";
        if (code.contains("INSUFFICIENT_STORAGE")) return "存储空间不足";
        if (code.contains("NO_MATCHING_ABIS")) return "安装包不包含这台设备的 CPU 架构";
        if (code.contains("MISSING_SPLIT")) return "缺少必要的 split 组件，请确认文件完整";
        if (code.contains("USER_RESTRICTED") || code.contains("ABORTED")) {
            return "安装被取消或未确认：系统弹出安装确认时请点允许（锁屏状态会直接拒绝）；"
                    + "若没弹窗，可在开发者选项开启「USB 安装」或关闭安装优化";
        }
        if (code.contains("INVALID_APK") || code.contains("PARSE_FAILED")) return "APK 文件损坏或格式不正确";
        if (code.contains("CONFLICTING_PROVIDER")) return "与已安装应用的 ContentProvider 冲突";
        if (code.contains("DUPLICATE_PERMISSION")) return "与已安装应用存在重复权限声明";
        if (code.contains("TEST_ONLY")) return "这是 testOnly 调试包，不能直接安装";
        if (code.contains("INTERNAL_ERROR")) return "系统安装服务内部错误，可重试";
        return null;
    }
}
