"""Unit tests for the deterministic explanation layer (explain.py)."""
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SCRIPTS = ROOT / 'skills/chess-review-open/scripts'
sys.path[:0] = [str(SCRIPTS)]

from chess_common import chess  # noqa: E402
from explain import (cost_tail, detect_reason, hanging_pieces, lesson_text,  # noqa: E402
                     opening_sentence, phase_sentence, uci_prefix_from_states,
                     user_pov_score, win_pct)


class ScoreHelpers(unittest.TestCase):
    def test_win_pct_monotonic_and_bounded(self):
        self.assertEqual(win_pct(0, None), 50)
        self.assertIsNone(win_pct(None, None))
        self.assertEqual(win_pct(None, 3), 98)
        self.assertEqual(win_pct(None, -3), 2)
        self.assertLess(win_pct(-300, None), win_pct(0, None))
        self.assertLess(win_pct(0, None), win_pct(300, None))
        self.assertGreaterEqual(win_pct(5000, None), 98)

    def test_user_pov_score_side_to_move_flip(self):
        # Opponent-to-move scores are stored from the opponent's side.
        self.assertEqual(user_pov_score({'cp': -40}, False, 'side_to_move'), (40, None))
        self.assertEqual(user_pov_score({'mate': 3}, False, 'side_to_move'), (None, -3))
        self.assertEqual(user_pov_score({'cp': 40}, True, 'side_to_move'), (40, None))
        self.assertEqual(user_pov_score({'cp': 40}, False, 'player'), (40, None))

    def test_user_pov_score_mate_zero_normalized(self):
        # "mate 0" = the side to move is checkmated now.
        self.assertEqual(user_pov_score({'mate': 0}, False, 'side_to_move')[1], 999)
        self.assertEqual(user_pov_score({'mate': 0}, True, 'side_to_move')[1], -999)
        # Player POV: Mate(0) loses its sign; rank_score disambiguates.
        self.assertEqual(user_pov_score({'mate': 0, 'rank_score': 100000}, True, 'player')[1], 999)
        self.assertEqual(user_pov_score({'mate': 0, 'rank_score': -100000}, True, 'player')[1], -999)
        self.assertEqual(win_pct(None, 999), 98)
        self.assertEqual(win_pct(None, -999), 2)


class BoardFeatures(unittest.TestCase):
    def test_hanging_piece_detected(self):
        board = chess.Board('4k3/8/4b3/8/2N2N2/8/8/4K3 w - - 0 1')
        # Bishop e6 is attacked by Nf4; white's Nc4 is attacked by Be6.
        self.assertEqual(hanging_pieces(board, chess.BLACK), [(chess.BISHOP, 'e6')])
        self.assertEqual(hanging_pieces(board, chess.WHITE), [(chess.KNIGHT, 'c4')])

    def test_pawn_excluded_from_hanging(self):
        board = chess.Board('4k3/8/8/8/8/2r5/3P4/4K3 w - - 0 1')
        self.assertEqual(hanging_pieces(board, chess.WHITE), [])

    def test_reason_lost_piece_via_engine_reply(self):
        # White to move; after any quiet move Black's queen wins the d2 pawn.
        fen = '4k3/8/8/8/8/2q5/3P4/4K3 w - - 0 1'
        board = chess.Board(fen)
        row = {'move': 'Kf1', 'is_user': True,
               'before': {'cp': 30}, 'after': {'cp': -300, 'pv': ['Qxd2']},
               'loss_rank': 300}
        reason, detail = detect_reason(board, chess.WHITE, 'Kf1', row, {'score_pov': 'side_to_move'})
        self.assertEqual(reason, 'lost_piece')
        self.assertEqual(detail['piece'], chess.PAWN)
        self.assertEqual(detail['sq'], 'd2')

    def test_reason_missed_mate(self):
        fen = '6k1/5ppp/8/8/8/8/8/R6K w - - 0 1'  # Ra8# available
        board = chess.Board(fen)
        row = {'move': 'Ra2', 'is_user': True,
               'before': {'mate': 1}, 'after': {'cp': 900},
               'loss_rank': 900}
        reason, detail = detect_reason(board, chess.WHITE, 'Ra2', row, {'score_pov': 'side_to_move'})
        self.assertEqual(reason, 'missed_mate')
        self.assertEqual(detail['n'], 1)

    def test_reason_allowed_mate(self):
        fen = '6k1/5ppp/8/8/8/8/8/R6K w - - 0 1'
        board = chess.Board(fen)
        row = {'move': 'Ra2', 'is_user': True,
               'before': {'cp': 30}, 'after': {'mate': 3},
               'loss_rank': 900}
        reason, detail = detect_reason(board, chess.WHITE, 'Ra2', row, {'score_pov': 'side_to_move'})
        self.assertEqual(reason, 'allowed_mate')
        self.assertEqual(detail['n'], 3)

    def test_reason_hanging(self):
        # White knight on f5 attacked by the d5 rook, defended by nothing.
        fen = '4k3/5p2/8/3r1N2/8/8/6P1/4K3 w - - 0 1'
        board = chess.Board(fen)
        row = {'move': 'Ke2', 'is_user': True,
               'before': {'cp': 0}, 'after': {'cp': -200, 'pv': ['Rxf5']},
               'loss_rank': 200}
        # Rxf5 is a capture - engine evidence wins over hanging heuristic.
        reason, detail = detect_reason(board, chess.WHITE, 'Ke2', row, {'score_pov': 'side_to_move'})
        self.assertEqual(reason, 'lost_piece')
        self.assertEqual(detail['sq'], 'f5')
        # Without any engine PV, the same position must degrade to hanging.
        row2 = {'move': 'Ke2', 'is_user': True,
                'before': {'cp': 0}, 'after': {'cp': -200}, 'loss_rank': 200}
        board = chess.Board(fen)
        reason2, detail2 = detect_reason(board, chess.WHITE, 'Ke2', row2, {'score_pov': 'side_to_move'})
        self.assertEqual(reason2, 'hanging')
        self.assertEqual(detail2['piece'], chess.KNIGHT)
        self.assertEqual(detail2['sq'], 'f5')


class SentenceBuilders(unittest.TestCase):
    def _row(self, **overrides):
        row = {'ply': 5, 'move': 'Kf1', 'is_user': True,
               'before': {'cp': 30}, 'after': {'cp': -300, 'pv': ['Qxd2']},
               'loss_rank': 300, 'cpl': 300, 'classification': 'blunder'}
        row.update(overrides)
        return row

    def test_lesson_text_blunder_full(self):
        fen = '4k3/8/8/8/8/2q5/3P4/4K3 w - - 0 1'
        out = lesson_text(fen, self._row(), {'score_pov': 'side_to_move'}, 'white', 'zh', 'Kf1')
        self.assertIn('胜率', out['summary'])
        self.assertIn('%', out['summary'])
        self.assertIn('d2', out['why'])
        self.assertIn('兵', out['why'])
        self.assertTrue(out['habit'])
        self.assertNotIn('{', ''.join(out.values()))
        self.assertNotIn('%s', ''.join(out.values()))

    def test_lesson_text_degrades_without_fen(self):
        out = lesson_text(None, self._row(), {'score_pov': 'side_to_move'}, 'white', 'en', 'Kf1')
        self.assertTrue(out['summary'])
        self.assertIn('Kf1', out['summary'])
        self.assertIn('Better was Kf1', out['fix'])

    def test_lesson_text_positive(self):
        row = self._row(classification='best', move='Qxd2',
                        before={'cp': 30, 'pv': ['Qxd2']}, after={'cp': 60}, cpl=5)
        fen = '4k3/8/8/8/8/2q5/3P4/4K3 w - - 0 1'
        out = lesson_text(fen, row, {'score_pov': 'side_to_move'}, 'white', 'zh', 'Qxd2')
        self.assertIn('好棋', out['why'])
        self.assertIn('第一候选', out['fix'])

    def test_lesson_text_strips_move_number_prefix(self):
        # analyze_game stores '2. Qh5' style labels; parsing must still work.
        fen = '4k3/8/8/8/8/2q5/3P4/4K3 w - - 0 1'
        row = self._row(move='1. Kf1')
        out = lesson_text(fen, row, {'score_pov': 'side_to_move'}, 'white', 'zh', 'Kf1')
        self.assertIn('d2', out['why'])
        self.assertIn('兵', out['why'])

    def test_lesson_text_checkmate_final_move(self):
        # The game-ending mate must read as winning, not as 2%.
        row = self._row(classification='best', move='4. Qxf7#',
                        before={'mate': 1}, after={'mate': 0}, cpl=0)
        fen = 'r1bqkb1r/pppp1Qpp/2n2n2/4p3/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 0 4'
        out = lesson_text(fen, row, {'score_pov': 'side_to_move'}, 'white', 'zh', 'Qxf7#')
        self.assertIn('98%', out['summary'])
        self.assertIn('→ 98%', out['summary'])

    def test_lesson_text_all_languages(self):
        fen = '4k3/8/8/8/8/2q5/3P4/4K3 w - - 0 1'
        for language in ('zh', 'en', 'ja'):
            out = lesson_text(fen, self._row(), {'score_pov': 'side_to_move'}, 'white', language, 'Kf1')
            for key in ('summary', 'why', 'fix', 'habit'):
                self.assertTrue(out[key], (language, key))
                self.assertNotIn('{', out[key])

    def test_cost_tail_thresholds(self):
        self.assertIn('兵', cost_tail(90, 'zh'))
        self.assertIn('轻子', cost_tail(250, 'zh'))
        self.assertIn('车', cost_tail(500, 'zh'))
        self.assertIn('后', cost_tail(900, 'zh'))
        self.assertEqual(cost_tail(50, 'zh'), '')
        self.assertEqual(cost_tail(200, 'en'), ' (roughly a minor piece)')


class OverviewLines(unittest.TestCase):
    def test_opening_sentence_from_headers(self):
        line = opening_sentence({'Opening': 'Sicilian Defense'}, [], 'zh')
        self.assertIn('Sicilian Defense', line)

    def test_opening_sentence_from_book(self):
        line = opening_sentence({}, ['e2e4', 'e7e5', 'g1f3'], 'zh')
        self.assertIn("King's Knight Opening", line)
        self.assertIn('离开理论', line)

    def test_opening_sentence_unknown(self):
        self.assertEqual(opening_sentence({}, ['a2a3'], 'zh'), '')

    def test_uci_prefix_from_states(self):
        states = [{'fen': 'x', 'from': '', 'to': ''},
                  {'fen': 'x', 'from': 'e2', 'to': 'e4'},
                  {'fen': 'x', 'from': 'e7', 'to': 'e5'}]
        self.assertEqual(uci_prefix_from_states(states), ['e2e4', 'e7e5'])

    def test_phase_sentence(self):
        rows = []
        for ply, cls, cpl in [(2, 'best', 8), (5, 'book', 0), (30, 'blunder', 500),
                              (31, 'good', 30), (90, 'mistake', 220)]:
            rows.append({'ply': ply, 'is_user': True, 'classification': cls, 'cpl': cpl})
        line = phase_sentence({'rows': rows}, 'zh')
        self.assertIn('开局', line)
        self.assertIn('中局', line)
        self.assertIn('残局', line)
        self.assertIn('明显失误', line)

    def test_all_eco_entries_are_legal_moves(self):
        import json
        book = json.loads((SCRIPTS / 'eco.json').read_text(encoding='utf-8'))['by_uci']
        self.assertGreater(len(book), 100)
        for seq, meta in book.items():
            board = chess.Board()
            for uci in seq.split():
                mv = chess.Move.from_uci(uci)
                self.assertIn(mv, board.legal_moves, f'Illegal UCI {uci} in {seq} ({meta})')
                board.push(mv)

    def test_tactical_enrichment_proves_mate_and_unique_defense(self):
        from explain import tactical_enrichment
        # Back-rank mate in 1 missed by Ra2
        fen = '6k1/5ppp/8/8/8/8/8/R6K w - - 0 1'
        row = {'move': 'Ra2', 'is_user': True, 'classification': 'miss',
               'before': {'mate': 1}, 'after': {'cp': 500}}
        res = tactical_enrichment(fen, row, {'score_pov': 'side_to_move'}, ['Ra8#'], 'zh')
        self.assertTrue(res['assert_mate'])
        self.assertIn('规则证明', res['extra_fix'])
        res_en = tactical_enrichment(fen, row, {'score_pov': 'side_to_move'}, ['Ra8#'], 'en')
        self.assertIn('[Verified proof]', res_en['extra_fix'])

    def test_phase_sentence_empty(self):
        self.assertEqual(phase_sentence({'rows': []}, 'zh'), '')


if __name__ == '__main__':
    unittest.main()
