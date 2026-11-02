# SPDX-License-Identifier: GPL-3.0
"""Deterministic move classification and accuracy from engine loss_rank.

Not bit-identical to Chess.com / Lichess. Documented thresholds for product UI.
Never display raw rank_score as pawns 鈥?use cpl (centipawn loss) capped for display.
"""

# Centipawn-like loss thresholds (same units as analyze_game loss_rank).
_BEST = 10
_EXCELLENT = 25
_GOOD = 50
_INACCURACY = 100
_MISTAKE = 200
# else Blunder

CLASS_ORDER = (
    'best', 'excellent', 'good', 'book', 'inaccuracy', 'mistake', 'blunder', 'miss',
)

_LABELS = {
    'zh': {
        'best': '最佳', 'excellent': '出色', 'good': '好棋', 'book': '理论',
        'inaccuracy': '不精确', 'mistake': '失误', 'blunder': '漏着', 'miss': '错过',
    },
    'en': {
        'best': 'Best', 'excellent': 'Excellent', 'good': 'Good', 'book': 'Book',
        'inaccuracy': 'Inaccuracy', 'mistake': 'Mistake', 'blunder': 'Blunder', 'miss': 'Miss',
    },
    'ja': {
        'best': '最善', 'excellent': '素晴らしい', 'good': '良い手', 'book': '定跡',
        'inaccuracy': 'やや甘い', 'mistake': 'ミス', 'blunder': '大悪手', 'miss': '見逃し',
    },
}


def classify_cpl(cpl, is_book=False):
    """Return classification id for a non-negative centipawn loss."""
    if is_book:
        return 'book'
    loss = max(0, int(cpl or 0))
    if loss <= _BEST:
        return 'best'
    if loss <= _EXCELLENT:
        return 'excellent'
    if loss <= _GOOD:
        return 'good'
    if loss <= _INACCURACY:
        return 'inaccuracy'
    if loss <= _MISTAKE:
        return 'mistake'
    return 'blunder'


def label_for(classification, language='zh'):
    table = _LABELS.get(language) or _LABELS['zh']
    return table.get(classification, classification)


def effective_loss(row):
    if row.get('loss_rank_refined') is not None:
        return max(0, int(row['loss_rank_refined']))
    return max(0, int(row.get('loss_rank') or 0))


def annotate_rows(analysis, book_plies=None):
    """Mutate analysis['rows'] with cpl + classification; set analysis['accuracy'] + counts.

    book_plies: optional set of ply indices treated as opening book.
    Returns the accuracy float 0鈥?00 (user moves only) or None if no user moves.
    """
    book = set(book_plies or [])
    rows = analysis.get('rows') or []
    counts = {k: 0 for k in CLASS_ORDER}
    user_cpls = []
    for row in rows:
        if not row.get('is_user'):
            row['cpl'] = None
            row['classification'] = None
            continue
        cpl = effective_loss(row)
        # Cap display cpl so mate sentinels do not explode UI.
        display_cpl = min(cpl, 1000)
        cls = classify_cpl(display_cpl, is_book=row.get('ply') in book)
        # Miss: large loss while a mate-in-N was available for the user (before eval mate > 0).
        before = row.get('before_refined') or row.get('before') or {}
        after = row.get('after_refined') or row.get('after') or {}
        # Android uses side-to-move POV; desktop analysis uses player POV.
        after_mate = after.get('mate')
        stm = analysis.get('score_pov') == 'side_to_move'
        kept_mate = after_mate is not None and (after_mate <= 0 if stm else after_mate >= 0)
        if before.get('mate') and before['mate'] > 0 and not kept_mate:
            if display_cpl >= _MISTAKE:
                cls = 'miss'
        row['cpl'] = display_cpl
        row['classification'] = cls
        counts[cls] = counts.get(cls, 0) + 1
        user_cpls.append(display_cpl)

    accuracy = accuracy_from_cpls(user_cpls) if user_cpls else None
    analysis['classification_counts'] = counts
    analysis['accuracy'] = accuracy
    return accuracy


def accuracy_from_cpls(cpls):
    """Weighted accuracy inspired by ACL-style curves; not Chess.com-identical.

    Each move maps cpl 鈫?win-prob-like score in [0, 1], then average * 100.
    """
    if not cpls:
        return None
    scores = []
    for cpl in cpls:
        # Smooth decay: 0 cpl 鈫?1.0, 50 鈫?~0.9, 100 鈫?~0.75, 300 鈫?~0.35, 1000 鈫?~0.05
        x = max(0, min(1000, int(cpl)))
        score = 1.0 / (1.0 + (x / 90.0) ** 1.35)
        scores.append(score)
    return round(100.0 * sum(scores) / len(scores), 1)


def quality_tail(classification, language='zh'):
    """Short suffix for move notes (no numeric eval)."""
    lab = label_for(classification, language)
    if language == 'en':
        return ' %s.' % lab, classification
    if language == 'ja':
        return ' %s。' % lab, classification
    return ' %s。' % lab, classification
