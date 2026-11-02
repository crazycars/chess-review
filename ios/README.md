# Chess Review Open · iOS App

把 chess-review-open 复盘技能装进 iPhone / iPad：贴入 PGN → 内置 Stockfish（WASM）全盘筛查 → 云端 LLM 撰写中文讲解 → 生成与桌面 / Android 相同的互动复盘 HTML，在 App 内 WKWebView 离线浏览并自动归档。

Android 工程在仓库 `android/`，本目录互不影响。

## 架构决策（相对 Android）

| 模块 | Android | iOS（本目录） |
|------|---------|----------------|
| 棋规 / PGN / 建页 | Chaquopy + python-chess + 技能脚本 | **纯 Swift**（`Chess/`、`Build/`） |
| Stockfish | `libstockfish.so` 子进程 UCI | **Stockfish.js 18 lite-single WASM**（隐藏 WKWebView Worker + UCI 桥） |
| UI | XML + AppCompat | SwiftUI |
| LLM | OkHttp SSE | URLSession SSE（同一 OpenAI 兼容协议） |
| 产物 | `filesDir/chess-reviews/` | `Documents/ChessReview/chess-reviews/`（Files 可见） |

iOS 沙箱不能像 Android 那样 `ProcessBuilder` 起原生引擎进程，因此引擎改为 WASM；筛查逻辑与 Android `AnalysisRunner` 对齐（全盘短时评估 + 用户方损失最大的 8 个局面加深）。

## 环境要求

- **macOS + Xcode 15+**（部署目标 iOS 17）
- Apple 开发者账号（真机 / TestFlight）；模拟器也可跑通（引擎较慢）
- 本仓库可在 Windows 上编辑源码，但 **只能在 Mac 上编译安装**

## 打开与构建

```bash
cd ios
python3 generate_xcodeproj.py   # 若增删了 Swift/资源文件，先重生成工程
open ChessReview.xcodeproj
```

在 Xcode 中：

1. 选中 Target **ChessReview** → Signing & Capabilities → 勾选自动签名并选你的 Team  
2. 选真机或模拟器 → Run  
3. 首次启动完成引导（隐私确认 + API）；设置里填 API 地址 / Key / 模型（默认智谱 GLM，与 Android 相同）。Key 存入钥匙串；可用「测试连接」。隐私政策与 GPL 源码说明见设置页 / `docs/`

命令行：

```bash
xcodebuild -project ChessReview.xcodeproj -scheme ChessReview -configuration Debug \
  -destination 'platform=iOS Simulator,name=iPhone 16' build
```

## 使用流程

与 Android 一致：粘贴或导入 PGN → 选执白/执黑 → 开始复盘 → 完成后打开档案页。复盘 HTML / PGN 落在 App 的 Documents 下，可在系统「文件」App 里看到，也可在档案页分享。

## 目录

```
ios/
├── ChessReview.xcodeproj/     # generate_xcodeproj.py 生成
├── Info.plist
├── generate_xcodeproj.py
├── stockfish-manifest.json
├── README.md
└── ChessReview/
    ├── ChessReviewApp.swift   # SwiftUI 入口
    ├── Prefs.swift / AppPaths.swift
    ├── Views/                 # 首页 · 设置 · 档案 WebView
    ├── Pipeline/              # 与 Android Pipeline 同序编排
    ├── Engine/                # WASM UCI + AnalysisRunner
    ├── LLM/                   # LlmCoach
    ├── Chess/                 # PGN / 局面 / 教练 prompt
    ├── Build/                 # review + library HTML 构建与校验
    └── Resources/
        ├── review-template.html
        ├── library-template.html
        ├── pieces.json          # 项目自有高对比度棋子 SVG
        └── stockfish/           # Stockfish.js 18 lite-single + engine.html
```

## 已知限制（v1）

- 仅标准国际象棋、单盘 PGN。
- 引擎为 **lite-single WASM**，比 Android 内置 Stockfish 19 全量 NNUE 弱一些；默认 movetime 可在设置里加大。
- WKWebView 内「下载 PGN」等 blob 能力会降级；用分享把 HTML 发到浏览器即可。
- API Key 存钥匙串（This Device Only）；定位为个人侧载 / TestFlight。公开分发见 `docs/DISTRIBUTION.md`。
- 尚无托管 LLM：需自备 OpenAI 兼容 Key。
- 在 Windows 上无法编译验证；首次请在 Mac 上 Run 一次并根据编译错误微调。

## 许可

- 自有代码与模板：**GPL-3.0**（© Mission Nine Lab Inc.），与仓库其余部分一致。
- 内置 **Stockfish.js / Stockfish**（GPL-3.0）与项目自有棋子图形。
- **公开上架或发给他人**时，整包须按 GPLv3 提供对应源码并保留署名。清单见 `docs/SOURCE_OFFER.md`。
