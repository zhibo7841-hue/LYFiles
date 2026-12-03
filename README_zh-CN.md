# 岚文件 · LY Files

<img src="app/src/main/res/mipmap-xxxhdpi/launcher_icon.png" width="96" height="96" alt="岚文件应用图标">

[English](README.md)

简洁高效的 Android 文件管理器，轻松管理本地与网络文件。岚文件 1.0.0 由 LanYun Studio 开发，支持 Android 6.0（API 23）及以上版本。

## 主要功能

- 在 Material 风格的列表或网格中浏览本地存储与 Android 文档提供方。常见手机竖屏下，大、中、小图标每行分别显示 3、4、5 项，默认使用中档。可为单个文件夹保存独立的显示设置。
- 在后台复制、剪切和粘贴文件，查看实时传输速度与进度。SMB 复制采用较大的读写块，并支持多个请求并行等待响应。
- 连接 SMB、FTP／FTPS／FTPES、SFTP 和 WebDAV 服务器，也可以在手机上启动 FTP 服务。
- 多选、重命名和删除文件，查看图片、编辑文本、创建及解压归档、检查 APK 属性与文件校验和。在具备条件的设备上可以使用 Root 或 Shizuku。
- 应用不集成 Firebase Analytics、Crashlytics 或替代的统计和崩溃上报服务。[隐私说明](PRIVACY.md)

## 下载

从发行页下载 `LYFiles-1.0.0.apk` 和 `SHA256SUMS.txt`。安装前可用校验文件核对 APK 的 SHA-256。[岚文件 1.0.0 发行页](https://github.com/zhibo7841-hue/LYFiles/releases/tag/v1.0.0)

应用包名为 `com.lanyun.files`。已安装 LanYun Studio 同签名旧版岚文件的用户可以直接覆盖安装，保留原有设置。首次使用时，请授予存储访问权限，并按需添加网络位置。[构建与签名说明](docs/RELEASE_PROCESS.md)

## 已知限制

- 网络长时间无响应时，共用该连接的传输可能一起失败。Android 解除阻塞写入和服务器释放文件句柄所需的时间尚未独立验证。
- 复制或移动失败可能留下残件或名称以 .ly-move- 开头的临时目录。重试前请核对源和目标。从 SFTP 等位置移出文件时，如果另一位写入者同时用同名文件替换源，替换文件可能被误删。显式覆盖已有文件后，传输失败可能丢失原目标内容。
- SFTP 当前接受服务器提供的主机密钥，缺少身份核验。已保存的连接凭据缺少额外的应用层加密，并可能进入系统备份。
- 手机 FTP 服务默认允许匿名登录和写入。启动前请检查共享目录和访问设置。

## 项目来源与许可证

岚文件基于 Hai Zhang 的 Material Files。原作者版权所有 © 2018 Hai Zhang。截至 2026-12-04，LanYun Studio 的修改包括独立应用身份与品牌图标、SMB 传输、网格与文件列表、传输信息显示，以及移除第三方统计和崩溃上报。项目按 GPL-3.0-or-later 授权。[上游 Material Files](https://github.com/zhanghai/MaterialFiles) · [许可证](LICENSE) · [第三方许可声明](app/src/main/res/raw/licenses.xml)
