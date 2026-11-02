# -*- coding: utf-8 -*-
"""Bridge between the Android Kotlin shell and the chess-review-open Python pipeline.

Every public function returns a JSON string so Kotlin only handles org.json types.
The skill's own modules (chess_common, build_review, build_library) are reused verbatim;
only template lookup gains an explicit path because inside the APK the scripts are not
laid out next to an assets/ directory.
"""
import html as html_module
import json
import re
from pathlib import Path

import chess_common
import build_review
import build_library
import fallback_review


def _clean_pgn_text(text):
    """Mobile share pipelines often turn newlines into <br/> tags and escape entities;
    restore a plain-text PGN before validation."""
    cleaned = re.sub(r'<br\s*/?>', '\n', text, flags=re.I)
    cleaned = html_module.unescape(cleaned)
    return cleaned.replace('\r\n', '\n').replace('\r', '\n')


def prepare(pgn_text, out_dir, game_index=None):
    """Validate one PGN and write normalized.pgn + positions.json (mirrors prepare_game.py)."""
    if len(pgn_text) > 256 * 1024:
        raise ValueError('PGN exceeds 256K characters')
    out = Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)
    tmp = out / 'input.pgn'
    tmp.write_text(_clean_pgn_text(pgn_text), encoding='utf-8')
    try:
        game, boards, moves, pgn = chess_common.load_game(str(tmp), game_index)
    except Exception as error:
        raise ValueError('棋谱校验失败：%s' % error) from error
    if not 1 <= len(moves) <= 600:
        raise ValueError('Expected one game with 1 to 600 plies')
    (out / 'normalized.pgn').write_text(pgn, encoding='utf-8')
    states = [chess_common.snapshot(boards[0])]
    for i, move in enumerate(moves):
        states.append(chess_common.snapshot(boards[i + 1], move, chess_common.label(boards[i], move)))
    data = {
        'headers': dict(game.headers),
        'plies': len(moves),
        'states': states,
        'result': game.headers.get('Result', '*'),
    }
    (out / 'positions.json').write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding='utf-8')
    return json.dumps({'verified_plies': len(moves), 'headers': dict(game.headers)}, ensure_ascii=False)


def build_review_html(pgn_path, review_json_path, out_dir, template_path, analysis_path=None):
    """Build and rule-check the single-file review HTML (wraps build_review.build)."""
    return json.dumps(
        build_review.build(
            pgn_path,
            review_json_path,
            out_dir,
            template_path=template_path,
            analysis_path=analysis_path or None,
        ),
        ensure_ascii=False)


def build_library_index(reviews_dir, template_path, language='zh'):
    """Rebuild the archive index.html (wraps build_library.build).

    Lazy mode: the index links sibling review files instead of embedding them, so it stays
    small no matter how many games are archived. WebViewAssetLoader serves the whole
    chess-reviews directory, so relative iframe/fetch URLs resolve same-origin in the app.
    """
    return json.dumps(
        build_library.build(reviews_dir, template_path=template_path, language=language, lazy=True),
        ensure_ascii=False)


def _pv_san(fen, pv_uci, count=6):
    if not pv_uci:
        return []
    board = chess_common.chess.Board(fen)
    moves = []
    for uci in pv_uci[:count]:
        try:
            moves.append(chess_common.chess.Move.from_uci(uci))
        except ValueError:
            break
    try:
        return chess_common.pv_san(board, moves, count)
    except Exception:
        return []


def _legal_sans(fen):
    board = chess_common.chess.Board(fen)
    return [board.san(move) for move in board.legal_moves]


def _fmt_eval(ev, flip):
    """Humanize one evaluation. flip=True converts side-to-move POV to White POV:
    + always means White is better, - means Black is better (the one global convention)."""
    if not ev:
        return '无评估'
    cp, mate = ev.get('cp'), ev.get('mate')
    if flip:
        cp = -cp if cp is not None else None
        mate = -mate if mate is not None else None
    if mate is not None:
        return ('%d 步白方可将死' % mate) if mate > 0 else ('%d 步内白方将被将死' % -mate)
    if cp is None:
        return '无评估'
    return '%+.2f 兵' % (cp / 100.0)


SYSTEM_PROMPT = '''你是国际象棋复盘教练，为一位业余棋手针对刚下完的一盘棋撰写互动复盘数据。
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
- 内部思考过程（reasoning）也请使用简体中文撰写。
- 不需要名字、等级分、用时或 URL，这些来自 PGN。'''

LANGUAGE_NAMES = {'zh': '简体中文', 'en': 'English', 'ja': '日本語'}

SYSTEM_PROMPT_EN = '''You are a chess review coach writing interactive review data for an amateur player after one of their games.
Output exactly one JSON object — no code fences, no commentary.

Rules:
- ply = the number of completed half-moves before the teaching position (before white's nth move: 2*(n-1); before black's nth: 2*(n-1)+1). Only positions where it is the user's turn.
- Pick 4-8 evidence-backed teaching moments: earliest deviation, first real material loss, decisive chances (including mate-in-one), and good moves worth keeping. Never invent mistakes to fill the quota.
- "better" is an array of SAN moves (no move numbers, e.g. ["Nf3"]) starting from that ply's real position; every move must be legal. Each candidate ply's FEN and full legal-move list are provided — the first "better" move MUST come from that list. Only claim mate with assert_mate true if the whole line ends in checkmate; otherwise do not write #.
- accepted_moves lists other reasonable, verified-legal first moves: {"san": "...", "feedback": "why it is also fine"}.
- positive: true marks a good move (demonstration may equal the played move).
- Be concrete: name pieces, squares, recapture order and consequences; habit must be executable next game.
- Never fabricate: do not guess resignation/timeout/mate from the result; lost games may still contain good moves and winning chances; ending/provenance/date_note must match the given evidence.
- Do not write a long note for every move; per-move replay notes are generated by the builder — you only write 4–8 key lessons.
- Do your internal reasoning in English as well.
- Names, ratings, clock and URL come from the PGN; do not fill them in.

Follow the typed JSON example supplied below. Every lesson requires a non-empty fix string and actual_plies must be a positive integer count, never an array of ply indices.'''

SYSTEM_PROMPT_JA = '''あなたはアマチュア棋士の対局後に、インタラクティブなレビューデータを作成するチェスコーチです。
コードフェンスも解説も付けず、JSON オブジェクトだけを出力してください。

ルール：
- ply = 教える局面までに完了した半手数（白の nth 手の前は 2*(n-1)、黒の nth 手の前は 2*(n-1)+1）。必ず自分の手番の局面を選ぶ。
- 証拠のある 4〜8 個の教材局面を選ぶ：最初の偏差、最初の実質的な駒損、決定的な好機（1手メイトを含む）、残す価値のある良手。埋め合わせのためのミスを捏造しない。
- "better" は SAN の配列（手番号なし、例 ["Nf3"])。その ply の実際の局面から始まり、すべて合法手であること。各候補局面の FEN と合法手全リストを与えるので、better の最初の一手は必ずそのリストから選ぶ。メイトを主張するのは全手順がメイトで終わり assert_mate を true にする場合のみ。確信がなければ # を書かない。
- accepted_moves は他の合理的で合法な初手を {"san": "...", "feedback": "なぜ問題ないか"} の形で列挙。
- positive: true は良手（実戦と同じ手順でよい）。
- 具体的に書く：駒・マス・取り返しの順序・結果を明示し、habit は次の対局ですぐ実行できるものにする。
- 捏造しない：結果から投了・切れ負け・メイトを推測しない。負けた対局にも良手と勝機がある。ending/provenance/date_note は与えられた証拠と一致させる。
- 一手ごとへの長文は書かない。逐手の解説はビルダーが生成する。あなたは 4〜8 個の重点レッスンだけ書く。
- 内部の推論（reasoning）も日本語で行ってください。
- 名前・レーティング・持ち時間・URL は PGN 由来。補って書かない。

下記の JSON 例の型を守ってください。fix は空でない文字列、actual_plies は正の整数（再生する半手数）であり、配列ではありません。'''


def build_fallback_review_json(
    positions_json_path,
    analysis_json_path,
    user_color,
    archive_date,
    timezone,
    language='zh',
    out_path=None,
):
    """Deterministic review.json when LLM coaching is unavailable."""
    analysis = json.loads(Path(analysis_json_path).read_text(encoding='utf-8'))
    positions = json.loads(Path(positions_json_path).read_text(encoding='utf-8'))
    review = fallback_review.build_fallback_review(
        analysis,
        user_color,
        archive_date,
        timezone,
        language,
        positions=positions,
    )
    if out_path:
        Path(out_path).write_text(json.dumps(review, ensure_ascii=False, indent=2), encoding='utf-8')
    return json.dumps(review, ensure_ascii=False)


def build_coach_prompt(positions_json_path, analysis_json_path, user_color, archive_date, timezone, language='zh'):
    """Assemble system+user messages for the coaching LLM from engine evidence."""
    positions = json.loads(Path(positions_json_path).read_text(encoding='utf-8'))
    analysis = json.loads(Path(analysis_json_path).read_text(encoding='utf-8'))
    states, headers = positions['states'], positions['headers']
    plies = positions['plies']
    user_is_white = user_color == 'white'

    prompts = {'zh': SYSTEM_PROMPT, 'en': SYSTEM_PROMPT_EN, 'ja': SYSTEM_PROMPT_JA}
    system = prompts.get(language, prompts['en'])
    first_ply = next((r['ply'] for r in analysis.get('rows', []) if r.get('is_user')), 0)
    row = next((r for r in analysis.get('rows', []) if r.get('ply') == first_ply), {})
    before = row.get('before_refined') or row.get('before') or {}
    demonstration = _pv_san(states[first_ply]['fen'], before.get('pv_uci', []), 1)
    if not demonstration:
        demonstration = _legal_sans(states[first_ply]['fen'])[:1]
    schema_example = {
        'archive_date': archive_date, 'timezone': timezone, 'user_color': user_color,
        'language': language, 'intro': 'One-sentence game summary',
        'overview': ['A factual paragraph, as a plain string'],
        'strengths': ['One concrete strength, as a plain string'],
        'training': [{'title': 'An actionable habit', 'text': 'How to practice it'}],
        'notes_prompt': 'A reflection question', 'review_guide': 'How to use the review',
        'ending': 'A readable sentence describing the verified ending, not a code such as win_mate',
        'provenance': 'Which engine evidence supports this review',
        'date_note': 'Distinguish the supplied archive date from the PGN game date',
        'lessons': [{
            'ply': first_ply, 'tag': 'Short label', 'title': 'Lesson title',
            'summary': 'What matters here', 'why': 'Concrete reason with pieces and squares',
            'fix': 'Explain the verified demonstration move, even for a positive lesson',
            'habit': 'An actionable check next game', 'hint': 'A useful clue',
            'actual_plies': 2, 'better': demonstration, 'positive': False,
            'assert_mate': False, 'accepted_moves': [],
        }],
    }
    system += '\n\nRequired JSON structure and value types:\n' + json.dumps(schema_example, ensure_ascii=False)
    system += ('\nReplace all example coaching text with your own evidence-based text in the requested language. '
               'Keep these exact field names and value types. overview and strengths are arrays of strings, '
               'not objects. Every lesson requires tag/title/summary/why/fix/habit/hint as non-empty strings. '
               'actual_plies is a positive integer COUNT (use 2), not a ply index or array. '
               'better contains SAN strings, not objects. Short games may have fewer than four lessons. '
               'Do not omit fix for good moves; explain why the demonstrated move is good.')

    lines = []
    if language != 'zh':
        lines.append('Write every user-facing text and your internal reasoning in %s. Set the top-level "language" field to "%s".' % (LANGUAGE_NAMES.get(language, language), language))
    lines.append('对局信息：白方 %s，黑方 %s，日期 %s，结果 %s，用时 %s，共 %d 个半回合。用户执%s。' % (
        headers.get('White', '?'), headers.get('Black', '?'), headers.get('Date', '?'),
        headers.get('Result', '?'), headers.get('TimeControl', '?'), plies, '白' if user_is_white else '黑'))
    lines.append('归档参数：archive_date=%s，timezone=%s。' % (archive_date, timezone))
    lines.append('引擎：%s；全盘筛查每局面 %.1f 秒，关键局面加深 %.1f 秒。' % (
        analysis.get('engine', '?'), analysis.get('screen_seconds', 0), analysis.get('refine_seconds', 0)))
    lines.append('')

    lines.append('用户每一步的评估变化（+ 为白方优、- 为黑方优；“损失”按内部排名分差估计，不要当作精确兵数展示）：')
    refined = set(analysis.get('refined_plies', []))
    for row in analysis['rows']:
        if not row.get('is_user'):
            continue
        ply = row['ply']
        flip = states[ply].get('color') != 'white'
        before = row.get('before_refined') or row.get('before')
        after = row.get('after_refined') or row.get('after')
        # The "after" evaluation comes from the position after the move, where the OPPONENT
        # is to move — flip it by that position's side, not the mover's.
        flip_after = states[ply + 1].get('color') != 'white' if ply + 1 < len(states) else flip
        line = '- ply %d %s：之前 %s → 之后 %s' % (ply, row['move'], _fmt_eval(before, flip), _fmt_eval(after, flip_after))
        if ply in refined:
            best = _pv_san(states[ply]['fen'], (row.get('before_refined') or row.get('before', {})).get('pv_uci', []))
            if best:
                line += '；引擎在此局面的主变：%s' % ' '.join(best)
        lines.append(line)
    lines.append('')

    lines.append('加深复查过的候选局面详情（ply · FEN · 该局面全部合法着法）：')
    for ply in sorted(refined):
        fen = states[ply]['fen']
        row = next((r for r in analysis['rows'] if r['ply'] == ply), None)
        label = row['move'] if row else ('ply %d' % ply)
        flip = states[ply].get('color') != 'white'
        before = (row or {}).get('before_refined') or (row or {}).get('before', {})
        after = (row or {}).get('after_refined') or (row or {}).get('after', {})
        flip_after = states[ply + 1].get('color') != 'white' if ply + 1 < len(states) else flip
        lines.append('- ply %d（%s，轮到用户）FEN: %s' % (ply, label, fen))
        lines.append('  之前评估 %s → 走完后 %s。合法着法：%s' % (
            _fmt_eval(before, flip), _fmt_eval(after, flip_after), ' '.join(_legal_sans(fen))))
    lines.append('终局 FEN：%s' % states[-1]['fen'])
    lines.append('')
    lines.append('请依据以上证据输出一个 JSON 对象（review.json），只输出 JSON 本身。')

    return json.dumps({'system': system, 'user': '\n'.join(lines)}, ensure_ascii=False)
