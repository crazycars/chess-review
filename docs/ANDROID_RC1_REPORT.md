# Android 1.3.0-rc1 候选版验收记录

日期：2026-10-26。正式包名现为 `com.Johns0n.chessview`（原 com.mission9lab.chessreview），versionCode 7，仅 arm64。

## 已实现

- 用户自备 HTTPS 兼容 API；拒绝云端同意时可仅使用本地引擎。移除 Android 的支付/托管入口及 Sentry SDK。
- 前台服务、通知暂停、任务日志、显式继续、进程中断恢复；网络失败不自动重试付费请求。
- 完整模型响应缓存、归档发布凭据、同任务恢复幂等；输入/输出大小限制、UCI 超时、失败回退。
- 加密 Key、数据与诊断导出、档案删除、撤回云端同意、笔记本地文件同步、受限 WebView 导航及页面进程恢复。
- 存储写入失败转为可重试提示，不因任务日志失败而在启动或服务清理时崩溃。
- 独立正式签名，Release/Preview 均混淆和压缩；禁止缺签名时回退 debug。
- Stockfish sf_19 原版源码与完整 NNUE 校验后，通过 NDK 重建为 ARM64 / 16 KB ELF 对齐版本。

## 已验证

- Python 单元测试 13 项通过；覆盖特殊着法、将死评分、输入限制、中英日生成、模板一致性与依赖门禁。
- Android Python bridge 平行验证通过。
- Playwright 两盘棋验证通过：棋子、试走、整盘回放、翻转、筛选、320/390 宽度及笔记原生桥恢复。
- OnePlus GM1905 / Android 10：独立 QA 应用共 11 个场景通过。包括端点/输入限制、不可写任务日志、无效棋谱、暂停续跑、拒绝云端后的 120 半回合执黑复盘、401、断网、后台云端成功、同任务发布幂等、诊断白名单、进程死亡后的显式恢复。
- 自动化云端场景使用本地假服务与合成 Key。另用手机已保存的真实自备 API（配置模型 glm-5.3）完成后台示例复盘，44.761 秒，engineOnly=false，无错误。
- 新签名 Preview 真机启动、本地复盘、离线档案、ZIP 导出和删除确认通过；导出含 HTML/PGN/笔记，不含偏好和密钥。
- 原调试应用覆盖升级，38 个已有档案文件及加密密钥文件保持不变；真实云端测试新增示例归档。没有卸载或清除原应用。
- lintDebug：0 errors、26 warnings。StaticFieldLeak 指向仅持有 applicationContext 的任务单例；WebView JavaScript 为互动复盘所需。仍有资源、排版和 ABI 范围等告警，报告已保留。
- 正式 APK 签名验证通过；9 个原生库 ELF LOAD 对齐均为 16384，zipalign 16 KB 校验通过，不含 Sentry/Billing 类。
- 终版还清空了删除任务后的旧状态提示，并调整了主动本地模式的完成文案。

原始记录在 artifacts/android/rc1-*.json；签名证书 SHA-256：
050c2a30c3da3fcee0c0fea67097ae65e510c5a6337377bb90f3c9decd001bee

## 安装及数据

Release 为正式包名的新签名 APK，不能直接覆盖此前 debug 签名。手机使用同调试签名升级版保留原数据；另有后缀 .rc 的“候选测试”共存包。QA 测试包完成后已移除。

密钥仅在本机用户目录 .android/chess-review-release/ 保存，不在项目或源码快照中；后续发版应沿用并保密备份。源码快照包含当前 Android/共享脚本、引擎源码、NNUE、构建说明及依赖源码，不是已发布的 Git tag。

## 上架材料进度（2026-10-30）

已写入：运营主体 Johns0n（个人）、邮箱 cuishen.cheng@gmail.com、隐私/源码指向 `crazycars/chess-review-skill`、HEAD `14e6d0a77b509caee5d87b7dc8aef2ea96da97ec`、华为 AI 策略 A（本地引擎默认 + BYOK 可选 + 云端讲解显式标识）。详见 `android/release-metadata.json` 与 [AI_STORE_DECLARATION.md](AI_STORE_DECLARATION.md)。

## 尚未完成，不能宣称已可直接上架

- APP 备案仍为「未备案」。
- 尚未将本仓库推送到 `https://github.com/crazycars/chess-review-skill`（当前该地址 404），隐私 raw URL 与源码页需可访问。
- 软著/版权材料与商店截图包未备；`storeListingReviewed` 仍为 false。
- 与最终 Release APK 字节对应的公开 tag/归档需在正式发包时再冻结一次。
- Android 13/15/16、16 KB 页设备的真实运行验证、多品牌系统、持续大量真实棋谱测试。当前手机页大小为 4096；静态 16 KB 对齐不等同于 16 KB 设备实测。
- 锁屏/省电策略的长期测试、应用商店后台审核及发布尚未进行。
- 备份 ZIP 当前可保全/离线查看内容，没有一键导入恢复入口；旧版笔记需打开对应复盘后才会复制进文件备份。

android/store-preflight.py 当前应返回 ready_for_store_submission=false；不要在材料缺失时绕过门禁。
