# 更新日志 / Changelog

本项目的所有重要改动都记录在这里。

## v1.7 — 2026-12-25

### 修复
- **`pm install-commit` 带 dexopt 警告被误判为失败**：Android 17 在 dexopt 处理 external profile 失败时会输出
  `Warning: … The profile does not match the APK …` 并以 `Completed with warning(s)` 结束（退出码 0，包实际已经装上），
  之前因为输出不含 `Success` 被当成「安装失败：Completed with warning(s)」。
  现在只以是否存在 `Failure` 与退出码判断失败；`Success` 或 `Completed with warning(s)` 都算成功，
  并额外记一行「commit 带 dexopt 警告但包已安装成功」。修复后 OBB 也会正常继续写入。

## v1.6 — 2026-12-25

### 行为变更
- **外部打开不再自动安装**：从 GamesToday / 文件管理器 / 浏览器打开的 `.apk` / `.apks` / `.xapk` / `.apkm`，解析完成后弹出
  「确认安装」对话框（显示应用名、包名、版本、组件数量与总大小、位置、OBB 数量），点「安装」才开始安装，点「取消」则不安装。
  App 内「选择文件」仍然只解析，由用户点页面上的「安装」按钮确认。

### 修复
- 日志长按选择复制与上下滑动的兼容：触摸拦截同时绑定日志面板与日志文字，并从 `logScroll` 的父级开始禁止外层拦截，
  这样外层 `ScrollView` 不再抢手势，内层 `logScroll` 仍能拦截子视图手势进行滚动，长按日志弹出可选择/复制对话框不受影响。

## v1.5 — 2026-12-25

### 新增
- **软件更新（检查更新）**：标题栏新增「检查更新」按钮，读取 GitHub Releases 最新版本并比较版本号；
  有新版本时弹出更新说明，确认后下载 APK（跟随 GitHub 重定向）、校验包名并用 Shizuku 覆盖安装，完成后重启 App 生效。
- 清单新增 `android.permission.INTERNET`（仅用于检查/下载更新）。

### 修复
- **日志面板无法上滑**：外层 `ScrollView` 会拦截内层日志的上下滑手势。现在触摸日志面板时调用
  `requestDisallowInterceptTouchEvent(true)`，日志可正常上下滑动，并显示常驻滚动条。
- 日志自动滚动改为「贴底才跟随」：往上翻看旧日志时，新日志不再强制把视图拉回底部；滑回底部后恢复自动跟随。
- 主界面日志保持可滚动，长按日志弹出**可选择/复制**的对话框（可长按文字选择，或点「复制全部」），
  标题提示「长按可选择复制」；日志高度 180dp → 220dp。

### 文档
- 新增完整 `CHANGELOG.md`；README 补充更新功能与链接。

## v1.4 — 2026-12-25

### 修复（来自 v1.3 实测日志）
- **base 分包排序**：GamesToday 解包目录计划里 `entry == null` 时排序判断出错，`base` 被放到最后写入；
  改为按 `remotePath` 的文件名/标签判断，现在 base 第一个写入。
- **`install-abandon` 异常栈**：`pm install-commit` 失败后系统已结束会话，再调用 abandon 会抛
  `SecurityException: Caller has no access to session` 打印一长串栈。现在 commit 失败不再调用 abandon；
  abandon 失败也只输出简短提示。
- **`INSTALL_FAILED_ABORTED` 提示**：改为「安装被取消或未确认：系统弹出安装确认时请点允许（锁屏状态会直接拒绝）；
  若没弹窗，可在开发者选项开启『USB 安装』或关闭安装优化」。
- **GamesToday FileProvider URI 还原**：`external_storage_root/…` → `/storage/emulated/0/…`；
  `root_path/…` → `/…`；`name/…` → `/data/user/0/com.hotplaygames.gt/files/com.hotplaygames.gt/…`；
  `privacy/…` → `…/files/privacy/…`。
- 去掉重复的「识别为 GamesToday 解包目录」日志行。

### 文档 / 构建
- 开源准备：完整 README、MIT LICENSE、`.gitignore`（忽略 out/ 与签名 keystore）、
  `build.sh` 支持 `ANDROID_JAR` / `D8_JAR` / `APKSIGNER_JAR` / `BUILD_DIR` 环境变量。

## v1.3 — 2026-12-25

### 修复
- **IntentFilter `pathPattern` 不生效的 Bug**：Android 的 `IntentFilter.matchData` 只有在 filter 同时声明
  scheme 和 authority(host) 时才会检查 pathPattern。v1.0–v1.2 的扩展名 filter 缺少 `android:host="*"`，
  导致 `*/*` 匹配所有 `content://` / `file://` 文件（本 App 出现在所有文件的「打开方式」里）。
  v1.3 补上 `<data android:host="*"/>` 后实测：`a.txt` / `a.zip` 不再匹配，`.apk/.xapk/.apks/.apkm` 正常匹配。

### 新增
- **日志显示安装包 / 压缩包详细位置**（`位置：…`，解析完成行也会附 `· 位置 …`）：
  - `file://` → 直接路径；
  - DocumentsProvider → 由 docId 还原：`primary:Download/foo.xapk` → `/storage/emulated/0/Download/foo.xapk`，
    其他卷 → `/storage/<vol>/…`；
  - MediaStore / 下载管理器 → 尝试 `_data` 列；
  - 其他 content URI → 回退显示完整 URI；
  - GamesToday 回退时显示解包目录 `/sdcard/Android/obb/com.hotplaygames.gt/xapk/<包名>`。

## v1.2 — 2026-12-25

### 新增：GamesToday 支持
- GamesToday（`com.hotplaygames.gt`）把下载的 XAPK 解包到
  `/sdcard/Android/obb/com.hotplaygames.gt/xapk/<包名>/`，点「打开」时对解包模式却传一个不存在的
  `<包名>.zip`（`FileProvider` URI），任何安装器都会 ENOENT。
- 新增 GamesToday 专用 intent-filter：`scheme=content` + `host=com.hotplaygames.gt.fileProvider` + `mimeType=*/*`。
- 收到 GamesToday URI 且读取失败时回退 `tryGamesTodayPlan()`：通过 Shizuku shell 检查解包目录
  （`test -f manifest.json` / `stat -c %s` / `cat`），解析 `manifest.json` 的 `split_apks` 生成远程安装计划。
- 远程 split 安装：`cat '<远程路径>' | pm install-write -S <size> <session> <name> -`，数据不经过 App 进程。
- 远程 OBB 部署：`mkdir -p <目标目录> && cat <源> > <目标> && chmod 644 <目标>`。
- `Plan.Split` 新增 `remotePath`，`Plan` 新增 `isRemote()`。
- 首次实测：F1 Manager 完整成功（安装 + 1.02GB OBB 写入）；蓝档案走到 vivo 安装确认界面。

## v1.1 — 2026-12-25

### 修复
- **收窄文件关联**：去掉 `application/zip`、`application/x-zip-compressed`、`application/octet-stream` MIME，
  只保留 `application/vnd.android.package-archive`（APK）和扩展名 pathPattern（`.xapk` / `.apks` / `.apkm` / `.apk`，大小写）。
  原因：GameToday / 文件管理器打开 12GB 的「下载内容.zip」（游戏资源包，不是安装包）时会被导到本 App 并报 ENOENT。
- 读取前拦截超过 6GB 的文件，提示「文件太大，不是 APK / APKS / XAPK 安装包」。
- ENOENT / EACCES 错误改为明确中文提示（文件不存在或授权失效 / 没有读取权限）。
- 日志打印收到的 URI（`URI: …`）。
- 普通 ZIP 里没有 APK 时提示「压缩包里没有 APK 文件（这不是 APK / APKS / XAPK 安装包）」。

## v1.0 — 2026-12-25

### 初始版本
- 支持 `.apk`、`.apks`（bundletool）、`.xapk`（APKPure 等）、`.apkm` 里的 APK 条目、普通含 APK 的 `.zip`。
- 打开即装：Shizuku `pm install-create` → `pm install-write`（stdin 流式）→ `pm install-commit`。
- APKS：收集 `splits/` 下全部分包与各模块 master；有 `universal.apk` 只装 universal；只有 `standalone/` 时按 ABI 选一个。
- XAPK：解析 `manifest.json` 的 `split_apks`（file + id）；`expansions` 里的 OBB 自动写入 `/sdcard/Android/obb/`。
- 选项：覆盖安装 `-r`（默认开）、允许降级 `-d`。
- 应用信息（图标 / 名称 / 包名 / 版本 / 组件列表与大小）、进度条、日志、结果弹窗（成功后可「打开应用」）。
- Shizuku 状态检测 / 一键申请授权 / 打开 Shizuku。
- 手写 AXML 清单（`build_manifest.py`，无资源文件、无需 aapt2 / Android SDK），纯 Java 构建。
