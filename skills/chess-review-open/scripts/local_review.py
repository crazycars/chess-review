# SPDX-License-Identifier: GPL-3.0
"""Evidence-first reviews. No language model, network service or UI dependency."""
from __future__ import annotations

import hashlib
import io
import json
import threading
import time
import uuid
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path

import chess
import chess.engine
import chess.pgn

from chess_common import snapshot
from tactical_verification import material_trace, sacrifice_explanation, ProofBudget

VERSION = 'local-review-2'
VALUES = {1: 1, 2: 3, 3: 3, 4: 5, 5: 9, 6: 0}
NAMES = {1: '兵', 2: '马', 3: '象', 4: '车', 5: '后', 6: '王'}


class Cancelled(Exception):
    pass


@dataclass(frozen=True)
class Budget:
    scan: int = 100_000
    refine: int = 1_000_000
    verify: int = 4_000_000
    seconds: float = 4.0
    total_seconds: float = 300.0
    candidates: int = 6


def parse_games(text):
    if not isinstance(text, str) or len(text.encode('utf-8')) > 256 * 1024:
        raise ValueError('棋谱必须是小于 256 KB 的文本。')
    stream = io.StringIO(text.lstrip('\ufeff'))
    games = []
    while (game := chess.pgn.read_game(stream)) is not None:
        if game.errors:
            raise ValueError('棋谱包含非法或含糊着法：' + str(game.errors[0]))
        board = game.board()
        if type(board) is not chess.Board or board.chess960 or not board.is_valid():
            raise ValueError('仅支持起始局面合法的标准国际象棋。')
        moves = list(game.mainline_moves())
        if not moves or len(moves) > 600:
            raise ValueError('每盘需要 1–600 个半回合。')
        for ply, move in enumerate(moves):
            if move not in board.legal_moves or board.is_game_over():
                raise ValueError(f'第 {ply + 1} 个半回合不合法或已自动终局。')
            board.push(move)
        games.append(game)
        if len(games) > 50:
            raise ValueError('一次最多导入 50 盘，请拆分文件。')
    if not games:
        raise ValueError('没有找到棋谱，请粘贴 PGN。')
    return games


def game_boards(game):
    board = game.board()
    boards = [board.copy()]
    for move in game.mainline_moves():
        board.push(move)
        boards.append(board.copy())
    return boards


def material(board, color):
    return sum(VALUES[p.piece_type] * (1 if p.color == color else -1)
               for p in board.piece_map().values())


def expected(score):
    wdl = score.get('wdl')
    return (wdl[0] + wdl[1] / 2) / sum(wdl) if wdl and sum(wdl) else None


def exact(score):
    return score.get('bound') == 'exact' and expected(score) is not None


def mate_kind(score):
    if score.get('mate') is None:
        return 0
    return 1 if score.get('winningMate') else -1


def loss(best, actual):
    if not exact(best) or not exact(actual):
        return None
    return expected(best) - expected(actual)


def acceptable(best, candidate):
    delta = loss(best, candidate)
    if delta is None:
        return None
    if mate_kind(best) == 1:
        return mate_kind(candidate) == 1
    if mate_kind(candidate) == -1 and mate_kind(best) != -1:
        return False
    return delta <= .02


def severity(value, stable):
    if not stable or value is None:
        return '待深入核对'
    if any(abs(value - t) < .01 for t in (.02, .05, .12)):
        return '值得比较'
    if value >= .12:
        return '重大失误'
    if value >= .05:
        return '明显失误'
    if value >= .02:
        return '可改进'
    return '近似等效'


def evidence(board, moves, kind, evidence_id):
    """A legal line is a branch fact, never a proof over unsearched defenses."""
    work = board.copy()
    actor = board.turn
    start_material = material(work, actor)
    states = [snapshot(work)]
    facts, sans, ucis = [], [], []
    for index, move in enumerate(moves):
        if move not in work.legal_moves:
            raise ValueError('证据变化包含非法着法。')
        mover = work.turn
        captured = work.piece_at(move.to_square)
        if work.is_en_passant(move):
            captured = chess.Piece(chess.PAWN, not mover)
        san = work.san(move)
        work.push(move)
        ucis.append(move.uci())
        sans.append(san)
        if captured:
            facts.append({'type': 'capture', 'ply': index + 1, 'side': 'white' if mover else 'black',
                          'piece': NAMES[captured.piece_type], 'square': chess.square_name(move.to_square)})
        # Only report the geometric motif, not guaranteed profit.
        targets = []
        for square in work.attacks(move.to_square):
            piece = work.piece_at(square)
            if piece and piece.color != mover and piece.piece_type != chess.PAWN:
                targets.append(chess.square_name(square))
        if len(targets) >= 2:
            facts.append({'type': 'double_attack_structure', 'ply': index + 1,
                          'from': chess.square_name(move.to_square), 'targets': targets})
        if move.promotion:
            facts.append({'type': 'promotion', 'ply': index + 1, 'piece': NAMES[move.promotion]})
        states.append(snapshot(work, move, san))
    if work.is_checkmate():
        winner = '白方' if not work.turn else '黑方'
        loser = '白王' if work.turn else '黑王'
        outcome = f'这条变化中，{winner}用 {sans[-1]} 将死{loser}。'
        theme = '将杀'
    else:
        change = material(work, actor) - start_material
        if change:
            outcome = f'到当前演示终点，走棋方净子力估值{"减少" if change < 0 else "增加"} {abs(change)} 分（兵=1、轻子=3、车=5、后=9）。'
            theme = '子力变化'
        else:
            outcome = '演示终点没有净子力变化；可对照双方的应对。'
            theme = '走法比较'
    return {'id': evidence_id, 'kind': kind, 'rootFen': board.fen(),
            'history': [m.uci() for m in board.move_stack], 'moves': ucis,
            'sans': sans, 'states': states, 'facts': facts, 'outcome': outcome,
            'theme': theme, 'scope': 'legal_branch',
            'limitation': '这里只证明展示变化中的事实，不代表所有防守都会产生同样结果。'}


class EngineSession:
    """One owner, one UCI stream. Cancellation stops the active search."""
    def __init__(self, path, cancel=None, budget=None):
        self.cancel = cancel or threading.Event()
        self.budget = budget or Budget()
        self.started = time.monotonic()
        self.engine = chess.engine.SimpleEngine.popen_uci(path, timeout=10)
        self.cache = {}
        self.snapshots = []
        options = {'Threads': 1, 'Hash': 128, 'UCI_ShowWDL': True}
        self.engine.configure({k: v for k, v in options.items() if k in self.engine.options})
        self.metadata = {'id': self.engine.id, 'options': options, 'version': VERSION,
                         'binarySha256': hashlib.sha256(Path(path).read_bytes()).hexdigest(),
                         'network': {k: o.default for k, o in self.engine.options.items() if k.startswith('EvalFile')}}

    def check(self):
        if self.cancel.is_set():
            raise Cancelled('分析已取消。')
        if time.monotonic() - self.started > self.budget.total_seconds:
            raise Cancelled('已达到本次分析时间预算。')

    def close(self):
        try:
            self.engine.quit()
        except (chess.engine.EngineError, TimeoutError):
            self.engine.close()

    def search(self, board, nodes, root=None, multipv=1):
        self.check()
        key = (board.root().fen(), tuple(m.uci() for m in board.move_stack), nodes,
               root.uci() if root else None, multipv)
        if key in self.cache:
            return self.cache[key]
        if 'Clear Hash' in self.engine.options:
            self.engine.configure({'Clear Hash': None})
        scored, completed = {}, {}
        with self.engine.analysis(board, chess.engine.Limit(nodes=nodes, time=self.budget.seconds),
                                  root_moves=[root] if root else None, multipv=multipv) as result:
            while True:
                self.check()
                if result.would_block():
                    time.sleep(.01)
                    continue
                update = result.next()
                if update is None:
                    break
                if 'score' in update:
                    rank = update.get('multipv', 1)
                    scored[rank] = update
                    if not update.get('lowerbound') and not update.get('upperbound'):
                        completed[rank] = update
            result.wait()
            # Aggregate info retains old upperbound/lowerbound keys. Use the last
            # score-bearing packet for bounds, score and PV as one coherent unit.
            infos = [completed.get(k, scored[k]) for k in sorted(scored)]
        output = []
        for info in infos:
            if 'score' not in info:
                continue
            score = info['score'].pov(board.turn)
            wdl = info.get('wdl')
            wdl = list(wdl.pov(board.turn)) if wdl else None
            item = {'id': 'a' + str(len(self.snapshots)), 'perspective': 'white' if board.turn else 'black',
                    'cp': score.score(), 'mate': score.mate(),
                    'winningMate': score.is_mate() and score > chess.engine.Cp(0),
                    'wdl': wdl, 'bound': 'lower' if info.get('lowerbound') else 'upper' if info.get('upperbound') else 'exact',
                    'depth': info.get('depth'), 'nodes': info.get('nodes'), 'budgetNodes': nodes,
                    'time': info.get('time'), 'rootMove': root.uci() if root else None,
                    'rootFen': board.fen(), 'initialFen': board.root().fen(),
                    'history': [m.uci() for m in board.move_stack],
                    'pv': [m.uci() for m in info.get('pv', [])]}
            self.snapshots.append(item)
            output.append(item)
        if not output:
            raise ValueError('引擎没有返回可用评分。')
        self.cache[key] = output
        return output


def candidate_priority(best, actual):
    delta = loss(best, actual)
    special = .6 if mate_kind(best) != mate_kind(actual) else 0
    cp = 0 if best.get('cp') is None or actual.get('cp') is None else max(0, best['cp'] - actual['cp']) / 2000
    return max(delta or 0, special, min(.5, cp))


def select_events(events, maximum=3):
    selected = []
    for event in sorted(events, key=lambda e: e['priority'], reverse=True):
        # Suppress a nearby repeat of the same teaching event, not every nearby move.
        if any(e['theme'] == event['theme'] and abs(e['ply'] - event['ply']) <= 4 for e in selected):
            continue
        selected.append(event)
        if len(selected) == maximum:
            break
    return sorted(selected, key=lambda e: e['ply'])


def refine_event(session, board, move, ply, game_moves):
    b = session.budget
    candidates = session.search(board, b.refine, multipv=3)
    roots = list(dict.fromkeys([move.uci()] + [s['pv'][0] for s in candidates if s['pv']]))
    first, second = {}, {}
    for uci in roots:
        root = chess.Move.from_uci(uci)
        first[uci] = session.search(board, b.refine, root=root)[0]
        second[uci] = session.search(board, b.verify, root=root)[0]
    valid = [u for u in roots if exact(second[u])]
    if not valid or not exact(second[move.uci()]):
        return None
    best_uci = max(valid, key=lambda u: (expected(second[u]), mate_kind(second[u]), second[u].get('cp') or 0))
    best, actual = second[best_uci], second[move.uci()]
    delta = loss(best, actual)
    stable_roots = {u for u in roots if exact(first[u]) and exact(second[u])
                    and abs(expected(first[u]) - expected(second[u])) <= .03
                    and mate_kind(first[u]) == mate_kind(second[u])}
    stability = best_uci in stable_roots and move.uci() in stable_roots
    proof_budget = ProofBudget(max_nodes=15_000, seconds=2, check=session.check)
    sacrifice = sacrifice_explanation(board, actual, first[move.uci()], best, first[best_uci], proof_budget)
    recommended_sacrifice = (sacrifice if best_uci == move.uci() else
                            sacrifice_explanation(board, best, first[best_uci], best, first[best_uci], proof_budget))
    if delta is None or (delta < .02 and mate_kind(best) == mate_kind(actual)
                         and candidate_priority(best, actual) < .05 and not sacrifice):
        return None
    prefix = f'e{ply}'
    actual_line = evidence(board, game_moves[ply:ply + 8], 'actual', prefix + '-actual')
    response = evidence(board, [chess.Move.from_uci(u) for u in actual['pv'][:24 if sacrifice else 12]], 'counterfactual', prefix + '-response')
    alternative = evidence(board, [chess.Move.from_uci(u) for u in best['pv'][:24 if recommended_sacrifice else 12]], 'alternative', prefix + '-alternative')
    theme = response['theme']
    reason = (f'实战选择 {board.san(move)} 后，对手可以走 {response["sans"][1]}。 '
              if len(response['sans']) > 1 else '') + response['outcome']
    fork = next((f for f in response['facts'] if f['type'] == 'double_attack_structure'), None)
    if fork and theme == '子力变化':
        reason += f' 其中 {fork["from"]} 的棋子同时攻击 {"、".join(fork["targets"])}；这只是本分支中的攻击结构。'
    if not stability:
        reason = '追加计算后评价仍有变化；先比较这两条合法变化，暂不作强结论。 ' + reason
    if sacrifice:
        theme = '弃子与补偿'
        reason = sacrifice['message'] + ' ' + reason
    elif recommended_sacrifice:
        reason += ' 推荐方案：' + recommended_sacrifice['message']
    positive = bool(sacrifice and stability and delta < .02 and sacrifice['category'] not in ('unresolved', 'insufficient_compensation'))
    return {'id': prefix, 'ply': ply, 'side': 'white' if board.turn else 'black',
            'moveNumber': board.fullmove_number, 'actualMove': move.uci(), 'actualSan': board.san(move),
            'bestMove': best_uci, 'bestSan': board.san(chess.Move.from_uci(best_uci)),
            'theme': theme, 'label': '有依据的子力投入' if positive else severity(delta, stability), 'stable': stability,
            'positive': positive, 'sacrifice': sacrifice, 'recommendedSacrifice': recommended_sacrifice,
            'loss': delta, 'coverage': 'sampled', 'evidenceLevel': 'legal_branch',
            'title': f'{board.fullmove_number}{"." if board.turn else "…"} {board.san(move)}：{theme}',
            'explanation': reason, 'habit': ('判断弃子前，把回吃和对手的拒绝接受也算进去，先看是否有强制后果。'
                                          if sacrifice or recommended_sacrifice else '落子前，先检查对手的将军、吃子和直接威胁。'),
            'hints': ['先检查对手有哪些将军、吃子和直接威胁。',
                      '考虑从 ' + best_uci[:2] + ' 出发的棋子。', '一个候选走法是 ' + board.san(chess.Move.from_uci(best_uci)) + '。'],
            'acceptedMoves': [u for u in sorted(stable_roots) if acceptable(best, second[u])
                              and acceptable(first[best_uci], first[u])],
            'candidates': second, 'baseline': best, 'evidence': [actual_line, response, alternative],
            'priority': .35 * min(1, max(0, delta) / .3) + .25 * int(stability)
                        + .2 * int(theme != '走法比较') + .15 * int(positive) + .1 / max(1, len(response['moves']) / 4),
            'exercise': stability and min(len(response['moves']), len(alternative['moves'])) <= 8
                        and mate_kind(best) != -1,
            'verification': {'budget': b.verify, 'seconds': b.seconds, 'version': VERSION}}


def review_game(game, side, engine_path, budget=None, cancel=None, progress=None):
    if side not in ('white', 'black', 'both'):
        raise ValueError('请选择白方、黑方或双方。')
    progress = progress or (lambda *args: None)
    boards = game_boards(game)
    moves = list(game.mainline_moves())
    states = [snapshot(boards[0])]
    states.extend(snapshot(boards[i + 1], m, boards[i].san(m)) for i, m in enumerate(moves))
    report = {'version': VERSION, 'revision': uuid.uuid4().hex, 'status': 'running',
              'createdAt': datetime.now(timezone.utc).isoformat(), 'side': side,
              'headers': dict(game.headers), 'states': states, 'moves': [m.uci() for m in moves],
              'initialFen': boards[0].fen(), 'events': [], 'rows': [], 'snapshots': [],
              'pgn': str(game), 'summary': '正在分析。', 'analyzedPlies': []}
    session = EngineSession(engine_path, cancel, budget)
    report['engine'] = session.metadata
    try:
        targets = [i for i, board in enumerate(boards[:-1])
                   if side == 'both' or board.turn == (side == 'white')]
        for n, i in enumerate(targets):
            progress('扫描局面', n, len(targets))
            board = boards[i]
            best = session.search(board, session.budget.scan)[0]
            actual = session.search(board, session.budget.scan, root=moves[i])[0]
            traces = [material_trace(board, s.get('pv', [])[:24]) for s in (best, actual)]
            material_candidate = any(t['minimum'] <= -2 and any(c['own'] and c['value'] >= 3 for c in t['captures']) for t in traces)
            report['rows'].append({'ply': i, 'best': best, 'actual': actual,
                                   'priority': max(candidate_priority(best, actual), .15 if material_candidate else 0)})
            report['analyzedPlies'].append(i)
        candidates = sorted(report['rows'], key=lambda r: r['priority'], reverse=True)
        candidates = [r for r in candidates if r['priority'] >= .02][:session.budget.candidates]
        all_events = []
        for n, row in enumerate(candidates):
            progress('复核关键局面', n, len(candidates))
            i = row['ply']
            event = refine_event(session, boards[i], moves[i], i, moves)
            if event:
                all_events.append(event)
                report['events'] = select_events(all_events)
        report['status'] = 'complete'
        report['summary'] = (f'本次选出 {len(report["events"])} 个值得比较的时刻（含 {sum(bool(e.get("positive")) for e in report["events"])} 个有依据的子力投入）。先看证据，再尝试候选走法。'
                             if report['events'] else '本次预算内没有筛选出可靠的关键失误。你仍可回放整盘棋；这不代表每步都是最佳。')
    except Cancelled as exc:
        report['status'] = 'partial'
        report['summary'] = f'{exc} 已分析 {len(report["analyzedPlies"])} 个局面；以下只代表已完成部分。'
    finally:
        report['snapshots'] = session.snapshots
        session.close()
    progress('完成' if report['status'] == 'complete' else '已停止', len(report['analyzedPlies']), len(targets))
    return report


def verify_answer(report, event_id, uci, engine_path, budget=None):
    event = next((e for e in report['events'] if e['id'] == event_id), None)
    if not event or not event['exercise']:
        raise ValueError('这个时刻尚未生成可验证练习。')
    board = chess.Board(report['initialFen'])
    for move in report['moves'][:event['ply']]:
        board.push_uci(move)
    try:
        move = chess.Move.from_uci(uci)
    except ValueError:
        raise ValueError('请输入合法 UCI 着法，例如 e2e4。') from None
    if move not in board.legal_moves:
        return {'status': 'illegal', 'message': '这一步不符合当前局面的棋规，请重新选择。'}
    if uci in event['acceptedMoves']:
        return {'status': 'accepted', 'message': '这是一个已核对的可行方案；不必与引擎第一选择完全相同。'}
    # Recompute the baseline too; never compare a new search to a stale, differently budgeted score.
    session = EngineSession(engine_path, budget=budget)
    try:
        base_move = chess.Move.from_uci(event['bestMove'])
        outcomes = []
        latest = None
        for nodes in (session.budget.refine, session.budget.verify):
            best = session.search(board, nodes, root=base_move)[0]
            latest = session.search(board, nodes, root=move)[0]
            outcomes.append((acceptable(best, latest), loss(best, latest)))
        if any(o[0] is None for o in outcomes) or outcomes[0][0] != outcomes[1][0] or abs(outcomes[0][1] - outcomes[1][1]) > .03:
            return {'status': 'unknown', 'message': '追加计算仍不稳定，暂不判对错。你可以比较变化或稍后重试。'}
        accepted = outcomes[-1][0]
        return {'status': 'accepted' if accepted else 'rejected',
                'message': '这也是一个可行方案。' if accepted else '按当前两轮分析，这步与已核对方案仍有明显差距。可以查看对手应对后重试。',
                'evidence': evidence(board, [chess.Move.from_uci(u) for u in latest['pv'][:12]], 'answer', 'answer-' + uuid.uuid4().hex),
                'snapshots': session.snapshots}
    except (Cancelled, chess.engine.EngineError, TimeoutError):
        return {'status': 'unknown', 'message': '本次未能完成核对，未将这步记为错误。'}
    finally:
        session.close()
