"""Exercise the exact Python bridge and HTML assets packaged into Android."""
import ast
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SCRIPTS = ROOT / 'skills/chess-review-open/scripts'
ASSETS = ROOT / 'android/app/src/main/assets'
EXAMPLES = ROOT / 'skills/chess-review-open/examples'
sys.path[:0] = [str(SCRIPTS), str(ROOT / 'android/app/src/main/python')]
import android_bridge as bridge
from fallback_review import build_fallback_review
from pieces import PIECE_SVG


class ReviewPipelineTests(unittest.TestCase):
    def test_no_automatic_reporting_or_billing_sdk_in_byo_distribution(self):
        manifest = ET.parse(ROOT / 'android/app/src/main/AndroidManifest.xml')
        ns = '{http://schemas.android.com/apk/res/android}'
        metadata = {n.get(ns + 'name'): n.get(ns + 'value')
                    for n in manifest.findall('./application/meta-data')}
        self.assertNotIn('io.sentry.auto-init', metadata)
        gradle = (ROOT / 'android/app/build.gradle.kts').read_text(encoding='utf-8')
        self.assertNotIn('io.sentry:sentry-android', gradle)
        self.assertNotIn('com.android.billingclient:', gradle)

    def test_input_bounds_and_special_moves(self):
        with tempfile.TemporaryDirectory() as tmp:
            for text in ('not a game', 'x' * (256 * 1024 + 1)):
                with self.assertRaises(ValueError): bridge.prepare(text, tmp)
            positions = [
                ('7k/P7/8/8/8/8/8/7K w - - 0 1', 'a8=Q+'),
                ('7k/P7/8/8/8/8/8/7K w - - 0 1', 'a8=N'),
                ('7k/8/8/3pP3/8/8/8/7K w - d6 0 2', 'exd6'),
                ('r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1', 'O-O'),
                ('7k/5Q2/6K1/8/8/8/8/8 w - - 0 1', 'Qe6'),
            ]
            for fen, san in positions:
                with self.subTest(san=san):
                    text = f'[SetUp "1"]\n[FEN "{fen}"]\n\n1. {san} *'
                    result = json.loads(bridge.prepare(text, tmp))
                    self.assertEqual(result['verified_plies'], 1)

    def test_packaged_sources_parse_and_templates_match(self):
        for path in list(SCRIPTS.glob('*.py')) + list((ROOT / 'android/app/src/main/python').glob('*.py')):
            ast.parse(path.read_text(encoding='utf-8-sig'), filename=str(path))
        for name in ('review-template.html', 'library-template.html'):
            self.assertEqual((ASSETS / name).read_text(encoding='utf-8'),
                             (SCRIPTS.parent / 'assets' / name).read_text(encoding='utf-8'))

    def assert_scripts_parse(self, path):
        node = shutil.which('node')
        self.assertIsNotNone(node, 'Node is required to validate the shipped JavaScript')
        script = """const fs=require('fs'),vm=require('vm');
        for(const m of fs.readFileSync(process.argv[1],'utf8').matchAll(/<script([^>]*)>([\\s\\S]*?)<\\/script>/g)){
          if(!m[1].includes('application/json')) new vm.Script(m[2],{filename:process.argv[1]});
        }"""
        proc = subprocess.run([node, '-e', script, str(path)], capture_output=True, text=True, encoding='utf-8')
        self.assertEqual(proc.returncode, 0, proc.stderr)

    def test_bridge_ai_fixture_and_fallback_in_all_languages(self):
        for color in ('white', 'black'):
            for language in ('zh', 'en', 'ja'):
                with self.subTest(color=color, language=language), tempfile.TemporaryDirectory() as tmp:
                    work = Path(tmp)
                    pgn = (EXAMPLES / f'{color}.pgn').read_text(encoding='utf-8')
                    prep = json.loads(bridge.prepare(pgn, str(work)))
                    self.assertGreater(prep['verified_plies'], 0)
                    positions = json.loads((work / 'positions.json').read_text(encoding='utf-8'))
                    rows = []
                    for i in range(positions['plies']):
                        before, after = positions['states'][i:i+2]
                        rows.append({'ply': i, 'move': after['san'], 'is_user': before['color'] == color,
                                     'before': {'cp': 20, 'pv_uci': [after['from'] + after['to']]},
                                     'after': {'cp': -20}, 'loss_rank': 0})
                    analysis = {'rows': rows, 'refined_plies': [], 'score_pov': 'side_to_move'}
                    analysis_path = work / 'analysis.json'
                    analysis_path.write_text(json.dumps(analysis), encoding='utf-8')
                    prompt = json.loads(bridge.build_coach_prompt(str(work / 'positions.json'),
                        str(analysis_path), color, '2000-01-02', 'Asia/Shanghai', language))
                    self.assertIn('system', prompt)
                    self.assertIn('user', prompt)
                    schema, _ = json.JSONDecoder().raw_decode(prompt['system'].split(
                        'Required JSON structure and value types:\n', 1)[1])
                    self.assertEqual(schema['user_color'], color)
                    self.assertIs(type(schema['lessons'][0]['actual_plies']), int)
                    self.assertGreater(schema['lessons'][0]['actual_plies'], 0)
                    self.assertTrue(schema['lessons'][0]['fix'])
                    self.assertIsInstance(schema['overview'][0], str)
                    for mode in ('ai-fixture', 'fallback'):
                        config = (json.loads((EXAMPLES / f'{color}-review.json').read_text(encoding='utf-8'))
                                  if mode == 'ai-fixture' else build_fallback_review(
                                      analysis, color, '2000-01-02', language=language, positions=positions))
                        config['language'] = language
                        config_path = work / f'{mode}.json'
                        config_path.write_text(json.dumps(config, ensure_ascii=False), encoding='utf-8')
                        output = work / mode
                        result = json.loads(bridge.build_review_html(str(work / 'normalized.pgn'),
                            str(config_path), str(output), str(ASSETS / 'review-template.html'), str(analysis_path)))
                        page = Path(result['html'])
                        source = page.read_text(encoding='utf-8')
                        data, _ = json.JSONDecoder().raw_decode(source.split('const DATA=', 1)[1])
                        self.assertEqual(data['pieces'], PIECE_SVG)
                        self.assertEqual(len(data['states']), positions['plies'] + 1)
                        self.assertTrue(data['lessons'])
                        self.assertNotRegex(source, r'@@[A-Z_]+@@|[\ue000-\uf8ff]')
                        self.assert_scripts_parse(page)
                        library = json.loads(bridge.build_library_index(str(output), str(ASSETS / 'library-template.html'), language))
                        self.assertEqual(library['games'], 1)
                        self.assert_scripts_parse(output / 'index.html')
                        # A repeat attempt must preserve the published review rather than overwrite it.
                        with self.assertRaises(FileExistsError):
                            bridge.build_review_html(str(work / 'normalized.pgn'), str(config_path),
                                str(output), str(ASSETS / 'review-template.html'), str(analysis_path))
                        self.assertEqual(page.read_text(encoding='utf-8'), source)

    def test_fallback_rejects_missing_pv_without_unbound_text_variables(self):
        with self.assertRaisesRegex(ValueError, 'no legal engine PV'):
            build_fallback_review({'rows': []}, 'white', '2000-01-02', language='en')


if __name__ == '__main__':
    unittest.main()
