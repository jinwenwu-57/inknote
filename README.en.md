<p align="center"><img src="docs/images/en/hero.png" alt="Mohen: handwritten notes for Android e-ink tablets"></p>

<p align="center"><a href="README.md">简体中文</a> · <b>English</b></p>

<p align="center">
<a href="https://github.com/jinwenwu-57/mohen/releases/latest"><img src="https://img.shields.io/github/v/release/jinwenwu-57/mohen?style=flat&color=161616" alt="Latest version"></a>
<a href="https://github.com/jinwenwu-57/mohen/releases"><img src="https://img.shields.io/github/downloads/jinwenwu-57/mohen/total?style=flat&color=161616" alt="Downloads"></a>
<img src="https://img.shields.io/badge/Android-11%2B-161616" alt="Android 11 or later">
<a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache_2.0-161616" alt="Apache 2.0 license"></a>
<img src="https://img.shields.io/badge/root-not_needed-161616" alt="No root needed">
<a href="https://github.com/jinwenwu-57/mohen/stargazers"><img src="https://img.shields.io/github/stars/jinwenwu-57/mohen?style=flat&color=ffe14d" alt="Stars"></a>
</p>

<h3 align="center"><a href="https://github.com/jinwenwu-57/mohen/releases/download/v1.0/Mohen-1.0.apk">⬇ Download Mohen 1.0 (APK, 32 MB)</a></h3>

<p align="center"><a href="#install">Install</a> · <a href="#let-an-ai-install-it">Let an AI install it</a> · <a href="#before-you-start">Before you start</a> · <a href="#which-tablets-work">Which tablets work</a> · <a href="#build-it-yourself">Source</a> · <a href="https://github.com/jinwenwu-57/mohen/issues/new/choose">Feedback</a></p>

The built-in notes app on an Android e-ink tablet usually writes more smoothly than third-party apps, but it often lacks features. Mohen aims for both: **smooth writing and powerful features.**

Free and open source, no account, no ads. Your notes stay on your tablet.

<p align="center"><img src="docs/images/en/demo.gif" alt="Demo: handwriting, linked recordings, split screen, outlines, PDF notes, search, text boxes, backup"></p>

## What it does

<table>
<tr>
<td width="50%"><img src="docs/images/en/split.png" alt="A paper on the upper half, notes on the lower half"><br><b>Split screen, write in both</b><br>Open two notes or PDFs, stacked or side by side.</td>
<td width="50%"><img src="docs/images/en/sound.png" alt="A note with the playback bar of its recording"><br><b>Circle a word, hear that moment</b><br>Or jump from the recording to what you wrote at that time.</td>
</tr>
<tr>
<td width="50%"><img src="docs/images/en/outline.png" alt="Outline of a recorded lecture with times"><br><b>Recordings become text and an outline</b><br>Runs on the tablet, offline. The outline quotes what was said; tap a line to play it.</td>
<td width="50%"><img src="docs/images/en/search.png" alt="Search results from handwriting and a recording"><br><b>Search your handwriting</b><br>Titles, PDF text, text boxes and transcripts are searched too.</td>
</tr>
<tr>
<td width="50%"><img src="docs/images/en/write.png" alt="Handwritten lecture notes"><br><b>Six pens, and shapes that tidy themselves</b><br>Adjust width, color and opacity. Lasso, layers and pen-end eraser included.</td>
<td width="50%"><img src="docs/images/en/text.png" alt="A blue text box beside handwriting"><br><b>Text boxes and pictures</b><br>Choose font, size, color and opacity, or import your own fonts.</td>
</tr>
<tr>
<td width="50%"><img src="docs/images/en/translate.png" alt="A Chinese translation beside highlighted English"><br><b>Translate as you highlight</b><br>English and Chinese only. Turn it on in the settings. Scanned PDFs are not supported.</td>
<td width="50%"><img src="docs/images/en/shelf.png" alt="A folder with two backed-up notes"><br><b>Folders, with backup if you want it</b><br>To your own Google Drive or Dropbox. You choose what and when.</td>
</tr>
</table>

You can also import PDFs, pictures, audio or a whole folder, and export PDFs or editable originals.

## Install

You need Android 11 or later, a 64-bit ARM processor and a pen (Wacom EMR pens work).

1. Download [Mohen-1.0.apk](https://github.com/jinwenwu-57/mohen/releases/download/v1.0/Mohen-1.0.apk) on the tablet.
2. Open it in the file manager and allow installs from that source.
3. Open Mohen, tap **＋** at the top right, pick a template and write.

Update the same way, over the old version. **Don't uninstall first: that deletes the notes stored in the app.**

### Let an AI install it

You need a computer and an AI assistant that can run commands on it, such as Claude Code or Codex. Turn on USB or wireless debugging on the tablet, then send:

```text
Please install Mohen on my Android tablet, a (your model).
Read https://github.com/jinwenwu-57/mohen/blob/main/AGENTS.md first and follow its steps.
Check whether my tablet can run it, tell me the result and what you will do, and install only after I agree.
Don't root or flash the tablet, don't uninstall or disable any app, and don't open my notes.
Tell me step by step whenever I need to tap something on the tablet.
```

<details>
<summary><b>Install from the command line</b></summary>

```bash
adb devices                      # the tablet must show as "device"
adb install -r Mohen-1.0.apk  # -r updates and keeps your notes
```

SHA-256: `e8421ae247d32418859157c57cfed90aac5f518bba659f6642b119d0b061ad54`

</details>

## Before you start

> [!WARNING]
> **This is a beta. Back up important notes to the cloud, and keep another copy.**

- Cloud backup is off by default. To use it you first create a free client ID of your own; see [Cloud backup](docs/cloud-backup.md).
- The interface is in English unless your tablet is set to Chinese. Change it under **Sort and settings → Settings and backup… → 语言 / Language**. The PDF manual is in Chinese only.
- Notes from other apps come in as PDFs or pictures. You can write on them but not edit the old strokes.
- Language packs are downloaded on first use, and speech-to-text needs a 176 MB model. After that they work offline.
- Handwriting and speech recognition work for English and Chinese only.
- Recognition, translation and transcripts contain mistakes. Check anything important.
- Ask the people present before you record.

## Which tablets work

| Tablet | How it draws | Tested |
|---|---|---|
| Bigme inkNote Color+, Android 11 | Vendor pen interface | On the device |
| Android 11, 14 and 16 | Standard Android | Virtual tablets only |
| Other Bigme models | Some may support the vendor interface | Not yet |
| Boox, iFLYTEK and others | Probably standard Android | Not yet |

Tested on the device: writing, split screen, and folder backup, renaming and moving with a real Google Drive. Automatic folder backup, catching up after being offline, restoring, notes with several recordings, text boxes and opacity have only been tested on virtual tablets. Pen latency has not been measured.

## Build it yourself

The source is in [`app`](app): plain Java, no Gradle. You need JDK 17, Python 3.9 or later, and an Android SDK with `platforms;android-30` and `build-tools;34.0.0`. Set `JAVA_HOME` and `ANDROID_HOME`, then:

```bash
cd app
python build.py   # makes out/mohen.apk; the first run downloads about 150 MB of libraries
python test.py    # unit tests, no tablet needed
```

Your own build is signed with a test key from your computer, so it can't be installed over the version from this page. To change code or texts, see [CONTRIBUTING.md](CONTRIBUTING.md).

## Help make it better

I want Mohen to write smoothly on every model, and that takes reports from real tablets. The [device report](https://github.com/jinwenwu-57/mohen/issues/new/choose) takes two minutes and tells me what to improve next, so this free, open-source app can help more people. English is fine.

If you find it useful, a ⭐ helps other e-ink users find it too.

## Privacy

Mohen has no server. Notes leave the tablet only when you back them up or share them. Recognition, translation and transcription run on the tablet. Google ML Kit, which the app uses, sends Google usage data such as device information and the chosen languages, but by Google's [terms](https://developers.google.com/ml-kit/terms) not your content.

[Changelog](CHANGELOG.md) (Chinese) · [Third-party components](THIRD_PARTY.md) · Licensed under [Apache 2.0](LICENSE)
