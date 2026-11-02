# SPDX-License-Identifier: GPL-3.0
"""Resolve Opening / ECO from PGN headers or a small embedded book."""
import json
from pathlib import Path

_ECO_CACHE = None


def _load_eco():
    global _ECO_CACHE
    if _ECO_CACHE is not None:
        return _ECO_CACHE
    here = Path(__file__).resolve().parent
    candidates = [
        here / 'eco.json',
        here.parent / 'assets' / 'eco.json',
    ]
    for path in candidates:
        if path.is_file():
            _ECO_CACHE = json.loads(path.read_text(encoding='utf-8'))
            return _ECO_CACHE
    _ECO_CACHE = {'by_uci': {}}
    return _ECO_CACHE


def from_headers(headers):
    """headers: mapping with optional Opening, ECO."""
    opening = (headers.get('Opening') or '').strip()
    eco = (headers.get('ECO') or '').strip()
    if opening or eco:
        return {'opening': opening or None, 'eco': eco or None, 'source': 'pgn'}
    return None


def lookup_uci_prefix(uci_moves, max_plies=16):
    """uci_moves: list of UCI strings in order. Match longest prefix in eco.json."""
    book = _load_eco().get('by_uci') or {}
    best = None
    key = []
    for i, uci in enumerate(uci_moves[:max_plies]):
        key.append(uci)
        joined = ' '.join(key)
        hit = book.get(joined)
        if hit:
            best = {'opening': hit.get('name'), 'eco': hit.get('eco'), 'source': 'book', 'plies': i + 1}
    return best


def resolve(headers, uci_moves=None):
    hit = from_headers(headers or {})
    if hit:
        return hit
    if uci_moves:
        return lookup_uci_prefix(uci_moves) or {'opening': None, 'eco': None, 'source': 'none'}
    return {'opening': None, 'eco': None, 'source': 'none'}
