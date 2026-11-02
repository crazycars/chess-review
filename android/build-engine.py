"""Build the unmodified Stockfish sf_19 sources for Android arm64 with 16 KB ELF alignment.

Usage: py -3 android/build-engine.py --source <Stockfish-sf_19> --ndk <NDK 28.2.13676358>
The source tree must contain the official nn-1a298aa575a0.nnue network in src/.
No downloaded program is executed: only the installed NDK compiler and stripper.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
import tarfile

parser = argparse.ArgumentParser()
parser.add_argument('--source', type=Path, required=True)
parser.add_argument('--ndk', type=Path, required=True)
parser.add_argument('--source-archive', type=Path, help='Pinned sf_19 tar.gz; defaults to a sibling of the source directory')
parser.add_argument('--verify-only', action='store_true')
args = parser.parse_args()
root = Path(__file__).resolve().parent
source = args.source.resolve() / 'src'
source_archive = args.source_archive or (args.source.resolve().parent / 'stockfish-source-sf19.tar.gz')
source_hash = '519b653d0d1ffb96531d982ccbe5c6a19425e8388e0e3c2f70f34b424ab32d76'
assert hashlib.sha256(source_archive.read_bytes()).hexdigest() == source_hash, 'Source archive checksum mismatch'
with tarfile.open(source_archive) as archive:
    for member in archive.getmembers():
        if member.isfile():
            relative = Path(*Path(member.name).parts[1:])
            assert (source.parent / relative).read_bytes() == archive.extractfile(member).read(), str(relative) + ' differs from upstream'
net = source / 'nn-1a298aa575a0.nnue'
net_hash = '1a298aa575a085434d29027978dc36867fe9c5bcea9376654b7a8eba1e52dfc2'
assert hashlib.sha256(net.read_bytes()).hexdigest() == net_hash, 'NNUE checksum mismatch'
if args.verify_only:
    print('All upstream source files and the complete NNUE checksum match.')
    raise SystemExit(0)
tools = args.ndk.resolve() / 'toolchains/llvm/prebuilt/windows-x86_64/bin'
compiler = tools / 'clang++.exe'
sysroot = args.ndk.resolve() / 'toolchains/llvm/prebuilt/windows-x86_64/sysroot'
build = root / 'build/stockfish-16k'
build.mkdir(parents=True, exist_ok=True)
makefile = (source / 'Makefile').read_text()
sources = re.search(r'^SRCS = (.*?)(?=\n\n)', makefile, re.M | re.S)[1].replace('\\\n', ' ').split()
flags = ['--target=aarch64-linux-android26', '--sysroot=' + str(sysroot), '-std=c++17',
         '-O3', '-DNDEBUG', '-DIS_64BIT', '-DUSE_NEON', '-DUSE_POPCNT', '-DUSE_PREFETCH',
         '-march=armv8-a', '-fPIE', '-fno-exceptions', '-pthread']

def compile_one(name):
    output = build / (name.replace('/', '_') + '.o')
    command = [str(compiler), *flags, '-c', name, '-o', str(output)]
    result = subprocess.run(command, cwd=source, capture_output=True, text=True)
    if result.returncode:
        raise RuntimeError(name + ': ' + result.stderr)
    print('Compiled', name, flush=True)
    return output

with ThreadPoolExecutor(max_workers=4) as pool:
    objects = list(pool.map(compile_one, sources))
binary = build / 'libstockfish.so'
link_flags = ['-pie', '-static-libstdc++', '-Wl,-z,max-page-size=16384', '-Wl,-z,common-page-size=16384', '-Wl,--build-id=sha1']
subprocess.run([str(compiler), *flags, *link_flags, *map(str, objects), '-o', str(binary)], check=True)
subprocess.run([str(tools / 'llvm-strip.exe'), '--strip-all', str(binary)], check=True)
data = binary.read_bytes()
phoff = struct.unpack_from('<Q', data, 32)[0]
phsize, phnum = struct.unpack_from('<HH', data, 54)
alignments = [struct.unpack_from('<Q', data, phoff + i * phsize + 48)[0]
              for i in range(phnum) if struct.unpack_from('<I', data, phoff + i * phsize)[0] == 1]
assert min(alignments) >= 16384
destination = root / 'app/src/main/jniLibs/arm64-v8a/libstockfish.so'
destination.write_bytes(data)
metadata = {'version': 'Stockfish 19', 'release_tag': 'sf_19', 'license': 'GPL-3.0',
            'source_url': 'https://github.com/official-stockfish/Stockfish/tree/sf_19',
            'source_archive_url': 'https://codeload.github.com/official-stockfish/Stockfish/tar.gz/refs/tags/sf_19',
            'source_archive_sha256': source_hash,
            'network_url': 'https://media.githubusercontent.com/media/official-stockfish/networks/master/' + net.name,
            'network_sha256': net_hash, 'ndk': args.ndk.name, 'android_api': 26,
            'compiler_flags': flags, 'linker_flags': link_flags,
            'binary_sha256': hashlib.sha256(data).hexdigest(), 'elf_load_alignment': min(alignments),
            'note': 'Unmodified upstream source, rebuilt with Android NDK for arm64 NEON and 16 KB pages. See build-engine.py.'}
# Do not include machine-specific paths in the public build manifest.
metadata['compiler_flags'] = [x for x in flags if not x.startswith('--sysroot=')]
(root / 'stockfish-manifest.json').write_text(json.dumps(metadata, indent=2) + '\n', encoding='utf-8')
print('Verified and installed 16 KB engine:', metadata['binary_sha256'], flush=True)
