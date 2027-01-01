# 给 AI 助手：帮用户安装 Mohen 墨痕

你在用户的电脑上运行，要把 Mohen 墨痕安装到用户的安卓平板。按顺序做，每一步都看实际输出，不要猜。用用户的语言交流，少用术语。

(Instructions for AI assistants that install the app. Talk to the user in their own language. To work on the source code instead, read [CONTRIBUTING.md](CONTRIBUTING.md).)

## 规则

- 第 1–3 步只读。第 4 步安装前，告诉用户检查结果和将要做的事，等用户同意。
- 不 Root、不刷机、不解锁 Bootloader、不改系统设置，不卸载或停用任何应用。
- **不要卸载已有的墨痕，也不要清除它的数据**，否则笔记会丢。
- 不打开、不截图、不复制用户的笔记。
- 平板上的确认框由用户自己点。配对码只用一次，不要写进文件。
- 每条 `adb` 命令都带 `-s <序列号>`。

## 版本信息

| 项目 | 值 |
|---|---|
| 版本 | 1.0（versionCode 18） |
| 包名 | `com.inkdesk.note` |
| 安装包 | <https://github.com/jinwenwu-57/mohen/releases/download/v1.0/Mohen-1.0.apk> |
| SHA-256 | `e8421ae247d32418859157c57cfed90aac5f518bba659f6642b119d0b061ad54` |
| 要求 | 安卓 11（API 30）以上，处理器支持 `arm64-v8a` |

## 1. 准备 adb

运行 `adb version`。没有的话，从 Google 官方页面下载 Platform-Tools 并解压，不要用其他来源：<https://developer.android.com/tools/releases/platform-tools>

## 2. 连接平板

请用户在「设置 → 关于平板」连点「版本号」7 次，打开开发者选项。

- **数据线**：打开「USB 调试」，接上电脑，请用户在平板上点「允许」。
- **无线**：平板和电脑连同一个 Wi-Fi，打开「无线调试」。
  1. 请用户点「使用配对码配对设备」，读出那里的地址和 6 位配对码，运行 `adb pair <地址:配对端口> <配对码>`。
  2. 再读出「无线调试」主界面上的地址，运行 `adb connect <地址:连接端口>`。两个端口不一样。

`adb devices -l` 显示 `device` 才算连上。显示 `unauthorized` 时，请用户在平板上点「允许」。有多台设备时，问用户是哪一台。

## 3. 检查（只读）

```bash
adb -s <序列号> shell getprop ro.product.model
adb -s <序列号> shell getprop ro.build.version.sdk      # 要 30 或更大
adb -s <序列号> shell getprop ro.product.cpu.abilist    # 要包含 arm64-v8a
adb -s <序列号> shell df -h /data                       # 建议至少剩 500 MB
adb -s <序列号> shell dumpsys package com.inkdesk.note  # 看 versionCode；没有就是没装过
```

- 系统版本或处理器不符合：告诉用户装不了，停止。
- 已装 versionCode 18 或更高：不用再装，停止。
- versionName 是 1.1 到 1.15、应用名是 InkNote：这是改名前的旧版，versionCode 更小，可以直接覆盖更新。
- 已装旧版：这次是覆盖安装，笔记会保留。请用户先退出正在写的笔记、停止录音，并确认重要笔记已有备份。

## 4. 下载、校验、安装

下载安装包，计算 SHA-256，和上面的值比对。**不一致就停止，不要安装。**

```bash
curl -L -o Mohen-1.0.apk https://github.com/jinwenwu-57/mohen/releases/download/v1.0/Mohen-1.0.apk
sha256sum Mohen-1.0.apk                               # Linux
shasum -a 256 Mohen-1.0.apk                           # macOS
Get-FileHash Mohen-1.0.apk -Algorithm SHA256          # Windows PowerShell（下载时用 curl.exe）
```

用户同意后：

```bash
adb -s <序列号> install -r Mohen-1.0.apk
```

| 出错信息 | 怎么办 |
|---|---|
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 平板上有签名不同的同名应用。**停下来，不要卸载**，告诉用户去仓库反馈 |
| `INSTALL_FAILED_VERSION_DOWNGRADE` | 已经装了更新的版本，不用处理 |
| `INSTALL_FAILED_NO_MATCHING_ABIS`、`INSTALL_FAILED_OLDER_SDK` | 平板不符合要求，装不了 |
| `INSTALL_FAILED_INSUFFICIENT_STORAGE` | 请用户自己腾出空间，不要替用户删文件 |
| `INSTALL_FAILED_USER_RESTRICTED` | 平板拦截了安装。请用户看看屏幕上有没有确认框，或开发者选项里有没有「USB 安装」开关 |
| `device offline`、找不到设备 | 重新打开调试再连接；无线调试的端口每次会变 |

命令行装不上时，把安装包拷到平板，请用户在文件管理里点开：`adb -s <序列号> push Mohen-1.0.apk /sdcard/Download/`

## 5. 确认装好

```bash
adb -s <序列号> shell dumpsys package com.inkdesk.note   # versionName 应为 1.0
adb -s <序列号> shell am start -n com.inkdesk.note/.ui.LibraryActivity
adb -s <序列号> logcat -d -b crash                       # 不应有 com.inkdesk.note
```

问用户平板上是否出现了标题为「笔记」（英文界面是 Notes）的书架页，再请用户新建一本笔记写几个字。

## 6. 告诉用户

- 点右上角的 ＋ 新建笔记；旧资料从「导入」图标放进来。
- 「排序和设置 → 设置与备份…」里的「书写方式」，显示用的是厂商接口还是通用方式。
- 这是测试版，重要笔记另外留一份。以后更新直接覆盖安装，不要卸载。
- 云备份默认关闭，登录要用户自己完成，步骤在 `Mohen-manual.pdf` 第 13–14 页，英文版在 `docs/cloud-backup.md`。不要向用户索要密钥或密码。
- 不再需要电脑连接时，关掉「USB 调试」或「无线调试」。

只报告你实际看到的结果。没确认的就说没确认。
