# SPDX-License-Identifier: GPL-3.0
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / 'skills' / 'chess-review-open' / 'scripts'
sys.path.insert(0, str(ROOT))

from classify import accuracy_from_cpls, annotate_rows, classify_cpl  # noqa: E402


class ClassifyTest(unittest.TestCase):
    def test_thresholds(self):
        self.assertEqual(classify_cpl(0), 'best')
        self.assertEqual(classify_cpl(20), 'excellent')
        self.assertEqual(classify_cpl(40), 'good')
        self.assertEqual(classify_cpl(80), 'inaccuracy')
        self.assertEqual(classify_cpl(150), 'mistake')
        self.assertEqual(classify_cpl(400), 'blunder')
        self.assertEqual(classify_cpl(0, is_book=True), 'book')

    def test_accuracy_perfect(self):
        self.assertEqual(accuracy_from_cpls([0, 0, 0]), 100.0)

    def test_android_mate_scores_flip_after_the_move(self):
        for mate_after, expected in ((-2, 'blunder'), (0, 'blunder'), (2, 'miss'), (None, 'miss')):
            analysis = {'score_pov': 'side_to_move', 'rows': [{
                'ply': 0, 'is_user': True, 'loss_rank': 250,
                'before': {'mate': 2}, 'after': {'mate': mate_after},
            }]}
            annotate_rows(analysis)
            self.assertEqual(analysis['rows'][0]['classification'], expected)

    def test_annotate_rows(self):
        analysis = {
            'rows': [
                {
                    'ply': 0,
                    'is_user': True,
                    'loss_rank': 5,
                    'before': {'mate': None, 'cp': 20},
                    'after': {'mate': None, 'cp': 15},
                },
                {
                    'ply': 1,
                    'is_user': False,
                    'loss_rank': 0,
                },
                {
                    'ply': 2,
                    'is_user': True,
                    'loss_rank': 250,
                    'before': {'mate': None, 'cp': 50},
                    'after': {'mate': None, 'cp': -200},
                },
            ]
        }
        acc = annotate_rows(analysis)
        self.assertIsNotNone(acc)
        self.assertEqual(analysis['rows'][0]['classification'], 'best')
        self.assertEqual(analysis['rows'][2]['classification'], 'blunder')
        self.assertIn('classification_counts', analysis)


if __name__ == '__main__':
    unittest.main()
