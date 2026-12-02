# 岚文件 / LY Files 隐私说明

本说明适用于 LanYun Studio 基于 Material Files 独立开发的岚文件 1.0.0-preview.1。

## 诊断与统计

本预览版已移除 Firebase Analytics、Crashlytics 及原生崩溃处理组件。应用未接入替代的遥测或崩溃上报服务。文件操作失败时，应用仍可显示错误信息并向 Android 本地日志写入异常。日志可能包含相关路径或错误细节。

## 文件、连接与系统服务

- 应用使用设备存储权限和用户授出的文档访问权限管理文件。使用远程位置时，应用按所选协议与目标服务器交换认证信息、目录、文件属性及所需文件内容。局域网名称服务和发现也可能发生网络通信。手机 FTP 服务由用户启动。
- 网络位置、书签和显示偏好保存在应用私有存储。部分连接设置包含密码、令牌或私钥。系统备份及设备迁移可能包含这些设置，具体取决于系统与设备配置。
- 查看带地理坐标的图片或视频属性时，应用可将坐标交给 Android 的地理编码服务以显示地址。该服务是否联网以及使用哪个提供方取决于设备。
- 使用“打开”或“分享”时，接收应用可按授予的 URI 权限访问相应文件，部分打开路径包含写权限。访问关于页中的外部链接会交由所选处理应用打开。

## 上游项目

Material Files 的原作者为 Hai Zhang。关于页保留原项目链接、上游隐私政策及开源许可证。[Material Files](https://github.com/zhanghai/MaterialFiles) · [上游隐私政策](https://github.com/zhanghai/MaterialFiles/blob/master/PRIVACY.md)

## English

LY Files 1.0.0-preview.1 is an independent derivative of Material Files by LanYun Studio. This version removes Firebase Analytics, Java and native Crashlytics, and their reporting integrations. It has no replacement telemetry or crash-reporting service. File jobs still display errors and can write exception details, including paths, to Android's local logs.

LY Files uses device storage permissions and document grants to manage files. Remote file operations exchange credentials, directory information and file data with the selected server. Local name services and network discovery can also communicate over the network. Users start the phone's FTP server explicitly.

Connection settings, bookmarks and preferences are stored in private app storage. Connection settings can include passwords, tokens or private keys. System backup and device transfer may include these settings, depending on device configuration. When media properties include coordinates, Android's geocoding service can resolve an address using a device-dependent provider. Opening or sharing a file grants the receiving app access to its URI, including write access on some open paths. External links open in the selected handler.
