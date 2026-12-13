# 灵译 · Android 离线翻译

适用于 Android 10 及以上的 ARM64 手机。应用 ID 为 `com.wenjh.fanyiapp`，版本为 2.0.0（5）。翻译、文字识别和日语语音识别的模型都随 APK 提供。最终应用清单移除了联网权限。

## 使用

| 入口 | 操作 | 边界 |
| --- | --- | --- |
| 文本 | 直接输入、粘贴或通过系统分享接收纯文本。可选自动检测、交换语言、复制、朗读 | 自动检测由模型判断。交换时会尝试按文字系统识别，无法判断时请手动选择。朗读依赖已安装的系统离线语音 |
| 拍照 | 拍照或从相册选择，自动识别并翻译。清空识别文字后可粘贴、手动修改或重新识别。移除图片会一并清空原文和译文 | 支持中文、日文、韩文、拉丁和天城文字。自动模式依次尝试识别器，明确指定原文语言一般更快 |
| 文档 | 导入 TXT、DOC、DOCX、PPT、PPTX。已译段落可立即查看、复制，支持暂停和继续，完成后可导出 UTF-8 TXT | 仅提取可读正文，保留原文件。未完成的进度只保存在当前会话，切换语言、更换文档、打开历史前会提示是否放弃进度。清除历史不会影响暂停的任务，结束进程会丢失未完成的进度。最近六份原文和译文保存在应用私有目录，可在文档页清除 |
| 字幕 | 选择设备音频或麦克风，授权后开始。默认只显示中文，可拖动。轻点字幕切换双语、字号或停止，也可从通知停止 | 固定日语转简体中文。部分播放器禁止捕获。拒绝设备音频授权后不会自行切换麦克风 |

文本、拍照和文档可以选择尼泊尔语作为原文或译文。拍摄尼泊尔语招牌或纸质文件时，可直接指定原文语言为「尼泊尔语」，使用内置天城文识字模型。

首次使用会从 APK 解包并校验模型。建议安装前至少预留 3 GB 可用空间。更换调试签名可能无法覆盖旧版本，请先导出需保留的译文。

## 构建

需要 JDK 17、Android SDK Platform 36、Build Tools 34.0.0、Platform Tools、Bash、curl、sha256sum 和 Python 3。Gradle 8.7 使用仓库中的 Wrapper。新环境构建时需要下载依赖与模型。

```bash
bash scripts/prepare-model.sh
./gradlew testDebugUnitTest lintDebug assembleDebug
bash scripts/verify-apk.sh
```

产物位于 `app/build/outputs/apk/debug/app-debug.apk`。GitHub Actions 在推送至 main 或 refactor 分支、向 main 发起 PR 以及手动运行时构建，上传 APK、SHA256SUMS 和检查报告。产物名为 `fanyiapp-arm64-debug-运行编号`。调试包只适合测试，正式分发需配置稳定签名。

需要保留现有安装时，运行 `./gradlew -PsubtitlePreview=true assembleDebug`。生成的「灵译·字幕测试」使用独立的应用 ID 和数据目录。

## 架构与模型

- 单 Activity 使用 ViewBinding 和 Material 3。WorkspaceViewModel 管理状态和协程任务，独立保存文本、图片、文档进度。切换页面不会重载模型。字幕服务独立于 Activity。
- 进程内共用一套 JNI 上下文。按段串行调用，生成时检查取消。对每个新片段重设上下文，减少跨任务串话。空输出会重试，目标文字系统不匹配会提示复核。
- [Hy-MT 1.5 1.8B 1.25bit](https://huggingface.co/AngelSlim/Hy-MT1.5-1.8B-1.25bit-GGUF) 使用项目原有 ARM64 STQ 内核。模型为 461860800 字节，SHA-256 固定于 `app/src/main/assets/hy_mt.sha256`。ModelScope 下载或校验失败时，脚本会改用 Hugging Face 的固定版本 `a84e7762`，两个来源执行相同的哈希校验。替换推理库或模型前必须验证 GGUF 量化类型编号、块布局和多语言推理。通用 llama.cpp 不能直接替换这套二进制。
- [AI4Bharat IndicTrans2](https://github.com/AI4Bharat/IndicTrans2) 的两套 INT8 ONNX 权重负责英语与尼泊尔语互译。涉及其他语言时，Hy-MT 在本机经英语中转。权重与词表按 `indic-trans2.manifest` 校验并在首次使用对应方向时解包。自动检测借助内置 ML Kit 区分共用天城文的语言，短文字可手动指定语言。
- [Vosk](https://alphacephei.com/vosk/models) 日语模型按 `model-ja-small.manifest` 逐文件检查大小与 SHA-256，启动时修复缺失或损坏的部分。16 kHz 单声道音频每 50 毫秒送入识别器，每 100 毫秒读取一次临时转写，句尾立即读取。按日语句尾和停顿断句，未完片段最多等 750 毫秒衔接下一段。默认可预译较稳定的片段，整句优先模式关闭预译。每个会话在内存中缓存最多 24 条译文，等待翻译的队列最多保留两句。新句到来时，超过 3 秒的旧翻译会让位。中文按实际字宽分页，横屏一行、竖屏最多两行。双语模式增加一行对应日文，长原文可在应用内查看。应用不落盘录音。
- [ML Kit](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) 使用内置识别模型。图片解码按长边 2048 像素限幅。确需外部相机、文件选择、系统朗读时，由 Android 调用对应应用。
- TXT 支持 UTF-8、带 BOM 的 UTF-16 和 GB18030。DOCX 与 PPTX 使用流式 XML，按演示文稿关系表排列页面。DOC 与 PPT 支持一部分 Office 97–2003 文件，复杂对象、增量保存版本、页眉、批注或旧编码可能遗漏、重复或乱序，建议先另存为新版格式。加密文件和纯扫描文档不支持。文件上限 32 MiB，旧版二进制 12 MiB，正文最多 10 万字、2000 段。
- 独立对话页、额外的 Whisper 与 Piper 资源、需要下载的翻译后端和占位入口已移除。保留文本及图片译文的系统离线朗读。

## 真机验收

安装完整 APK，在飞行模式下首次打开，按 [真机检查清单](docs/device-checks.md) 验证。JVM 和模拟界面测试无法替代 ARM64 手机上的 JNI、相机、麦克风、投屏授权与持续运行测试。
