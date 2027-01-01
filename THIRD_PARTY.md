# 第三方组件

墨痕自己的代码按 [Apache 2.0](LICENSE) 许可。它使用了下列组件，各自按原许可使用。许可全文在 [licenses](licenses) 文件夹。

| 组件 | 用途 | 许可 |
|---|---|---|
| [PDFium](https://pdfium.googlesource.com/pdfium/) | 显示 PDF | [BSD 3-Clause、Apache 2.0](licenses/PDFium.txt) |
| [PdfiumAndroidKt](https://github.com/johngray1965/PdfiumAndroidKt) 2.0.3 | 在安卓上调用 PDFium | [Apache 2.0](licenses/PdfiumAndroidKt.txt) |
| [PdfBox-Android](https://github.com/TomRoush/PdfBox-Android) 2.0.27.0 | 导出 PDF | [Apache 2.0](licenses/PdfBox-Android.txt) |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 2.0.4 | 录音转文字 | [Apache 2.0](licenses/sherpa-onnx.txt) |
| [ONNX Runtime](https://github.com/microsoft/onnxruntime) | 运行语音模型 | [MIT](licenses/ONNX-Runtime.txt) |
| [Silero VAD](https://github.com/snakers4/silero-vad) | 找出录音里有人说话的部分 | [MIT](licenses/Silero-VAD.txt) |
| [Liberation Fonts](https://github.com/liberationfonts/liberation-fonts) | PDF 字体 | [SIL OFL 1.1](licenses/Liberation-Fonts.txt) |
| [OkHttp、Okio](https://square.github.io/okhttp/)、[Guava](https://github.com/google/guava)、[AndroidX](https://developer.android.com/jetpack/androidx)、[Kotlin](https://kotlinlang.org/) | 上面几项用到的基础库 | [Apache 2.0](LICENSE) |
| [Bouncy Castle](https://www.bouncycastle.org/) | PdfBox 用到的加密库 | [Bouncy Castle 许可（MIT）](https://www.bouncycastle.org/licence.html) |
| [Google ML Kit](https://developers.google.com/ml-kit) | 手写识别和翻译 | [ML Kit 条款](https://developers.google.com/ml-kit/terms) |

语音包不在安装包里，在你第一次转文字时从 Hugging Face 下载。

应用自己的代码里没有平板厂商的代码。`app/stubs` 只写了厂商手写接口的名称，用于编译，不会放进安装包。

English: the table lists each component, what it is used for, and its license. ML Kit is not open source; its use is subject to Google's terms. `app/stubs` only declares the names of the vendor's pen interface for compiling and is never packaged.
