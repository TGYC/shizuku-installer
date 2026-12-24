package io.minis.shizukuinstaller;

import android.graphics.Bitmap;

import java.util.ArrayList;
import java.util.List;

/** 一次安装的解析结果：应用信息 + 需要写入安装会话的 split 列表。 */
public class Plan {
    public static final int TYPE_APK = 0;
    public static final int TYPE_XAPK = 1;
    public static final int TYPE_APKS = 2;
    public static final int TYPE_ZIP = 3;

    public int type;
    public String typeLabel = "APK";

    public String fileName;
    public long fileSize;

    public String appName;
    public String packageName;
    public String versionName;
    public long versionCode = -1;

    public Bitmap iconBitmap;

    public final List<Split> splits = new ArrayList<>();
    public final List<String> expansions = new ArrayList<>(); // XAPK 里的 OBB 条目
    public final List<String> notes = new ArrayList<>();

    public static class Split {
        /** 压缩包内条目路径（单 APK 时为 null）。 */
        public String entry;
        /** 直接文件路径（单 APK 时使用）。 */
        public String filePath;
        /** 只有 shell 可读的远程路径（GamesToday 解包目录等），由 sh cat | pm install-write 写入。 */
        public String remotePath;
        /** 传给 pm install-write 的分包名。 */
        public String name;
        /** 界面上显示的名称。 */
        public String label;
        public long size;
    }

    public long totalSize() {
        long t = 0;
        for (Split s : splits) t += s.size;
        return t;
    }

    public boolean hasBase() {
        for (Split s : splits) {
            if ("base".equals(s.label)) return true;
        }
        return false;
    }

    /** 是否所有组件都来自 shell 可读的远程路径（没有本地压缩包）。 */
    public boolean isRemote() {
        for (Split s : splits) {
            if (s.remotePath == null) return false;
        }
        return !splits.isEmpty();
    }
}
