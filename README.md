# Shizuku 安装器（APKS / XAPK 打开即装）

一个极简 Android 安装器：在文件管理器 / 浏览器里直接打开 `.apks`、`.xapk` 文件，就会自动交给 Shizuku
以 shell 身份完成安装（`pm install-create` → `install-write` → `install-commit`）。

## 功能

- 支持 `.apk` / `.apks` / `.xapk` / `.apkm` 及普通 ZIP 里的 APK
- 从文件管理器点「打开」自动读取 → 解析 → 安装
- 选项：覆盖安装 `-r`、允许降级 `-d`
- 进度条 + 日志 + 结果弹窗（成功后可打开应用）

## 使用

1. 启动 Shizuku 并保留运行
2. 安装 APK，打开一次并允许 Shizuku 授权
3. 打开 `.xapk` / `.apks` 文件即可

## 构建

```sh
sh build.sh
# 产物：out/Shizuku安装器.apk
```

## License

[MIT](LICENSE)
