# 酷安上架清单 · 国际象棋复盘

面向 [酷安开发者中心](https://developer.coolapk.com/)。个人开发者可投；一般不强制软著。以后台当时字段为准。

## 提交前必做

1. **正式签名 Release APK（已重打）**  
   目录：`artifacts/android/coolapk-listing/`  
   文件：`ChessReview-1.3.0-rc1-arm64-release.apk`（包名 `com.Johns0n.chessview`，含 Johns0n 隐私页 / 默认仅引擎 / AI 标识）。
2. `check-apk.py` 已通过（16 KB 对齐，无 Sentry/Billing）。
3. 把仓库推到 `https://github.com/crazycars/chess-review-skill`，否则隐私政策 raw 链接打不开。
4. **512 图标与截图已整理**到 `artifacts/android/coolapk-listing/`（`icon-512.png` 为近似导出，可用真机截图标替换）。

## 账号步骤

1. 打开 https://developer.coolapk.com/ → 登录/注册。
2. 完成**个人开发者认证**（姓名、身份证、手持照等，按页面要求）。
3. 首次认领应用：按文档做**开发者签名校验包**（用你的 release keystore 给酷安提供的校验 APK 签名后上传）。
4. 创建/认领应用 → 上传 APK → 填资料 → 提交审核（通常 1–3 个工作日）。

## 可直接粘贴的资料

| 字段 | 建议填写 |
|------|----------|
| 应用名称 | 国际象棋复盘 |
| 包名 | `com.Johns0n.chessview` |
| 版本名 | 以新打 APK 为准（当前工程 `1.3.0-rc1` / code 7） |
| 开发者 | Johns0n |
| 联系邮箱 | cuishen.cheng@gmail.com |
| 分类 | 工具 / 教育学习（二选一以后台选项为准；偏工具更稳） |
| 一句话简介 | 本机 Stockfish 复盘国际象棋，可选自备 AI 讲解，离线互动网页归档。 |
| 隐私政策 | https://raw.githubusercontent.com/crazycars/chess-review-skill/main/docs/privacy.md |
| 开源/源码 | https://github.com/crazycars/chess-review-skill |

### 详细介绍（可粘贴）

```text
把 Chess.com / Lichess 的 PGN 贴进 App，用内置 Stockfish 在手机上分析对局，生成可离线打开的互动复盘网页：关键失误、改进走法、自己试走、整盘回放与档案库。

默认仅用本地引擎，不强制上云。若你自行配置 OpenAI 兼容 API（如智谱），可选用云端讲解；讲解页会标注「人工智能生成」。API Key 经本机加密保存，不上传到本应用服务器（应用不运营托管模型）。

特点：
· 仅 arm64；分析在本机完成
· 支持中 / 英 / 日
· 可从 Lichess、Chess.com 按用户名导入公开棋谱，或粘贴 / 选文件
· 复盘与笔记可导出；可清除本机数据与 Key

许可证：自有代码与引擎组件为 GPL-3.0 等，公开分发提供对应源码。详见应用内「GPL 源码提供说明」。
```

### 现有截图素材（可先用）

- `artifacts/android/rc1-onboarding.png`
- `artifacts/android/rc1-review.png`
- `artifacts/android/rc1-data-controls.png`
- `artifacts/android/ChessReview-phone-tested.png`

建议再补 1–2 张：首页贴 PGN、设置里「强制仅引擎」开关。

## 审核话术要点

- 实用工具，非游戏，无内购/广告/支付。
- 默认本地引擎；云端为用户自备 Key 的可选功能。
- 权限：联网（可选导入/可选 AI）、前台服务（复盘任务）、通知（进度）。
- 不收集账号体系数据；诊断不自动上报。

## 与华为门禁的关系

酷安一般不拦「未备案 / 无软著」。华为仍缺备案与版权材料；本清单不改变华为 `store-preflight` 状态。
