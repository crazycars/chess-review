# SPDX-License-Identifier: GPL-3.0
"""Deterministic human-language explanations for engine-only reviews.

No LLM, no network: features come from python-chess boards plus the engine
scores/PVs already stored in analysis rows, rendered through small trilingual
sentence banks (zh/en/ja). Every public helper degrades to empty/neutral
output when engine fields are missing, so callers can always fall back to the
generic fallback_review texts.
"""
import json
from pathlib import Path

from chess_common import chess

PIECE_VALUE = {chess.PAWN: 1, chess.KNIGHT: 3, chess.BISHOP: 3, chess.ROOK: 5,
               chess.QUEEN: 9, chess.KING: 0}

_PIECE = {
    'zh': {chess.KING: '王', chess.QUEEN: '后', chess.ROOK: '车',
           chess.BISHOP: '象', chess.KNIGHT: '马', chess.PAWN: '兵'},
    'en': {chess.KING: 'king', chess.QUEEN: 'queen', chess.ROOK: 'rook',
           chess.BISHOP: 'bishop', chess.KNIGHT: 'knight', chess.PAWN: 'pawn'},
    'ja': {chess.KING: 'キング', chess.QUEEN: 'クイーン', chess.ROOK: 'ルーク',
           chess.BISHOP: 'ビショップ', chess.KNIGHT: 'ナイト', chess.PAWN: 'ポーン'},
}


def piece_name(piece_type, language='zh'):
    return _PIECE.get(language, _PIECE['zh']).get(piece_type, '?')


# --- score POV helpers -----------------------------------------------------

def _san_only(move_label):
    """Drop the move-number prefix analyze_game adds ('2. Qh5' → 'Qh5')."""
    return (move_label or '').split()[-1] if move_label else ''


def user_pov_score(score, user_to_move, score_pov):
    """(cp_user, mate_user) from an engine score dict; mate_user>0 = user mates in n.

    'side_to_move' POV (Android bridge) stores scores from the mover's side, so
    scores of positions where the opponent moves must be negated. Any other POV
    (desktop 'player') already uses the user's side. "mate 0" (side to move is
    checkmated now) is sign-ambiguous under both conversions; it is resolved
    via the mover relation or the user-POV rank_score mate sentinel.
    """
    if not score:
        return (None, None)
    cp, mate = score.get('cp'), score.get('mate')
    if score_pov == 'side_to_move':
        sign = 1 if user_to_move else -1
        cp = None if cp is None else cp * sign
        if mate is not None:
            # "mate 0" = the side to move is checkmated now (mover loses).
            mate = -sign * 999 if mate == 0 else mate * sign
    elif mate == 0:
        # Player POV: python-chess loses the sign of Mate(0) under .pov(), but
        # rank_score is user-POV in both pipelines (mate sentinel ±100000) and
        # disambiguates who delivered the mate.
        rank = score.get('rank_score')
        mate = 999 if (rank is not None and rank > 0) else -999
    return (cp, mate)


def win_pct(cp, mate):
    """User win probability in percent (2..98); None when no score at all."""
    if mate is not None:
        return 98 if mate > 0 else 2
    if cp is None:
        return None
    clamped = max(-1200, min(1200, int(cp)))
    pct = 100.0 / (1.0 + 10.0 ** (-clamped / 400.0))
    return int(round(max(2.0, min(98.0, pct))))


# --- board features --------------------------------------------------------

def material(board, color):
    return sum(PIECE_VALUE[p.piece_type] for p in board.piece_map().values()
               if p.color == color)


def hanging_pieces(board, color, min_value=3):
    """Own pieces (minor+) attacked more often than defended, best-first."""
    result = []
    for sq, piece in board.piece_map().items():
        if piece.color != color or PIECE_VALUE[piece.piece_type] < min_value:
            continue
        attackers = len(board.attackers(not color, sq))
        defenders = len(board.attackers(color, sq))
        if attackers > defenders:
            result.append((PIECE_VALUE[piece.piece_type], piece.piece_type,
                           chess.square_name(sq)))
    return [(t, name) for _, t, name in sorted(result, reverse=True)]


def first_reply(board_after_user, score):
    """First move of the opponent's engine PV, parsed on the position after the
    user's move. Accepts SAN ('pv') or UCI ('pv_uci'); None when unusable."""
    if not score:
        return None
    sans = score.get('pv') or []
    ucis = score.get('pv_uci') or []
    for san in sans[:1]:
        try:
            return board_after_user.parse_san(san)
        except ValueError:
            return None
    for uci in ucis[:1]:
        try:
            move = chess.Move.from_uci(uci)
        except ValueError:
            return None
        return move if move in board_after_user.legal_moves else None
    return None


def detect_reason(board_before, user_color, san, row, analysis):
    """Why-classify one user move. Returns (reason_key, details).

    reason_key: missed_mate | allowed_mate | lost_piece | hanging | positional
    Engine evidence (opponent PV captures) always outranks static heuristics.
    """
    board = board_before.copy()
    board.push(board.parse_san(_san_only(san)))
    before = row.get('before_refined') or row.get('before') or {}
    after = row.get('after_refined') or row.get('after') or {}
    pov = analysis.get('score_pov')
    _, mate0 = user_pov_score(before, True, pov)
    _, mate1 = user_pov_score(after, False, pov)
    if mate0 is not None and mate0 > 0 and not (mate1 is not None and mate1 > 0):
        return 'missed_mate', {'n': int(mate0)}
    if mate1 is not None and mate1 < 0 and (mate0 is None or mate0 >= 0):
        return 'allowed_mate', {'n': int(-mate1)}

    reply = first_reply(board, after)
    if reply is not None and board.is_capture(reply):
        if board.is_en_passant(reply):
            victim = chess.PAWN
        else:
            victim_piece = board.piece_at(reply.to_square)
            victim = victim_piece.piece_type if victim_piece else chess.PAWN
        return 'lost_piece', {'piece': victim, 'sq': chess.square_name(reply.to_square)}
    if reply is not None:
        board.push(reply)
    hang = hanging_pieces(board, user_color)
    if hang:
        return 'hanging', {'piece': hang[0][0], 'sq': hang[0][1]}
    return 'positional', {}


def suggest_reason(board_before, user_color, better_san, hang_before):
    """One-word reason for the engine's first recommendation."""
    board = board_before.copy()
    move = board.parse_san(better_san)
    if board.is_capture(move):
        victim = board.piece_at(move.to_square)
        return 'capture', {'piece': victim.piece_type if victim else chess.PAWN}
    if board.gives_check(move):
        return 'check', {}
    board.push(move)
    if hang_before and not hanging_pieces(board, user_color):
        return 'defend', {'piece': hang_before[0][0]}
    return 'improve', {}


# --- sentence banks --------------------------------------------------------

_COST_SHORT = {
    'zh': {(800, '约一个后'), (400, '约一个车'), (200, '约一个轻子'), (90, '约一个兵')},
    'en': {(800, 'roughly a queen'), (400, 'roughly a rook'),
           (200, 'roughly a minor piece'), (90, 'roughly a pawn')},
    'ja': {(800, 'クイーン1枚分'), (400, 'ルーク1枚分'), (200, '小駒1枚分'), (90, 'ポーン1枚分')},
}


def cost_short(loss, language='zh'):
    for threshold, phrase in sorted(_COST_SHORT.get(language, _COST_SHORT['zh']),
                                    key=lambda pair: -pair[0]):
        if loss >= threshold:
            return phrase
    return ''


def cost_tail(loss, language='zh'):
    cost = cost_short(loss, language)
    if not cost:
        return ''
    if language == 'en':
        return ' (%s)' % cost
    if language == 'ja':
        return '（%s）' % cost
    return '（%s）' % cost


_T = {
    'zh': {
        'summary': '{move}：胜率 {before}% → {after}%。',
        'summary_noscore': '{move}。',
        'why_lost_piece': '这步之后，对方最好的应招是吃掉你在 {sq} 的{piece}。',
        'why_hanging': '这步之后，你在 {sq} 的{piece}失去保护，对方可以随时吃掉它。',
        'why_missed_mate': '此时你有一个 {n} 步将杀的机会，这一步错过了。',
        'why_allowed_mate': '这步让对方获得了 {n} 步将杀的机会。',
        'why_positional': '没有直接丢子，但引擎评估这步让局面明显变差。',
        'why_positive_exact': '这一手与引擎首选完全一致，是值得保留的好棋。',
        'why_positive': '引擎认可这一手，与推荐着法方向一致。',
        'fix_capture': '更好的是 {move}——吃掉对方在 {sq} 的{piece}。',
        'fix_check': '更好的是 {move}——带将施压。',
        'fix_defend': '更好的是 {move}——保住受攻击的{piece}。',
        'fix_improve': '更好的是 {move}。',
        'fix_match': '这就是引擎的第一候选；沿主变巩固优势即可。',
        'fix_fallback': '从 {move} 开始，逐步查看引擎验证过的变化。',
        'habit_lost_piece': '吃子和换子前，先算清对方能否吃回更大子力。',
        'habit_hanging': '落子后检查自己的子是否被攻击且没有足够保护。',
        'habit_missed_mate': '局面占优时，每步先寻找将杀或制胜路线。',
        'habit_allowed_mate': '对方有攻势时，优先解除将杀与致命威胁。',
        'habit_positional': '在候选着法之间犹豫时，优先选择不削弱己方结构的着法。',
        'habit_positive': '把这类好棋记入笔记，巩固开局与中局的理解。',
        'opening_book': '开局：{name}（第 {move_no} 回合起离开理论）。',
        'opening_pgn': '开局：{name}。',
        'phase': '{name} {pct}%{slips}。',
        'phase_slips': '，明显失误 {n} 次',
        'phase_opening': '开局', 'phase_middle': '中局', 'phase_end': '残局',
        'phase_none': '各阶段准确率接近，整体平稳。',
        'proof_mate': '【规则证明】已遍历全部合法应招，证实 {move} 后 {plies} 个半回合内可强制将死。',
        'proof_unique': '【唯一防守】已核查本局面全部 {total} 种合法走法，{move} 是唯一能避免 {horizon} 个半回合内被强杀的走法。',
        'proof_sac_mate': '【弃子强杀】主变途中主动投入 {sac} 分子力，已验证后续可强制将死，并非白丢。',
        'proof_sac_recover': '【子力账本】主变途中一度投入 {sac} 分子力，至变化终点已追回（净子力 {net:+d} 分）。',
    },
    'en': {
        'summary': '{move}: win chance {before}% → {after}%.',
        'summary_noscore': '{move}.',
        'why_lost_piece': "After this move the opponent's best reply wins your {piece} on {sq}.",
        'why_hanging': 'After this move your {piece} on {sq} is undefended; the opponent can take it at any time.',
        'why_missed_mate': 'You had a mate in {n} here — this move missed it.',
        'why_allowed_mate': 'This move lets the opponent force mate in {n}.',
        'why_positional': 'No material is lost directly, but the engine rates this move clearly worse.',
        'why_positive_exact': 'This move matches the engine\u2019s first choice — one to keep.',
        'why_positive': 'The engine approves this move.',
        'fix_capture': 'Better was {move} — winning the {piece} on {sq}.',
        'fix_check': 'Better was {move} — checking and pressing.',
        'fix_defend': 'Better was {move} — saving the attacked {piece}.',
        'fix_improve': 'Better was {move}.',
        'fix_match': 'This is the engine\u2019s first choice; follow the line to consolidate.',
        'fix_fallback': 'Explore the engine-verified line starting with {move}.',
        'habit_lost_piece': 'Before a capture or trade, check whether the opponent recaptures something bigger.',
        'habit_hanging': 'After moving, check whether any of your pieces is attacked and underdefended.',
        'habit_missed_mate': 'When winning, look for mate or a decisive line every move.',
        'habit_allowed_mate': 'When the opponent has an attack, remove mating threats first.',
        'habit_positional': 'Torn between candidates? Prefer the move that keeps your structure sound.',
        'habit_positive': 'Note this move down to reinforce your opening and middlegame understanding.',
        'opening_book': 'Opening: {name} (leaves theory from move {move_no}).',
        'opening_pgn': 'Opening: {name}.',
        'phase': '{name} {pct}%{slips}. ',
        'phase_slips': ', {n} clear mistakes',
        'phase_opening': 'Opening', 'phase_middle': 'Middlegame', 'phase_end': 'Endgame',
        'phase_none': 'Accuracy is similar in all phases — a steady game.',
        'proof_mate': '[Verified proof] Exhausted all legal defenses: {move} forces checkmate within {plies} plies.',
        'proof_unique': '[Only defense] Checked all {total} legal moves: {move} is the only move avoiding forced mate within {horizon} plies.',
        'proof_sac_mate': '[Mating sacrifice] Gives up {sac} points of material along the line to force checkmate.',
        'proof_sac_recover': '[Material ledger] Temporarily invests {sac} points, recovering by the end of the line (net {net:+d}).',
    },
    'ja': {
        'summary': '{move}：勝率 {before}% → {after}%。',
        'summary_noscore': '{move}。',
        'why_lost_piece': 'この手の後、相手の最善応手は {sq} のあなたの{piece}を取ることです。',
        'why_hanging': 'この手の後、{sq} のあなたの{piece}が無防備になり、いつでも取られます。',
        'why_missed_mate': 'ここで {n} 手詰めのチャンスがありましたが、この手はそれを逃しました。',
        'why_allowed_mate': 'この手で相手に {n} 手詰めを許します。',
        'why_positional': '駒は直接失いませんが、エンジンの評価はこの手を明確に悪いとみなしています。',
        'why_positive_exact': 'この手はエンジンの第一候補と完全に一致しています。残すべき好手です。',
        'why_positive': 'エンジンはこの手を評価しています。',
        'fix_capture': 'より良いのは {move}——{sq} の相手の{piece}を取ります。',
        'fix_check': 'より良いのは {move}——チェックをかけ圧力をかけます。',
        'fix_defend': 'より良いのは {move}——狙われている{piece}を守ります。',
        'fix_improve': 'より良いのは {move}。',
        'fix_match': 'これがエンジンの第一候補です。主手順に沿って優位を固めましょう。',
        'fix_fallback': '{move} から始まる検証済みの手順を確認してください。',
        'habit_lost_piece': '駒を取る・交換する前に、相手がより大きな駒を取り返せないか確認しましょう。',
        'habit_hanging': '指した後、自分の駒が攻撃され十分な守りがないか確認しましょう。',
        'habit_missed_mate': '優勢なときは毎手、詰みや決定筋を探しましょう。',
        'habit_allowed_mate': '相手に攻めがあるときは、詰みの脅威をまず取り除きましょう。',
        'habit_positional':'候補手で迷ったら、自陣の形を崩さない手を優先しましょう。',
        'habit_positive': 'この好手をメモして、定跡と中盤の理解を深めましょう。',
        'opening_book': '序盤：{name}（{move_no} 手目から定跡を外れます）。',
        'opening_pgn': '序盤：{name}。',
        'phase': '{name} {pct}%{slips}。',
        'phase_slips': '、明確なミス {n} 回',
        'phase_opening': '序盤', 'phase_middle': '中盤', 'phase_end': '終盤',
        'phase_none': 'どのフェーズも精度が近く、安定した対局です。',
        'proof_mate': '【証明済み】全合法応手を検証し、{move} から {plies} 半手以内の強制メイトを確認しました。',
        'proof_unique': '【唯一の受け】全 {total} 通りの合法手を検証し、{move} が {horizon} 半手以内の強制メイトを防ぐ唯一の手です。',
        'proof_sac_mate': '【捨て駒メイト】手順中で一時的に {sac} 点を投資し、強制メイトへ導きます。',
        'proof_sac_recover': '【駒損益】一時的に {sac} 点を投資しますが、手順終点までに回収します（純損益 {net:+d}）。',
    },
}


def bank(language):
    return _T.get(language, _T['zh'])


# --- public helpers --------------------------------------------------------

def lesson_text(fen, row, analysis, user_color, language, better_first):
    """(summary, why, fix, habit) for one key-moment lesson.

    Returns neutral strings on any missing engine/board data so callers can
    merge with their own defaults. `better_first` is the engine's first SAN.
    """
    text = bank(language)
    before = row.get('before_refined') or row.get('before') or {}
    after = row.get('after_refined') or row.get('after') or {}
    pov = analysis.get('score_pov')
    cp0, mate0 = user_pov_score(before, True, pov)
    cp1, mate1 = user_pov_score(after, False, pov)
    p0, p1 = win_pct(cp0, mate0), win_pct(cp1, mate1)
    move = row.get('move', '')
    san = _san_only(move)
    if p0 is not None and p1 is not None:
        summary = text['summary'].format(move=move, before=p0, after=p1)
    else:
        summary = text['summary_noscore'].format(move=move)

    try:
        board_before = chess.Board(fen)
        reason, detail = detect_reason(board_before, user_color, san, row, analysis)
    except Exception:
        board_before, reason, detail = None, None, {}
    positive = row.get('classification') in ('best', 'excellent', 'good', 'book')
    played_engine_choice = bool(better_first and san == better_first)

    why = habit = fix = None
    if positive:
        if played_engine_choice:
            why = text['why_positive_exact']
        else:
            why = text['why_positive']
        habit = text['habit_positive']
    elif reason == 'lost_piece':
        why = text['why_lost_piece'].format(
            sq=detail.get('sq', '?'), piece=piece_name(detail.get('piece'), language))
        habit = text['habit_lost_piece']
    elif reason == 'hanging':
        why = text['why_hanging'].format(
            sq=detail.get('sq', '?'), piece=piece_name(detail.get('piece'), language))
        habit = text['habit_hanging']
    elif reason == 'missed_mate':
        why = text['why_missed_mate'].format(n=detail.get('n', '?'))
        habit = text['habit_missed_mate']
    elif reason == 'allowed_mate':
        why = text['why_allowed_mate'].format(n=detail.get('n', '?'))
        habit = text['habit_allowed_mate']
    elif reason == 'positional':
        why = text['why_positional']
        habit = text['habit_positional']

    if better_first:
        fix = text['fix_improve'].format(move=better_first)
        if positive and played_engine_choice:
            fix = text['fix_match']
        try:
            if board_before is not None and not positive:
                hang_before = hanging_pieces(board_before, user_color)
                key, sub = suggest_reason(board_before, user_color, better_first, hang_before)
                if key == 'capture':
                    fix = text['fix_capture'].format(
                        move=better_first, sq=chess.square_name(
                            board_before.parse_san(better_first).to_square),
                        piece=piece_name(sub.get('piece'), language))
                elif key == 'check':
                    fix = text['fix_check'].format(move=better_first)
                elif key == 'defend':
                    fix = text['fix_defend'].format(
                        move=better_first, piece=piece_name(sub.get('piece'), language))
        except Exception:
            pass

    return {'summary': summary, 'why': why, 'fix': fix, 'habit': habit}


def opening_sentence(headers, uci_moves, language):
    """"开局：…" line from PGN headers or the embedded ECO book; '' if unknown."""
    import opening as opening_mod
    info = opening_mod.resolve(headers or {}, uci_moves or [])
    name = info.get('opening')
    if not name:
        return ''
    text = bank(language)
    if info.get('source') == 'book' and info.get('plies'):
        move_no = info['plies'] // 2 + 1
        return text['opening_book'].format(name=name, move_no=move_no)
    return text['opening_pgn'].format(name=name)


def uci_prefix_from_states(states, limit=24):
    """Rebuild the UCI move list from positions.json states (from/to fields)."""
    result = []
    for state in (states or [])[1:limit + 1]:
        src, dst = state.get('from'), state.get('to')
        if len(src or '') == 2 and len(dst or '') == 2:
            result.append(src + dst)
    return result


def phase_sentence(analysis, language):
    """Per-phase accuracy overview from classified user rows; '' if no data."""
    from classify import accuracy_from_cpls
    text = bank(language)
    buckets = {'opening': [], 'middle': [], 'end': []}
    slip_counts = {'opening': 0, 'middle': 0, 'end': 0}
    names = {'opening': text['phase_opening'], 'middle': text['phase_middle'],
             'end': text['phase_end']}
    for row in analysis.get('rows') or []:
        if not row.get('is_user') or row.get('classification') is None:
            continue
        ply = row.get('ply') or 0
        phase = 'opening' if ply < 20 else ('end' if ply >= 80 else 'middle')
        buckets[phase].append(max(0, row.get('cpl') or 0))
        if row['classification'] in ('mistake', 'blunder', 'miss'):
            slip_counts[phase] += 1
    parts = []
    for key in ('opening', 'middle', 'end'):
        cpls = buckets[key]
        if not cpls:
            continue
        pct = accuracy_from_cpls(cpls)
        slips = text['phase_slips'].format(n=slip_counts[key]) if slip_counts[key] else ''
        parts.append(text['phase'].format(name=names[key], pct=pct, slips=slips))
    if not parts:
        return ''
    if not any(slip_counts.values()):
        parts.append(text['phase_none'])
    return ''.join(parts).strip()


def tactical_enrichment(fen, row, analysis, better_sans, language='zh'):
    """Bounded rule-certificate & material-ledger enrichment via tactical_verification.

    Never trusts raw engine mate claims without replay verification; degrades to empty
    extras whenever proof budgets expire or inputs are incomplete.
    """
    empty = {'extra_why': '', 'extra_fix': '', 'better_override': None,
             'assert_mate': False, 'accepted_moves': []}
    if not fen or not better_sans:
        return empty
    try:
        from tactical_verification import (MateProver, ProofBudget, certificate_line,
                                           check_certificate, defense_audit, material_trace)
        board = chess.Board(fen)
        first_move = board.parse_san(better_sans[0])
    except Exception:
        return empty

    text = bank(language)
    sep = ' ' if language == 'en' else ''
    before = row.get('before_refined') or row.get('before') or {}
    after = row.get('after_refined') or row.get('after') or {}
    pov = (analysis or {}).get('score_pov')
    _, mate0 = user_pov_score(before, True, pov)
    _, mate1 = user_pov_score(after, False, pov)
    positive = row.get('classification') in ('best', 'excellent', 'good', 'book')

    extra_why_parts = []
    extra_fix_parts = []
    better_override = None
    assert_mate = False
    accepted_moves = []

    # 1. Bounded AND/OR forced-mate proof for short mates (up to 3 full moves = 5 plies after first move).
    if mate0 is not None and 1 <= mate0 <= 3:
        child = board.copy()
        child.push(first_move)
        if child.is_checkmate():
            better_override = [board.san(first_move)]
            assert_mate = True
            if not positive:
                extra_fix_parts.append(text['proof_mate'].format(move=better_override[0], plies=1))
        else:
            horizon = min(5, max(1, 2 * int(mate0) - 1))
            prover = MateProver(ProofBudget(max_nodes=8_000, seconds=0.5))
            cert = prover.solve(child, board.turn, horizon)
            if cert.get('value') is True and check_certificate(child, board.turn, horizon, cert):
                rep_ucis = certificate_line(cert)
                walk = board.copy()
                line_sans = [walk.san(first_move)]
                walk.push(first_move)
                ok = True
                for u in rep_ucis:
                    mv = chess.Move.from_uci(u)
                    if mv not in walk.legal_moves:
                        ok = False
                        break
                    line_sans.append(walk.san(mv))
                    walk.push(mv)
                if ok and walk.is_checkmate():
                    better_override = line_sans
                    assert_mate = True
                    if not positive:
                        extra_fix_parts.append(
                            text['proof_mate'].format(move=line_sans[0], plies=len(line_sans)))

    # 2. All-legal-root-moves defense audit when the played move allowed a short mate.
    if not positive and mate1 is not None and -3 <= mate1 <= -1 and (mate0 is None or mate0 <= 0):
        try:
            audit = defense_audit(board.copy(), horizon=3, budget=ProofBudget(max_nodes=10_000, seconds=0.6))
            if audit.get('status') == 'complete':
                if audit.get('uniqueMove') == first_move.uci():
                    extra_why_parts.append(text['proof_unique'].format(
                        total=len(audit.get('rows') or []), move=better_sans[0], horizon=3))
        except Exception:
            pass

    # 3. Material & sacrifice ledger over the demonstrated line.
    active_sans = better_override or list(better_sans)
    if len(active_sans) >= 2:
        try:
            walk = board.copy()
            ucis = []
            for s in active_sans:
                mv = walk.parse_san(s)
                ucis.append(mv.uci())
                walk.push(mv)
            ledger = material_trace(board, ucis)
            own_sac = any(c['own'] and c['value'] >= 3 for c in ledger['captures'])
            if own_sac and ledger['minimum'] <= -2:
                sac_pts = abs(int(ledger['minimum']))
                actor_name = 'white' if board.turn == chess.WHITE else 'black'
                if assert_mate or ledger.get('winner') == actor_name:
                    extra_fix_parts.append(text['proof_sac_mate'].format(sac=sac_pts))
                elif not ledger.get('exchangeOpen') and ledger['final'] >= 0:
                    extra_fix_parts.append(
                        text['proof_sac_recover'].format(sac=sac_pts, net=int(ledger['final'])))
        except Exception:
            pass

    return {
        'extra_why': sep.join(extra_why_parts),
        'extra_fix': sep.join(extra_fix_parts),
        'better_override': better_override,
        'assert_mate': assert_mate,
        'accepted_moves': accepted_moves,
    }
