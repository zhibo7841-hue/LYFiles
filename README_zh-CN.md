# 岚文件 · LY Files

<img src="app/src/main/res/mipmap-xxxhdpi/launcher_icon.png" width="96" height="96" alt="岚文件应用图标">

[English](README.md)

岚文件是 LanYun Studio 基于 Hai Zhang 的 Material Files 独立开发的 Android 文件管理器。当前预览版为 1.0.0-preview.1，支持 Android 6.0（API 23）及以上版本。

## 主要功能

- 浏览本地存储及 Android 文档提供方。支持列表、三档网格密度和多选。
- 复制、剪切、重命名和删除文件，查看后台传输进度及实时速度。
- 连接 SMB、FTP／FTPS／FTPES、SFTP 和 WebDAV 服务器。需要时可在手机上启动 FTP 服务。
- 查看图片、编辑文本、创建及解压归档、检查 APK 属性和文件校验和。在具备条件的设备上可使用 Root 或 Shizuku。

## 下载与初次使用

预览版正式发布后，此处将提供 APK 下载入口。岚文件使用独立包名 `com.lanyun.files`，可与 Material Files 及此前的内部版本共存。首次使用请重新授权存储访问，并按需设置网络连接、书签和显示偏好。[构建与签名说明](docs/RELEASE_PROCESS.md)

## 预览版已知限制

- **SMB 的 P1 稳定性问题仍阻塞公开发布验收。** 网络长时间无响应时，服务端文件句柄可能保留至会话关闭。底层套接字阻塞发送缺少应用层硬截止时间。复制失败或取消后，目标可能只写入了一部分，重试前请核对目标文件。
- SFTP 连接目前接受服务端提供的主机密钥，缺少身份核验。保存的网络凭据缺少额外的应用层加密，并可能进入系统备份。手机 FTP 服务默认允许匿名登录和写入，启动前请检查共享目录和访问设置。[隐私说明](PRIVACY.md)

## 项目来源与许可证

原作者版权所有 © 2018 Hai Zhang。截至 2026-12-02，LanYun Studio 的修改包括独立应用身份与品牌图标、SMB 传输、文件列表与传输交互，以及移除第三方统计和崩溃上报。源码保留原有版权声明，项目按 GPL-3.0-or-later 授权。[上游 Material Files](https://github.com/zhanghai/MaterialFiles) · [许可证](LICENSE) · [第三方许可声明](app/src/main/res/raw/licenses.xml)
