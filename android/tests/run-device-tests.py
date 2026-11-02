"""Install and exercise only the disposable .qa application, never the user's app/data."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import time

p = argparse.ArgumentParser()
p.add_argument('--adb', type=Path, required=True)
p.add_argument('--serial', required=True)
p.add_argument('--output', type=Path, required=True)
# The suite exercises BYOK cloud behavior against a fake service, so it targets the
# standard flavor by default; the cn pure-tool flavor has no cloud path to test.
p.add_argument('--flavor', choices=['standard', 'cn'], default='standard')
a = p.parse_args()
root = Path(__file__).resolve().parents[1]
adb = [str(a.adb), '-s', a.serial]

def command(*args, timeout=90):
    return subprocess.check_output(adb + list(args), timeout=timeout, text=True, encoding='utf-8', errors='replace')

apk_main = f'app/build/outputs/apk/{a.flavor}/qa/app-{a.flavor}-qa.apk'
apk_test = f'app/build/outputs/apk/androidTest/{a.flavor}/qa/app-{a.flavor}-qa-androidTest.apk'
for apk in [apk_main, apk_test]:
    print(command('install', '-r', str(root / apk)), flush=True)

results = {}
for scenario in ['suite', 'start-kill', 'recover']:
    if scenario == 'recover': command('shell', 'am', 'force-stop', 'com.Johns0n.chessview.qa')
    proc = subprocess.Popen(adb + ['shell', 'am', 'instrument', '-w', '-e', 'scenario', scenario,
        'com.Johns0n.chessview.qa.test/androidx.test.runner.AndroidJUnitRunner'], stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')
    time.sleep(2)
    # Some OEMs defer the instrumented process until an Activity launch; bring only QA forward.
    command('shell', 'am', 'start', '-W', '-n', 'com.Johns0n.chessview.qa/com.mission9lab.chessreview.MainActivity')
    try: output, _ = proc.communicate(timeout=240)
    except subprocess.TimeoutExpired:
        proc.kill()
        command('shell', 'am', 'force-stop', 'com.Johns0n.chessview.qa')
        raise
    print(output, flush=True)
    assert 'OK (1 test)' in output and 'FAILURES' not in output and 'FAILED' not in output, scenario
    results[scenario] = output

a.output.parent.mkdir(parents=True, exist_ok=True)
report = {'model': command('shell', 'getprop', 'ro.product.model').strip(),
          'android': command('shell', 'getprop', 'ro.build.version.release').strip(),
          'qa_apk_sha256': hashlib.sha256((root / apk_main).read_bytes()).hexdigest(),
          'scenarios': results, 'user_application_modified': False}
a.output.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
print('Saved device evidence:', a.output)
