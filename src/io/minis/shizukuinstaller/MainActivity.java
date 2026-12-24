package io.minis.shizukuinstaller;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.json.JSONArray;
import org.json.JSONObject;

import rikka.shizuku.Shizuku;

public class MainActivity extends Activity {

    // ---------- 颜色 ----------
    static final int BG = 0xFF0E1116;
    static final int CARD = 0xFF161B22;
    static final int CARD2 = 0xFF1D242E;
    static final int TXT = 0xFFF2F5F8;
    static final int SUBTXT = 0xFFC7D2E0;
    static final int DIM = 0xFF8B98A9;
    static final int ACCENT = 0xFF3B82F6;
    static final int GREEN = 0xFF22C55E;
    static final int YELLOW = 0xFFF59E0B;
    static final int RED = 0xFFEF4444;
    static final int BORDER = 0xFF2B3541;
    static final int WARN = 0xFFF5B84A;

    static final int REQ_PICK = 1001;
    static final int REQ_SHIZUKU_PERM = 1002;

    // ---------- 状态 ----------
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService task = Executors.newSingleThreadExecutor();
    private final ArrayList<String> logLines = new ArrayList<String>();
    private final SimpleDateFormat tsFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private LinearLayout root;
    private View statusDot;
    private TextView statusTitle, statusDetail, statusAction;
    private TextView pickBtn, fileTitle, fileSub;
    private LinearLayout fileInfoBox, progressBox;
    private ImageView appIcon;
    private TextView appNameView, appPkgView, appVerView, appSplitsView, appNoteView;
    private CheckBox cbReplace, cbDowngrade;
    private TextView installBtn, progressText, logView;
    private TextView updateBtn;
    private ProgressBar progressBar;
    private ScrollView logScroll;
    private boolean logPinned = true; // 日志是否自动跟随到底部（用户上滑查看旧日志后暂停）
    private boolean checkingUpdate = false;

    static final String UPDATE_OWNER = "TGYC";
    static final String UPDATE_REPO = "shizuku-installer";

    private boolean loading = false;
    private boolean installing = false;
    private int parseSeq = 0;
    private int shizukuState = -1; // 0 未运行 / 1 未授权 / 2 就绪
    private boolean confirmInstallPending = false; // 外部打开（GamesToday / 文件管理器 / 浏览器）时等用户确认后再安装

    private File currentArchive;
    private Plan currentPlan;
    private String currentLocation;

    private interface CopyProgress {
        void onProgress(long copied, long total);
    }

    // ---------- 生命周期 ----------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);

        buildUi();
        deleteRec(new File(getCacheDir(), "work"));

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener, main);
        Shizuku.addBinderDeadListener(binderDeadListener, main);
        Shizuku.addRequestPermissionResultListener(permListener);

        addLog("Shizuku 安装器已启动");
        refreshShizuku(false);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshShizuku(false);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { Shizuku.removeBinderReceivedListener(binderReceivedListener); } catch (Throwable ignore) { }
        try { Shizuku.removeBinderDeadListener(binderDeadListener); } catch (Throwable ignore) { }
        try { Shizuku.removeRequestPermissionResultListener(permListener); } catch (Throwable ignore) { }
        task.shutdownNow();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            String name = queryDisplayName(uri);
            loadUri(uri, name != null ? name : "file", false, false);
        }
    }

    // ---------- Shizuku ----------

    private final Shizuku.OnBinderReceivedListener binderReceivedListener = new Shizuku.OnBinderReceivedListener() {
        @Override
        public void onBinderReceived() {
            main.post(new Runnable() {
                @Override
                public void run() {
                    refreshShizuku(true);
                }
            });
        }
    };

    private final Shizuku.OnBinderDeadListener binderDeadListener = new Shizuku.OnBinderDeadListener() {
        @Override
        public void onBinderDead() {
            main.post(new Runnable() {
                @Override
                public void run() {
                    shizukuState = 0;
                    addLog("[Shizuku] 服务连接断开");
                    refreshShizuku(false);
                }
            });
        }
    };

    private final Shizuku.OnRequestPermissionResultListener permListener = new Shizuku.OnRequestPermissionResultListener() {
        @Override
        public void onRequestPermissionResult(int requestCode, int grantResult) {
            final boolean granted = grantResult == PackageManager.PERMISSION_GRANTED;
            main.post(new Runnable() {
                @Override
                public void run() {
                    addLog("[Shizuku] 授权结果：" + (granted ? "已允许" : "被拒绝"));
                    refreshShizuku(false);
                }
            });
        }
    };

    private void refreshShizuku(final boolean verbose) {
        int st = 0;
        String detail;
        int version = -1;
        try {
            if (!Shizuku.pingBinder()) {
                st = 0;
                detail = "Shizuku 服务未运行：请先启动 Shizuku（无线调试 / root）";
            } else {
                version = Shizuku.getVersion();
                if (Shizuku.isPreV11()) {
                    st = 0;
                    detail = "Shizuku 版本过旧（v" + version + "），需要 v11 以上";
                } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    st = 2;
                    detail = "Shizuku v" + version + " · 已授权 · 可静默安装";
                } else {
                    st = 1;
                    detail = "Shizuku v" + version + " · 尚未授权，点右侧「授权」";
                }
            }
        } catch (Throwable t) {
            st = 0;
            detail = "检测 Shizuku 失败：" + t;
        }
        shizukuState = st;
        if (statusDot != null) {
            statusDot.setBackground(oval(st == 2 ? GREEN : st == 1 ? YELLOW : RED));
            statusTitle.setText(st == 2 ? "Shizuku 已就绪" : st == 1 ? "Shizuku 已连接" : "Shizuku 未就绪");
            statusDetail.setText(detail);
            statusAction.setText(st == 1 ? "授权" : st == 0 ? "打开 Shizuku" : "刷新");
        }
        updateInstallButton();
        if (verbose) addLog("[Shizuku] " + detail);
    }

    private void onStatusAction() {
        if (shizukuState == 1) {
            requestShizukuPermission();
        } else if (shizukuState == 0) {
            openShizuku();
        } else {
            refreshShizuku(true);
        }
    }

    private void requestShizukuPermission() {
        try {
            addLog("[Shizuku] 申请授权…");
            Shizuku.requestPermission(REQ_SHIZUKU_PERM);
        } catch (Throwable t) {
            addLog("申请 Shizuku 授权失败：" + t);
            toast("申请授权失败：" + t);
        }
    }

    private void openShizuku() {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage("moe.shizuku.manager");
            if (i != null) {
                startActivity(i);
            } else {
                toast("未找到 Shizuku 应用，请先安装并启动 Shizuku");
            }
        } catch (Throwable t) {
            toast("无法打开 Shizuku：" + t);
        }
    }

    // ---------- 文件选择与读取 ----------

    private void pickFile() {
        if (installing) {
            toast("正在安装，请稍候");
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(Intent.createChooser(i, "选择 APKS / XAPK / APK"), REQ_PICK);
        } catch (Throwable t) {
            toast("无法打开文件选择器：" + t);
        }
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(action) || "android.intent.action.INSTALL_PACKAGE".equals(action)) {
            uri = intent.getData();
        } else if (Intent.ACTION_SEND.equals(action)) {
            try { uri = intent.getParcelableExtra(Intent.EXTRA_STREAM); } catch (Throwable ignore) { }
        }
        if (uri == null) return;
        String name = queryDisplayName(uri);
        if (TextUtils.isEmpty(name)) {
            String last = uri.getLastPathSegment();
            name = TextUtils.isEmpty(last) ? "file" : last;
            int slash = name.lastIndexOf('/');
            if (slash >= 0) name = name.substring(slash + 1);
        }
        String sourceFrom = null;
        try { sourceFrom = intent.getStringExtra("ext_source_from"); } catch (Throwable ignore) { }
        String auth = uri.getAuthority();
        final boolean gamesToday = "com.hotplaygames.gt".equals(sourceFrom)
                || (auth != null && auth.startsWith("com.hotplaygames.gt"));
        addLog("[打开] " + name);
        addLog("URI: " + uri);
        loadUri(uri, name, true, gamesToday);
    }

    private void loadUri(final Uri uri, final String name, boolean auto, final boolean gamesToday) {
        if (installing) {
            toast("正在安装，请稍候");
            return;
        }
        final int seq = ++parseSeq;
        confirmInstallPending = auto;
        loading = true;
        currentArchive = null;
        currentPlan = null;

        fileTitle.setText(name);
        fileSub.setText("正在读取文件…");
        fileInfoBox.setVisibility(View.GONE);
        progressBox.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);
        progressText.setText("读取文件…");
        updateInstallButton();
        currentLocation = describeLocation(uri);
        addLog("读取：" + name);
        addLog("位置：" + currentLocation);

        final long sizeHint = querySize(uri);
        task.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    File dir = new File(getCacheDir(), "work");
                    deleteRec(dir);
                    if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建缓存目录");
                    if (sizeHint > 6L * 1024 * 1024 * 1024) {
                        throw new Exception("文件太大（" + ShizukuInstaller.humanSize(sizeHint)
                                + "），不是 APK / APKS / XAPK 安装包");
                    }
                    if (sizeHint > 0) {
                        long avail = dir.getUsableSpace();
                        if (avail < sizeHint + 32L * 1024 * 1024) {
                            throw new Exception("存储空间不足：需要约 " + ShizukuInstaller.humanSize(sizeHint)
                                    + "，可用 " + ShizukuInstaller.humanSize(avail));
                        }
                    }
                    final File dst = new File(dir, "package" + extOf(name));
                    copyUri(uri, dst, sizeHint, new CopyProgress() {
                        private long lastPost = 0;

                        @Override
                        public void onProgress(long copied, long total) {
                            long now = SystemClock.uptimeMillis();
                            if (now - lastPost < 120 && (total <= 0 || copied < total)) return;
                            lastPost = now;
                            final int pct = total > 0 ? (int) Math.min(100, copied * 100 / total) : -1;
                            final long c = copied;
                            final long t = total;
                            main.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (seq != parseSeq) return;
                                    progressBar.setProgress(pct < 0 ? 0 : pct * 10);
                                    progressText.setText("读取文件  " + ShizukuInstaller.humanSize(c)
                                            + (t > 0 ? " / " + ShizukuInstaller.humanSize(t) + "  " + pct + "%" : ""));
                                }
                            });
                        }
                    });
                    if (seq != parseSeq) return;

                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != parseSeq) return;
                            progressText.setText("解析安装包…");
                        }
                    });

                    final Plan plan = ArchiveParser.buildPlan(MainActivity.this, dst, name);
                    if (seq != parseSeq) return;
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != parseSeq) return;
                            loading = false;
                            currentArchive = dst;
                            currentPlan = plan;
                            progressBox.setVisibility(View.GONE);
                            showPlan(plan);
                            updateInstallButton();
                            maybeConfirmInstall();
                        }
                    });
                } catch (final Throwable t) {
                    String errText = readErrorText(t);
                    Plan remotePlan = null;
                    if (gamesToday) {
                        // GamesToday 的「打开」对解包模式的下载会传一个不存在的 <包名>.zip，
                        // 这里回退到它的解包目录 /sdcard/Android/obb/com.hotplaygames.gt/xapk/<包名>/
                        remotePlan = tryGamesTodayPlan(name);
                        if (remotePlan == null) {
                            errText = "GamesToday 的「打开」传入了不存在的 " + name
                                    + "（它的解包目录里也没找到对应的 XAPK）。可以在 GamesToday 里重新下载或用它自带的安装按钮。";
                        }
                    }
                    final String msg = errText;
                    final Plan rp = remotePlan;
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != parseSeq) return;
                            loading = false;
                            progressBox.setVisibility(View.GONE);
                            if (rp != null) {
                                currentArchive = null;
                                currentPlan = rp;
                                showPlan(rp);
                                updateInstallButton();
                                maybeConfirmInstall();
                                return;
                            }
                            fileSub.setText("读取失败");
                            addLog("✗ " + msg);
                            toast("读取失败：" + msg);
                            updateInstallButton();
                        }
                    });
                }
            }
        });
    }

    private void copyUri(Uri uri, File dst, long total, CopyProgress cb) throws Exception {
        ContentResolver cr = getContentResolver();
        InputStream in = cr.openInputStream(uri);
        if (in == null) throw new Exception("无法打开文件");
        OutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[256 * 1024];
            long copied = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                copied += n;
                if (cb != null) cb.onProgress(copied, total);
            }
            out.flush();
            if (cb != null) cb.onProgress(copied, total);
        } finally {
            try { in.close(); } catch (Throwable ignore) { }
            try { out.close(); } catch (Throwable ignore) { }
        }
    }

    private String queryDisplayName(Uri uri) {
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            String p = uri.getPath();
            int i = p.lastIndexOf('/');
            return i >= 0 ? p.substring(i + 1) : p;
        }
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && !c.isNull(idx)) return c.getString(idx);
            }
        } catch (Throwable ignore) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignore) { }
        }
        String last = uri.getLastPathSegment();
        if (last != null) {
            last = Uri.decode(last);
            int i = last.lastIndexOf('/');
            if (i >= 0) last = last.substring(i + 1);
        }
        return last;
    }

    private long querySize(Uri uri) {
        if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            return new File(uri.getPath()).length();
        }
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Throwable ignore) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignore) { }
        }
        return -1;
    }

    private void showPlan(final Plan p) {
        fileTitle.setText(p.fileName);
        fileSub.setText(p.typeLabel + " · " + ShizukuInstaller.humanSize(p.fileSize)
                + " · " + p.splits.size() + " 个组件");
        fileInfoBox.setVisibility(View.VISIBLE);
        if (p.iconBitmap != null) {
            appIcon.setImageBitmap(p.iconBitmap);
            appIcon.setVisibility(View.VISIBLE);
        } else {
            appIcon.setVisibility(View.GONE);
        }
        appNameView.setText(!TextUtils.isEmpty(p.appName) ? p.appName : "未知应用");
        appPkgView.setText(!TextUtils.isEmpty(p.packageName) ? p.packageName : "包名未知");

        StringBuilder ver = new StringBuilder("版本 ");
        if (!TextUtils.isEmpty(p.versionName)) ver.append(p.versionName);
        if (p.versionCode >= 0) ver.append(" (").append(p.versionCode).append(")");
        if (TextUtils.isEmpty(p.versionName) && p.versionCode < 0) ver.append("未知");
        ver.append(" · ").append(p.typeLabel);
        appVerView.setText(ver.toString());

        StringBuilder sb = new StringBuilder();
        sb.append("安装组件 ").append(p.splits.size()).append(" 个（")
                .append(ShizukuInstaller.humanSize(p.totalSize())).append("）：");
        for (int i = 0; i < p.splits.size(); i++) {
            Plan.Split s = p.splits.get(i);
            sb.append("\n  ").append(i + 1).append(". ").append(s.label)
                    .append("  ").append(ShizukuInstaller.humanSize(s.size));
        }
        appSplitsView.setText(sb.toString());

        StringBuilder notes = new StringBuilder();
        if (!p.expansions.isEmpty()) {
            notes.append("含 ").append(p.expansions.size())
                    .append(" 个 OBB 数据文件，安装成功后自动写入 /sdcard/Android/obb/");
        }
        for (String w : p.notes) {
            if (notes.length() > 0) notes.append("\n");
            notes.append("⚠ ").append(w);
        }
        appNoteView.setText(notes.toString());
        appNoteView.setVisibility(notes.length() > 0 ? View.VISIBLE : View.GONE);

        addLog("识别为 " + p.typeLabel + "：" + p.appName + " / " + p.packageName
                + " / " + p.splits.size() + " 个组件"
                + (currentLocation != null ? " · 位置 " + currentLocation : ""));
    }

    /** GamesToday 解包目录回退（在后台线程调用）：返回 Plan 或 null。 */
    private Plan tryGamesTodayPlan(String displayName) {
        try {
            String pkg = displayName;
            if (pkg != null) {
                String low = pkg.toLowerCase(Locale.ROOT);
                if (low.endsWith(".zip")) pkg = pkg.substring(0, pkg.length() - 4);
                else if (low.endsWith(".xapk")) pkg = pkg.substring(0, pkg.length() - 5);
            }
            if (TextUtils.isEmpty(pkg)) return null;
            final String dir = "/sdcard/Android/obb/com.hotplaygames.gt/xapk/" + pkg;
            ShizukuInstaller.ShellProbe probe = new ShizukuInstaller.ShellProbe();
            if (!probe.exists(dir + "/manifest.json")) {
                bgLog("[GamesToday] 找不到解包目录：" + dir);
                return null;
            }
            bgLog("[GamesToday] 检测到解包目录，直接从目录安装：" + dir);
            Plan p = ArchiveParser.buildGamesTodayPlan(pkg, dir, probe);
            currentLocation = dir;
            return p;
        } catch (Throwable t) {
            bgLog("[GamesToday] 回退失败：" + t);
            return null;
        }
    }

    private void bgLog(final String line) {
        main.post(new Runnable() {
            @Override
            public void run() {
                addLog(line);
            }
        });
    }

    // ---------- 软件更新（GitHub Releases） ----------

    private static class UpdateInfo {
        String versionName;
        String notes;
        String apkUrl;
        long size;
    }

    private String getCurrentVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    private void checkForUpdate() {
        if (checkingUpdate) return;
        checkingUpdate = true;
        if (updateBtn != null) {
            updateBtn.setEnabled(false);
            updateBtn.setAlpha(0.5f);
            updateBtn.setText("检查中…");
        }
        addLog("[更新] 检查 GitHub Releases…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                UpdateInfo info = null;
                String err = null;
                try {
                    info = fetchLatestRelease();
                } catch (Throwable t) {
                    err = t.toString();
                }
                final UpdateInfo fi = info;
                final String fe = err;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        checkingUpdate = false;
                        if (updateBtn != null) {
                            updateBtn.setEnabled(true);
                            updateBtn.setAlpha(1f);
                            updateBtn.setText("检查更新");
                        }
                        if (fe != null) {
                            addLog("[更新] 检查失败：" + fe);
                            toast("检查更新失败：" + fe);
                            return;
                        }
                        if (fi == null) {
                            addLog("[更新] 没有找到可用的 Release");
                            toast("没有找到可用的更新");
                            return;
                        }
                        String cur = getCurrentVersionName();
                        addLog("[更新] 最新版本 v" + fi.versionName + "，当前 v" + cur);
                        if (compareVersion(fi.versionName, cur) <= 0) {
                            addLog("[更新] 已是最新版本");
                            toast("已是最新版本 v" + cur);
                            return;
                        }
                        showUpdateDialog(fi);
                    }
                });
            }
        }, "update-check").start();
    }

    private UpdateInfo fetchLatestRelease() throws Exception {
        String api = "https://api.github.com/repos/" + UPDATE_OWNER + "/" + UPDATE_REPO + "/releases/latest";
        HttpURLConnection c = (HttpURLConnection) new URL(api).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "ShizukuInstaller/" + getCurrentVersionName());
        int code = c.getResponseCode();
        if (code != 200) {
            c.disconnect();
            throw new Exception("HTTP " + code);
        }
        InputStream in = c.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        c.disconnect();

        JSONObject root = new JSONObject(new String(bo.toByteArray(), "UTF-8"));
        UpdateInfo info = new UpdateInfo();
        String tag = root.optString("tag_name", "");
        if (tag.startsWith("v") || tag.startsWith("V")) tag = tag.substring(1);
        info.versionName = tag.trim();
        info.notes = root.optString("body", "");
        JSONArray assets = root.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "");
                if (name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    info.apkUrl = a.optString("browser_download_url", null);
                    info.size = a.optLong("size", -1);
                    break;
                }
            }
        }
        if (TextUtils.isEmpty(info.versionName) || TextUtils.isEmpty(info.apkUrl)) return null;
        return info;
    }

    private static int compareVersion(String a, String b) {
        try {
            String[] pa = a.split("[^0-9]+");
            String[] pb = b.split("[^0-9]+");
            int n = Math.max(pa.length, pb.length);
            for (int i = 0; i < n; i++) {
                int x = (i < pa.length && !pa[i].isEmpty()) ? Integer.parseInt(pa[i]) : 0;
                int y = (i < pb.length && !pb[i].isEmpty()) ? Integer.parseInt(pb[i]) : 0;
                if (x != y) return x > y ? 1 : -1;
            }
        } catch (Throwable ignore) { }
        return a.compareTo(b);
    }

    private void showUpdateDialog(final UpdateInfo info) {
        if (isFinishing() || isDestroyed()) return;
        try {
            StringBuilder msg = new StringBuilder();
            msg.append("当前版本：v").append(getCurrentVersionName());
            msg.append("\n最新版本：v").append(info.versionName);
            if (info.size > 0) msg.append("（").append(ShizukuInstaller.humanSize(info.size)).append("）");
            if (!TextUtils.isEmpty(info.notes)) {
                String notes = info.notes.trim();
                if (notes.length() > 900) notes = notes.substring(0, 900) + "…";
                msg.append("\n\n").append(notes);
            }
            new AlertDialog.Builder(this)
                    .setTitle("发现新版本 v" + info.versionName)
                    .setMessage(msg.toString())
                    .setPositiveButton("下载并安装", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            startUpdate(info);
                        }
                    })
                    .setNegativeButton("稍后", null)
                    .show();
        } catch (Throwable ignore) { }
    }

    private void startUpdate(final UpdateInfo info) {
        if (installing || loading) {
            toast("当前有任务进行中，请稍候");
            return;
        }
        if (shizukuState != 2) {
            toast("Shizuku 未就绪，无法安装更新");
            onStatusAction();
            return;
        }
        installing = true;
        updateInstallButton();
        progressBox.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);
        progressText.setText("下载更新 v" + info.versionName + "…");
        addLog("[更新] 开始下载：" + info.apkUrl);

        task.execute(new Runnable() {
            @Override
            public void run() {
                File dir = new File(getCacheDir(), "update");
                deleteRec(dir);
                if (!dir.exists() && !dir.mkdirs()) {
                    failUpdate("无法创建更新缓存目录");
                    return;
                }
                final File apk = new File(dir, "update.apk");
                try {
                    downloadFile(info.apkUrl, apk, info.size, new CopyProgress() {
                        private long last = 0;

                        @Override
                        public void onProgress(long copied, long total) {
                            long now = SystemClock.uptimeMillis();
                            if (now - last < 150 && (total <= 0 || copied < total)) return;
                            last = now;
                            final int pct = total > 0 ? (int) Math.min(100, copied * 100 / total) : -1;
                            final long c = copied;
                            final long t = total;
                            main.post(new Runnable() {
                                @Override
                                public void run() {
                                    progressBar.setProgress(pct < 0 ? 0 : pct * 10);
                                    progressText.setText("下载更新  " + ShizukuInstaller.humanSize(c)
                                            + (t > 0 ? " / " + ShizukuInstaller.humanSize(t) + "  " + pct + "%" : ""));
                                }
                            });
                        }
                    });
                } catch (Throwable t) {
                    failUpdate("下载失败：" + t);
                    return;
                }

                final Plan plan = new Plan();
                plan.type = Plan.TYPE_APK;
                plan.typeLabel = "APK";
                plan.fileName = "Shizuku安装器-v" + info.versionName + ".apk";
                plan.fileSize = apk.length();
                Plan.Split s = new Plan.Split();
                s.filePath = apk.getAbsolutePath();
                s.name = "base.apk";
                s.label = "base";
                s.size = apk.length();
                plan.splits.add(s);
                try {
                    android.content.pm.PackageInfo pi = getPackageManager()
                            .getPackageArchiveInfo(apk.getAbsolutePath(), 0);
                    if (pi == null) {
                        failUpdate("下载的文件不是有效的 APK");
                        return;
                    }
                    if (!getPackageName().equals(pi.packageName)) {
                        failUpdate("下载的 APK 不是本应用（" + pi.packageName + "）");
                        return;
                    }
                    plan.packageName = pi.packageName;
                    plan.versionName = pi.versionName;
                    plan.versionCode = pi.getLongVersionCode();
                    plan.appName = "Shizuku 安装器";
                } catch (Throwable t) {
                    failUpdate("解析更新包失败：" + t);
                    return;
                }

                main.post(new Runnable() {
                    @Override
                    public void run() {
                        addLog("[更新] 下载完成（" + ShizukuInstaller.humanSize(apk.length())
                                + "），开始安装 v" + info.versionName);
                        progressText.setText("安装更新 v" + info.versionName + "…");
                        progressBar.setProgress(0);
                    }
                });

                ShizukuInstaller.Callback cb = new ShizukuInstaller.Callback() {
                    @Override
                    public void onLog(final String line) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                addLog(line);
                            }
                        });
                    }

                    @Override
                    public void onProgress(final double fraction, final String stage) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                int p = (int) Math.max(0, Math.min(1000, fraction * 1000));
                                progressBar.setProgress(p);
                                progressText.setText(stage + "  " + (int) (fraction * 100) + "%");
                            }
                        });
                    }
                };
                final ShizukuInstaller.Result r = ShizukuInstaller.install(
                        MainActivity.this, apk, plan, true, false, cb);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        installing = false;
                        updateInstallButton();
                        if (r.ok) {
                            progressBar.setProgress(1000);
                            progressText.setText("更新成功，重新打开应用后生效");
                            addLog("✓ 更新成功：v" + info.versionName + "（安装时 App 可能被系统关闭，重新打开即可）");
                            toast("更新成功，请重新打开应用");
                        } else {
                            progressText.setText("更新失败");
                            addLog("✗ 更新失败：" + r.message);
                            if (r.message != null && r.message.contains("INSTALL_FAILED")) {
                                showResultDialog(false, plan, r);
                            } else {
                                toast(r.message != null ? r.message : "更新失败");
                            }
                        }
                    }
                });
            }
        });
    }

    private void failUpdate(final String msg) {
        main.post(new Runnable() {
            @Override
            public void run() {
                installing = false;
                updateInstallButton();
                progressText.setText("更新失败");
                addLog("✗ " + msg);
                toast(msg);
            }
        });
    }

    private void downloadFile(String urlStr, File dst, long expectSize, CopyProgress cb) throws Exception {
        HttpURLConnection c = openHttp(urlStr);
        long total = c.getContentLengthLong();
        if (total <= 0) total = expectSize;
        InputStream in = c.getInputStream();
        OutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[64 * 1024];
            long copied = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                copied += n;
                if (cb != null) cb.onProgress(copied, total);
            }
            out.flush();
        } finally {
            try { in.close(); } catch (Throwable ignore) { }
            try { out.close(); } catch (Throwable ignore) { }
            try { c.disconnect(); } catch (Throwable ignore) { }
        }
    }

    /** 打开 URL 并手动跟随 301/302/303/307/308 重定向（GitHub Release 资源会跳转到 objects.githubusercontent.com）。 */
    private HttpURLConnection openHttp(String urlStr) throws Exception {
        String current = urlStr;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(current).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "ShizukuInstaller/" + getCurrentVersionName());
            c.setRequestProperty("Accept", "application/octet-stream");
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null || loc.isEmpty()) throw new Exception("HTTP " + code + " 没有 Location");
                current = loc;
                continue;
            }
            if (code != 200) {
                c.disconnect();
                throw new Exception("HTTP " + code);
            }
            return c;
        }
        throw new Exception("重定向次数过多");
    }

    // ---------- 安装 ----------

    /** 外部打开（GamesToday / 文件管理器 / 浏览器）解析完成后：先弹确认框，等用户点「安装」才装。 */
    private void maybeConfirmInstall() {
        if (!confirmInstallPending) return;
        if (loading || installing) return;
        if (currentPlan == null) return;
        if (currentArchive == null && !currentPlan.isRemote()) return;
        confirmInstallPending = false;
        showConfirmInstallDialog(currentPlan);
    }

    private void showConfirmInstallDialog(final Plan p) {
        if (isFinishing() || isDestroyed()) return;
        try {
            StringBuilder msg = new StringBuilder();
            msg.append("应用：").append(!TextUtils.isEmpty(p.appName) ? p.appName : p.fileName).append("\n");
            if (!TextUtils.isEmpty(p.packageName)) msg.append("包名：").append(p.packageName).append("\n");
            if (!TextUtils.isEmpty(p.versionName) || p.versionCode >= 0) {
                msg.append("版本：");
                if (!TextUtils.isEmpty(p.versionName)) msg.append(p.versionName);
                if (p.versionCode >= 0) msg.append(" (").append(p.versionCode).append(")");
                msg.append("\n");
            }
            msg.append("组件：").append(p.splits.size()).append(" 个，共 ")
                    .append(ShizukuInstaller.humanSize(p.totalSize())).append("\n");
            if (!TextUtils.isEmpty(currentLocation)) msg.append("位置：").append(currentLocation).append("\n");
            if (!p.expansions.isEmpty()) msg.append("含 ").append(p.expansions.size()).append(" 个 OBB 数据文件\n");
            msg.append("\n要安装这个应用吗？");
            addLog("等待用户确认安装：" + (!TextUtils.isEmpty(p.appName) ? p.appName : p.fileName));
            new AlertDialog.Builder(this)
                    .setTitle("确认安装")
                    .setMessage(msg.toString())
                    .setPositiveButton("安装", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            addLog("用户已确认，开始安装");
                            startInstall();
                        }
                    })
                    .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            addLog("用户取消安装");
                            toast("已取消安装");
                        }
                    })
                    .show();
        } catch (Throwable ignore) { }
    }

    private void startInstall() {
        if (installing) return;
        if (loading) {
            toast("文件还在读取中");
            return;
        }
        if (shizukuState != 2) {
            toast("Shizuku 未就绪");
            onStatusAction();
            return;
        }
        final Plan plan = currentPlan;
        final File archive = currentArchive;
        if (plan == null) return;
        if (archive == null && !plan.isRemote()) return;

        installing = true;
        updateInstallButton();
        progressBox.setVisibility(View.VISIBLE);
        progressBar.setProgress(0);
        progressText.setText("准备安装…");
        final boolean replace = cbReplace.isChecked();
        final boolean downgrade = cbDowngrade.isChecked();

        addLog("开始安装：" + plan.appName + "（" + plan.splits.size() + " 个组件）");
        task.execute(new Runnable() {
            @Override
            public void run() {
                ShizukuInstaller.Callback cb = new ShizukuInstaller.Callback() {
                    @Override
                    public void onLog(final String line) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                addLog(line);
                            }
                        });
                    }

                    @Override
                    public void onProgress(final double fraction, final String stage) {
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                int p = (int) Math.max(0, Math.min(1000, fraction * 1000));
                                progressBar.setProgress(p);
                                progressText.setText(stage + "  " + (int) (fraction * 100) + "%");
                            }
                        });
                    }
                };
                final ShizukuInstaller.Result r = ShizukuInstaller.install(
                        MainActivity.this, archive, plan, replace, downgrade, cb);
                if (r.ok && !plan.expansions.isEmpty()) {
                    progressText.post(new Runnable() {
                        @Override
                        public void run() {
                            progressText.setText("写入 OBB 数据…");
                        }
                    });
                    ShizukuInstaller.deployExpansions(archive, plan, cb);
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        installing = false;
                        updateInstallButton();
                        if (r.ok) {
                            progressBar.setProgress(1000);
                            progressText.setText("安装成功");
                            addLog("✓ 安装成功：" + plan.appName + " / " + plan.packageName);
                        } else {
                            progressText.setText("安装失败");
                            addLog("✗ " + r.message);
                        }
                        showResultDialog(r.ok, plan, r);
                    }
                });
            }
        });
    }

    private void showResultDialog(boolean ok, final Plan plan, ShizukuInstaller.Result r) {
        if (isFinishing() || isDestroyed()) return;
        try {
            AlertDialog.Builder b = new AlertDialog.Builder(this);
            if (ok) {
                StringBuilder msg = new StringBuilder();
                if (!TextUtils.isEmpty(plan.appName)) msg.append(plan.appName).append("\n");
                if (!TextUtils.isEmpty(plan.packageName)) msg.append(plan.packageName).append("\n\n");
                msg.append(plan.splits.size()).append(" 个组件已安装");
                if (!plan.expansions.isEmpty()) msg.append("\nOBB 数据已写入 /sdcard/Android/obb/");
                b.setTitle("安装成功");
                b.setMessage(msg.toString());
                b.setPositiveButton("打开应用", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        openApp(plan.packageName);
                    }
                });
                b.setNegativeButton("关闭", null);
            } else {
                b.setTitle("安装失败");
                b.setMessage(r.message != null ? r.message : "未知错误");
                b.setPositiveButton("好", null);
            }
            b.show();
        } catch (Throwable ignore) { }
    }

    private void openApp(String pkg) {
        if (TextUtils.isEmpty(pkg)) return;
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } else {
                toast("找不到应用启动入口");
            }
        } catch (Throwable t) {
            toast("打开失败：" + t);
        }
    }

    private void updateInstallButton() {
        if (installBtn == null) return;
        boolean enabled = !installing && !loading && currentPlan != null && shizukuState == 2;
        installBtn.setEnabled(enabled);
        installBtn.setAlpha(enabled ? 1f : 0.42f);
        installBtn.setText(installing ? "安装中…" : loading ? "读取中…" : "安装");
        installBtn.setBackground(roundRect(enabled ? ACCENT : CARD2, enabled ? 0 : BORDER, enabled ? 0 : 1, 12));
    }

    // ---------- UI 构建 ----------

    private void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        sv.addView(root, new ScrollView.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        sv.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                root.setPadding(dp(16), dp(16) + insets.getSystemWindowInsetTop(),
                        dp(16), dp(24) + insets.getSystemWindowInsetBottom());
                return insets;
            }
        });
        setContentView(sv);

        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout headCol = new LinearLayout(this);
        headCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = text("Shizuku 安装器", TXT, 25, true);
        headCol.addView(title);
        TextView sub = text("v" + getCurrentVersionName() + " · 打开即装 · Shizuku 静默安装", DIM, 12.5f, false);
        headCol.addView(sub, mt(4));
        headRow.addView(headCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        updateBtn = text("检查更新", ACCENT, 13, true);
        updateBtn.setGravity(Gravity.CENTER);
        updateBtn.setBackground(roundRect(CARD2, BORDER, 1, 8));
        updateBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        updateBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                checkForUpdate();
            }
        });
        LinearLayout.LayoutParams ublp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ublp.leftMargin = dp(8);
        headRow.addView(updateBtn, ublp);
        root.addView(headRow);

        // 状态卡
        LinearLayout statusCard = card();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dlp.rightMargin = dp(10);
        row.addView(statusDot, dlp);
        statusTitle = text("检查 Shizuku…", TXT, 15, true);
        row.addView(statusTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        statusAction = text("刷新", ACCENT, 13, true);
        statusAction.setGravity(Gravity.CENTER);
        statusAction.setBackground(roundRect(CARD2, BORDER, 1, 8));
        statusAction.setPadding(dp(12), dp(7), dp(12), dp(7));
        statusAction.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onStatusAction();
            }
        });
        row.addView(statusAction);
        statusCard.addView(row);
        statusDetail = text("", DIM, 12, false);
        statusCard.addView(statusDetail, mt(8));
        root.addView(statusCard, mt(14));

        // 文件卡
        LinearLayout fileCard = card();
        pickBtn = text("选择 APKS / XAPK / APK 文件", Color.WHITE, 15, true);
        pickBtn.setGravity(Gravity.CENTER);
        pickBtn.setBackground(roundRect(ACCENT, 0, 0, 12));
        pickBtn.setPadding(dp(14), dp(14), dp(14), dp(14));
        pickBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickFile();
            }
        });
        fileCard.addView(pickBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        fileTitle = text("也可以从文件管理器直接打开 .apks / .xapk", DIM, 12.5f, false);
        fileCard.addView(fileTitle, mt(12));
        fileSub = text("", DIM, 11.5f, false);
        fileCard.addView(fileSub, mt(3));

        fileInfoBox = new LinearLayout(this);
        fileInfoBox.setOrientation(LinearLayout.VERTICAL);
        fileInfoBox.setVisibility(View.GONE);
        LinearLayout appRow = new LinearLayout(this);
        appRow.setOrientation(LinearLayout.HORIZONTAL);
        appRow.setGravity(Gravity.CENTER_VERTICAL);
        appIcon = new ImageView(this);
        appIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(46), dp(46));
        ilp.rightMargin = dp(12);
        appRow.addView(appIcon, ilp);
        LinearLayout nameCol = new LinearLayout(this);
        nameCol.setOrientation(LinearLayout.VERTICAL);
        appNameView = text("", TXT, 16, true);
        nameCol.addView(appNameView);
        appPkgView = text("", DIM, 12, false);
        nameCol.addView(appPkgView, mt(2));
        appRow.addView(nameCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        fileInfoBox.addView(appRow, mt(12));
        appVerView = text("", SUBTXT, 12.5f, false);
        fileInfoBox.addView(appVerView, mt(10));
        appSplitsView = text("", DIM, 12, false);
        appSplitsView.setLineSpacing(0, 1.15f);
        fileInfoBox.addView(appSplitsView, mt(6));
        appNoteView = text("", WARN, 12, false);
        appNoteView.setLineSpacing(0, 1.15f);
        fileInfoBox.addView(appNoteView, mt(6));
        fileCard.addView(fileInfoBox);

        // 选项
        LinearLayout optRow = new LinearLayout(this);
        optRow.setOrientation(LinearLayout.HORIZONTAL);
        cbReplace = new CheckBox(this);
        cbReplace.setText("覆盖安装 (-r)");
        cbReplace.setTextColor(SUBTXT);
        cbReplace.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cbReplace.setChecked(true);
        cbReplace.setButtonTintList(ColorStateList.valueOf(ACCENT));
        optRow.addView(cbReplace);
        cbDowngrade = new CheckBox(this);
        cbDowngrade.setText("允许降级 (-d)");
        cbDowngrade.setTextColor(SUBTXT);
        cbDowngrade.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cbDowngrade.setButtonTintList(ColorStateList.valueOf(ACCENT));
        LinearLayout.LayoutParams oplp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        oplp.leftMargin = dp(14);
        optRow.addView(cbDowngrade, oplp);
        fileCard.addView(optRow, mt(10));

        installBtn = text("安装", Color.WHITE, 16, true);
        installBtn.setGravity(Gravity.CENTER);
        installBtn.setPadding(dp(14), dp(15), dp(14), dp(15));
        installBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startInstall();
            }
        });
        fileCard.addView(installBtn, mt(10));
        root.addView(fileCard, mt(12));

        // 进度
        progressBox = new LinearLayout(this);
        progressBox.setOrientation(LinearLayout.VERTICAL);
        progressBox.setVisibility(View.GONE);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        progressBar.setProgressTintList(ColorStateList.valueOf(ACCENT));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(CARD2));
        progressBox.addView(progressBar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6)));
        progressText = text("", DIM, 12, false);
        progressBox.addView(progressText, mt(6));
        root.addView(progressBox, mt(12));

        // 日志卡
        LinearLayout logCard = card();
        TextView logTitle = text("日志 · 长按可选择复制", DIM, 12, true);
        logCard.addView(logTitle);
        logScroll = new ScrollView(this);
        logScroll.setBackground(roundRect(0xFF0A0D12, 0, 0, 10));
        logScroll.setVerticalScrollBarEnabled(true);
        logScroll.setScrollbarFadingEnabled(false);
        // 外层 ScrollView 会抢走内层日志的上下滑手势：触摸日志面板或日志文字时禁止外层拦截。
        // 注意从 logScroll 的父级（logCard）开始禁止：这样外层不抢手势，logScroll 自己仍能拦截
        // 子视图（logView）的手势进行滚动，长按 logView 选择复制也不受影响。
        final View.OnTouchListener logTouchBlocker = new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                    logScroll.getParent().requestDisallowInterceptTouchEvent(true);
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    logScroll.getParent().requestDisallowInterceptTouchEvent(false);
                }
                return false;
            }
        };
        logScroll.setOnTouchListener(logTouchBlocker);
        logScroll.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
                if (!v.canScrollVertically(1)) {
                    logPinned = true; // 回到底部后恢复自动跟随
                } else if (scrollY < oldScrollY) {
                    logPinned = false; // 用户往上翻看旧日志时不要抢回底部
                }
            }
        });
        logView = text("", 0xFFB9C6D8, 11, false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setLineSpacing(0, 1.18f);
        logView.setPadding(dp(10), dp(8), dp(10), dp(8));
        logScroll.addView(logView);
        logView.setOnTouchListener(logTouchBlocker);
        logView.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showLogDialog();
                return true;
            }
        });
        LinearLayout.LayoutParams lslp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(220));
        lslp.topMargin = dp(8);
        logCard.addView(logScroll, lslp);
        root.addView(logCard, mt(12));

        updateInstallButton();
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(roundRect(CARD, BORDER, 1, 14));
        c.setPadding(dp(14), dp(14), dp(14), dp(14));
        return c;
    }

    private LinearLayout.LayoutParams mt(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private TextView text(String s, int color, float sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.12f);
        return t;
    }

    private GradientDrawable roundRect(int fill, int strokeColor, int strokeW, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (strokeW > 0) g.setStroke(dp(strokeW), strokeColor);
        return g;
    }

    private GradientDrawable oval(int fill) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(fill);
        return g;
    }

    /** 长按主界面日志弹出可选择/复制的对话框（主界面日志本身保持可上下滚动，不抢手势）。 */
    private void showLogDialog() {
        if (logView == null) return;
        final String all = logView.getText().toString();
        if (TextUtils.isEmpty(all)) {
            toast("日志是空的");
            return;
        }
        try {
            TextView tv = new TextView(this);
            tv.setText(all);
            tv.setTextColor(0xFFD6E0EC);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setTextIsSelectable(true);
            tv.setPadding(dp(14), dp(10), dp(14), dp(10));
            ScrollView sc = new ScrollView(this);
            sc.setBackgroundColor(0xFF0A0D12);
            sc.addView(tv);
            new AlertDialog.Builder(this)
                    .setTitle("日志（长按文字选择，或点「复制全部」）")
                    .setView(sc)
                    .setPositiveButton("复制全部", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            try {
                                android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                        getSystemService(CLIPBOARD_SERVICE);
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("Shizuku 安装器日志", all));
                                toast("已复制全部日志");
                            } catch (Throwable t) {
                                toast("复制失败：" + t);
                            }
                        }
                    })
                    .setNegativeButton("关闭", null)
                    .show();
        } catch (Throwable t) {
            toast("无法显示日志：" + t);
        }
    }

    private void addLog(String line) {
        if (line == null) return;
        String ts = tsFmt.format(new Date());
        String[] parts = line.split("\n");
        for (String s : parts) {
            String t = s.trim();
            if (t.isEmpty()) continue;
            logLines.add(ts + "  " + t);
        }
        while (logLines.size() > 300) logLines.remove(0);
        StringBuilder sb = new StringBuilder();
        for (String s : logLines) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        if (logView != null) {
            logView.setText(sb.toString());
            if (logScroll != null && logPinned) {
                logScroll.post(new Runnable() {
                    @Override
                    public void run() {
                        if (logPinned) {
                            logScroll.fullScroll(View.FOCUS_DOWN);
                        }
                    }
                });
            }
        }
    }

    private void toast(String msg) {
        try {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignore) { }
    }

    /** 把 content:// / file:// 尽量还原成存储上的真实路径，供日志显示。 */
    private String describeLocation(Uri uri) {
        try {
            String scheme = uri.getScheme();
            if ("file".equals(scheme)) {
                return uri.getPath() != null ? uri.getPath() : uri.toString();
            }
            if ("content".equals(scheme)) {
                String auth = uri.getAuthority();
                // GamesToday FileProvider：把 /name/、/external_storage_root/ 等还原成真实路径
                if ("com.hotplaygames.gt.fileProvider".equals(auth)) {
                    List<String> segs = uri.getPathSegments();
                    if (segs != null && segs.size() >= 2) {
                        String root = segs.get(0);
                        StringBuilder rel = new StringBuilder();
                        for (int i = 1; i < segs.size(); i++) {
                            if (i > 1) rel.append('/');
                            rel.append(segs.get(i));
                        }
                        if ("external_storage_root".equals(root)) return "/storage/emulated/0/" + rel;
                        if ("root_path".equals(root)) return "/" + rel;
                        if ("name".equals(root)) {
                            return "/data/user/0/com.hotplaygames.gt/files/com.hotplaygames.gt/" + rel;
                        }
                        if ("privacy".equals(root)) {
                            return "/data/user/0/com.hotplaygames.gt/files/privacy/" + rel;
                        }
                    }
                }
                // DocumentsProvider：content://...externalstorage.documents/document/primary%3ADownload%2Ffoo.xapk
                if (auth != null && auth.contains("documents")) {
                    String docId = null;
                    try { docId = DocumentsContract.getDocumentId(uri); } catch (Throwable ignore) { }
                    if (docId == null) {
                        String seg = uri.getLastPathSegment();
                        if (seg != null) docId = Uri.decode(seg);
                    }
                    if (docId != null) {
                        int colon = docId.indexOf(':');
                        if (colon >= 0) {
                            String vol = docId.substring(0, colon);
                            String rel = docId.substring(colon + 1);
                            if ("primary".equalsIgnoreCase(vol)) return "/storage/emulated/0/" + rel;
                            return "/storage/" + vol + "/" + rel;
                        }
                    }
                }
                // MediaStore / Downloads：尝试 _data 列
                Cursor c = null;
                try {
                    c = getContentResolver().query(uri, new String[]{MediaStore.MediaColumns.DATA}, null, null, null);
                    if (c != null && c.moveToFirst()) {
                        int idx = c.getColumnIndex(MediaStore.MediaColumns.DATA);
                        if (idx >= 0 && !c.isNull(idx)) {
                            String p = c.getString(idx);
                            if (!TextUtils.isEmpty(p)) return p;
                        }
                    }
                } catch (Throwable ignore) {
                } finally {
                    if (c != null) try { c.close(); } catch (Throwable ignore) { }
                }
            }
        } catch (Throwable ignore) { }
        return uri.toString();
    }

    private static String readErrorText(Throwable t) {
        String m = t.getMessage() == null ? t.toString() : t.getMessage();
        if (t instanceof java.io.FileNotFoundException || m.contains("ENOENT")) {
            return "无法打开文件：文件不存在或访问授权已失效（下载器可能在「打开」后删除了临时文件）";
        }
        if (t instanceof SecurityException || m.contains("EACCES") || m.contains("Permission Denial")) {
            return "没有读取该文件的权限，请重新从文件管理器打开或在本 App 内选择文件";
        }
        return m;
    }

    private static String extOf(String name) {
        String l = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (l.endsWith(".apk")) return ".apk";
        if (l.endsWith(".xapk")) return ".xapk";
        if (l.endsWith(".apks")) return ".apks";
        if (l.endsWith(".apkm")) return ".apkm";
        if (l.endsWith(".zip")) return ".zip";
        return ".bin";
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] list = f.listFiles();
            if (list != null) {
                for (File c : list) deleteRec(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
