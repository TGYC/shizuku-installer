# Shizuku 安装器（APKS / XAPK 打开即装）

一个极简 Android 安装器：在文件管理器 / 浏览器 / GamesToday 里直接打开 `.apks`、`.xapk`、`.apkm`、`.apk`
文件，就会自动交给 Shizuku 以 shell 身份完成安装（`pm install-create` → `install-write` → `install-commit`），
不需要 root、不需要手动选择 split、不需要解压。

> A tiny Android installer that opens `.apks` / `.xapk` / `.apkm` / `.apk` files and installs them through
> Shizuku silently. It also handles GamesToday downloads (unpacked XAPK directories) and auto-deploys OBB files.

无第三方运行时依赖，整个 APK 约 66 KB，纯 Java + 代码构建 UI。

## 功能

- 支持输入：`.apk`、`.apks`（bundletool）、`.xapk`（APKPure 等）、普通含 APK 的 `.zip`、`.apkm` 里的 APK 条目
- **打开即装**：从文件管理器 / 下载完成通知点「打开」时自动读取 → 解析 → 弹出「确认安装」对话框，点「安装」后才开始（不会不询问就装）
- **APKS**：收集 `splits/` 下全部分包 + 各模块 master；有 `universal.apk` 只装 universal；只有 `standalone/` 时按 ABI 选一个
- **XAPK**：读 `manifest.json` 的 `split_apks`（file + id），自动处理 `expansions`（OBB）
- **GamesToday（com.hotplaygames.gt）**：GamesToday 把下载的 XAPK 解包在
  `/sdcard/Android/obb/com.hotplaygames.gt/xapk/<包名>/`，它点「打开」时却传一个不存在的 `<包名>.zip`；
  本 App 收到 GamesToday 的 FileProvider URI 后会回退到这个解包目录，通过 Shizuku shell 直接读取
  `manifest.json` 并用 `cat … | pm install-write` 安装（OBB 同样自动写入 `/sdcard/Android/obb/<包名>/`）
- 选项：覆盖安装 `-r`（默认开）、允许降级 `-d`
- 显示应用图标、名称、包名、版本、组件列表与大小
- 进度条 + 日志 + 结果弹窗（成功后可「打开应用」）
- 日志显示安装包 / 压缩包的**详细位置**：
  - `file://` 直接给路径
  - DocumentsProvider 由 docId 还原：`primary:Download/foo.xapk` → `/storage/emulated/0/Download/foo.xapk`
  - MediaStore / 下载管理器尝试 `_data` 列
  - GamesToday FileProvider 按 `external_storage_root/…`、`name/…` 等还原
  - 其余回退显示完整 URI
- Shizuku 状态检测 / 一键申请授权 / 打开 Shizuku
- **软件更新**：标题栏「检查更新」读取 GitHub Releases 最新版本；有新版本可一键下载并通过 Shizuku 覆盖安装（自更新）
- 日志面板可上下滑动查看历史日志；自动滚到底部仅在贴底时生效；长按日志可选择/复制全部日志

## 下载

到 [Releases](../../releases) 下载最新的 `Shizuku安装器.apk`（或自行构建，见下）。
完整版本历史见 [CHANGELOG.md](CHANGELOG.md)。

- 系统要求：Android 9+（minSdk 28），Shizuku v11+（已在 Shizuku v13 / Android 17 上测试）

## 使用

1. 手机上启动 Shizuku（无线调试或 root），保持运行。
2. 安装 APK，打开一次并允许 Shizuku 授权。
3. 在文件管理器 / 浏览器下载完成通知里点「打开」`.xapk` / `.apks`，App 会读取 → 解析 → 弹出「确认安装」对话框，点「安装」后开始安装。
   也可以打开 App 后点「选择 APKS / XAPK / APK 文件」，再点页面上的「安装」按钮。
4. 标题栏点「检查更新」可从 GitHub Releases 下载新版本并用 Shizuku 直接覆盖安装（自更新）。

> 部分国产系统（vivo / 小米 / OPPO 等）会拦截 shell 安装：在系统弹出的「安全守护 / 安装确认」里点**继续安装**；
> 也可到开发者选项打开「USB 安装」；**锁屏状态下系统会直接拒绝安装**（`INSTALL_FAILED_ABORTED: User rejected permissions`）。

## 构建

不需要 Android SDK / Gradle / aapt2（本项目的清单是 `build_manifest.py` 手写的二进制 AXML，UI 全部用代码构建）。

```sh
# 依赖：JDK 17+、Android build-tools 的 d8.jar / apksigner.jar、任意版本的 android.jar
export ANDROID_JAR=/path/to/android.jar        # 例如 $ANDROID_HOME/platforms/android-34/android.jar
export D8_JAR=/path/to/build-tools/34.0.0/lib/d8.jar
export APKSIGNER_JAR=/path/to/build-tools/34.0.0/lib/apksigner.jar

sh build.sh
# 产物：out/Shizuku安装器.apk
# 第一次构建会用 keytool 自动生成 shizukuinstaller.keystore（已 gitignore，请勿提交自己的签名密钥）
```

也可以直接用 `/tmp/sdk` 下已有的工具（`/tmp/sdk/p37x/android-37.0/android.jar`、`/tmp/sdk/bt34/android-14/lib/{d8,apksigner}.jar`），
这是脚本的默认路径。

依赖的 Shizuku 13.1.0 jars 已放在 `libs/`：`shizuku-api` / `shizuku-aidl` / `shizuku-shared` / `shizuku-provider`。

## 代码结构

```
src/io/minis/shizukuinstaller/
  MainActivity.java        界面、Shizuku 状态/授权、文件选择、ACTION_VIEW 打开、位置解析、调用安装
  ArchiveParser.java       识别 APK/APKS/XAPK/ZIP，生成 Plan（split、应用信息、图标、OBB）；GamesToday 解包目录
  Plan.java                数据模型（含 remotePath）
  ShizukuInstaller.java    pm install-create/write/commit 流式安装、远程 cat|pm、错误翻译、OBB 部署
build_manifest.py          生成 AndroidManifest.xml（文件关联 intent-filter + ShizukuProvider）
build.sh                   编译 / d8 / 打包 / 签名
libs/                      Shizuku API 13.1.0 jars
```

## 权限与清单要点

- `moe.shizuku.manager.permission.API_V23` + `rikka.shizuku.ShizukuProvider` + `moe.shizuku.client.V3_SUPPORT`
- `android.permission.QUERY_ALL_PACKAGES`（用于「打开应用」和读取归档 APK 的图标 / 名称）
- `android.permission.INTERNET`（仅用于「检查更新」访问 GitHub Releases 并下载新版本 APK）
- 文件关联：
  - APK：`application/vnd.android.package-archive`
  - 扩展名 pathPattern：`.*\.xapk`、`.*\.apks`、`.*\.apkm`、`.*\.apk`（大小写）
    - **必须同时写 `<data android:host="*"/>`**：Android 的 `IntentFilter.matchData` 只有同时声明 scheme 和
      authority 时才检查 pathPattern；只写 scheme 不写 host 时 path 会被忽略，`*/*` 会匹配所有 content/file 文件
  - GamesToday 专用：`scheme=content` + `host=com.hotplaygames.gt.fileProvider` + `*/*`，只接它的 FileProvider URI
  - 不声明 `application/zip` / `application/octet-stream`，避免把普通压缩包（例如 12GB 的游戏资源包）也导到本 App

## 已知限制

- 单 APK / APKS / XAPK 均可装；普通 ZIP 里若包含多个不同包名的 APK，会因同一会话包名不一致而失败
- `.apkm`（APKMirror 加密容器）暂未解密，只能识别其中未加密的 APK 条目
- 没有多用户选择界面，固定安装到当前用户
- 未做签名校验（最终校验由系统在 commit 时完成）
- OBB 直接写入 `/sdcard/Android/obb/<包名>/` 需要 Shizuku shell 权限（已完成验证）

## 更新记录

- 1.0 初版：APKS/XAPK 打开即装（Shizuku + `pm` 会话）
- 1.1 收窄文件关联（去掉 zip/octet-stream MIME），6GB 大小拦截，ENOENT/EACCES 友好报错，日志打印 URI
- 1.2 增加 GamesToday 专用关联 + 解包目录回退；远程 split 用 `cat … | pm install-write` 写入；OBB 远程部署
- 1.3 修复 `pathPattern` 必须配 `host="*"` 才生效（之前会匹配所有 content/file 文件）；日志显示详细位置
- 1.4 修复远程计划 base 排序（之前 base 最后写入）；commit 失败后不再多调 `install-abandon` 刷异常栈；
  ABORTED 提示改为「安装被取消或未确认」；GamesToday FileProvider URI 还原为真实路径显示
- 1.5 「检查更新」自更新（GitHub Releases）；修复日志面板无法上滑（嵌套 ScrollView 手势冲突），
  自动滚动改为贴底才跟随；新增 CHANGELOG.md
- 1.6 外部打开（GamesToday / 文件管理器 / 浏览器）不再直接安装，改为弹出「确认安装」对话框等待用户确认；
  长按日志可选择/复制（对话框），并兼容日志上下滑动
- 1.7 修复 Android 17 `pm install-commit` 输出 `Completed with warning(s)`（dexopt 警告、包已装好）被误判为失败的问题

完整更新日志见 [CHANGELOG.md](CHANGELOG.md)。

## 参考与致谢

- [Shizuku](https://github.com/RikkaApps/Shizuku)（RikkaApps）— 免 root 的 shell 权限框架
- [InstallerX / InstallerX-Revived](https://github.com/wxxsfxyzm/InstallerX-Revived) — 文件关联与 APKS/XAPK 处理思路参考（未复制其代码）

## License

[MIT](LICENSE)
