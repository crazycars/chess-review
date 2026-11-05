#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0
"""Run the local, model-free review app: python serve_review.py --open."""
from __future__ import annotations

import argparse
import copy
import json
import secrets
import threading
import uuid
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

from bundled_engine import resolve_engine
from local_review import Budget, Cancelled, parse_games, review_game, verify_answer, evidence
from tactical_verification import defense_audit, ProofBudget
from teaching_corpus import load_corpus, case_board, save_review
import chess
from pieces import PIECE_SVG

ASSETS = Path(__file__).resolve().parent.parent / 'assets' / 'local-review'


class Store:
    def __init__(self, engine_path, directory, budget=None):
        self.engine_path = engine_path
        self.directory = Path(directory)
        self.directory.mkdir(parents=True, exist_ok=True)
        self.budget = budget or Budget()
        self.jobs = {}
        self.reports = {}
        self.lock = threading.Lock()
        self.worker = threading.Lock()

    def save(self, report):
        path = self.directory / (report['revision'] + '.json')
        temp = path.with_suffix('.tmp')
        temp.write_text(json.dumps(report, ensure_ascii=False), encoding='utf-8')
        temp.replace(path)
        with self.lock:
            self.reports[report['revision']] = report

    def start_defense(self, report, ply, horizon):
        if type(ply) is not int or not 0 <= ply < len(report['moves']):
            raise ValueError('请选择棋谱中的一个待走局面。')
        if type(horizon) is not int or horizon not in (1, 3, 5):
            raise ValueError('请选择 1、3 或 5 个后续半回合。')
        if not self.worker.acquire(blocking=False):
            raise ValueError('已有分析或验证进行中。')
        job_id, cancel = uuid.uuid4().hex, threading.Event()
        with self.lock:
            self.jobs[job_id] = {'status': 'running', 'phase': '遍历全部合法防守', 'done': 0, 'total': 1, 'cancel': cancel}

        def check():
            if cancel.is_set():
                raise Cancelled('防守验证已取消，原报告保留。')

        def run():
            try:
                board = chess.Board(report['initialFen'])
                for uci in report['moves'][:ply]:
                    board.push_uci(uci)
                audit = defense_audit(board, horizon, ProofBudget(max_nodes=40_000, seconds=12, check=check))
                # Certificates are immutable side-by-side revisions, never overwrite old evidence.
                revised = copy.deepcopy(report)
                revised['parentRevision'] = report['revision']
                revised['revision'] = uuid.uuid4().hex
                revised.setdefault('defenseAudits', {})[str(ply)] = audit
                for row in audit['rows']:
                    row['evidence'] = evidence(board, [chess.Move.from_uci(u) for u in row['line']], 'defense', 'defense-' + row['move'])
                self.save(revised)
                with self.lock:
                    self.jobs[job_id].update(status='complete', phase='防守验证完成', done=1, revision=revised['revision'])
            except Cancelled as exc:
                with self.lock:
                    self.jobs[job_id].update(status='cancelled', error=str(exc))
            except Exception as exc:
                with self.lock:
                    self.jobs[job_id].update(status='error', error=str(exc))
            finally:
                self.worker.release()
        threading.Thread(target=run, daemon=True).start()
        return job_id

    def get_report(self, revision):
        if not isinstance(revision, str) or len(revision) != 32 or any(c not in '0123456789abcdef' for c in revision):
            raise ValueError('报告编号不合法。')
        with self.lock:
            report = self.reports.get(revision)
        if report is None:
            path = self.directory / (revision + '.json')
            if not path.exists():
                raise ValueError('报告不存在。')
            report = json.loads(path.read_text(encoding='utf-8'))
        return report

    def start(self, game, side):
        if not self.worker.acquire(blocking=False):
            raise ValueError('已有分析或答案核对正在进行，请等待完成或取消。')
        job_id = uuid.uuid4().hex
        cancel = threading.Event()
        with self.lock:
            self.jobs[job_id] = {'status': 'running', 'phase': '准备引擎', 'done': 0, 'total': 1, 'cancel': cancel}

        def update(phase, done, total):
            with self.lock:
                self.jobs[job_id].update(phase=phase, done=done, total=total)

        def run():
            try:
                report = review_game(game, side, self.engine_path, self.budget, cancel, update)
                self.save(report)
                with self.lock:
                    self.reports[report['revision']] = report
                    self.jobs[job_id].update(status='complete', revision=report['revision'])
            except Exception as exc:
                with self.lock:
                    self.jobs[job_id].update(status='error', error=str(exc))
            finally:
                self.worker.release()
        threading.Thread(target=run, daemon=True).start()
        return job_id


def make_handler(store, token):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def send(self, status, data, kind='application/json; charset=utf-8'):
            raw = json.dumps(data, ensure_ascii=False).encode() if kind.startswith('application/json') else data
            self.send_response(status)
            self.send_header('Content-Type', kind)
            self.send_header('Content-Length', str(len(raw)))
            self.send_header('Cache-Control', 'no-store')
            self.send_header('X-Content-Type-Options', 'nosniff')
            self.send_header('Content-Security-Policy', "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; connect-src 'self'; frame-ancestors 'none'")
            self.end_headers()
            self.wfile.write(raw)

        def allowed_host(self):
            return self.headers.get('Host') == f'127.0.0.1:{self.server.server_port}'

        def do_GET(self):
            if not self.allowed_host():
                return self.send(403, {'error': '仅允许本机访问。'})
            path = urlsplit(self.path).path
            try:
                if path == '/api/bootstrap':
                    return self.send(200, {'token': token, 'pieces': PIECE_SVG})
                if path == '/api/corpus':
                    data = load_corpus()
                    reviews_path = store.directory / 'corpus-reviews.json'
                    records = json.loads(reviews_path.read_text(encoding='utf-8')) if reviews_path.exists() else []
                    for case in data['cases']:
                        board = case_board(case)
                        case['fen'] = board.fen()
                        case['displayStates'] = [{'fen': board.fen(), 'san': ''}]
                        for uci in case.get('line', []):
                            san = board.san(chess.Move.from_uci(uci))
                            board.push_uci(uci)
                            case['displayStates'].append({'fen': board.fen(), 'san': san})
                        case['latestReview'] = next((r for r in reversed(records) if r['caseId'] == case['id'] and r['fingerprint'] == case['fingerprint']), None)
                    return self.send(200, data)
                if path == '/api/reports':
                    records = []
                    for p in sorted(store.directory.glob('*.json'), key=lambda p: p.stat().st_mtime, reverse=True)[:30]:
                        try:
                            r = json.loads(p.read_text(encoding='utf-8'))
                            records.append({k: r[k] for k in ('revision', 'headers', 'createdAt', 'status')})
                        except (ValueError, KeyError, TypeError):
                            continue
                    return self.send(200, records)
                if path.startswith('/api/jobs/'):
                    with store.lock:
                        job = store.jobs.get(path.rsplit('/', 1)[-1])
                        if not job:
                            return self.send(404, {'error': '任务不存在。'})
                        return self.send(200, {k: v for k, v in job.items() if k != 'cancel'})
                if path.startswith('/api/reports/'):
                    return self.send(200, store.get_report(path.rsplit('/', 1)[-1]))
                names = {'/': ('index.html', 'text/html; charset=utf-8'),
                         '/app.js': ('app.js', 'text/javascript; charset=utf-8'),
                         '/app.css': ('app.css', 'text/css; charset=utf-8')}
                if path in names:
                    filename, mime = names[path]
                    return self.send(200, (ASSETS / filename).read_bytes(), mime)
                self.send(404, {'error': '页面不存在。'})
            except (ValueError, OSError) as exc:
                self.send(400, {'error': str(exc)})

        def do_POST(self):
            if not self.allowed_host() or not secrets.compare_digest(self.headers.get('X-Review-Token', ''), token):
                return self.send(403, {'error': '请从本地页面发起请求。'})
            try:
                size = int(self.headers.get('Content-Length', '0'))
                if not 0 < size <= 300 * 1024:
                    raise ValueError('请求大小不合法。')
                body = json.loads(self.rfile.read(size))
                if not isinstance(body, dict):
                    raise ValueError('请求必须是对象。')
                path = urlsplit(self.path).path
                if path == '/api/import':
                    games = parse_games(body.get('pgn'))
                    return self.send(200, {'games': [{'index': i, 'headers': dict(g.headers), 'plies': len(list(g.mainline_moves()))} for i, g in enumerate(games)]})
                if path == '/api/review':
                    games = parse_games(body.get('pgn'))
                    index, side = body.get('index', 0), body.get('side', 'white')
                    if type(index) is not int or not 0 <= index < len(games) or side not in ('white', 'black', 'both'):
                        raise ValueError('请选择有效对局与执棋方。')
                    return self.send(202, {'jobId': store.start(games[index], side)})
                if path == '/api/cancel':
                    with store.lock:
                        job = store.jobs.get(body.get('jobId'))
                        if not job:
                            raise ValueError('任务不存在。')
                        job['cancel'].set()
                    return self.send(200, {'status': 'cancelling'})
                if path == '/api/defense':
                    report = store.get_report(body.get('revision'))
                    return self.send(202, {'jobId': store.start_defense(report, body.get('ply'), body.get('horizon', 3))})
                if path == '/api/corpus-review':
                    case = next((c for c in load_corpus()['cases'] if c['id'] == body.get('caseId')), None)
                    if not case:
                        raise ValueError('题目不存在。')
                    with store.lock:
                        result = save_review(store.directory, case, body)
                    return self.send(200, result)
                if path == '/api/answer':
                    report = store.get_report(body.get('revision'))
                    if not store.worker.acquire(blocking=False):
                        return self.send(409, {'error': '引擎忙碌，请稍后核对。'})
                    try:
                        result = verify_answer(report, body.get('eventId'), body.get('move', ''), store.engine_path, store.budget)
                        return self.send(200, result)
                    finally:
                        store.worker.release()
                if path == '/api/delete':
                    report = store.get_report(body.get('revision'))
                    (store.directory / (report['revision'] + '.json')).unlink(missing_ok=True)
                    with store.lock:
                        store.reports.pop(report['revision'], None)
                    return self.send(200, {'status': 'deleted'})
                self.send(404, {'error': '接口不存在。'})
            except (ValueError, TypeError, KeyError, OSError) as exc:
                self.send(400, {'error': str(exc)})
            except Exception:
                self.send(500, {'error': '本次操作未完成，请重试；没有将未知结果判为错误。'})
    return Handler


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, default=8765)
    parser.add_argument('--engine')
    parser.add_argument('--data', default='chess-reviews/local')
    parser.add_argument('--open', action='store_true')
    parser.add_argument('--quick', action='store_true', help='Lower search budgets for testing; not a quality guarantee')
    args = parser.parse_args()
    directory = Path(args.data).resolve()
    engine = resolve_engine(args.engine, directory / 'engine-cache')
    budget = Budget(scan=20_000, refine=80_000, verify=240_000, seconds=1.0, candidates=4) if args.quick else Budget()
    store = Store(engine, directory, budget)
    server = ThreadingHTTPServer(('127.0.0.1', args.port), make_handler(store, secrets.token_urlsafe(32)))
    url = f'http://127.0.0.1:{server.server_port}'
    print(f'Chess Review Open: {url}\nLocal reports: {directory}', flush=True)
    if args.open:
        webbrowser.open(url)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        with store.lock:
            for job in store.jobs.values():
                job['cancel'].set()
    finally:
        server.server_close()


if __name__ == '__main__':
    main()
