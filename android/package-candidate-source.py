"""Create an allow-listed Android source snapshot, excluding credentials and user data."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import zipfile

p = argparse.ArgumentParser()
p.add_argument('--stockfish-source', type=Path, required=True)
p.add_argument('--stockfish-archive', type=Path, required=True)
p.add_argument('--output', type=Path, required=True)
a = p.parse_args()
root = Path(__file__).resolve().parent.parent
if a.output.exists(): raise FileExistsError('Choose a new output filename; existing snapshots are immutable.')
paths = subprocess.check_output(['git', 'ls-files', '--cached', '--others', '--exclude-standard', '-z'], cwd=root).decode().split('\0')
files = {}
for name in sorted(set(paths)):
    rel = Path(name)
    if not name or not (root / rel).is_file() or (root / rel).is_symlink(): continue
    if not (name.startswith(('android/', 'skills/chess-review-open/', 'tests/', 'docs/', '.github/')) or name in ['LICENSE', 'COPYING', 'README.md', '.gitignore']): continue
    if any(x in rel.parts for x in ['build', '.gradle', 'node_modules', '__pycache__', 'work-parity', 'engine-cache']): continue
    if name.startswith('skills/chess-review-open/vendor/') and rel.suffix not in ['.json', '.md', '.txt', '.py']: continue
    if rel.name in ['local.properties', 'gradle.properties', 'signing.json'] or rel.name.startswith('.env') or rel.suffix in ['.p12', '.jks', '.keystore', '.apk', '.aab', '.pyc']: continue
    files[name] = root / rel
# The local pure-Python dependency is necessary for an offline Gradle dependency input.
for wheel in (root / 'android/app/libs').glob('*.whl'): files[wheel.relative_to(root).as_posix()] = wheel
for file in a.stockfish_source.rglob('*'):
    if file.is_file(): files['third_party/Stockfish-sf_19/' + file.relative_to(a.stockfish_source).as_posix()] = file
files['third_party/stockfish-source-sf19.tar.gz'] = a.stockfish_archive
manifest = {'base_git_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root).decode().strip(),
            'working_tree_snapshot': True, 'version': '1.3.0-rc1',
            'files': {name: hashlib.sha256(file.read_bytes()).hexdigest() for name, file in files.items()}}
a.output.parent.mkdir(parents=True, exist_ok=True)
with zipfile.ZipFile(a.output, 'x', compression=zipfile.ZIP_DEFLATED, compresslevel=6) as archive:
    for name, file in files.items(): archive.write(file, name)
    archive.writestr('android/gradle.properties', 'org.gradle.jvmargs=-Xmx3g -Dfile.encoding=UTF-8\nandroid.useAndroidX=true\nandroid.nonTransitiveRClass=true\nkotlin.code.style=official\n')
    for wheel in (root / 'android/app/libs').glob('*.whl'):
        with zipfile.ZipFile(wheel) as dependency:
            for name in dependency.namelist():
                archive.writestr('third_party/python-chess/' + name, dependency.read(name))
    archive.writestr('SOURCE-MANIFEST.json', json.dumps(manifest, indent=2))
    archive.writestr('SOURCE-BUILD.txt', '''Android 1.3.0-rc1 local source snapshot (not a published git tag).
Read android/README.md and docs/STORE_RELEASE.md. Obtain JDK 17, Python 3.11,
Android Platform/Build Tools 35 and NDK 28.2.13676358; set your SDK local.properties.
On Windows rebuild the bundled engine:
py -3 android/build-engine.py --source third_party/Stockfish-sf_19 --ndk <NDK directory>
Then build debug with android/gradlew.bat -p android assembleDebug.
The compiler verifies unmodified upstream sources and complete NNUE hashes first.
For a release use your own private signing configuration; secrets are deliberately absent.
Gradle/Chaquopy dependencies are fetched by their pinned build configuration.
Stockfish source/weights and pure-Python chess sources/licenses are under third_party/.
Public operator metadata and corresponding source hosting are still pending.
''')
with zipfile.ZipFile(a.output) as archive:
    assert archive.testzip() is None
print(json.dumps({'source_snapshot': str(a.output), 'files': len(files), 'bytes': a.output.stat().st_size,
                  'sha256': hashlib.sha256(a.output.read_bytes()).hexdigest()}, indent=2))
