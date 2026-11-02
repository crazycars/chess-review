# Android 国内商店候选版发布流程

当前 1.3.0-rc1 / code 7，正式包名 `com.Johns0n.chessview`。**国内提交使用 `cn` flavor 纯工具版**（`release.ps1 -Flavor Cn -Variant Release`）：仅本机 Stockfish 与规则校验，云端 LLM 功能面在编译期整体移除（`LLM_COACH_ENABLED=false`），设置页与引导页无任何 AI/云端入口。`standard` flavor（默认本地引擎、云端 BYOK 可选）用于 Play / GitHub 分发，不提交国内商店。无托管计费、支付、自动远程崩溃上报。

## 已写入的上架身份

见 `android/release-metadata.json`：

- 运营主体：Johns0n（个人）
- 联系邮箱：cuishen.cheng@gmail.com
- 隐私政策：https://raw.githubusercontent.com/crazycars/chess-review-skill/main/docs/privacy.md
- 对应源码：https://github.com/crazycars/chess-review-skill @ `14e6d0a77b509caee5d87b7dc8aef2ea96da97ec`
- 华为 AI 策略 A：本地引擎为主，云端可选；说明见 [AI_STORE_DECLARATION.md](AI_STORE_DECLARATION.md)

## 资料门禁

执行 `py -3 android/store-preflight.py`。当前仍会因下列项返回非零退出码：

- **APP 备案号**仍为「未备案」——完成工信部 APP 备案前不可宣称可提交。
- **storeListingReviewed=false**——尚无软著/版权材料与商店截图包。
- 须先把本仓库推送到 `crazycars/chess-review-skill`，使隐私与源码 HTTPS 地址可访问；发布后若 revision 变化，同步更新元数据与 App 内源码页。

`aiServiceRequirementsReviewed` 已按策略 A 记为 true；不能因自备 API 假定豁免审核追问。

## 构建和校验

1. 保密备份工作区外的 keystore 和签名配置，不提交源码或输出到日志。
2. `./android/release.ps1 -Flavor Cn -Variant Release` 生成国内纯工具正式签名包（standard 包用默认 `-Flavor Standard`），缺少密钥则失败。Preview 生成 .rc 共存测试包，不能上架。
3. APK 位于 android/app/build/outputs/apk/cn/release/app-cn-release.apk，开启混淆/资源压缩。
4. `py -3 android/tests/check-apk.py <APK>` 检查 ELF 16 KB 对齐及不含 Sentry/Billing SDK。
5. SDK `apksigner verify --print-certs` 和 `zipalign -c -P 16 -v 4` 验证签名/封装；静态校验不能替代 16 KB 设备实测。

现有调试 APK 与新正式签名不同，不能直接覆盖。用调试升级包或共存预览包继续测试；切换正式包前导出档案。ZIP 目前只用于保全数据，没有一键恢复入口。

## 回归要求

- 单元测试：`py -3 -m unittest discover -s tests -v`；桥接平行验证：`py -3 android/parity_test.py`。
- QA 构建 assembleQa / assembleQaAndroidTest，用 android/tests/run-device-tests.py 在真机运行；脚本只操作 .qa。
- 运行 lintDebug，修复新增错误，记录剩余告警。
- 真机检查：默认仅引擎、可选 BYOK、失败回退、后台、暂停、进程恢复、档案、笔记导出、数据删除和撤回同意；云端页须出现「人工智能生成」标识。
- 补充 Android 13/15/16、通知/前台服务/存储/WebView、16 KB 页环境和多种真实棋谱持续测试。

iOS 另见 ios/README.md，本次 Android 候选版不代表 iOS 已准备就绪。
