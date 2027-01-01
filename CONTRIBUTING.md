# Contributing

中文、English 都可以。

**最有用的是真机反馈** · Reports from real tablets help most: [open an issue](https://github.com/jinwenwu-57/mohen/issues/new/choose). Please never attach private notes or keys.

## Build and test

See [Build it yourself](README.en.md#build-it-yourself) / [自己编译](README.md#自己编译). Run `python test.py` before a pull request; the same checks run on GitHub.

`libs.py` downloads the libraries and checks the fixed ones by SHA-256. Builds contain 64-bit ARM code only, so an x86 emulator can't run them.

## Where things are

| Folder in `app/src/com/inkdesk/note` | Contents |
|---|---|
| `ink` | The page on screen, pens, erasing. `Panel` is the part that differs between tablets |
| `model` | Notes, pages and their file format. Every stroke is written to disk at once |
| `ui` | Screens and menus |
| `rec` | Recording, speech to text, outlines |
| `search` | Handwriting recognition, search index, translation |
| `sync` | Backup to Google Drive and Dropbox |
| `io` | Import, export, PDF |

**支持新的平板 · Supporting another tablet**: add a subclass of `Panel` and choose it in `Panel.java`. Without one, Mohen uses `StandardPanel`, which needs only public Android interfaces.

## Texts and translations

Texts are written in Chinese in the code, as `T.s("中文")`. `app/assets/lang/en.txt` holds one line per text: Chinese, a tab, English. `LangTest` fails if a text is missing there.

Better English is welcome: just edit that file. For another language, add `xx.txt` beside it and the choice in `App.language` and `SettingsActivity`.

## Rules

- Notes must survive a crash at any moment. Changes to `model` or `sync` need a test.
- Backup never deletes anything in the cloud.
- No root, no changes to the system, no analytics of our own.

Contributions are licensed under [Apache 2.0](LICENSE).
