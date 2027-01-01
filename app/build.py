"""Builds Mohen without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.

Needs Python 3.9+, JDK 17 (JAVA_HOME or PATH) and an Android SDK (ANDROID_HOME) with platforms;android-30 and build-tools;34.0.0.
    python build.py                    out/mohen.apk, signed with a test key made on this computer
    python build.py --keystore K --password-file P [--alias mohen]
"""
import argparse, os, pathlib, shutil, subprocess, sys, zipfile
A = pathlib.Path(__file__).resolve().parent
WIN = os.name == 'nt'

def find_java():
    h = os.environ.get('JAVA_HOME')
    if h: return pathlib.Path(h) / 'bin'
    j = shutil.which('javac')
    if not j: raise SystemExit('JDK 17 not found: set JAVA_HOME')
    return pathlib.Path(j).resolve().parent

def run(*a):
    a = [str(x) for x in a]
    if subprocess.run(a, stdin=subprocess.DEVNULL).returncode: raise SystemExit(f'failed: {os.path.basename(a[0])} {a[1] if len(a) > 1 else ""}')

def files(d, ext): return sorted(str(f) for f in pathlib.Path(d).rglob('*' + ext))

def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('--keystore'); p.add_argument('--password-file'); p.add_argument('--alias', default='mohen')
    p.add_argument('--app', default=A, type=pathlib.Path, help='folder with AndroidManifest.xml, src, res, assets and stubs')
    p.add_argument('--libs', default=A / 'libs', type=pathlib.Path); p.add_argument('--out', default=A / 'out', type=pathlib.Path)
    o = p.parse_args(); app, libs, out = o.app.resolve(), o.libs.resolve(), o.out.resolve()
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    if not sdk: raise SystemExit('Android SDK not found: set ANDROID_HOME')
    bt, jar = pathlib.Path(sdk) / 'build-tools' / '34.0.0', pathlib.Path(sdk) / 'platforms' / 'android-30' / 'android.jar'
    for x in (bt, jar):
        if not x.exists(): raise SystemExit(f'missing {x}\ninstall it with: sdkmanager "platforms;android-30" "build-tools;34.0.0"')
    aapt, align, j = bt / 'aapt2', bt / 'zipalign', find_java()
    if not (libs / 'packages.txt').exists(): run(sys.executable, A / 'libs.py')
    r8 = libs / 'r8.jar'
    work = out / 'work'; shutil.rmtree(work, ignore_errors=True)
    for d in ('stubs', 'classes', 'dex', 'gen'): (work / d).mkdir(parents=True)

    # Libraries: compiled to dex and flat resources once.
    if not (libs / 'flat').is_dir():
        (libs / 'flat.part').mkdir(exist_ok=True)
        for r in sorted((libs / 'res').iterdir()): run(aapt, 'compile', '--dir', r, '-o', libs / 'flat.part' / (r.name + '.zip'))
        (libs / 'flat.part').rename(libs / 'flat')
    if not (libs / 'dex' / 'classes.dex').exists():
        (libs / 'dex').mkdir(exist_ok=True)
        run(j / 'java', '-Xmx3g', '-cp', r8, 'com.android.tools.r8.D8', '--release', '--min-api', '30', '--lib', jar, '--output', libs / 'dex', *files(libs / 'jars', '.jar'))

    # The libraries' components and permissions go into the manifest.
    m = (app / 'AndroidManifest.xml').read_text('utf8')
    perms = '\n'.join(f'<uses-permission android:name="{x}"/>' for x in (libs / 'permissions.txt').read_text().split())
    (work / 'AndroidManifest.xml').write_text(m.replace('<!--LIB_PERMISSIONS-->', perms).replace('<!--LIB_COMPONENTS-->', (libs / 'components.xml').read_text('utf8')), 'utf8')
    run(aapt, 'compile', '--dir', app / 'res', '-o', work / 'res.zip')
    apk = work / 'unaligned.apk'; link = []
    for z in files(libs / 'flat', '.zip'): link += ['-R', z]
    run(aapt, 'link', '-I', jar, '--manifest', work / 'AndroidManifest.xml', '--java', work / 'gen', '-A', libs / 'assets', '-A', app / 'assets', '--auto-add-overlay',
        '--extra-packages', (libs / 'packages.txt').read_text().strip(), '-o', apk, *link, '-R', work / 'res.zip')

    # Stubs are on the class path only and never packaged.
    run(j / 'javac', '-encoding', 'UTF-8', '--release', '8', '-Xlint:-options', '-cp', jar, '-d', work / 'stubs', *files(app / 'stubs', '.java'))
    src = work / 'sources.txt'; src.write_text('\n'.join('"' + f.replace('\\', '/') + '"' for f in files(app / 'src', '.java') + files(work / 'gen', '.java')), 'utf8')
    run(j / 'javac', '-encoding', 'UTF-8', '-source', '17', '-target', '17', '-Xlint:-options', '-nowarn', '-cp', os.pathsep.join(map(str, (jar, work / 'stubs', libs / 'jars' / '*'))), '-d', work / 'classes', f'@{src}')
    run(j / 'jar', '--create', '--file', work / 'classes.jar', '-C', work / 'classes', '.')
    run(j / 'java', '-cp', bt / 'lib' / 'd8.jar', 'com.android.tools.r8.D8', '--release', '--min-api', '30', '--lib', jar, '--classpath', work / 'stubs', '--output', work / 'dex', work / 'classes.jar')

    # classes.dex is our code, classes2.dex and up are the libraries.
    with zipfile.ZipFile(apk, 'a', zipfile.ZIP_DEFLATED) as z:
        for f in files(work / 'dex', '.dex'): z.write(f, os.path.basename(f))
        for n, f in enumerate(files(libs / 'dex', '.dex'), 2): z.write(f, f'classes{n}.dex')
        for f in files(libs / 'lib', '.so'): z.write(f, pathlib.Path(f).relative_to(libs).as_posix())
    run(align, '-f', '4', apk, work / 'aligned.apk')
    ks, pw = o.keystore, ['--ks-pass', f'file:{o.password_file}']
    if not ks:
        ks, pw = out / 'test.keystore', ['--ks-pass', 'pass:android']
        if not ks.exists(): run(j / 'keytool', '-genkeypair', '-keystore', ks, '-storepass', 'android', '-alias', o.alias, '-keyalg', 'RSA', '-keysize', '2048', '-validity', '20000', '-dname', 'CN=Mohen test')
    final = out / 'mohen.apk'
    run(j / 'java', '-jar', bt / 'lib' / 'apksigner.jar', 'sign', '--ks', ks, *pw, '--ks-key-alias', o.alias, '--v4-signing-enabled', 'false', '--out', final, work / 'aligned.apk')
    run(j / 'java', '-jar', bt / 'lib' / 'apksigner.jar', 'verify', final)
    print(f'built {final} ({final.stat().st_size} bytes)')

if __name__ == '__main__': main()
