# LY Files · 岚文件

<img src="app/src/main/res/mipmap-xxxhdpi/launcher_icon.png" width="96" height="96" alt="LY Files app icon">

[简体中文](README_zh-CN.md)

A lightweight Android file manager for local and network files. LY Files 1.0.0 is developed by LanYun Studio and supports Android 6.0 (API 23) and later.

## Features

- Browse local storage and Android document providers in a Material-style list or grid. On a typical portrait phone, large, medium and small icons fit three, four and five items per row. Medium is the default. Save a different view for an individual folder.
- Copy files, or cut and paste to move them. Follow background transfer progress and speed in real time. SMB transfers use larger reads and writes and can overlap requests during a copy.
- Connect to SMB, FTP/FTPS/FTPES, SFTP and WebDAV servers, or start an FTP server on the phone.
- Select multiple files, rename or delete them, view images, edit text, create and extract archives, and inspect APKs and file checksums. Root and Shizuku access are available on supported setups.
- The app includes no Firebase Analytics, Crashlytics or replacement analytics and crash-reporting service. [Privacy information](PRIVACY.md)

## Download

The release page is the download location for `LYFiles-1.0.0.apk` and `SHA256SUMS.txt` once published. Check the APK against the checksum before installing. [LY Files 1.0.0 release](../../releases/tag/v1.0.0)

The package is `com.lanyun.files`. Users upgrading a previous LY Files installation signed by LanYun Studio can install over it and keep their settings. First-time users should grant storage access and add their network locations. [Build and signing instructions](docs/RELEASE_PROCESS.md)

## Known limitations

- **An open P1 SMB reliability issue blocks public-release acceptance.** During a prolonged network stall, a server file handle can remain open until the session closes. A blocked socket write has no application-enforced deadline. Failed or cancelled copies can leave partial destination files. Check the destination before retrying.
- SFTP currently accepts the server's host key without verifying its identity. Saved connection credentials have no additional application-level encryption and can be included in system backups.
- The phone's FTP server initially permits anonymous login and writes. Review the shared directory and access settings before starting it.

## Source and license

LY Files is based on Material Files by Hai Zhang. Copyright © 2018 Hai Zhang. Through 2026-12-03, LanYun Studio's changes include the LY Files identity and artwork, SMB transfers, grid and file-list controls, transfer reporting, and removal of third-party analytics and crash reporting. LY Files is licensed under GPL-3.0-or-later. [Upstream Material Files](https://github.com/zhanghai/MaterialFiles) · [License](LICENSE) · [Third-party notices](app/src/main/res/raw/licenses.xml)
