# 屏译泰语版更新与旧模型恢复

从 0.4.8-thai.6 开始，正式包名为 `com.gameocr.app.thai.stable`。证书 SHA-256 为 `0efe4cb46b31a624b9410c9970ed16eb97455983e2ca9a0d557c8410926d9c9a`。

## 用手机更新

1. 已安装 .6 或 .7 时，打开签名 APK。系统应提示更新该应用。若意外提示新装、签名冲突或需要卸载，请取消。只有 .4 的手机会将正式版识别为另一个应用，请先保留 .4。
2. 更新后先核对模型、API 配置、设置、词库及字幕历史。已装模型无需重新下载。模型完整时，恢复和下载入口不会重复导入。
3. 屏译 .4 的签名和包名均不同。它的内部数据不随正式版升级迁移。旧版「导出设置」可以转移部分配置，不能转移 Android Keystore 的密钥和模型权重。导入设置前请先备份正式版当前设置。

## 在「翻译设置 → 语音识别」选择对应的本地模型

- 打开模型页面，应用会检查当前目录，对同一模型其他修订下的缺失文件核对大小与 SHA-256。符合当前清单时用硬链接复用内容，保留旧文件。文件系统不允许链接时会停止，不自动改用下载。已安装的当前修订使用文件类型、长度快检。
- 手机仍有原始文件时，优先用「扫描文件夹并导入当前模型」选择包含文件的目录，或用原有的「本地导入」多选文件。只检查授权树中最多 5 层、128 个目录、4096 条记录。每组文件需要在同一目录，文件夹导入使用清单原名。重名文件有多套时请直接选择目标子目录。不会扫描其他应用的内部目录。
- 仅 .4 保存着模型时，可以点「检测屏译 .4 的读取权限」。只接受包名 `com.gameocr.app.thai.debug`、版本码 25、允许调试且签名吻合的 .4。没有可用的 Shizuku 服务时只提示限制。已有该服务时，由用户决定是否授权。仅允许 Android shell 身份，通过系统 run-as 检查清单文件的长度和首字节。手机系统可能拒绝。没有通过检查时不提供复制按钮。
- 预检成功后按模型确认复制，保持页面打开。复制到正式版私有目录，按大小和 SHA-256 校验，完整通过后切换。取消、校验失败时保留源文件。跨应用复制会额外占用空间，无需中间公共副本。预检按整个模型估算空间。正式版后续更新复用同一目录。
- 该入口只处理内置清单中的 ASR 模型。自定义 Whisper、GGUF、API 密钥及旧版数据库不在跨包复制范围。无法读取旧版且没有外部原文件时，请保留旧版继续使用。不要清数据或移除旧版。无需 Root。
- 删除按钮会在用户确认后移除所选模型的所有本地修订，包括保留的部分文件。此操作不作用于其他包。

## 数据位置

以 Android 当前用户的应用数据目录为根。主用户通常为 `/data/user/0/<包名>/`。

| 内容 | 相对路径 |
| --- | --- |
| 内置 ASR | `files/asr/<模型枚举小写>/<模型仓库修订>/` |
| 自定义 Whisper | `files/asr/custom-whisper/` |
| 本地翻译模型 | `files/models/llm/` |
| 主设置 | `files/datastore/game_ocr_settings.preferences_pb` |
| 精译配置 | `shared_prefs/speech_refinement.xml` |
| 字幕历史 | `databases/speech-history.db` |
| 术语、记忆、相册 | `databases/translation-glossary.db`、`databases/translation-memory.db`、`databases/gallery-translation.db` |

## 正式构建

递增 app/build.gradle.kts 的 versionCode 与版本名。签名文件与密码文件放在仓库外，沿用 .6 的密钥，禁止重新初始化。通过环境变量 THAI_SIGNING_FILE 和 THAI_SIGNING_PASSWORD_FILE 提供两个文件的路径。

```sh
bash gradlew --no-configuration-cache -PthaiUpdate=true :app:testStableUnitTest :app:assembleStable
bash tools/verify-thai-apk.sh app/build/outputs/apk/stable/app-stable.apk v0.4.8-thai.8
```

每个正式版本应在带有发布工作流的提交上使用与版本名一致的 v 前缀标签。发布校验要求完整历史标签，以 .7 的 28 为下限，并比较其他泰语标签的版本码。请勿分发 debug 或上游 release 变体。发布文件名为 `ScreenTranslator-<版本名>-arm64.apk`。应用只检查 L791/overlay-translator 的最新正式发布与精确匹配的文件名，用户仍需在系统界面确认安装。

如果使用 GitHub Actions，先为受保护的 thai-stable 环境配置原密钥的 THAI_STABLE_P12_BASE64 和密码 THAI_STABLE_PASSWORD，并限制可发布的标签与审批人。缺少原签名、校验或测试失败时停止。也可在受信任的本地环境签名、验包后单独发布。不要提交私钥、密码或配置密钥。
