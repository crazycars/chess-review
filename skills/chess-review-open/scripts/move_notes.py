# SPDX-License-Identifier: GPL-3.0
"""Deterministic per-move replay notes (fact sentence + optional engine quality tag).

Does not call an LLM. Does not emit pawn-unit scores or rank_score numbers.
Keys are post-move state indices (1…N), matching review-template movelist buttons.
"""
from chess_common import chess
from classify import classify_cpl, label_for, quality_tail
from explain import cost_tail

_PIECE_ZH = {
    chess.KING: '王', chess.QUEEN: '后', chess.ROOK: '车',
    chess.BISHOP: '象', chess.KNIGHT: '马', chess.PAWN: '兵',
}
_PIECE_EN = {
    chess.KING: 'king', chess.QUEEN: 'queen', chess.ROOK: 'rook',
    chess.BISHOP: 'bishop', chess.KNIGHT: 'knight', chess.PAWN: 'pawn',
}
_PIECE_JA = {
    chess.KING: 'キング', chess.QUEEN: 'クイーン', chess.ROOK: 'ルーク',
    chess.BISHOP: 'ビショップ', chess.KNIGHT: 'ナイト', chess.PAWN: 'ポーン',
}


def build_move_notes(boards, moves, lessons, user_color, analysis=None, language='zh'):
    """Return {str(ply): {text, kind}} for every completed move.

    boards: list of Board, length len(moves)+1
    lessons: list of lesson dicts with at least ply, summary, tag, optional positive
    user_color: 'white' or 'black'
    analysis: optional dict from analyze_game.py (rows, refined_plies)
    """
    user_is_white = user_color == 'white'
    loss_by_ply = {}
    for row in (analysis or {}).get('rows') or []:
        ply = row.get('ply')
        if ply is None:
            continue
        if row.get('loss_rank_refined') is not None:
            loss_by_ply[ply] = row['loss_rank_refined']
        else:
            loss_by_ply[ply] = row.get('loss_rank', 0)

    lesson_by_after = {}
    for lesson in lessons:
        ply = lesson.get('ply')
        if isinstance(ply, int) and 0 <= ply < len(moves):
            lesson_by_after[ply + 1] = lesson

    notes = {}
    for i, move in enumerate(moves):
        after_ply = i + 1
        before = boards[i]
        after = boards[i + 1]
        is_user = before.turn == user_is_white
        san = before.san(move)

        lesson = lesson_by_after.get(after_ply)
        if lesson is not None:
            tag = (lesson.get('tag') or '').strip()
            summary = (lesson.get('summary') or '').strip()
            text = ('%s · %s' % (tag, summary)) if tag else summary
            kind = 'positive' if lesson.get('positive') else 'critical'
            notes[str(after_ply)] = {'text': text, 'kind': kind}
            continue

        fact, kind = _fact_sentence(before, after, move, san, language)
        classification = None
        cpl = None
        if is_user and analysis is not None:
            row = None
            for r in (analysis.get('rows') or []):
                if r.get('ply') == i:
                    row = r
                    break
            if row and row.get('classification'):
                classification = row['classification']
                cpl = row.get('cpl')
            else:
                loss = loss_by_ply.get(i, 0) or 0
                classification = classify_cpl(loss)
                cpl = min(int(loss or 0), 1000)
            quality, qkind = quality_tail(classification, language)
            if quality:
                fact = fact + quality
                # Attach the material cost of the slip in human units.
                if qkind in ('inaccuracy', 'mistake', 'blunder', 'miss') and cpl:
                    tail = cost_tail(int(cpl), language)
                    if tail:
                        end = '.' if language == 'en' else '。'
                        fact = fact.rstrip('。.') + tail + end
            if qkind in ('inaccuracy', 'mistake', 'blunder', 'miss'):
                kind = 'slip'
            elif qkind in ('best', 'excellent', 'good', 'book'):
                kind = kind if kind in ('check', 'capture') else 'quiet'
        note = {'text': fact, 'kind': kind}
        if classification:
            note['classification'] = classification
            note['classification_label'] = label_for(classification, language)
        if cpl is not None:
            note['cpl'] = cpl
        notes[str(after_ply)] = note
    return notes


def _side_name(board, language):
    white = board.turn  # before the move: side about to move
    if language == 'en':
        return 'White' if white else 'Black'
    if language == 'ja':
        return '白' if white else '黒'
    return '白方' if white else '黑方'


def _piece_name(piece_type, language):
    table = {'zh': _PIECE_ZH, 'en': _PIECE_EN, 'ja': _PIECE_JA}.get(language, _PIECE_ZH)
    return table.get(piece_type, '?')


def _fact_sentence(before, after, move, san, language):
    side = _side_name(before, language)
    piece = before.piece_at(move.from_square)
    piece_type = piece.piece_type if piece else chess.PAWN
    pname = _piece_name(piece_type, language)
    to_sq = chess.square_name(move.to_square)

    if before.is_kingside_castling(move):
        kind = 'quiet'
        if language == 'en':
            text = '%s castles kingside.' % side
        elif language == 'ja':
            text = '%sがショートキャッスル。' % side
        else:
            text = '%s短易位。' % side
    elif before.is_queenside_castling(move):
        kind = 'quiet'
        if language == 'en':
            text = '%s castles queenside.' % side
        elif language == 'ja':
            text = '%sがロングキャッスル。' % side
        else:
            text = '%s长易位。' % side
    else:
        is_capture = before.is_capture(move)
        promo = move.promotion
        if language == 'en':
            if promo:
                promo_name = _piece_name(promo, language)
                if is_capture:
                    text = '%s %s captures on %s and promotes to %s.' % (side, pname, to_sq, promo_name)
                else:
                    text = '%s %s moves to %s and promotes to %s.' % (side, pname, to_sq, promo_name)
            elif is_capture:
                text = '%s %s captures on %s.' % (side, pname, to_sq)
            else:
                text = '%s %s moves to %s.' % (side, pname, to_sq)
        elif language == 'ja':
            if promo:
                promo_name = _piece_name(promo, language)
                if is_capture:
                    text = '%sの%sが%sで駒を取り、%sに成る。' % (side, pname, to_sq, promo_name)
                else:
                    text = '%sの%sが%sへ行き、%sに成る。' % (side, pname, to_sq, promo_name)
            elif is_capture:
                text = '%sの%sが%sの駒を取る。' % (side, pname, to_sq)
            else:
                text = '%sの%sが%sへ。' % (side, pname, to_sq)
        else:
            if promo:
                promo_name = _piece_name(promo, language)
                if is_capture:
                    text = '%s%s吃到 %s 并升变为%s。' % (side, pname, to_sq, promo_name)
                else:
                    text = '%s%s走到 %s 并升变为%s。' % (side, pname, to_sq, promo_name)
            elif is_capture:
                text = '%s%s吃到 %s。' % (side, pname, to_sq)
            else:
                text = '%s%s走到 %s。' % (side, pname, to_sq)
        kind = 'capture' if is_capture else 'quiet'

    if after.is_checkmate():
        kind = 'check'
        if language == 'en':
            text += ' Checkmate.'
        elif language == 'ja':
            text += ' チェックメイト。'
        else:
            text += ' 将死。'
    elif after.is_check():
        kind = 'check'
        if language == 'en':
            text += ' Check.'
        elif language == 'ja':
            text += ' チェック。'
        else:
            text += ' 将军。'
    return text, kind

