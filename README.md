# LY Files · 岚文件

<img src="app/src/main/res/mipmap-xxxhdpi/launcher_icon.png" width="96" height="96" alt="LY Files app icon">

[简体中文](README_zh-CN.md)

LY Files is an independent Android file manager from LanYun Studio, based on Material Files by Hai Zhang. Preview 1.0.0-preview.1 supports Android 6.0 (API 23) and later.

## Features

- Browse local storage and Android document providers. Use list or grid view, adjust grid density and select multiple items.
- Copy, move, rename and delete files. Follow background transfers with progress and speed indicators.
- Browse SMB, FTP/FTPS/FTPES, SFTP and WebDAV servers. Start a phone-hosted FTP server when needed.
- View images, edit text, create and extract archives, and inspect APKs and file checksums. Root and Shizuku access are available on supported setups.

## Download and setup

The APK download link will be added here after publication. The preview uses the independent package `com.lanyun.files`. It can coexist with Material Files and earlier internal builds. Grant storage access and configure connections, bookmarks and display preferences separately in LY Files. [Build and signing instructions](docs/RELEASE_PROCESS.md)

## Known preview limitations

- **SMB has an open P1 reliability issue that blocks public-release acceptance.** A long network stall can leave a server handle open until the session closes. A blocked socket write has no application-enforced deadline. A failed or cancelled copy can leave a partial destination. Check the destination before retrying.
- SFTP currently accepts the server’s host key without verifying its identity. Saved network credentials can enter system backups and have no extra application-level encryption. The phone’s FTP server initially allows anonymous login and writes. Review its settings and shared directory before starting it. [Privacy information](PRIVACY.md)

## Source and license

Copyright © 2018 Hai Zhang. LanYun Studio’s changes through 2026-12-02 include the LY Files identity and artwork, SMB transfers, file-list and transfer controls, and removal of third-party analytics and crash reporting. Original copyright notices remain in the source. The project is licensed under GPL-3.0-or-later. [Upstream Material Files](https://github.com/zhanghai/MaterialFiles) · [License](LICENSE) · [Third-party notices](app/src/main/res/raw/licenses.xml)
