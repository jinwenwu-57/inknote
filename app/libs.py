"""Downloads the third-party libraries and unpacks them into libs/ (jars, arm64 code, resources, assets).
build.py runs it once; run it again after changing LIBS. Finds the Maven dependencies itself (the highest version wins)."""
import hashlib, os, pathlib, re, shutil, urllib.error, urllib.request, zipfile, xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
LIBS = ['com.google.mlkit:digital-ink-recognition:19.0.0', 'com.google.mlkit:translate:17.0.3', 'io.legere:pdfiumandroid:2.0.3',
        'com.tom-roush:pdfbox-android:2.0.27.0']
# Offline speech recognition (Apache-2.0), its voice detector (MIT) and the dex compiler (BSD), with their SHA-256.
SHERPA = ('https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar', '0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087')
VAD = ('https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.int8.onnx', 'c36d490aff5ab924ca6c7aeec4d8f6bd3d22db6fa17611b9c5b17eae58ac3a20')
R8 = ('https://dl.google.com/dl/android/maven2/com/android/tools/r8/9.6.3/r8-9.6.3.jar', '1b6a1ae2e088c7821256c71e1e5df7b0d0b1e4ed397bede779bfe116754895ac')
REPOS = ['https://dl.google.com/dl/android/maven2/', 'https://repo1.maven.org/maven2/']
A = pathlib.Path(__file__).resolve().parent
OUT = (A / 'libs').as_posix(); CACHE = pathlib.Path(os.environ.get('MOHEN_CACHE', A / '.cache')).as_posix()

def save(f, d):
    os.makedirs(CACHE, exist_ok=True)
    with open(f + '.part', 'wb') as o: o.write(d)
    os.replace(f + '.part', f)

def fetch(url, sha):
    """A single file with a known checksum."""
    f = f'{CACHE}/{url.rsplit("/", 1)[1]}'
    if not os.path.exists(f): save(f, urllib.request.urlopen(urllib.request.Request(url, headers={'User-Agent': 'mohen-build'}), timeout=120).read())
    if hashlib.sha256(open(f, 'rb').read()).hexdigest() != sha: os.remove(f); raise SystemExit(f'wrong checksum: {url}')
    return f

def get(path):
    f = f"{CACHE}/{path.replace('/', '_')}"
    if os.path.exists(f): return open(f, 'rb').read()
    for r in REPOS:
        try:
            d = urllib.request.urlopen(urllib.request.Request(r + path, headers={'User-Agent': 'mohen-build'}), timeout=60).read()
            save(f, d); return d
        except urllib.error.HTTPError as e:
            if e.code not in (403, 404): raise
    return None

def base(g, a, v): return f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}"
def ver(v): return [(0, int(x)) if x.isdigit() else (-1, x) for x in re.split(r'[.\-+]', v)]
def pom(g, a, v):
    d = get(base(g, a, v) + '.pom')
    if d is None: raise SystemExit(f'no pom for {g}:{a}:{v}')
    t = ET.fromstring(re.sub(rb'xmlns="[^"]+"', b'', d, count=1)); props = {'project.version': v, 'project.groupId': g}
    for p in t.findall('properties/*'): props[p.tag] = (p.text or '').strip()
    par = t.find('parent'); managed = {}
    if par is not None:
        _, psub, pm = pom(par.findtext('groupId'), par.findtext('artifactId'), par.findtext('version')); props = {**psub.props, **props}; managed = dict(pm)
    sub = lambda s: re.sub(r'\$\{([^}]+)\}', lambda m: props.get(m[1], m[0]), s or '').strip()
    sub.props = props
    for x in t.findall('dependencyManagement/dependencies/dependency'):
        managed[sub(x.findtext('groupId')), sub(x.findtext('artifactId'))] = sub(x.findtext('version'))
    return t, sub, managed

def lower(f):
    """Some libraries are built for Java 21; our JDK is 17. The bytecode is the same, only the version number differs."""
    z = zipfile.ZipFile(f); items = [(i, z.read(i)) for i in z.infolist()]; z.close()
    if not any(i.filename.endswith('.class') and d[7] > 61 for i, d in items): return
    with zipfile.ZipFile(f, 'w', zipfile.ZIP_DEFLATED) as o:
        for i, d in items: o.writestr(i.filename, d[:7] + bytes([61]) + d[8:] if i.filename.endswith('.class') and d[7] > 61 else d)

def main():
    best, todo = {}, [tuple(x.split(':')) for x in LIBS]
    while todo:
        g, a, v = todo.pop(); k = (g, a)
        if k in best and ver(best[k]) >= ver(v): continue
        best[k] = v
        t, sub, m = pom(g, a, v)
        for d in t.findall('dependencies/dependency'):
            if (d.findtext('scope') or 'compile') not in ('compile', 'runtime') or d.findtext('optional') == 'true': continue
            dg, da = sub(d.findtext('groupId')), sub(d.findtext('artifactId')); dv = sub(d.findtext('version')) or m.get((dg, da), '')
            dv = dv.strip('[]()').split(',')[0]
            if dv: todo.append((dg, da, dv))

    def library(k):
        g, a = k; v = best[k]
        for e in ('aar', 'jar'):
            d = get(base(g, a, v) + '.' + e)
            if d: return k, e, len(d)
        return k, None, 0
    with ThreadPoolExecutor(8) as ex: found = sorted(ex.map(library, best))
    for (g, a), e, n in found:
        if e is None: raise SystemExit(f'not found: {g}:{a}:{best[g, a]}')

    shutil.rmtree(OUT, ignore_errors=True)
    for d in ('jars', 'lib/arm64-v8a', 'res', 'assets'): os.makedirs(f'{OUT}/{d}')
    packages, comps, perms = [], {}, set()
    # Their classes are part of the newer kotlin-stdlib.
    DROP = {'kotlin-stdlib-common', 'kotlin-stdlib-jdk7', 'kotlin-stdlib-jdk8'}
    for (g, a), e, _ in found:
        v = best[g, a]; f = f'{CACHE}/{g.replace(".", "_")}_{a}_{v}_{a}-{v}.{e}'
        if a in DROP: continue
        if e == 'jar':
            shutil.copy(f, f'{OUT}/jars/{a}.jar'); continue
        z = zipfile.ZipFile(f)
        for i in z.infolist():
            n = i.filename
            if n.endswith('/'): continue
            if n == 'classes.jar': t = f'jars/{a}.jar'
            elif n.startswith('libs/') and n.endswith('.jar'): t = f'jars/{a}-{os.path.basename(n)}'
            elif n.startswith('jni/arm64-v8a/'): t = 'lib/arm64-v8a/' + os.path.basename(n)
            elif n.startswith('assets/'): t = n
            elif n.startswith('res/'): t = f'res/{a}/' + n[4:]
            else: continue
            d = z.read(i)
            # Attributes newer than Android 11, unknown to the android-30 platform we link against.
            if t.startswith('res/') and n.endswith('.xml'): d = re.sub(rb'<attr name="android:lStar"\s*/>', b'', d)
            os.makedirs(os.path.dirname(f'{OUT}/{t}'), exist_ok=True); open(f'{OUT}/{t}', 'wb').write(d)
        m = z.read('AndroidManifest.xml').decode()
        perms.update(re.findall(r'<uses-permission[^>]*android:name="([^"]+)"', m))
        app = re.search(r'<application(?:[^>]*[^/])?>(.*)</application>', m, re.S)
        for x in ET.fromstring('<a xmlns:android="A" xmlns:tools="T">' + re.sub(r'<!--.*?-->', '', app[1], flags=re.S) + '</a>') if app else ():
            # The same service declared by several libraries is one service with all their meta-data.
            have = comps.setdefault((x.tag, x.get('{A}name')), x)
            if have is not x:
                names = {c.get('{A}name') for c in have}
                have.extend(c for c in x if c.get('{A}name') not in names)
        if z.read('R.txt').strip(): packages.append(re.search(r'package="([^"]+)"', z.read('AndroidManifest.xml').decode())[1])
    # Offline speech recognition (Apache-2.0) and its voice detector.
    z = zipfile.ZipFile(fetch(*SHERPA))
    open(f'{OUT}/jars/sherpa-onnx.jar', 'wb').write(z.read('classes.jar'))
    open(f'{OUT}/lib/arm64-v8a/libsherpa-onnx-jni.so', 'wb').write(z.read('jni/arm64-v8a/libsherpa-onnx-jni.so'))
    shutil.copy(fetch(*VAD), f'{OUT}/assets/silero_vad.int8.onnx')
    shutil.copy(fetch(*R8), f'{OUT}/r8.jar')
    for j in os.listdir(OUT + '/jars'): lower(f'{OUT}/jars/{j}')
    ET.register_namespace('android', 'A')
    xml = '\n'.join(re.sub(r' (xmlns:\w+|\w+:ignore|ns\d+:\w+)="[^"]*"', '', ET.tostring(x, encoding='unicode')).strip() for x in comps.values())
    open(f'{OUT}/components.xml', 'w', encoding='utf8').write(xml.replace('${applicationId}', 'com.inkdesk.note'))
    open(f'{OUT}/permissions.txt', 'w').write('\n'.join(sorted(x for x in perms if '$' not in x)))
    open(f'{OUT}/versions.txt', 'w').write(''.join(f'{g}:{a}:{best[g, a]}\n' for (g, a), e, _ in found))
    # Last, because its presence means that all of this is complete.
    open(f'{OUT}/packages.txt', 'w').write(':'.join(sorted(set(packages))))
    print(len(os.listdir(OUT + '/jars')), 'jars;', os.listdir(OUT + '/lib/arm64-v8a'), os.listdir(OUT + '/res'), len(packages), 'R packages')

if __name__ == '__main__': main()
