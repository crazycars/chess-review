"""Evidence, multi-answer and local HTTP boundary regressions."""
import json
from pathlib import Path
import sys
import tempfile
import threading
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from http.server import ThreadingHTTPServer

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'skills/chess-review-open/scripts'))
import chess
import chess.engine
from local_review import (Budget, Cancelled, EngineSession, acceptable, evidence,
                          expected, game_boards, loss, parse_games, review_game,
                          select_events, severity, verify_answer)
from serve_review import Store, make_handler
from bundled_engine import resolve_engine


def score(w=100, d=800, l=100, mate=None, winning=False, bound='exact'):
    return {'wdl': [w, d, l], 'mate': mate, 'winningMate': winning, 'bound': bound, 'cp': 0}


class EvidenceTests(unittest.TestCase):
    def test_pgn_validation_and_multi_game(self):
        for pgn in ('not a game', '1. e4 e5 2. Bh6 *', '[Variant "Atomic"]\n\n1. e4 *'):
            with self.subTest(pgn=pgn), self.assertRaises(ValueError):
                parse_games(pgn)
        self.assertEqual(len(parse_games('1. e4 *\n\n1. d4 *')), 2)

    def test_history_not_just_fen(self):
        game = parse_games('1. Nf3 Nf6 2. Ng1 Ng8 3. Nf3 Nf6 4. Ng1 Ng8 *')[0]
        board = game_boards(game)[-1]
        self.assertTrue(board.is_repetition(3))
        self.assertEqual(len(board.move_stack), 8)

    def test_special_moves_and_legal_evidence(self):
        fixtures = [('7k/P7/8/8/8/8/8/7K w - - 0 1', 'a7a8n'),
                    ('7k/8/8/3pP3/8/8/8/7K w - d6 0 2', 'e5d6'),
                    ('r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1', 'e1g1')]
        for fen, move in fixtures:
            with self.subTest(move=move):
                result = evidence(chess.Board(fen), [chess.Move.from_uci(move)], 'alternative', 'e')
                self.assertEqual(len(result['states']), 2)
                self.assertEqual(result['scope'], 'legal_branch')
        with self.assertRaises(ValueError):
            evidence(chess.Board(), [chess.Move.from_uci('e2e5')], 'actual', 'bad')

    def test_capture_and_recapture_not_free_piece(self):
        game = parse_games('1. e4 d5 2. exd5 Qxd5 *')[0]
        boards = game_boards(game)
        result = evidence(boards[2], list(game.mainline_moves())[2:], 'counterfactual', 'e')
        self.assertIn('没有净子力变化', result['outcome'])
        self.assertEqual(len([f for f in result['facts'] if f['type'] == 'capture']), 2)

    def test_wdl_is_expected_score_not_win_probability(self):
        self.assertEqual(expected(score(0, 1000, 0)), .5)
        self.assertEqual(loss(score(1000, 0, 0), score(0, 1000, 0)), .5)
        self.assertIsNone(loss(score(bound='lower'), score()))

    def test_mate_and_equivalent_answers(self):
        self.assertTrue(acceptable(score(), score(90, 800, 110)))
        self.assertFalse(acceptable(score(), score(0, 0, 1000, mate=-1)))
        self.assertFalse(acceptable(score(1000, 0, 0, mate=2, winning=True), score(1000, 0, 0)))
        self.assertTrue(acceptable(score(1000, 0, 0, mate=2, winning=True), score(1000, 0, 0, mate=5, winning=True)))
        self.assertEqual(severity(.4, False), '待深入核对')

    def test_selection_deduplicates_related_events(self):
        events = [{'ply': p, 'theme': theme, 'priority': weight}
                  for p, theme, weight in [(4, '子力变化', .8), (6, '子力变化', .7), (7, '将杀', .6), (20, '子力变化', .5)]]
        self.assertEqual([e['ply'] for e in select_events(events)], [4, 7, 20])

    def test_unlisted_answer_is_searched_and_can_be_accepted(self):
        report = {'initialFen': chess.STARTING_FEN, 'moves': [], 'events': [
            {'id': 'e0', 'ply': 0, 'exercise': True, 'bestMove': 'e2e4', 'acceptedMoves': ['e2e4']}]}
        class FakeSession:
            budget = Budget()
            snapshots = []
            def __init__(self, *args, **kwargs): pass
            def search(self, board, nodes, root=None): return [{**score(), 'pv': [root.uci()]}]
            def close(self): pass
        with patch('local_review.EngineSession', FakeSession):
            result = verify_answer(report, 'e0', 'd2d4', 'unused')
            self.assertEqual(result['status'], 'accepted')
            self.assertEqual(result['evidence']['moves'][0], 'd2d4')
            self.assertEqual(verify_answer(report, 'e0', 'e2e5', 'unused')['status'], 'illegal')


class HttpTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.store = Store('unused', self.tmp.name)
        self.server = ThreadingHTTPServer(('127.0.0.1', 0), make_handler(self.store, 'test-token'))
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.url = f'http://127.0.0.1:{self.server.server_port}'

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()
        self.tmp.cleanup()

    def request(self, path, body=None, token='test-token', host=None):
        headers = {'X-Review-Token': token, 'Content-Type': 'application/json'}
        if host: headers['Host'] = host
        req = Request(self.url + path, data=None if body is None else json.dumps(body).encode(), headers=headers)
        with urlopen(req, timeout=5) as result:
            return result.read()

    def test_static_and_same_origin_boundary(self):
        self.assertIn(b'PGN', self.request('/'))
        self.assertIn('pieces', json.loads(self.request('/api/bootstrap')))
        with self.assertRaises(HTTPError) as error:
            self.request('/api/import', {'pgn': '1. e4 *'}, token='')
        self.assertEqual(error.exception.code, 403)
        with self.assertRaises(HTTPError) as error:
            self.request('/api/bootstrap', host='attacker.example')
        self.assertEqual(error.exception.code, 403)

    def test_import_errors_and_path_validation(self):
        result = json.loads(self.request('/api/import', {'pgn': '1. e4 e5 *'}))
        self.assertEqual(result['games'][0]['plies'], 2)
        with self.assertRaises(HTTPError): self.request('/api/import', {'pgn': 'not chess'})
        with self.assertRaises(ValueError): self.store.get_report('../secret')
        self.assertEqual(json.loads(self.request('/api/reports')), [])

    def test_corpus_review_persists_without_breaking_report_history(self):
        corpus = json.loads(self.request('/api/corpus'))
        case = corpus['cases'][0]
        self.assertEqual(len(corpus['cases']), 34)
        self.assertTrue(case['displayStates'])
        payload = {'caseId': case['id'], 'fingerprint': case['fingerprint'],
                   'reviewer': 'Automated HTTP test', 'note': 'Test-only record in temporary storage',
                   'decision': 'needs_changes', 'checks': [False, False, False]}
        self.request('/api/corpus-review', payload)
        reloaded = json.loads(self.request('/api/corpus'))['cases'][0]
        self.assertEqual(reloaded['latestReview']['decision'], 'needs_changes')
        self.assertEqual(json.loads(self.request('/api/reports')), [])
        with self.assertRaises(HTTPError):
            self.request('/api/corpus-review', {**payload, 'fingerprint': 'stale'})


class RealEngineTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.engine = resolve_engine(cache_dir=ROOT / 'work/test-local-engine')
        cls.budget = Budget(scan=20_000, refine=80_000, verify=240_000, seconds=2, candidates=4)

    def test_black_mate_threat_report_and_answers(self):
        game = parse_games('1. e4 e5 2. Bc4 Nc6 3. Qh5 Nf6 4. Qxf7# 1-0')[0]
        report = review_game(game, 'black', self.engine, self.budget)
        self.assertEqual(report['status'], 'complete')
        event = next(e for e in report['events'] if e['ply'] == 5)
        self.assertEqual(event['theme'], '将杀')
        self.assertTrue(event['exercise'])
        self.assertLessEqual(len(report['events']), 3)
        self.assertEqual(event['baseline']['perspective'], 'black')
        self.assertEqual(event['candidates']['g8f6']['mate'], -1)
        self.assertIn('Qxf7#', event['explanation'])
        for evidence_line in event['evidence']:
            board = chess.Board(evidence_line['rootFen'])
            for move in evidence_line['moves']:
                board.push_uci(move)
            self.assertEqual(board.fen(), evidence_line['states'][-1]['fen'])
        answer = verify_answer(report, event['id'], event['acceptedMoves'][0], self.engine, self.budget)
        self.assertEqual(answer['status'], 'accepted')
        answer = verify_answer(report, event['id'], 'g8f6', self.engine, self.budget)
        self.assertEqual(answer['status'], 'rejected')

    def test_cancellation_preserves_partial_and_engine_can_restart(self):
        cancel = threading.Event()
        def progress(phase, done, total):
            if done == 1:
                cancel.set()
        game = parse_games('1. e4 e5 2. Nf3 Nc6 *')[0]
        report = review_game(game, 'white', self.engine, self.budget, cancel, progress)
        self.assertEqual(report['status'], 'partial')
        self.assertEqual(report['analyzedPlies'], [0])
        session = EngineSession(self.engine, budget=self.budget)
        try:
            result = session.search(chess.Board(), 20_000)[0]
            self.assertEqual(result['bound'], 'exact')
        finally:
            session.close()


if __name__ == '__main__':
    unittest.main()
