# SPDX-License-Identifier: GPL-3.0
"""Validate and run curated chess cases. Machine checks never sign human review."""
import argparse
import copy
import hashlib
import json
from pathlib import Path

import chess

from tactical_verification import MateProver, ProofBudget, check_certificate, defense_audit, material_trace

DEFAULT_CORPUS = Path(__file__).resolve().parent.parent / 'assets/teaching-corpus.json'


def load_corpus(path=DEFAULT_CORPUS):
    data = json.loads(Path(path).read_text(encoding='utf-8-sig'))
    ids, groups = set(), {}
    for case in data['cases']:
        if case['id'] in ids:
            raise ValueError('题库 ID 重复。')
        ids.add(case['id'])
        group = case['sourceGroup']
        if groups.setdefault(group, case['split']) != case['split']:
            raise ValueError('同一来源组泄漏到了开发集和保留集。')
        if not case.get('source', {}).get('reference'):
            raise ValueError('题库缺少来源。')
        board = case_board(case)
        if not board.is_valid():
            raise ValueError(f'{case["id"]}: 起始局面非法。')
        for uci in case.get('line', []):
            move = chess.Move.from_uci(uci)
            if move not in board.legal_moves:
                raise ValueError(f'{case["id"]}: 演示走法非法 {uci}。')
            board.push(move)
        case['fingerprint'] = fingerprint(case)
    return data


def fingerprint(case):
    return hashlib.sha256(json.dumps({k: v for k, v in case.items() if k not in ('review', 'fingerprint')},
                                     sort_keys=True, ensure_ascii=False).encode()).hexdigest()


def case_board(case):
    board = chess.Board(case['initialFen'])
    for uci in case.get('history', []):
        board.push_uci(uci)
    return board


def variants(case):
    """Color/rank mirror is rule-preserving. File mirror excludes castling rights."""
    variants = []
    for vertical, horizontal in ((False, False), (True, False), (False, True), (True, True)):
        original = chess.Board(case['initialFen'])
        if horizontal and original.castling_rights:
            continue
        mapped = original.mirror() if vertical else original.copy()
        if horizontal:
            mapped = mapped.transform(chess.flip_horizontal)
        mask = (56 if vertical else 0) ^ (7 if horizontal else 0)
        def transform_move(uci):
            move = chess.Move.from_uci(uci)
            return chess.Move(move.from_square ^ mask, move.to_square ^ mask, promotion=move.promotion).uci()
        item = copy.deepcopy(case)
        item['id'] += ('-color' if vertical else '') + ('-file' if horizontal else '')
        item['initialFen'] = mapped.fen()
        item['history'] = [transform_move(u) for u in case.get('history', [])]
        item['line'] = [transform_move(u) for u in case.get('line', [])]
        expected = item['expected']
        for key in ('move', 'uniqueMove'):
            if expected.get(key):
                expected[key] = transform_move(expected[key])
        if 'survivors' in expected:
            expected['survivors'] = sorted(transform_move(u) for u in expected['survivors'])
        if vertical:
            if 'attacker' in expected:
                expected['attacker'] = 'black' if expected['attacker'] == 'white' else 'white'
            if expected.get('terminal') in ('1-0', '0-1'):
                expected['terminal'] = '0-1' if expected['terminal'] == '1-0' else '1-0'
        item['baseId'] = case['id']
        item['fingerprint'] = fingerprint(item)
        variants.append(item)
    return variants


def check_case(case):
    board, expected = case_board(case), case['expected']
    if not board.is_valid():
        raise AssertionError('非法局面')
    kind = case['kind']
    if kind == 'material':
        actual = material_trace(board, case['line'])
    elif kind == 'legal':
        actual = {'legal': chess.Move.from_uci(expected['move']) in board.legal_moves}
    elif kind == 'mate':
        attacker = expected['attacker'] == 'white'
        proof = MateProver(ProofBudget(seconds=10, max_nodes=100_000)).solve(board, attacker, expected['plies'])
        actual = {'value': proof['value']}
        if not check_certificate(board, attacker, expected['plies'], proof):
            raise AssertionError('证书未通过独立重放或预算不足')
    elif kind == 'defense':
        actual = defense_audit(board, expected['horizon'], ProofBudget(seconds=10, max_nodes=100_000))
        actual['survivors'] = sorted(r['move'] for r in actual['rows'] if r['status'] == 'survives_horizon')
    else:
        raise ValueError('未知题库类型。')
    for key, value in expected.items():
        if key in ('attacker', 'plies', 'horizon', 'move'):
            continue
        if actual.get(key) != value:
            raise AssertionError(f'{key}: expected {value!r}, got {actual.get(key)!r}')
    return {'id': case['id'], 'baseId': case.get('baseId', case['id']), 'status': 'passed', 'split': case['split']}


def run_corpus(data, symmetry=True):
    results = []
    for case in data['cases']:
        for instance in variants(case) if symmetry else [case]:
            try:
                results.append(check_case(instance))
            except (AssertionError, ValueError) as exc:
                results.append({'id': instance['id'], 'baseId': case['id'], 'split': case['split'], 'status': 'failed', 'error': str(exc)})
    return {'originalCases': len(data['cases']), 'sourceGroups': len({c['sourceGroup'] for c in data['cases']}),
            'instances': len(results), 'passed': sum(r['status'] == 'passed' for r in results),
            'humanVerified': sum(c.get('review', {}).get('status') == 'verified' for c in data['cases']),
            'note': '通过的是规则回归断言，不是人类评审通过率或解释精确率。', 'results': results}


def save_review(directory, case, payload):
    if payload.get('fingerprint') != fingerprint(case):
        raise ValueError('题目已变更，请重新加载后验收。')
    reviewer, note = payload.get('reviewer', '').strip(), payload.get('note', '').strip()
    decision = payload.get('decision')
    if not reviewer or len(reviewer) > 80 or not note or len(note) > 2000:
        raise ValueError('请填写验收人和具体复核说明。')
    if decision not in ('verified', 'needs_changes', 'rejected'):
        raise ValueError('请选择明确的验收结论。')
    checks = payload.get('checks')
    if not isinstance(checks, list) or len(checks) != 3 or any(type(c) is not bool for c in checks):
        raise ValueError('请提交三项明确的复核检查。')
    if decision == 'verified' and not all(checks):
        raise ValueError('通过前需确认棋规、反例与措辞范围三项检查。')
    from datetime import datetime, timezone
    path = Path(directory) / 'corpus-reviews.json'
    records = json.loads(path.read_text(encoding='utf-8')) if path.exists() else []
    record = {'caseId': case['id'], 'fingerprint': fingerprint(case), 'reviewer': reviewer, 'note': note,
              'decision': decision, 'checks': payload.get('checks', []), 'at': datetime.now(timezone.utc).isoformat(),
              'method': 'user_attestation'}
    records.append(record)
    temp = path.with_suffix('.tmp')
    temp.write_text(json.dumps(records, ensure_ascii=False, indent=2), encoding='utf-8')
    temp.replace(path)
    return record


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--corpus', default=str(DEFAULT_CORPUS))
    parser.add_argument('--out')
    parser.add_argument('--no-symmetry', action='store_true')
    args = parser.parse_args()
    result = run_corpus(load_corpus(args.corpus), not args.no_symmetry)
    if args.out:
        Path(args.out).write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps({k: v for k, v in result.items() if k != 'results'}, ensure_ascii=False))
    for row in result['results']:
        if row['status'] == 'failed':
            print(json.dumps(row, ensure_ascii=False))
    raise SystemExit(int(result['passed'] != result['instances']))


if __name__ == '__main__':
    main()
