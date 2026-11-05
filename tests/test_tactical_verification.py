"""Proofs must survive independent replay; scores never substitute for proof."""
import copy
import json
from pathlib import Path
import sys
import tempfile
import threading
import time
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'skills/chess-review-open/scripts'))
import chess
from tactical_verification import (MateProver, ProofBudget, check_certificate, defense_audit,
                                   material_trace, sacrifice_explanation)
from teaching_corpus import load_corpus, case_board, variants, run_corpus, save_review
from local_review import Budget, EngineSession, refine_event
from bundled_engine import resolve_engine
from serve_review import Store

OPERA = '4kb1r/p2n1ppp/4q3/4p1B1/4P3/1Q6/PPP2PPP/2KR4 w k - 0 16'
UNIQUE = '8/8/8/8/8/2k5/8/K1q4R w - - 0 1'


def score(pv, wdl=(500, 500, 0), mate=None):
    return {'id': 'test-score', 'pv': pv.split(), 'bound': 'exact', 'wdl': list(wdl),
            'mate': mate, 'winningMate': mate is not None and mate > 0, 'cp': None if mate else 100}


class ProofTests(unittest.TestCase):
    def test_unique_requires_every_root_and_replay(self):
        board = chess.Board(UNIQUE)
        result = defense_audit(board, 1)
        self.assertEqual(result['uniqueMove'], 'h1c1')
        self.assertEqual(len(result['rows']), board.legal_moves.count())
        self.assertIn('1 个半回合', result['message'])
        for row in result['rows']:
            child = board.copy()
            child.push_uci(row['move'])
            self.assertTrue(check_certificate(child, chess.BLACK, 1, row['certificate']))

    def test_budget_exhaustion_never_means_safe_or_unique(self):
        result = defense_audit(chess.Board(UNIQUE), 3, ProofBudget(max_nodes=0))
        self.assertEqual(result['status'], 'partial')
        self.assertIsNone(result['uniqueMove'])
        self.assertTrue(all(r['status'] == 'unknown' for r in result['rows']))

    def test_multiple_defenses_and_lost_position(self):
        board = chess.Board('8/8/8/8/8/2k5/R2q4/K7 w - - 0 1')
        result = defense_audit(board, 3)
        self.assertIsNone(result['uniqueMove'])
        self.assertEqual(sum(r['status'] == 'survives_horizon' for r in result['rows']), 2)

    def test_certificate_tampering_and_missing_defense_rejected(self):
        board = chess.Board(OPERA)
        board.push_uci('b3b8')
        proof = MateProver().solve(board, chess.WHITE, 2)
        self.assertTrue(check_certificate(board, chess.WHITE, 2, proof))
        missing = copy.deepcopy(proof)
        missing['children'].pop(next(iter(missing['children'])))
        self.assertFalse(check_certificate(board, chess.WHITE, 2, missing))
        fake = {'value': True, 'reason': 'terminal', 'children': {}}
        self.assertFalse(check_certificate(board, chess.WHITE, 2, fake))

    def test_claimable_draw_for_defender_but_not_forced_on_attacker(self):
        board = chess.Board('7k/8/5KQ1/8/8/8/8/8 w - - 100 60')
        proof = MateProver().solve(board, chess.WHITE, 1)
        self.assertTrue(proof['value'])  # White may mate instead of claiming a draw.
        self.assertTrue(check_certificate(board, chess.WHITE, 1, proof))
        board.turn = chess.BLACK
        proof = MateProver().solve(board, chess.WHITE, 3)
        self.assertFalse(proof['value'])  # Black can claim instead of cooperating.


class SacrificeTests(unittest.TestCase):
    def test_opera_queen_is_not_hanging_piece_error(self):
        board = chess.Board(OPERA)
        winning = score('b3b8 d7b8 d1d8', (1000, 0, 0), mate=2)
        result = sacrifice_explanation(board, winning, winning, winning, winning)
        self.assertEqual(result['category'], 'proven_mating_sacrifice')
        self.assertEqual(result['ledger']['minimum'], -9)
        self.assertEqual(result['ledger']['terminal'], '1-0')

    def test_short_proof_timeout_downgrades_engine_mate(self):
        winning = score('b3b8 d7b8 d1d8', (1000, 0, 0), mate=2)
        result = sacrifice_explanation(chess.Board(OPERA), winning, winning, winning, winning, ProofBudget(max_nodes=0))
        self.assertEqual(result['category'], 'engine_supported_mating_sacrifice')
        self.assertNotEqual(result['scope'], 'bounded_mate_proof')

    def test_temporary_queen_investment_recovers_material(self):
        board = chess.Board('3r3k/p1q5/2N5/8/8/8/8/K2Q4 w - - 0 1')
        good = score('d1d8 c7d8 c6d8')
        result = sacrifice_explanation(board, good, good, good, good)
        self.assertEqual(result['category'], 'temporary_investment')
        self.assertEqual(result['ledger']['minimum'], -4)
        self.assertEqual(result['ledger']['final'], 5)

    def test_losing_queen_without_compensation(self):
        board = chess.Board('3r3k/8/8/8/8/8/8/K2Q4 w - - 0 1')
        bad = score('d1d4 d8d4', (0, 0, 1000))
        best = score('d1d8', (1000, 0, 0))
        result = sacrifice_explanation(board, bad, bad, best, best)
        self.assertEqual(result['category'], 'insufficient_compensation')

    def test_static_compensation_is_engine_supported_not_causal_proof(self):
        board = chess.Board('3r3k/3b4/8/8/8/8/8/K2R4 w - - 0 1')
        equivalent = score('d1d7 d8d7')
        result = sacrifice_explanation(board, equivalent, equivalent, equivalent, equivalent)
        self.assertEqual(result['category'], 'engine_supported_compensation')
        self.assertEqual(result['scope'], 'engine_and_branch')
        unstable = score('d1d7 d8d7', (0, 0, 1000))
        result = sacrifice_explanation(board, equivalent, unstable, equivalent, equivalent)
        self.assertEqual(result['category'], 'unresolved')


class CorpusTests(unittest.TestCase):
    def test_all_120_instances_and_source_groups(self):
        data = load_corpus()
        result = run_corpus(data)
        self.assertEqual(result['originalCases'], 34)
        self.assertEqual(result['sourceGroups'], 27)
        self.assertEqual(result['instances'], 120)
        self.assertEqual(result['passed'], 120, [r for r in result['results'] if r['status'] != 'passed'])
        self.assertEqual(result['humanVerified'], 0)
        self.assertGreaterEqual(sum(c['negative'] for c in data['cases']), len(data['cases']) / 3)

    def test_variants_never_cross_split_and_keep_repetition_history(self):
        data = load_corpus()
        for case in data['cases']:
            for variant in variants(case):
                self.assertEqual(variant['split'], case['split'])
                self.assertEqual(variant['sourceGroup'], case['sourceGroup'])
        repeated = next(c for c in data['cases'] if c['id'] == 'repeat-claim')
        for variant in variants(repeated):
            self.assertTrue(case_board(variant).is_repetition(3))

    def test_human_review_requires_version_name_notes_and_checks(self):
        case = load_corpus()['cases'][0]
        payload = {'fingerprint': case['fingerprint'], 'reviewer': 'Test reviewer', 'note': 'Test only',
                   'decision': 'verified', 'checks': [True, True, True]}
        with tempfile.TemporaryDirectory() as temp:
            for key, value in [('fingerprint', 'stale'), ('reviewer', ''), ('note', ''), ('checks', [False, True, True]), ('checks', [1, 1, 1])]:
                with self.subTest(key=key), self.assertRaises(ValueError):
                    save_review(temp, case, {**payload, key: value})
            saved = save_review(temp, case, payload)
            self.assertEqual(saved['method'], 'user_attestation')
            self.assertEqual(case['review']['status'], 'pending')
            self.assertEqual(len(json.loads((Path(temp) / 'corpus-reviews.json').read_text(encoding='utf-8'))), 1)

    def test_defense_job_makes_new_revision_without_mutating_original(self):
        report = {'revision': 'a' * 32, 'initialFen': UNIQUE, 'moves': ['h1c1'], 'events': []}
        with tempfile.TemporaryDirectory() as temp:
            store = Store('unused', temp)
            store.save(report)
            job = store.start_defense(report, 0, 1)
            for _ in range(100):
                if store.jobs[job]['status'] != 'running': break
                time.sleep(.02)
            self.assertEqual(store.jobs[job]['status'], 'complete')
            revised = store.get_report(store.jobs[job]['revision'])
            self.assertNotEqual(revised['revision'], report['revision'])
            self.assertNotIn('defenseAudits', report)
            self.assertEqual(revised['defenseAudits']['0']['uniqueMove'], 'h1c1')


class EngineSacrificeTests(unittest.TestCase):
    def test_actual_stockfish_keeps_correct_sacrifice_as_teaching_event(self):
        path = resolve_engine(cache_dir=ROOT / 'work/test-local-engine')
        session = EngineSession(path, budget=Budget(scan=20000, refine=80000, verify=240000, seconds=2))
        try:
            board = chess.Board(OPERA)
            moves = [chess.Move.from_uci(u) for u in ('b3b8', 'd7b8', 'd1d8')]
            event = refine_event(session, board, moves[0], 0, moves)
            self.assertIsNotNone(event)
            self.assertTrue(event['positive'])
            self.assertEqual(event['sacrifice']['category'], 'proven_mating_sacrifice')
            self.assertNotIn('失误', event['label'])
        finally:
            session.close()


if __name__ == '__main__':
    unittest.main()
