# SPDX-License-Identifier: GPL-3.0
"""Bounded, replayable tactical certificates and sacrifice evidence.

No engine score is a proof. False means no forced mate *within the horizon*;
None means unfinished. The defender may claim a draw, the attacker need not.
"""
import time
from dataclasses import dataclass

import chess

VALUES = {1: 1, 2: 3, 3: 3, 4: 5, 5: 9, 6: 0}


@dataclass
class ProofBudget:
    max_nodes: int = 30_000
    seconds: float = 8.0
    check: object = None


def terminal(board, attacker):
    outcome = board.outcome()
    if outcome is not None:
        return outcome.winner == attacker, 'terminal'
    if board.turn != attacker and board.can_claim_draw():
        return False, 'defender_claim_draw'
    return None


class MateProver:
    def __init__(self, budget=None):
        self.budget = budget or ProofBudget()
        self.started = time.monotonic()
        self.nodes = 0

    def solve(self, board, attacker, plies):
        if self.budget.check:
            self.budget.check()
        if self.nodes >= self.budget.max_nodes or time.monotonic() - self.started >= self.budget.seconds:
            return {'value': None, 'reason': 'budget', 'children': {}}
        self.nodes += 1
        end = terminal(board, attacker)
        if end is not None:
            return {'value': end[0], 'reason': end[1], 'children': {}}
        if plies == 0:
            return {'value': False, 'reason': 'horizon', 'children': {}}
        is_attacker = board.turn == attacker
        children = {}
        # Ordering only. Every required branch must be covered for a certificate.
        moves = sorted(board.legal_moves, key=lambda m: (not board.gives_check(m), not board.is_capture(m), m.uci()))
        unknown = False
        for move in moves:
            board.push(move)
            try:
                child = self.solve(board, attacker, plies - 1)
            finally:
                board.pop()
            children[move.uci()] = child
            if child['value'] is is_attacker:
                return {'value': is_attacker, 'reason': 'exists', 'children': {move.uci(): child}}
            if child['value'] is None:
                unknown = True
                # No more budget: unfinished siblings must not become a proof.
                break
        return {'value': None if unknown else not is_attacker, 'reason': 'incomplete' if unknown else 'all',
                'children': children}


def check_certificate(board, attacker, plies, certificate):
    """Independent replay checker. Rejects missing defenses and tampered leaves."""
    value = certificate.get('value')
    if type(value) is not bool:
        return False
    end = terminal(board, attacker)
    if end is not None:
        return value == end[0] and certificate.get('reason') == end[1] and not certificate.get('children')
    if plies == 0:
        return value is False and certificate.get('reason') == 'horizon' and not certificate.get('children')
    children = certificate.get('children', {})
    legal = {m.uci() for m in board.legal_moves}
    existential = (board.turn == attacker) == value
    if not children or not set(children) <= legal:
        return False
    if not existential and set(children) != legal:
        return False
    for uci, child in children.items():
        if child.get('value') is not value:
            return False
        board.push_uci(uci)
        try:
            if not check_certificate(board, attacker, plies - 1, child):
                return False
        finally:
            board.pop()
    return True


def certificate_line(certificate):
    result = []
    while certificate.get('children'):
        uci = sorted(certificate['children'])[0]
        result.append(uci)
        certificate = certificate['children'][uci]
    return result


def defense_audit(board, horizon=3, budget=None):
    """For each legal root move, can the opponent force mate in N further plies?"""
    if not board.is_valid() or type(board) is not chess.Board or board.chess960:
        raise ValueError('防守验证仅支持合法的标准棋局。')
    if not 1 <= horizon <= 5:
        raise ValueError('将杀验证范围为 1–5 个后续半回合。')
    prover = MateProver(budget)
    actor = board.turn
    rows = []
    if board.is_game_over() or board.can_claim_draw():
        return {'status': 'not_applicable', 'coverage': 'terminal_or_claimable_draw', 'horizon': horizon,
                'rows': [], 'uniqueMove': None, 'message': '当前已终局或可以申和，不作唯一防守判断。', 'nodes': 0}
    for move in sorted(board.legal_moves, key=lambda m: m.uci()):
        san = board.san(move)
        board.push(move)
        try:
            proof = prover.solve(board, not actor, horizon)
            checked = proof['value'] is not None and check_certificate(board, not actor, horizon, proof)
        finally:
            board.pop()
        status = ('forced_mate' if proof['value'] else 'survives_horizon') if checked else 'unknown'
        rows.append({'move': move.uci(), 'san': san, 'status': status, 'certificate': proof,
                     'checked': checked, 'line': [move.uci()] + certificate_line(proof)})
    unknown = [r['move'] for r in rows if r['status'] == 'unknown']
    survivors = [r for r in rows if r['status'] == 'survives_horizon']
    unique = survivors[0] if len(survivors) == 1 and not unknown else None
    message = (f'已检查全部 {len(rows)} 个合法走法。{unique["san"]} 是唯一能避免随后 {horizon} 个半回合内被强制将杀的走法。'
               if unique else f'已覆盖 {len(rows) - len(unknown)}/{len(rows)} 个合法走法；找到 {len(survivors)} 个能避免随后 {horizon} 个半回合内被强制将杀的走法。')
    if unknown:
        message += f' 还有 {len(unknown)} 个走法未完成证明，不能称为唯一防守。'
    elif not survivors:
        message += ' 在此范围内所有走法都会被强制将杀。'
    return {'status': 'partial' if unknown else 'complete', 'coverage': 'all_legal_root_moves',
            'scope': 'bounded_mate_proof', 'horizon': horizon, 'rows': rows, 'unknownMoves': unknown,
            'uniqueMove': unique['move'] if unique else None, 'message': message, 'nodes': prover.nodes,
            'limitation': '不被短杀不等于能够保和或获胜；结论不覆盖更长变化。',
            'initialFen': board.root().fen(), 'history': [m.uci() for m in board.move_stack]}


def material_trace(board, moves):
    actor = board.turn
    value = lambda b: sum(VALUES[p.piece_type] * (1 if p.color == actor else -1) for p in b.piece_map().values())
    board = board.copy()
    initial = value(board)
    trace = [{'ply': 0, 'delta': 0}]
    captures = []
    for ply, uci in enumerate(moves, 1):
        move = chess.Move.from_uci(uci)
        if move not in board.legal_moves:
            raise ValueError('子力账本遇到非法变化。')
        victim = board.piece_at(move.to_square)
        if board.is_en_passant(move):
            victim = chess.Piece(chess.PAWN, not board.turn)
        if victim:
            captures.append({'ply': ply, 'piece': victim.symbol(), 'value': VALUES[victim.piece_type],
                             'own': victim.color == actor, 'square': chess.square_name(move.to_square)})
        board.push(move)
        trace.append({'ply': ply, 'delta': value(board) - initial})
    terminal_outcome = board.outcome()
    recaptures = []
    if moves and not terminal_outcome:
        last = chess.Move.from_uci(moves[-1])
        recaptures = [m.uci() for m in board.legal_moves if board.is_capture(m) and m.to_square == last.to_square]
    return {'trace': trace, 'minimum': min(t['delta'] for t in trace), 'final': trace[-1]['delta'],
            'captures': captures, 'exchangeOpen': not terminal_outcome and (board.is_check() or bool(recaptures)),
            'recaptures': recaptures, 'terminal': None if not terminal_outcome else terminal_outcome.result(),
            'winner': None if not terminal_outcome or terminal_outcome.winner is None else ('white' if terminal_outcome.winner else 'black')}


def sacrifice_explanation(board, score, first_score, best, first_best, proof_budget=None):
    """A material deficit is observable; intent and long-term causes are not."""
    from local_review import acceptable, exact, expected, mate_kind
    moves = score.get('pv', [])[:24]
    ledger = material_trace(board, moves)
    # Require the mover to have actually lost a minor piece or more in this line.
    own_loss = any(c['own'] and c['value'] >= 3 for c in ledger['captures'])
    if ledger['minimum'] > -2 or not own_loss:
        return None
    stable = all(exact(s) for s in (score, first_score, best, first_best)) and (
        abs(expected(score) - expected(first_score)) <= .03
        and abs(expected(best) - expected(first_best)) <= .03
        and mate_kind(score) == mate_kind(first_score))
    comparable = stable and acceptable(best, score) and acceptable(first_best, first_score)
    proof, category = None, 'unresolved'
    detail = f'在展示变化中，走棋方的子力账本一度减少 {abs(ledger["minimum"])} 分。'
    if not stable:
        detail += ' 两轮评价尚不稳定，不能据此判断弃子是否有补偿。'
    elif mate_kind(score) == 1 and comparable and moves:
        child = board.copy()
        child.push_uci(moves[0])
        prover = MateProver(proof_budget or ProofBudget(max_nodes=15_000, seconds=3))
        proof = prover.solve(child, board.turn, 5)
        if proof['value'] is True and check_certificate(child, board.turn, 5, proof):
            category = 'proven_mating_sacrifice'
            detail += ' 已遍历所需防守分支，证明第一步之后 5 个半回合内可强制将杀；不能把少子视为白送。'
        else:
            category = 'engine_supported_mating_sacrifice'
            detail += ' 两轮引擎均找到将杀；独立短杀证明未完成，仅标记为引擎支持的弃子进攻。'
    elif comparable and ledger['terminal'] == '1/2-1/2':
        category = 'drawing_sacrifice'
        detail += ' 展示分支以和棋结束；这说明该分支的和棋补偿，并不证明对手必须这样走。'
    elif ledger['exchangeOpen']:
        detail += ' 演示终点仍在将军或可直接回吃，交换尚未结束，暂不判断补偿。'
    elif comparable and ledger['final'] >= 0:
        category = 'temporary_investment'
        detail += ' 到演示终点子力已经追回；两轮评价也接近推荐走法。这是本分支中的暂时投入。'
    elif comparable and expected(score) >= .45 and expected(first_score) >= .45:
        category = 'engine_supported_compensation'
        detail += ' 子力尚未追回，但两轮评价维持竞争力且接近推荐走法；存在引擎支持的补偿。补偿来源尚不能可靠归因为某个位置因素。'
    elif stable and acceptable(best, score) is False and acceptable(first_best, first_score) is False:
        category = 'insufficient_compensation'
        detail += ' 两轮分析均显示它不如推荐方案，当前证据不足以支持这次子力投入。'
    else:
        detail += ' 即使接近最佳方案，也可能是败势中的选择，不能称为充分补偿。'
    return {'category': category, 'message': detail, 'ledger': ledger, 'stable': bool(stable),
            'scope': 'bounded_mate_proof' if category == 'proven_mating_sacrifice' else 'engine_and_branch',
            'certificate': proof, 'analysisIds': [s.get('id') for s in (score, first_score, best, first_best)],
            'line': moves, 'rootMove': moves[0] if moves else None}
