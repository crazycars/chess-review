import Foundation

/// Port of `android_bridge.build_coach_prompt` + `SYSTEM_PROMPT` (Chinese, verbatim).
enum CoachPrompt {

    static let systemPrompt = """
你是国际象棋复盘教练，为一位业余棋手针对刚下完的一盘棋撰写互动复盘数据。
你只输出一个 JSON 对象，不加代码围栏、不加任何解释文字。字段要求：

{
  "archive_date": "<给定的归档日期>",
  "timezone": "<给定的时区>",
  "user_color": "white 或 black",
  "intro": "一句话：本盘最值得改进的是什么",
  "overview": ["整体判断段落，2-4 段，按本盘事实写"],
  "strengths": ["下得好的具体回合与原因"],
  "training": [{"title": "检查习惯名", "text": "下一盘可执行的一条检查习惯"}],
  "notes_prompt": "引导用户写笔记的问题",
  "review_guide": "怎么使用本页复盘的说明",
  "ending": "准确的终局情况",
  "provenance": "如实注明引擎与核对范围",
  "date_note": "解释归档日期与原棋谱日期的关系",
  "lessons": [{
    "ply": <整数：教学局面之前已完成的半回合数>,
    "tag": "失误/漏算/好棋/机会 等短标签",
    "title": "这个关键步的标题",
    "summary": "一句话描述局面",
    "why": "实战走法的问题与实际后果",
    "fix": "用具体棋子和格子解释更好的走法",
    "habit": "下一盘可以执行的检查习惯",
    "hint": "不直接给完整答案的提示",
    "actual_plies": 4,
    "better": ["SAN", "着法数组"],
    "positive": false,
    "assert_mate": false,
    "accepted_moves": []
  }]
}

必须遵守：
- ply 语义：教学局面之前已经完成的半回合数。普通起始局面白方第 n 步之前为 2*(n-1)，黑方第 n 步之前为 2*(n-1)+1。只能选轮到用户走棋的局面。
- 通常选 4-8 个有引擎证据的教学点：最早的偏差、第一次实际丢子、决定性的机会（含一步杀）、值得保留的好棋。没有证据就不写，不为凑数制造错误。
- better 是 SAN 数组（不带回合号，如 ["Nf3"] 或 ["Qxf7#"]），从该 ply 的真实局面开始，每一步都必须合法。用户证据里对每个候选局面给出了 FEN 和完整合法着法列表：better 的第一步必须从该列表中选择，后续着法必须是在前一步之后的合法延续。声称将死时，整条变化走完必须确为将死，并设 assert_mate 为 true；不确定就不要写 #。
- accepted_moves 列出其他同样合理、已核对合法的首着，每项 {"san": "...", "feedback": "为什么这手也合理"}。
- positive 为 true 表示好棋，示范可以与实战相同。
- 所有文字用简体中文，讲清楚具体棋子、格子、吃回顺序和后果；habit 要下一盘立刻能执行。
- 不编造：不根据比分猜认输、超时或将死；输掉的棋也可能有好棋与获胜机会；ending、provenance、date_note 必须与给定的证据一致。
- 不要为每一手写长文；整盘逐步讲解由构建器旁注承担，你只写 4–8 个重点课。
- 不需要名字、等级分、用时或 URL，这些来自 PGN。
"""

    static func build(
        positions: PositionsFile,
        analysis: [String: Any],
        userColor: String,
        archiveDate: String,
        timezone: String
    ) -> (system: String, user: String) {
        let states = positions.states
        let headers = positions.headers
        let plies = positions.plies
        let userIsWhite = userColor == "white"

        var lines: [String] = []
        lines.append(String(
            format: "对局信息：白方 %@，黑方 %@，日期 %@，结果 %@，用时 %@，共 %d 个半回合。用户执%@。",
            headers["White"] ?? "?",
            headers["Black"] ?? "?",
            headers["Date"] ?? "?",
            headers["Result"] ?? "?",
            headers["TimeControl"] ?? "?",
            plies,
            userIsWhite ? "白" : "黑"
        ))
        lines.append("归档参数：archive_date=\(archiveDate)，timezone=\(timezone)。")
        let engineName = analysis["engine"] as? String ?? "?"
        let screenSec = analysis["screen_seconds"] as? Double ?? 0
        let refineSec = analysis["refine_seconds"] as? Double ?? 0
        lines.append(String(
            format: "引擎：%@；全盘筛查每局面 %.1f 秒，关键局面加深 %.1f 秒。",
            engineName, screenSec, refineSec
        ))
        lines.append("")

        lines.append("用户每一步的评估变化（评估为用户视角；“损失”按内部排名分差估计，不要当作精确兵数展示）：")
        let refinedList: [Int] = {
            if let ints = analysis["refined_plies"] as? [Int] { return ints }
            if let nums = analysis["refined_plies"] as? [NSNumber] { return nums.map(\.intValue) }
            return []
        }()
        let refined = Set(refinedList)
        let rows = analysis["rows"] as? [[String: Any]] ?? []
        for row in rows {
            guard (row["is_user"] as? Bool) == true else { continue }
            let ply: Int
            if let p = row["ply"] as? Int {
                ply = p
            } else if let n = row["ply"] as? NSNumber {
                ply = n.intValue
            } else {
                continue
            }
            let flip = states[ply].color != userColor
            let before = (row["before_refined"] as? [String: Any]) ?? (row["before"] as? [String: Any])
            let after = (row["after_refined"] as? [String: Any]) ?? (row["after"] as? [String: Any])
            let move = row["move"] as? String ?? ""
            var line = "- ply \(ply) \(move)：之前 \(fmtEval(before, flip: flip)) → 之后 \(fmtEval(after, flip: flip))"
            if refined.contains(ply) {
                let ev = (row["before_refined"] as? [String: Any]) ?? (row["before"] as? [String: Any]) ?? [:]
                let pvUci = ev["pv_uci"] as? [String] ?? []
        let best = LegalHelpers.pvSan(fen: states[ply].fen, pvUci: pvUci, count: 6)
                if !best.isEmpty {
                    line += "；引擎在此局面的主变：\(best.joined(separator: " "))"
                }
            }
            lines.append(line)
        }
        lines.append("")

        lines.append("加深复查过的候选局面详情（ply · FEN · 该局面全部合法着法）：")
        for ply in refined.sorted() {
            let fen = states[ply].fen
            let row = rows.first { ($0["ply"] as? Int) == ply }
            let label = (row?["move"] as? String) ?? "ply \(ply)"
            let flip = states[ply].color != userColor
            let before = (row?["before_refined"] as? [String: Any])
                ?? (row?["before"] as? [String: Any])
                ?? [:]
            let after = (row?["after_refined"] as? [String: Any])
                ?? (row?["after"] as? [String: Any])
                ?? [:]
            lines.append("- ply \(ply)（\(label)，轮到用户）FEN: \(fen)")
            lines.append(String(
                format: "  之前评估 %@ → 走完后 %@。合法着法：%@",
                fmtEval(before, flip: flip),
                fmtEval(after, flip: flip),
                LegalHelpers.legalSans(fen: fen).joined(separator: " ")
            ))
        }
        lines.append("终局 FEN：\(states.last?.fen ?? "")")
        lines.append("")
        lines.append("请依据以上证据输出一个 JSON 对象（review.json），只输出 JSON 本身。")

        return (systemPrompt, lines.joined(separator: "\n"))
    }

    private static func fmtEval(_ ev: [String: Any]?, flip: Bool) -> String {
        guard let ev else { return "无评估" }
        var cp: Int?
        var mate: Int?
        if ev["cp"] is NSNull {
            cp = nil
        } else if let v = ev["cp"] as? Int {
            cp = v
        } else if let n = ev["cp"] as? NSNumber {
            cp = n.intValue
        }
        if ev["mate"] is NSNull {
            mate = nil
        } else if let v = ev["mate"] as? Int {
            mate = v
        } else if let n = ev["mate"] as? NSNumber {
            mate = n.intValue
        }
        if flip {
            if let c = cp { cp = -c }
            if let m = mate { mate = -m }
        }
        if let mate {
            return mate > 0
                ? "\(mate) 步可将杀对方"
                : "\(-mate) 步内会被对方将死"
        }
        guard let cp else { return "无评估" }
        return String(format: "%+.2f 兵", Double(cp) / 100.0)
    }
}
