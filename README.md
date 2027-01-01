<p align="center"><img src="docs/images/hero.png" alt="Mohen 墨痕：安卓电纸书上的手写笔记"></p>

<p align="center"><b>简体中文</b> · <a href="README.en.md">English</a></p>

<p align="center">
<a href="https://github.com/jinwenwu-57/mohen/releases/latest"><img src="https://img.shields.io/github/v/release/jinwenwu-57/mohen?style=flat&label=%E7%89%88%E6%9C%AC&color=161616" alt="最新版本"></a>
<a href="https://github.com/jinwenwu-57/mohen/releases"><img src="https://img.shields.io/github/downloads/jinwenwu-57/mohen/total?style=flat&label=%E4%B8%8B%E8%BD%BD&color=161616" alt="下载次数"></a>
<img src="https://img.shields.io/badge/安卓-11_以上-161616" alt="安卓 11 以上">
<a href="LICENSE"><img src="https://img.shields.io/badge/许可-Apache_2.0-161616" alt="Apache 2.0 许可"></a>
<img src="https://img.shields.io/badge/Root-不需要-161616" alt="不需要 Root">
<a href="https://github.com/jinwenwu-57/mohen/stargazers"><img src="https://img.shields.io/github/stars/jinwenwu-57/mohen?style=flat&label=Star&color=ffe14d" alt="Star 数"></a>
</p>

<h3 align="center"><a href="https://github.com/jinwenwu-57/mohen/releases/download/v1.0/Mohen-1.0.apk">⬇ 下载 Mohen 1.0（APK，32 MB）</a></h3>

<p align="center"><a href="#安装">安装</a> · <a href="#让-ai-帮你装">让 AI 帮你装</a> · <a href="#使用须知">使用须知</a> · <a href="#哪些平板能用">哪些平板能用</a> · <a href="#常见问题">常见问题</a> · <a href="Mohen-manual.pdf">说明书</a> · <a href="#自己编译">源代码</a> · <a href="https://github.com/jinwenwu-57/mohen/issues/new/choose">反馈</a></p>

安卓电纸书自带的笔记写着跟手，功能却常常不够。Mohen 墨痕想把两样都做好：**上面看论文，下面记笔记；圈住一行字，就能听到写它时的录音。** 没有账号，没有广告，代码公开，笔记存在你自己的平板上。

<p align="center"><img src="docs/images/demo.gif" alt="演示：手写笔记、录音对照、批注 PDF、划词翻译、分屏、文本框、搜索"></p>

## 能做什么

<table>
<tr>
<td width="50%"><img src="docs/images/split.png" alt="上半屏是论文，下半屏是笔记"><br><b>分屏，两边都能写</b><br>同时打开两本笔记或 PDF，上下或左右排列。</td>
<td width="50%"><img src="docs/images/sound.png" alt="笔记下方的录音播放条"><br><b>圈住字，听当时的录音</b><br>也能从录音跳回写字的地方。录音可以离线转成文字和提纲。</td>
</tr>
<tr>
<td><img src="docs/images/translate.png" alt="荧光笔划过英文，旁边出现译文"><br><b>划过英文，译文就在旁边</b><br>用荧光笔划 PDF 里的英文即可，扫描版 PDF 除外。</td>
<td><img src="docs/images/search.png" alt="搜索手写内容的结果"><br><b>手写的字也能搜</b><br>书名、PDF 正文、文本框和录音文字稿一起搜。</td>
</tr>
<tr>
<td><img src="docs/images/write.png" alt="手写课堂笔记"><br><b>六种笔，画图自动变规整</b><br>粗细、颜色、透明度都能调，还有套索、图层和笔尾橡皮。</td>
<td><img src="docs/images/text.png" alt="手写笔记旁边的蓝色文本框"><br><b>文本框，字体随你换</b><br>点一下页面就能打字。字体、字号、颜色、透明度都能调，也能导入自己的字体。图片也能调透明度，让下面的字透出来。</td>
</tr>
</table>

**文件夹和云备份**：传到你自己的 Google Drive 或 Dropbox。传哪些、什么时候传，由你决定。

<p align="center"><img src="docs/images/shelf.png" width="70%" alt="书架上的文件夹和笔记"></p>

还可以导入 PDF、图片、声音文件，或官方笔记导出的整个文件夹；导出 PDF 或可编辑原件。

## 安装

需要：安卓 11 或更高版本、64 位 ARM 处理器、手写笔（包括 Wacom 电磁笔）。

### 在平板上直接装

1. 用平板的浏览器下载 [Mohen-1.0.apk](https://github.com/jinwenwu-57/mohen/releases/download/v1.0/Mohen-1.0.apk)，或在电脑上下载后拷过去。
2. 在文件管理里点开它。系统询问时，允许安装这个来源的应用。
3. 打开墨痕，点右上角的 **＋**，选一种模板，开始写。

以后更新也是这样，直接覆盖安装。**不要先卸载，卸载会删掉应用里的笔记。**

### 让 AI 帮你装

适合不熟悉安卓安装的人。你需要一台电脑，以及能在电脑上执行命令的 AI 助手，例如 Claude Code 或 Codex。网页版聊天机器人只能告诉你步骤，不能替你装。

1. 在平板的「设置 → 关于平板」里，连点「版本号」7 次，打开开发者选项。
2. 用数据线把平板接到电脑，在开发者选项里打开「USB 调试」。没有数据线就打开「无线调试」，让平板和电脑连同一个 Wi-Fi。
3. 填好型号，把下面这段发给 AI：

```text
请帮我把 Mohen 墨痕装到我的安卓平板上，型号是（填你的型号）。
先读 https://github.com/jinwenwu-57/mohen/blob/main/AGENTS.md ，按里面的步骤做。
先检查平板能不能装，告诉我结果和你要做的事，我同意后再安装。
不要 Root，不要刷机，不要卸载或停用任何应用，不要打开我的笔记。
需要我在平板上点的地方，一步一步告诉我。
```

平板弹出「允许 USB 调试吗？」或安装确认时，要你自己点。装完后可以关掉调试。

<details>
<summary><b>自己用命令行装</b></summary>

```bash
adb devices                      # 平板显示为 device 才算连上
adb install -r Mohen-1.0.apk  # -r 表示覆盖安装，保留笔记
```

`adb` 在 Google 的 [Platform-Tools](https://developer.android.com/tools/releases/platform-tools) 里。

安装包的 SHA-256：

```text
e8421ae247d32418859157c57cfed90aac5f518bba659f6642b119d0b061ad54
```

</details>

## 使用须知

> [!WARNING]
> **这是测试版，重要笔记请另外留一份。**

- **更新时不要卸载。** 直接覆盖安装，笔记会保留。
- **云备份默认关闭。** 第一次用要先申请一个免费的登录编号，步骤在 [说明书](Mohen-manual.pdf) 第 13–14 页。
- **旧笔记只能当背景。** 官方笔记要先导出成 PDF 或图片再导入，可以在上面写，不能逐笔修改。
- **第一次识别、翻译要联网**下载语言包；录音转文字要下载 176 MB 的语音包。之后离线也能用。
- **识别、翻译和转文字会出错**，重要内容请对照原文。
- **分屏只能放墨痕里的笔记或 PDF。** 和其他应用并排，要用平板系统的分屏，可能没有全屏跟手。
- **录音前**请先征得在场的人同意。

## 按钮在哪

<p align="center"><img src="docs/images/buttons-shelf.png" width="49%" alt="书架页的按钮：右上角依次是搜索、全部录音、多选、导入、排序设置、新建笔记"> <img src="docs/images/buttons-page.png" width="49%" alt="写字页的工具栏按钮"></p>

全部功能见 [使用说明书（PDF，17 页）](Mohen-manual.pdf)。

## 哪些平板能用

| 平板 | 书写方式 | 测试情况 |
|---|---|---|
| Bigme inkNote Color+，安卓 11 | 厂商手写接口 | 实机检测 |
| 安卓 11、14、16 | 通用方式 | 只在虚拟平板上测过 |
| 其他 Bigme | 部分机型可能能用厂商手写接口 | 还没有实机测试 |
| Boox、科大讯飞等 | 预计用通用方式 | 还没有实机测试 |

实机检测过的有：书写、分屏，以及用真实 Google Drive 备份文件夹、改名和移动。文件夹自动备份、断网后补传、云端恢复，多段录音和笔迹的对应，以及文本框和透明度，目前只在虚拟平板上测过。书写延迟还没有测量，所以这里不写毫秒数。

<details>
<summary><b>你的平板写起来不跟手？让 AI 查一下能不能适配</b></summary>

把平板连上电脑，填好型号，发给 Claude Code 或 Codex。查到的结果欢迎贴到 [机型反馈](https://github.com/jinwenwu-57/mohen/issues/new/choose)。

```text
我有一台安卓电纸书，型号是（填你的型号），无线调试已和这台电脑配对。请查清它的原厂手写能力，写一份给第三方笔记应用用的适配说明。
限制：先只读检查。不 Root、不刷机、不改系统文件、不停用系统应用、不打开我的笔记。要安装东西先问我。
1. 记录安卓版本、处理器、屏幕，笔的压感、悬停和橡皮。
2. 找出原厂笔记用的手写接口，查有没有官方开发包，第三方应用能不能调用。
3. 分清：能直接用的、只能模拟的、拿不到的，都附证据。
4. 我同意后，用单独的小应用试写。原厂接口失败就退回安卓标准方式。
5. 写明型号、系统版本、接口、调用方法和风险。
```

</details>

## 常见问题

**会不会弄坏平板或原来的笔记？**
墨痕是普通应用，不 Root，也不改系统和自带笔记。想用旧笔记，导出后再导入，原件不动。

**笔记存在哪里？能带走吗？**
存在平板上，每本在 `Documents/Mohen/备份` 里还有一份。可以导出成 PDF 或可编辑的原件。

**界面有英文吗？**
有。平板系统是中文就显示中文，其他语言显示英文；也可以在「设置 → 语言 / Language」里自己选。手写识别支持中文和英文。

**写起来和自带笔记一样跟手吗？**
接上厂商手写接口的平板，用的是同一条低延迟通道；其他平板用安卓标准方式，取决于平板本身。我们还没有测出具体延迟。

## 接下来想做

- [ ] 在更多真机上测试：其他 Bigme、Boox、科大讯飞
- [ ] 接入 Boox 的官方手写开发包
- [ ] 云备份登录不用自己申请编号
- [ ] 书签、双页对照、尺子

想先要哪个，到 [Issues](https://github.com/jinwenwu-57/mohen/issues) 说一声。

## 隐私

- 墨痕没有自己的服务器。笔记存在平板上，只有你选择云备份或主动分享时才会发出。
- 手写识别、翻译和录音转文字都在平板上进行。
- 应用使用 Google ML Kit，它会向 Google 发送设备信息、性能和所选语言等使用数据。按 Google 的条款，输入内容和识别结果不会发给 Google，见 [ML Kit 条款](https://developers.google.com/ml-kit/terms)。

## 自己编译

源代码在 [`app`](app) 文件夹，用 Java 写成，不需要 Gradle。准备好 JDK 17、Python 3.9 以上，以及安卓 SDK 的 `platforms;android-30` 和 `build-tools;34.0.0`，设好 `JAVA_HOME` 和 `ANDROID_HOME`，然后：

```bash
cd app
python build.py   # 生成 out/mohen.apk，第一次会下载约 150 MB 的依赖
python test.py    # 单元测试，不需要平板
```

自己编译的包用的是你电脑上的测试签名，不能覆盖安装到这里下载的版本上。想改代码或翻译，见 [CONTRIBUTING.md](CONTRIBUTING.md)。

## 一起把它做好

**最需要的是真机反馈。** 装上写一页，花两分钟填 [机型反馈](https://github.com/jinwenwu-57/mohen/issues/new/choose)，同款平板的人就知道能不能用。觉得有用，点个 ⭐ Star，能让更多电纸书用户看到它。

遇到问题时，请写明平板型号、安卓版本和出问题前做了什么。不要上传私人笔记。

每个版本改了什么，见 [更新记录](CHANGELOG.md)。用到的第三方组件和许可，见 [THIRD_PARTY.md](THIRD_PARTY.md)。

源代码按 [Apache 2.0](LICENSE) 许可公开。
