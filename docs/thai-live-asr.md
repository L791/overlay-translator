# 屏译 0.4.8 泰语直播增强版

本版本基于 ciddwd 的屏译 0.4.8（`64a7aa2c9605c88dd35bdeea42ab5c0f1c18ce5e`）二次开发。原版、版权及三方声明见 [上游项目](https://github.com/ciddwd/overlay-translator)、[LICENSE](../LICENSE) 和 [NOTICE](../NOTICE)。

## 小米 14 Pro 起步设置

1. 在「设置 → 语音识别」选择 **Typhoon Thai → Typhoon Thai FastConformer INT8**，点击自动下载。模型为独立下载，安装包里不含权重。
2. 在识别语言中选择 **泰语**，或从高级设置点「泰语实时」。该预设使用 550 ms 静音、5.5 秒分段上限、0.30 人声检测阈值和 4× 峰值限制增益。「泰语高精度」使用 700 ms、11 秒、0.45 和 8×，以保留更多连续且音量偏轻的语音。两个按钮都固定泰语，模型可以独立切换。
3. 保持常用的 **Hy-MT2-1.8B** 翻译设置。语音路径在固定泰语时将泰语作为翻译源语言，屏幕 OCR 继续使用原有语言设置。先用「语音识别测试台」分别检查原文和译文，再在悬浮球开启视频实时翻译。
4. 检测不到声量较轻的句首时，可以小幅调低人声检测阈值。背景音乐或笑声频繁触发时，可小幅调高阈值，并降低输入增益。增大静音时长会增加句子结束到字幕出现的延迟。
5. 在测试台用同一个有真实多人对话的直播片段对比 Typhoon Thai 和 Typhoon Whisper Turbo，重点看原文、人名和识别耗时。模型内存会与 OCR、翻译和直播应用共享。系统提示内存不足时，可切回 Typhoon Thai，或让电脑负责识别。

测试台支持最多 30 秒的麦克风录音和最多 60 秒的本地音频。优先使用 16-bit PCM WAV，也可用设备解码器支持的 AAC、MP3 等音频。总延迟为开始准备识别到翻译完成的耗时，录音和音频文件解码时间单独在界面状态中显示。测试会使用当前选择的翻译引擎生成简体中文。

## 导入自定义 Whisper 模型

在「Whisper → 自定义语音识别模型」填写显示名，选择文件夹或多选三个文件。文件名分别需要含 `encoder`、`decoder` 和 `tokens`，扩展名为 ONNX、ONNX、TXT。若同一目录里放有多个精度的图，请只多选一组。三者必须来自同一个 **sherpa-onnx 多语言 Whisper 导出**，且模型声明支持泰语。此版本将数据复制到应用目录，记录三份文件的字节数和 SHA-256，检查 ONNX 元数据和张量接口，再使用实际 sherpa 推理做导入探测。内置模型下载使用固定提交、已知文件大小和发布方 SHA-256。自定义文件的 SHA-256 来自导入时的副本，来源真实性可用发布者提供的哈希另行比对。

自定义列表显示名称、大小和语言。点「使用模型」后固定泰语，可在语言下拉框改为该模型声明的语言。选回原有 Whisper 规格会重新使用内置模型。删除正在使用的模型前，先停止悬浮字幕和测试。导入限三个独立文件合计 2 GB，词表最多 8 MB。普通 Transformers/Optimum ONNX、外部权重分片、GGML、GGUF、PyTorch 和 Safetensors 需先由相应的后端处理。

模型下载也可通过浏览器访问下表中的模型仓库，再从手机批量导入匹配的 encoder、decoder 和 tokens。大型 Whisper 图选 INT8 独立文件，并保留足够空间供下载及导入暂存。Typhoon Thai 有四份文件，使用同名内置模型卡片上的导入入口。

## 让电脑负责语音识别

1. 电脑启动实现 `POST /v1/audio/transcriptions` 的服务。接口需接收 multipart WAV、`model` 与 `language`，返回包含字符串 `text` 的 JSON。服务绑定局域网地址，手机与电脑使用互通的网络。
2. 手机选择「语音识别 → OpenAI 兼容 → 文件转写」，填写例如 `http://192.168.1.10:8000/v1` 的 Base URL 和实际模型名称。电脑服务允许无鉴权时 API Key 可留空。请求超时可在语音设置中独立调整。已有的安全策略允许局域网私有 IP 使用 HTTP。
3. 点「测试音频转写连接」。该按钮实际发送 1 秒的合成静音并检查返回 JSON。仅提供 `/v1/models` 的服务无法通过此测试。用测试台的真实泰语片段进一步确认。点击设置页的「保存」写入凭据草稿。
4. 服务支持 Whisper prompt 时，可以从高级设置选「提示词＋热词」，填人名、昵称或启用术语表。服务器采用 `keywords[]` 时选择相应模式。只有服务端实现对应字段才会影响识别。sherpa-onnx 1.13.8 的本地 Whisper JNI 接口没有公开提示词或热词参数。原有翻译术语表仍可用于译文。

## 模型兼容与选择

表中模型体积为运行所需的 INT8 文件合计，RAM 和实时率需要在目标手机实测。公开 FLEURS 与排行榜使用不同语料、权重及归一化，分数只应在同一评测协议内比较。排行榜的 TVSpeech 更接近广播节目，仍与高噪声、重叠发言的直播不同。

| 模型 | 当前版本 | 权重许可证 / 格式及体积 | 公开泰语识别结果及部署取舍 |
| --- | --- | --- | --- |
| Typhoon Thai FastConformer | 本地预置下载，泰语专用，以 VAD 分段解码 | CC BY 4.0，[juti-ai 转换，sherpa NeMo Transducer INT8](https://huggingface.co/juti-ai/typhoon-asr-realtime-onnx)，131.4 MiB | 转换发布者抽样报告 FLEURS 泰语 14.64、TVSpeech 8.56 CER。桌面三段 FLEURS 音频已实际解码，适合作为手机首测。 |
| Typhoon Whisper Turbo | 本地预置下载，泰语微调 | MIT，[Guohao2012 的 sherpa ONNX INT8 导出](https://huggingface.co/Guohao2012/mascotai-typhoon-whisper-turbo-onnx)，988.5 MiB | 公开排行榜给出泰语 FLEURS 7.90、TVSpeech 6.38 CER，测的是排行榜使用的权重与推理设置。 |
| Whisper tiny / base | 原有本地 | MIT，sherpa ONNX INT8，约 98 / 153 MiB | OpenAI FLEURS 泰语表中 58.8 / 38.2。可用于对延迟敏感的快速比较。 |
| Whisper Small 多语种 | 本地预置下载 | MIT，[sherpa ONNX INT8](https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small)，358.1 MiB | OpenAI FLEURS 泰语 21.9。新增通用 Whisper 中体积最小，可对比多语言内容。 |
| Whisper Medium 多语种 | 本地预置下载 | MIT，[sherpa ONNX INT8](https://huggingface.co/csukuangfj/sherpa-onnx-whisper-medium)，902.2 MiB | OpenAI FLEURS 泰语 15.4。录音测试台比较后再用于直播。 |
| Whisper Large-v3 | 本地预置下载 | MIT，[sherpa ONNX INT8](https://huggingface.co/csukuangfj/sherpa-onnx-whisper-large-v3)，1,693.5 MiB | 原模型 FLEURS 泰语图表约 8.4。当前下载组只用独立 INT8 两张图，建议优先在电脑上跑。 |
| Whisper Large-v3-Turbo | 本地预置下载 | MIT，[sherpa ONNX INT8](https://huggingface.co/csukuangfj/sherpa-onnx-whisper-turbo)，988.6 MiB | [Lomasub 的三数据集评测](https://huggingface.co/lomasub/lomasub-open)给出 FLEURS 9.79、TVSpeech 15.40、GigaSpeech2 20.02 CER。其解码层数少于 Large-v3，编码器仍占约 644 MiB。 |
| 泰语微调 Whisper（Typhoon Medium / Large-v3、Thonburian 等） | 合规 sherpa 导出可尝试自定义导入。原始权重由电脑后端处理 | [Typhoon Medium](https://huggingface.co/typhoon-ai/typhoon-whisper-medium) 与 [Large-v3](https://huggingface.co/typhoon-ai/typhoon-whisper-large-v3) 标注 MIT，发布方另列使用条款。原始 Transformers / Safetensors，转换后视具体导出决定 | Typhoon Medium 模型卡报告 TVSpeech 7.50 CER。发布结果、热词机制及量化精度随模型而异。当前未预置或验证这些导出。 |
| VISAI OpenSpeech | 电脑可运行，需 HTTP 转写适配；未接入安卓本地 | CC BY-SA 4.0，[自定义 FastConformer/CTC/注意力 ONNX FP32](https://huggingface.co/VISAI-AI/visai-openspeech-offline-flash-preview)，流式 encoder 单件约 1.05 GB | [公开排行榜](https://paxalabs.com/models/paxa-poopeyasr)上的离线 FLEURS 6.62、TVSpeech 4.67 CER。流式版本有 CTC 词提升，需实现输入特征、缓存和对应的解码协议。 |
| Paxa PoopeyASR 50M | 电脑可运行，需 HTTP 转写适配；未接入安卓本地 | 权重 CC BY-SA 4.0，代码 Apache-2.0，[自定义音节边界推理与 INT8 57 MB](https://huggingface.co/paxalabs/paxa-poopeyasr-50m) | 同一排行榜中离线 FLEURS 7.27、TVSpeech 5.28 CER。发布方给出的 640–1,280 ms 流式延迟和 CPU 吞吐不代表安卓实测。移动端优先值得移植，需其分段、缓存及解码逻辑。 |
| SenseVoice / 双语 Zipformer | 原有本地 | 见 [NOTICE](../NOTICE) | 原模型的语言表不含泰语。 |

公开资料：[OpenAI Whisper FLEURS 表](https://cdn.openai.com/papers/whisper.pdf#page=24)、[Large-v3 模型卡](https://huggingface.co/openai/whisper-large-v3)、[Turbo 模型卡](https://huggingface.co/openai/whisper-large-v3-turbo)、[VISAI 流式模型卡](https://huggingface.co/VISAI-AI/visai-openspeech-streaming-flash-preview)。

## 源码审查和验证范围

- 原有采集入口以 Android 10 及以上 MediaProjection/AudioPlaybackCapture 获取其他应用播放的音频，输出 16 kHz 单声道 PCM。系统或播放应用可禁用采集。测试台额外使用 Android AudioRecord，和悬浮模式独立。
- 采集线程把分块送入已有的有界音频队列。SenseVoice、Whisper 和 Typhoon Thai 接 Silero VAD，Zipformer 延续原生流式端点，远程 HTTP 继续使用有界请求队列及顺序结果。最终 ASR 文本交给原字幕协调器，原翻译路由接手。语音模型的实时捕获与测试共用一个本地推理租约，结束时关闭 native stream、recognizer 和 VAD。
- sherpa-onnx 1.13.8（Apache-2.0）和 OCR 共用 ARM64 ONNX Runtime 1.28.2（MIT）。APK 保留 llama.cpp/GGUF（MIT）及原有 JNI。Silero VAD 是 MIT。第三方依赖的版权及包含的 Google ML Kit 条款以原 [NOTICE](../NOTICE) 为准。新增预置权重为独立下载，OpenAI Whisper 和 Typhoon Whisper Turbo 标注 MIT，Typhoon Thai 标注 CC BY 4.0，转换者与许可见 NOTICE。
- 测试台对比 ASR 和中文翻译各阶段，单独检测兼容 HTTP 端点。原实时 WebSocket 和厂商云引擎继续由悬浮模式使用。
- 当前未实现语音分离、说话人标注、音乐消除或专门的直播降噪，也未接入 whisper.cpp。重叠人声和歌词仍可能识别出错；Silero 的短段检测也可能漏掉非常短的应答。
- 目标真机验证项目包括小米 14 Pro 的 HyperOS 安装与后台保活、系统音频采集授权、模型切换和导入、局域网端点、30 分钟热量和耗电、同播并行 Hy-MT2 及真实直播准确率。桌面模型冒烟和 Android 编译无法替代这些项目。

## 构建

```sh
git submodule update --init --recursive
export PATH="$ANDROID_HOME/cmake/3.22.1/bin:$PATH"
bash gradlew --no-daemon :app:testDebugUnitTest :app:assembleDebug
```

本次验证环境为 JDK 17、Gradle 8.10.2、Android SDK 35、NDK 27.0.12077973、CMake 3.22.1。需要桌面本机 C/C++ 编译器构建 Vulkan shader 生成器。输出 `app/build/outputs/apk/debug/app-debug.apk` 是 ARM64 调试签名包，包名 `com.gameocr.app.debug`，可与上游正式版并存。已有其他签名的同名调试应用时，Android 会要求先解决签名冲突。
