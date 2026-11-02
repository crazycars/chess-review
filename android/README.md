# Chess Review Open · Android

`1.3.0-rc1`（versionCode 7）。两个分发变体（`distribution` flavor）：

- **standard**：完整版，默认本地引擎，云端 AI 为可选 BYOK。用于 Play / GitHub 分发。
- **cn**：国内商店纯工具版，云端 LLM 的设置入口、引导步骤与流水线调用全部以 `LLM_COACH_ENABLED=false` 编译期移除，产品内不存在任何 AI 功能面。

见 [发布流程](../docs/STORE_RELEASE.md) 与 [AI 声明](../docs/AI_STORE_DECLARATION.md)。

## 使用

单盘 PGN → 内置 Stockfish 19 筛查/加深 →（可选）自备兼容 API 讲解 → 棋规/结构校验 → 离线互动档案。

- 首次默认「仅用本地引擎」；云端需在设置中关闭强制仅引擎、确认隐私并配置 API。
- 云端讲解会写入「人工智能生成」显式标识；引擎路径标注未使用云端 AI。
- 正式构建仅支持 HTTPS API，禁止 URL 内嵌凭证、查询参数和片段，不跟随重定向。默认智谱兼容接口；模型需填账号可用的名称。
- Key 经 Android Keystore 加密保存在本机，不进入备份或诊断。无托管计费、订阅支付及自动远程崩溃上报。
- 前台服务支持切到其他应用、暂停和继续。进程中断后标为已暂停，需主动恢复；不会自动重发付费请求。
- 网络失败不自动重试，回退引擎讲解。模型结构/棋规错误最多共请求 3 次（初次加 2 次校正），可能额外计费。完整响应先落盘，已发布的同一任务重复恢复不会再请求模型。
- 数据管理可导出档案 ZIP/诊断、清除档案、删除 Key、撤回云端同意。ZIP 包含讲解与笔记，不含 Key；目前没有一键 ZIP 导入。
- 笔记同步到本机文件，WebView 内可导出棋谱和笔记；卸载前须手动备份。
- 支持中英日文、标准国际象棋；上限 256 Ki 字符 / 600 半回合。不支持多盘 PGN、截图 OCR。

## 构建

JDK 17、Android SDK Platform 35 / Build Tools 35.0.0、Python 3.11、Gradle wrapper。SDK 路径写入不提交的 local.properties。

```powershell
./android/gradlew.bat -p android :app:assembleDebug          # 所有 flavor×buildType 的 debug
./android/gradlew.bat -p android :app:assembleStandardDebug  # 指定 flavor
./android/gradlew.bat -p android :app:assembleQa :app:assembleQaAndroidTest :app:lintDebug
./android/release.ps1 -Variant Release                # standard 正式签名包
./android/release.ps1 -Variant Preview               # standard .rc 共存包
./android/release.ps1 -Flavor Cn -Variant Release    # 国内纯工具正式包
```

Debug 保留原包名和调试签名，可覆盖原调试版；QA 使用 .qa 后缀，仅用于自动测试；Preview 使用 .rc 后缀和新签名，可共存；Release 使用正式包名和正式签名。没有正式签名配置时 Release 构建失败，不回退 debug。flavor 不改变包名；cn 与 standard 共用 `com.Johns0n.chessview` 应用身份，互相覆盖安装时以签名为准。

签名脚本默认读取 `%USERPROFILE%/.android/chess-review-release/signing.json`，字段为 storeFile / storePassword / keyAlias / keyPassword。配置与 keystore 必须保密备份；用 -SigningFile 可指定受控路径。

## 引擎与测试

仅 arm64-v8a。使用未修改的官方 Stockfish sf_19 源码和官方 NNUE，在 NDK 28.2.13676358 上以 API 26、ARMv8 NEON 和 16 KB ELF 对齐构建，作为独立 UCI 子进程运行。来源、参数、完整网络/二进制哈希见 stockfish-manifest.json。

```powershell
py -3 android/build-engine.py --source <Stockfish-sf_19目录> --ndk <NDK目录>
py -3 android/tests/check-apk.py <APK路径>
py -3 -m unittest discover -s tests -v
py -3 android/parity_test.py
py -3 android/tests/run-device-tests.py --adb <adb路径> --serial <序号> --output <报告路径>
```

引擎脚本当前面向 Windows NDK；src/ 中需有校验匹配的 NNUE；将 stockfish-source-sf19.tar.gz 放在源码目录旁，或用 --source-archive 指定。源码快照已包含二者。设备自动测试只操作 .qa，默认针对 standard flavor（BYOK 假服务场景），可用 --flavor 切换；cn 版无云端路径，BYOK 场景不适用。静态 ELF 对齐检查不代表已在 16 KB 页设备上实测。

## 许可与状态

自有代码/模板采用 GPL-3.0，包含 Stockfish、python-chess、Chaquopy 和项目原创棋子，保留已有版权署名。公开分发须提供对应完整源码与构建说明，见 [SOURCE_OFFER](../docs/SOURCE_OFFER.md)。

运营主体 Johns0n / cuishen.cheng@gmail.com 与源码地址已写入元数据；APP 备案、crazycars 仓库推送、软著与商店截图仍缺，门禁未通过前不要提交商店。
