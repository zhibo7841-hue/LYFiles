# 岚文件 · 本地发布构建

本预览版使用独立的 Android 应用标识 `com.lanyun.files`，版本名 `1.0.0-preview.1`、版本码 `1`。后续每个可分发更新都要递增版本码，并保留同一签名身份。应用可以与 Material Files 的包名共存。首次使用岚文件时请重新授权存储并配置网络位置、书签和显示偏好。应用不导入其他应用的私有数据或加密计数状态。

## 可独立构建的源码

检出审核通过的预览源码。Gradle Wrapper、依赖版本、应用及单元测试、SMBJ 适配和 ASM 变换、JNI、AIDL、CMake、R8 规则以及品牌资源均随源码提供。需要 JDK 17、匹配 `app/build.gradle` 的 Android SDK、Build Tools、NDK 和 SDK CMake。依赖已在本机缓存后可使用离线构建。首次准备缓存需要由构建者从配置的依赖仓库取得依赖。

```shell
./gradlew --offline --no-scan :app:assembleDebug :app:testDebugUnitTest :app:lintRelease :app:checkDebugDuplicateClasses :app:checkReleaseDuplicateClasses
```

Windows 使用 `gradlew.bat`。本预览支持 arm64-v8a、armeabi-v7a、x86 和 x86_64，最低 API 23。

## 正式签名与备份

使用岚文件专用的发布密钥。首次建立身份时，先检查已有签名档案。若确为首次，可在仓库以外的私有、非同步目录执行下面的命令，令 keytool 在本地终端隐藏输入密码。运行前确认目标文件不存在。文件和别名示例为 `LYFiles-release.jks` 和 `lyfiles`。

```shell
keytool -genkeypair -keystore LYFiles-release.jks -storetype JKS -alias lyfiles -keyalg RSA -keysize 3072 -validity 10958 -dname "CN=LY Files Release, O=LanYun Studio"
```

保管人应另存至少两份安全、可恢复的独立备份，并单独保管口令。用 `keytool -list -v -keystore <keystore> -alias <alias>` 核对公开指纹及有效期。已有发布密钥时复用原件或已核实的备份。更换密钥可能使已安装用户无法更新。私钥、签名密码和密钥库不属于公开源码或发行附件。

Release 使用项目的 `signing.gradle`。路径及别名可通过 `LYFILES_KEYSTORE`、`LYFILES_KEY_ALIAS` 或根据示例建立的本机 `signing.properties` 指定。该文件仅用于路径和别名。密码经一次构建进程的环境传递，支持不同的私钥密码。可用 `LYFILES_CERT_SHA256` 固定预期公开指纹。以下 PowerShell 示例在本机终端执行，关闭后不保留会话秘密。构建前查看 dry-run 计划，确认只有预期本地任务。

```powershell
$env:LYFILES_KEYSTORE = Read-Host 'Existing private keystore path'
$env:LYFILES_KEY_ALIAS = Read-Host 'Release alias'
$env:LYFILES_CERT_SHA256 = Read-Host 'Expected certificate SHA-256'
try {
    $env:LYFILES_STORE_PASSWORD = [Net.NetworkCredential]::new('', (Read-Host 'Keystore password' -AsSecureString)).Password
    $env:LYFILES_KEY_PASSWORD = [Net.NetworkCredential]::new('', (Read-Host 'Key password (empty for same)' -AsSecureString)).Password
    .\gradlew.bat --offline --no-scan --no-configuration-cache --no-daemon :app:assembleRelease --dry-run
    if ($LASTEXITCODE -ne 0) { throw 'Release plan failed' }
    if ((Read-Host 'Type BUILD after reviewing local tasks') -ceq 'BUILD') {
        .\gradlew.bat --offline --no-scan --no-configuration-cache --no-daemon :app:assembleRelease
        if ($LASTEXITCODE -ne 0) { throw 'Release build failed' }
    }
} finally {
    Remove-Item Env:LYFILES_STORE_PASSWORD,Env:LYFILES_KEY_PASSWORD -ErrorAction SilentlyContinue
}
```

正式身份校验要求可用的专用私钥条目，并拒绝 Android 调试证书。缺少凭据时 Release 打包明确失败。Release 启用 R8 及资源裁剪。归档本次构建对应的 `app/build/outputs/mapping/release/mapping.txt` 与本项目未剥离的 JNI 调试符号，以便日后在本机诊断。

## 交付核验

1. 在干净的已审查提交上构建，记录提交、工具版本、版本号、应用标识及 ABI。
2. 用 SDK 的 `aapt2 dump badging` 及打包 Manifest 核对身份、名称、版本和组件。校验 ZIP CRC，并运行 `zipalign -c -P 16 4 <apk>` 与 `apksigner verify --verbose --print-certs <apk>`。按字节计算 APK 的 SHA-256 并与交付副本核对。
3. 验证首次安装、并存、同签更新、文件提供方、文件作业和网络位置。记录设备覆盖范围、实际结果和未验证项。只使用专用测试数据。
4. 发布前再次检查公开分支和标签的全部可达对象，确认 APK 与完整对应源码配套。已知 SMB 稳定性和网络认证风险见项目首页。公开发布及其范围由维护者单独决定。
