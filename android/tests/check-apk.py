"""Read-only APK gate: native page alignment and absence of unwanted SDK classes."""
import argparse
import hashlib
import json
import struct
import zipfile
from pathlib import Path

p = argparse.ArgumentParser()
p.add_argument('apk', type=Path)
a = p.parse_args()
native = {}
with zipfile.ZipFile(a.apk) as apk:
    for name in apk.namelist():
        if name.startswith('lib/') and name.endswith('.so'):
            b = apk.read(name)
            assert b[:5] == b'\x7fELF\x02', name
            start = struct.unpack_from('<Q', b, 32)[0]
            size, count = struct.unpack_from('<HH', b, 54)
            align = [struct.unpack_from('<Q', b, start + i * size + 48)[0] for i in range(count)
                     if struct.unpack_from('<I', b, start + i * size)[0] == 1]
            assert align and min(align) >= 16384, name + ': needs 16 KB rebuild'
            native[name] = min(align)
        elif name.endswith('.dex'):
            dex = apk.read(name)
            for sdk in [b'Lio/sentry/', b'Lcom/android/billingclient/']:
                assert sdk not in dex, 'Unexpected SDK: ' + sdk.decode()
    assert len(native) >= 9
print(json.dumps({'apk': str(a.apk), 'sha256': hashlib.sha256(a.apk.read_bytes()).hexdigest(),
                  'native_alignments': native, 'unwanted_sdks_absent': True}, indent=2))
