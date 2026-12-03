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

The release page is the download location for `LYFiles-1.0.0.apk` and `SHA256SUMS.txt`. Check the APK against the checksum before installing. [LY Files 1.0.0 release](https://github.com/zhibo7841-hue/LYFiles/releases/tag/v1.0.0)

The package is `com.lanyun.files`. Users upgrading a previous LY Files installation signed by LanYun Studio can install over it and keep their settings. First-time users should grant storage access and add their network locations. [Build and signing instructions](docs/RELEASE_PROCESS.md)

## Known limitations

- If a network connection stalls, the affected transfers may stop together. The time needed for Android to unblock a write and for the server to release open files has not been independently verified.
- A failed move or copy can leave partial files or a temporary folder whose name starts with .ly-move-. Check both locations before retrying. When moving from a provider such as SFTP, another writer replacing the source under the same name can cause the replacement to be deleted. Overwriting an existing file can lose its previous contents if the transfer fails.
- SFTP currently accepts the server's host key without verifying its identity. Saved connection credentials have no additional application-level encryption and can be included in system backups.
- The phone's FTP server initially permits anonymous login and writes. Review the shared directory and access settings before starting it.

## Source and license

LY Files is based on Material Files by Hai Zhang. Copyright © 2018 Hai Zhang. Through 2026-12-04, LanYun Studio's changes include the LY Files identity and artwork, SMB transfers, grid and file-list controls, transfer reporting, and removal of third-party analytics and crash reporting. LY Files is licensed under GPL-3.0-or-later. [Upstream Material Files](https://github.com/zhanghai/MaterialFiles) · [License](LICENSE) · [Third-party notices](app/src/main/res/raw/licenses.xml)
