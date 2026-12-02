# SPDX-License-Identifier: GPL-3.0
"""Build a verified engine-only review when cloud coaching is unavailable."""
import json
from pathlib import Path

from classify import annotate_rows, effective_loss, label_for
from explain import (lesson_text, opening_sentence, phase_sentence,
                     tactical_enrichment, uci_prefix_from_states)

_TEXT = {
    'zh': {
        'title': '复盘 %s', 'summary': '对照引擎主变化，比较这一手的选择。',
        'why': '比较实战与引擎建议中的威胁、吃子和防守。',
        'fix': '从 %s 开始，逐步查看已验证的引擎变化。',
        'habit': '落子前检查对方的将军、吃子和直接威胁。',
        'hint': '先观察双方的威胁，再选择候选着法。',
        'intro': '本页为引擎离线复盘（无 AI 讲解），优先展示值得比较的局面。',
        'ending': '终局结果以棋谱记录为准。',
        'provenance': '根据 Stockfish 分析生成，未使用云端 AI 讲解。',
        'date_note': '归档日期为设备上生成本页的日期。',
        'overview': '准确率 %s%%（启发式指标，非 Chess.com 同款）。',
        'strengths': '保留有效的走法，并比较其他候选着法。',
        'training_title': '练习关键局面',
        'training_text': '先自己尝试，再查看引擎建议的第一手。',
        'notes_prompt': '这一盘最值得记住的经验是什么？',
        'review_guide': '先看关键复盘并试走，再进行整盘回放。',
    },
    'en': {
        'title': 'Review %s', 'summary': 'Compare your move with the engine continuation.',
        'why': 'Compare threats, captures and defensive moves in both lines.',
        'fix': 'Explore the verified engine line starting with %s.',
        'habit': 'Check the opponent’s checks, captures and direct threats before moving.',
        'hint': 'Look at both sides’ threats before choosing candidate moves.',
        'intro': 'Engine-only review (no AI coach), focusing on positions worth comparing.',
        'ending': 'Result taken from the PGN record.',
        'provenance': 'Generated from Stockfish analysis without cloud AI coaching.',
        'date_note': 'Archive date is when this page was built on-device.',
        'overview': 'Accuracy %s%% (heuristic; not the Chess.com metric).',
        'strengths': 'Keep effective moves and compare other candidates.',
        'training_title': 'Practice a key moment',
        'training_text': 'Try it yourself before revealing the engine’s first move.',
        'notes_prompt': 'What is the most useful lesson from this game?',
        'review_guide': 'Try the key moments, then replay the full game.',
    },
    'ja': {
        'title': '%s を復習', 'summary': '実戦の手とエンジンの手順を比較します。',
        'why': '両方の手順で脅威、駒取り、防御を比較してください。',
        'fix': '%s から始まる検証済みの手順を確認してください。',
        'habit': '指す前に相手の王手、駒取り、直接の脅威を確認しましょう。',
        'hint': '双方の脅威を確認してから候補手を選びましょう。',
        'intro': 'エンジンのみのレビューです。AIコーチは使用していません。',
        'ending': '結果は棋譜の記録に基づきます。',
        'provenance': 'Stockfishの分析から生成。クラウドAIは使用していません。',
        'date_note': '保存日は端末でこのページを生成した日です。',
        'overview': '精度 %s%%（推定値。Chess.comとは異なる指標）。',
        'strengths': '有効な手を残し、他の候補手と比較しましょう。',
        'training_title': '重要な局面を練習',
        'training_text': 'エンジンの手を見る前に自分で試してください。',
        'notes_prompt': 'この対局から何を学びましたか？',
        'review_guide': '重要な局面を練習してから対局全体を再生してください。',
    },
}


def _pv_sans(row, fen=None):
    before = row.get('before_refined') or row.get('before') or {}
    sans = before.get('pv') or []
    if not fen:
        return list(sans)[:4]
    from chess_common import chess
    board = chess.Board(fen)
    result = []
    for move_text in (sans or before.get('pv_uci') or [])[:4]:
        try:
            move = board.parse_san(move_text) if sans else chess.Move.from_uci(move_text)
            if move not in board.legal_moves:
                break
            result.append(board.san(move))
            board.push(move)
        except ValueError:
            break
    return result


def build_fallback_review(analysis, user_color, archive_date, timezone='UTC',
                          language='zh', max_lessons=6, positions=None):
    if analysis.get('accuracy') is None:
        annotate_rows(analysis)
    text = _TEXT.get(language, _TEXT['en'])
    states = (positions or {}).get('states') or []
    rows = [r for r in (analysis.get('rows') or []) if r.get('is_user')]
    lessons = []
    for row in sorted(rows, key=effective_loss, reverse=True):
        if len(lessons) >= max_lessons:
            break
        ply = row['ply']
        fen = states[ply]['fen'] if 0 <= ply < len(states) else None
        better = _pv_sans(row, fen)
        if not better:
            continue
        cls = row.get('classification') or 'good'
        # Deterministic explanations (win% swing, reason, better-move rationale);
        # any missing engine data falls back to the generic texts below.
        explained = lesson_text(fen, row, analysis, user_color, language, better[0])
        tactical = tactical_enrichment(fen, row, analysis, better, language)
        sep = ' ' if language == 'en' else ''
        why_text = explained['why'] or text['why']
        if tactical['extra_why']:
            why_text = why_text + sep + tactical['extra_why']
        fix_text = explained['fix'] or (text['fix'] % better[0])
        if tactical['extra_fix']:
            fix_text = fix_text + sep + tactical['extra_fix']
        lessons.append({
            'ply': ply, 'tag': label_for(cls, language),
            'title': text['title'] % row.get('move', ''),
            'summary': explained['summary'] or text['summary'],
            'why': why_text,
            'fix': fix_text,
            'habit': explained['habit'] or text['habit'],
            'hint': text['hint'], 'actual_plies': 2,
            'better': tactical['better_override'] or better,
            'positive': cls in ('best', 'excellent', 'good', 'book'),
            'assert_mate': bool(tactical['assert_mate']),
            'accepted_moves': tactical['accepted_moves'],
        })
    if not lessons:
        raise ValueError('Cannot build fallback review: no legal engine PV on user moves')
    accuracy = analysis.get('accuracy')
    overview = [text['overview'] % (accuracy if accuracy is not None else '—')]
    opening_line = opening_sentence(
        analysis.get('headers'), uci_prefix_from_states(states), language)
    if opening_line:
        overview.append(opening_line)
    phase_line = phase_sentence(analysis, language)
    if phase_line:
        overview.append(phase_line)
    return {
        'language': language, 'archive_date': archive_date, 'timezone': timezone,
        'user_color': user_color, 'intro': text['intro'],
        'overview': overview,
        'strengths': [text['strengths']],
        'training': [{'title': text['training_title'], 'text': text['training_text']}],
        'notes_prompt': text['notes_prompt'], 'review_guide': text['review_guide'],
        'ending': text['ending'], 'provenance': text['provenance'],
        'date_note': text['date_note'], 'lessons': lessons, 'coaching_mode': 'fallback',
    }


def write_fallback(analysis_path, out_path, user_color, archive_date,
                   timezone='UTC', language='zh', positions_path=None):
    analysis = json.loads(Path(analysis_path).read_text(encoding='utf-8'))
    positions = json.loads(Path(positions_path).read_text(encoding='utf-8')) if positions_path else None
    review = build_fallback_review(
        analysis, user_color, archive_date, timezone, language, positions=positions)
    Path(out_path).write_text(json.dumps(review, ensure_ascii=False, indent=2), encoding='utf-8')
    return review
