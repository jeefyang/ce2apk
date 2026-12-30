#!/usr/bin/env bash
# Run after tools/m0/build.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
BT="${BT:-${SDK:-/d/android_sdk}/build-tools/35.0.1}"
mkdir -p out
w=$(mktemp -d out/pc-test.XXXXXX)
trap 'rm -rf "$w"' EXIT
export TEST_DIR="$w"
export JAVA_PC="$JDK/bin/java" ALIGN_PC="$BT/zipalign"
if [[ $OSTYPE == msys* ]]; then
  JAVA_PC=$(cygpath -m "$JAVA_PC.exe")
  ALIGN_PC=$(cygpath -m "$ALIGN_PC.exe")
fi
bash tools/m0/dynboot.sh com.swordfish.lemuroid.app.LemuroidApplication "$w/dyn.dex"
python - <<'PY'
import hashlib, itertools, os, struct, subprocess, zlib
from pathlib import Path
from zipfile import ZipFile, ZIP_STORED, ZIP_DEFLATED

w = Path(os.environ['TEST_DIR'])
def run(tool, *args, code=0):
    p = subprocess.run([os.environ['JAVA_PC'], '-Dzipalign='+os.environ['ALIGN_PC'],
                        '-cp', 'tools/m0/build/classes', 'com.ce2apk.m0.'+tool, *args],
                       stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    assert p.returncode == code, p.stdout
    if not code:
        for line in p.stdout.splitlines():
            if b'STORED' in line or b'definal' in line:
                print(line.decode('ascii', 'replace'))

hello = 'tools/m0/fixtures/hello.apk'
apk = w/'patched.apk'
libs = {abi: Path('payload/native/out/libscan-'+abi+'.so') for abi in
        ('arm64-v8a','x86_64','armeabi-v7a')}
def patch(src, *args, code=0):
    run('PatchTool','patch',src,apk,'tools/m0/build/payload.dex','none',*args,code=code)
for group in itertools.permutations(libs,2):
    patch(hello, *(arg for abi in group for arg in ('--so',libs[abi])))
    with ZipFile(apk) as z:
        for abi in group:
            e = z.getinfo('lib/'+abi+'/libutil.so')
            assert e.compress_type == ZIP_STORED and z.read(e) == libs[abi].read_bytes()
    patch(hello,'--so',libs[group[0]],'--so',libs[group[0]],code=1)
arm = libs['arm64-v8a']
patch(hello,arm)
saved = w/'saved.apk'
apk.rename(saved)
patch(saved,'--dyn','--so',arm,code=1)
print('multi-so permutations, duplicate ABI, collision and legacy OK')

src = 'compat/apks/gba/lemuroid-v1.17.0.apk'
cls = 'com.swordfish.lemuroid.app.LemuroidApplication'
patch(src,code=3)
run('DexDefinal',src,apk,cls)
with ZipFile(src) as a, ZipFile(apk) as b:
    assert a.namelist() == b.namelist()
    for e in a.infolist():
        assert e.compress_type == b.getinfo(e.filename).compress_type
        if e.filename != 'classes2.dex':
            assert a.read(e) == b.read(e.filename)
    d = a.read('classes2.dex')
    result = b.read('classes2.dex')
def u(i): return struct.unpack_from('<I',d,i)[0]
for i in range(u(96)):
    p = u(100)+32*i
    j = u(u(60)+4*u(u(68)+4*u(p)))
    while d[j]&128: j += 1
    if d[j+1:d.index(0,j+1)] == ('L'+cls.replace('.','/')+';').encode():
        break
else: raise AssertionError(cls)
assert u(p+4)&16
expected = bytearray(d)
expected[p+4] ^= 16
expected[12:32] = hashlib.sha1(expected[32:]).digest()
struct.pack_into('<I',expected,8,zlib.adler32(expected[12:]))
assert result == expected
print('Lemuroid flags, SHA-1, Adler-32 and all other entries OK')
run('DexDefinal',apk,saved,cls)
assert saved.read_bytes() == apk.read_bytes()
run('DexDefinal',apk,saved,'missing.Test',code=4)
for idx,method in enumerate((ZIP_STORED,ZIP_DEFLATED),2):
    with ZipFile(saved,'w') as z:
        z.writestr('classes.dex',(w/'dyn.dex').read_bytes())
        name = f'classes{idx}.dex'
        z.writestr(name,d,method)
    run('DexDefinal',saved,apk,cls)
    with ZipFile(apk) as z:
        assert z.read(name) == expected and z.getinfo(name).compress_type == method
print('multi-dex, compression, non-final and missing class OK')
PY
