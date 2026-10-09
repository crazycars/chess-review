# Chess Review Open · Android App

把 chess-review-open 复盘技能装进一个 Android APK：贴入 PGN → 内置 Stockfish 19 全盘筛查 → 云端 LLM 撰写中文讲解 → 生成与桌面版完全相同的互动复盘 HTML，在 App 内 WebView 离线浏览，自动归档。

## 架构

```
PGN 粘贴/选文件
   → Python（Chaquopy）：chess_common.load_game 校验 → positions.json
   → Kotlin：libstockfish.so（UCI 子进程）全盘筛查 + 前 8 个关键局面加深 → analysis.json
   → Kotlin（OkHttp）：android_bridge.build_coach_prompt 组装证据 → 云端 LLM（OpenAI 兼容）→ review.json
   → Python：build_review.build 校验（将死/着法/执子方）→ 单文件 HTML
   → Python：build_library.build 更新档案 index.html
   → WebView（WebViewAssetLoader 服务 filesDir/chess-reviews/）
```

分工原则与桌面技能一致：确定性的事交给脚本（引擎证据、规则校验），AI 只写讲解，且讲解里的每个棋类断言都会被 python-chess 重新核验（不通过自动带错误重试一次 LLM）。

## 首次使用

1. 打开 App → 右上角 **设置**，其中**讲解与界面语言**支持 跟随系统 / 简体中文 / English / 日本語：App 界面、AI 讲解文字、生成的复盘网页与档案入口会整体切换到所选语言（engine 证据与规则校验逻辑不受语言影响）。其余设置：
   - **API 地址**：任何 OpenAI 兼容端点。默认智谱 GLM `https://open.bigmodel.cn/api/paas/v4/`（国际版用 `https://api.z.ai/api/paas/v4/`），也可换成 OpenAI 等。
   - **API Key**：你自己的 key，仅保存在本机（明文 SharedPreferences，勿在公用设备保存）。
   - **模型名**：填你的账号可用的模型。
   - 引擎时长参数一般不用动。
2. 回到首页粘贴 PGN（或选 `.pgn` 文件），顶部会显示棋谱里的白黑方名字帮助确认。
3. 选择你执白/执黑 → **开始复盘**。全盘筛查约需 1 分钟（60 半回合 × 0.3 秒 + 8 × 2 × 1.5 秒加深），随后 LLM 撰写 1–2 分钟。
4. 完成后自动打开档案页；每盘棋收进同一个 `index.html`。

## 构建

依赖：JDK 17、Android SDK（Platform 35、Build-Tools 35.0.0）、Gradle 8.9（wrapper 自动下载）。

```bash
# local.properties 指向你的 SDK（本仓库已 gitignore）
echo "sdk.dir=C\\:/Users/<you>/AppData/Local/Android/Sdk" > local.properties

./gradlew.bat assembleDebug   # Windows
./gradlew assembleDebug       # macOS / Linux
# 产物：app/build/outputs/apk/debug/app-debug.apk
adb install app/build/outputs/apk/debug/app-debug.apk
```

仅支持 `arm64-v8a`（覆盖市面上绝大多数手机）。Engine 以 `jniLibs/arm64-v8a/libstockfish.so`
形式打包，安装时解压到 `nativeLibraryDir` 并由 `ProcessBuilder` 以独立进程运行（UCI over
stdin/stdout，不链接、不修改）——与桌面技能相同的进程隔离方式。

## 桌面平行验证

`parity_test.py` 在桌面 Python 上以 App 相同的调用方式（相同函数、显式模板路径）跑示例棋局，
证明 APK 内的 Python 路径与技能原脚本行为一致：

```bash
py -3 -m venv .tools/venv
.tools/venv/Scripts/python.exe -m pip install "chess>=1.11.2,<2"
.tools/venv/Scripts/python.exe parity_test.py
```

如需完整的浏览器验收（回放、试走、将死标记、窄屏），用仓库现有的 Playwright 检查器跑
`work-parity/chess-reviews/` 下的产物即可，与桌面技能同一套验收。

## 已知限制（v1）

- 语言支持：中文 / English / 日本語。讲解文字可由模型输出任何语言，但网页界面文案的翻译表目前覆盖这三者（新增语言只需在 `skills/chess-review-open/scripts/ui_text.py` 补一张表 + App 加对应 `values-XX` 资源）。
- 仅标准国际象棋、单盘 PGN；多盘对局会提示错误（先拆开再贴）。
- 不支持棋谱截图 OCR 输入（桌面技能支持，App 端暂未实现）。
- WebView 内「下载 PGN / 复制 / 导出笔记」按钮会降级（blob 下载在 WebView 内不可直接落盘）；
  用右上角 **分享** 把 HTML 文件发出去，在真浏览器里这些功能完整可用。
- 笔记存在 App 的 WebView localStorage，卸载 App 即丢失；重要笔记请导出。
- 明文保存 API Key；v1 定位为个人侧载自用。

## 许可

- 本 App 复用仓库自有脚本与模板（PolyForm Noncommercial 1.0.0，© Mission Nine Lab Inc.）。
- APK 内置 **Stockfish 19**（GPL-3.0，官方未修改 Android arm64 构建，来源与 SHA-256 见
  `stockfish-manifest.json`）、**python-chess** 与 Burnett 棋子 SVG（GPL-3.0+，经 Chaquopy 分发）、
  **Chaquopy**（MIT）。
- **仅自用侧载时不构成对外分发**。一旦公开分发（应用商店、发给别人），整个 APK 必须按
  **GPLv3** 提供对应源码（含自有代码，需版权方以 GPL 兼容方式再许可），并保留各组件署名。

## 目录

```
android/
├── app/
│   ├── src/main/java/com/mission9lab/chessreview/   # Kotlin：UI、引擎、分析、LLM、管线
│   ├── src/main/python/android_bridge.py            # Python 入口（四个函数，返回 JSON 字符串）
│   ├── src/main/assets/                             # 从技能复制的两个 HTML 模板
│   ├── src/main/jniLibs/arm64-v8a/libstockfish.so   # 官方 Stockfish 19 android arm64
│   └── build.gradle.kts                             # AGP + Kotlin + Chaquopy 配置
├── stockfish-manifest.json   # 引擎来源与哈希（verify-first，沿用 vendor/manifest.json 风格）
├── parity_test.py            # 桌面平行验证
└── README.md
```
