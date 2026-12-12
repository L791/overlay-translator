# 安卓泰语语音识别

0.4.8-thai.2 在原有 Whisper、SenseVoice、Zipformer、Typhoon 和远程 ASR 之外，加入三个本地选项。新版仍基于 ciddwd 的屏译，保留原 [LICENSE](../LICENSE) 与 [NOTICE](../NOTICE)。

| 选项 | 模型格式与后端 | 字幕发出方式 | 许可 |
| --- | --- | --- | --- |
| Paxa PoopeyASR INT8 | 约 50.5M 参数。21,302,790 字节的流式帧图加 35,663,421 字节的音节解码图。ONNX Runtime CPU，INT8 权重存储，图内反量化 | 640 ms 音频步进，保留 12 个帧组的上下文及最近 8 个音节，输出已确认文本草稿。Silero 用于停顿探测，整句提交给翻译 | 权重 CC BY-SA 4.0，官方代码 Apache-2.0 |
| VISAI OpenSpeech Streaming | 同系列约 337M 参数，C5 FastConformer 图与导出前端图，约 1.06 GB，官方 FP32。ONNX Runtime CPU | 每 400 ms 分批编码，编码器状态及 CTC 重复折叠状态跨音频块保留，端点后完成该句 | 权重 CC BY-SA 4.0，官方代码 Apache-2.0 |
| VISAI OpenSpeech Performance | 全上下文 FastConformer，交叉注意力、预填充和逐词 ONNX 图，约 1.75 GB，官方 FP32。ONNX Runtime CPU | VAD 结束该句后做宽度 4 的注意力搜索。用于离线高精度识别和直播整句识别 | 权重 CC BY-SA 4.0，官方代码 Apache-2.0 |

Paxa 使用 16 kHz 单声道 PCM、128 维 Slaney log-mel、周期 Hann 和字符 CTC。其图输出包含边界判定及音节缓存。VISAI 的流式前端图输出 80 维特征，编码器处理 40 个特征帧并回传卷积和注意力状态；性能版由编码器直接读 PCM，再运行跨注意力与自回归解码，两个版本都按官方 SentencePiece 词表、byte fallback 和特殊 token 规则拼字。原 sherpa API 没有这两种打包格式的调度器，继续用 sherpa 的 Silero VAD，与 OCR 共用原有的 ARM64 ONNX Runtime 1.28.2。VISAI 的 FP32 版本使用预留内存检查；目前没有设备验证过的 VISAI INT8 版本。

官方材料：[Paxa 源码和 ONNX 示例](https://github.com/paxalabs/paxa-poopeyasr/tree/26d86bd5278c104311cfb3eba140cbf1915dd7aa)、[Paxa 权重](https://huggingface.co/paxalabs/paxa-poopeyasr-50m)、[VISAI 推理服务](https://github.com/visai-ai/visai-openspeech-inference-server/tree/0e972c61dd02bb498faddd049de19e304f999ffe)、[VISAI 流式模型](https://huggingface.co/VISAI-AI/visai-openspeech-streaming-flash-preview)、[VISAI 离线模型](https://huggingface.co/VISAI-AI/visai-openspeech-offline-flash-preview)。

## 下载和导入

- 在「设置 → 语音识别」选择模型。尝试直播时可先选 Paxa INT8。两个 VISAI 模型各自有独立的下载、导入及删除按钮。
- Paxa 在 Hugging Face 的原版 ONNX 下载需要先同意模型条款，然后使用有仓库读取权限的令牌。应用中的令牌只用于这次前台下载，不写入 WorkManager、设置、文件或请求 URL。离开设置页可取消下载，续传仍校验发行文件的固定 SHA-256。模型页可从下载对话框打开。
- 若已下载或取得部署提供的 Paxa 包，解压后同时选择 `stream.int8.onnx` 与 `read.int8.onnx` 导入。也可用 `python3 -m pip install numpy onnx safetensors`，再运行 `bash tools/export-paxa-int8.sh` 从 Paxa 官方浏览器权重重建。生成的两份文件与官方 ONNX 字节一致。整段 `model.int8.onnx` 文件不用于这条流式路径。
- VISAI Streaming 导入 `encoder_chunk_c5.fp32.onnx`、`frontend.fp32.onnx`、`spec.json` 与 `tokenizer.model`。VISAI Performance 导入 `encoder5.fp32.onnx`、`cross_kv3.fp32.onnx`、`dec_prefill_topk.fp32.onnx`、`dec_lean_topk.fp32.onnx`、`spec.json` 与 `tokenizer.model`。下载和导入锁定在 [清单](../app/src/main/java/com/gameocr/app/asr/AsrModelCatalog.kt) 的官方发布提交和哈希。
- 可先用语音测试台选一个音频片段看识别原文，再开启悬浮球的播放音频翻译。泰语和英语混说时，Paxa 与 VISAI Streaming 自动识别。Performance 可另选泰语或自动。两款流式模型展示当前文本，Silero 边界后才调用翻译，避免反复对草稿计费。

## 独立选择翻译

「语音识别」独立于「翻译引擎」。可将三个 ASR 选项分别搭配本地 Hy-MT2 或 OpenAI 兼容的 Gemini Flash。设置中的「填入 Gemini Flash 地址」会配置 Google 的兼容端点与 `gemini-3.8-flash`，模型 ID 也可手改。切换到另一个域名时，设置表单清除原供应商的令牌字段，防止发错。填入你自己的 Gemini API Key 后可先试译，确认后保存。对应的 [Google 兼容接口说明](https://ai.google.dev/gemini-api/docs/openai)。

「统一试译」使用当前表单和翻译路由。它记录第一段非空译文出现的时间和完整耗时。同步接口或命中本地记忆时，两者可能几乎相同。有道图片翻译选择本地图片，首段可见文本一同随图像接口返回。屏幕 OCR、原有模型管理与 API 设置继续沿用现有入口。

## 验证边界

版内选择的是 Paxa 官方 INT8 与 VISAI 官方 FP32。流式 VISAI 当前使用 CTC 贪心，不包含注意力版的实时 `<wait>` 解码和热词。Performance 版使用注意力离线搜索。桌面冒烟使用与应用相同的 Kotlin 识别器和实权重，测试统计区分音频时钟、计算耗时、字符错误率和进程 RSS。安卓编译和调试签名校验无法代替小米的真机安装、局域网或 Gemini 联调、耗电和长时间 HyperOS 后台运行。

## VISAI 的内存保护

在「语音识别 → 高级设置」选择 VISAI 后查看系统总内存、当前可用内存、模型预计峰值、正常加载要求、Android 低内存阈值与手动尝试下限。旧规则对所有大模型用三倍文件大小再加 256 MB。对 Performance 算出约 5.52 GB，另外还要保留 Android 的低内存阈值。新版按常驻模型文件总量、最大单图的一份加载副本和 768 MiB 推理工作区估算，Performance 约 3.37 GiB，再另加系统预留。Streaming 的工作区为 512 MiB。保守档在均衡档上多预留 512 MiB。Android 报告低内存时两个档位都拒绝加载。

当系统可用内存低于正常加载要求，但仍足够容纳模型文件、推理工作区和系统预留，可以主动确认「手动尝试加载一次」。确认后请在两分钟内开始测试或实时识别。授权只用于一次加载，模型变更、档位变更或进程重启后需要重新确认。真正加载时会重新读取内存，跌破最低线仍然拒绝。预计值是保护策略的估算值，和每台设备上测出的实际峰值可能不同。

切换实时模型时，控制器先停止音频读取并等待推理退出，再释放旧模型。测试台与实时识别共用单模型加载锁。VISAI 逐个打开 ONNX 会话，异常回滚及停止时按逆序关闭全部会话。VISAI 关闭了权重预打包，Performance 的编码器只接收解码器需要的输出。

在 x86-64 Linux 上使用 ONNX Runtime 1.24.4 CPU、四张官方 FP32 图、两线程、15 秒固定合成输入与四路解码八步。进程峰值 RSS 从 2,251 MiB 降至 1,829 MiB。同一输入的解码 token 一致，单次推理耗时从 1.00 秒增至 1.35 秒。这组数值是桌面诊断数据，需在 Android ARM64 上测不同音频长度和与本地翻译同时运行的峰值。

### INT8 适配试验

官方当前发布的是 FP32。桌面上对 `cross_kv3.fp32.onnx` 的 12 个 `MatMul` 进行动态、按通道 QInt8 权重量化，文件从 28.38 MB 降至 7.21 MB。用 20 和 188 帧合成输入验证了全部 13 个输出的名字、形状和数据类型，浮点输出相对 L2 误差约 1.15%。该图只占整包一小部分。下一步应对编码器和两张解码图的常量权重支持做分图排查，保留 K/V、注意力掩码与输出接口，重点评估层归一化、卷积及低信噪比下的精度。整套 INT8 需要通过 ARM64 加载、泰语 CER、RTF 和峰值内存测试后才能在应用内开放。

## 覆盖更新和旧模型迁移

固定更新渠道使用 `com.gameocr.app.thai.stable`。发布时使用同一签名证书并递增版本号，让 Android 在覆盖更新时保留该应用的设置、已装模型及其他应用数据。`tools/init-thai-update-signing.sh` 仅在首次建立更新渠道时运行，接收仓库外的一个新私有目录。把生成的公开证书摘要提交到仓库。私钥和密码仅保存在受访问控制的备份中。已经固定证书时，脚本拒绝生成替代签名，构建也会拒绝签名不符的 APK。

```sh
export THAI_SIGNING_FILE=/private/location/thai-updates.p12
export THAI_SIGNING_PASSWORD_FILE=/private/location/password
./gradlew --no-daemon --no-configuration-cache -PthaiUpdate=true :app:assembleDebug
```

`.4` 和 `.5` 是早期测试渠道，Android 将它们和固定更新渠道识别为不同应用。它们的私有模型可在授权的 Android 调试 Shell 中使用 `tools/export-legacy-thai-models.sh` 导出到 `Download/ThaiScreenTranslator-Models`。保留旧版，导入或测试通过后再决定是否移除。脚本只枚举这两个调试渠道的模型文件，原数据保持在原安装中。不同模型、版本和 APK 的文件分目录保存，重复执行时会核对已导出的文件。空白或未写完的文件不会当作导出成功。

通过已配对的 ADB 执行 `adb shell sh < tools/export-legacy-thai-models.sh`，或用已授权的 Shizuku `rish` 执行脚本。使用手机无线调试时，可以通过同一手机上的终端与系统配对。设备禁用 `run-as` 时，脚本会提示无法读取旧版。把导出的 `.gguf` 通过「模型管理 → 导入 GGUF 模型」导入。在「语音识别」选择对应模型，再从同一模型的同一版本目录选中所有要求的文件进行本地导入。

截图里「导出设置」生成的是独立设置包，包含可迁移设置、预设、术语和字体。API Key 和模型权重需要分别处理。
