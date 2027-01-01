"""Unit tests on the computer, no Android needed: python test.py   (JDK 17, internet the first time)"""
import os, pathlib, shutil, subprocess, sys
from build import A, find_java
from libs import fetch
os.chdir(A); j = find_java(); out = A / 'out' / 'test'; shutil.rmtree(out, ignore_errors=True); out.mkdir(parents=True)
json = fetch('https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar', '3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed')
P = 'src/com/inkdesk/note/'
S = [P + 'model/' + x for x in 'Element Stroke ImageEl TextEl SoundEl Edit PageLog PageWriter Files Note InkLines'.split()] + \
    [P + x for x in 'rec/Recording rec/Outline rec/Resampler search/SearchText InkTrace T ink/StrokeBuilder ink/ShapeRecognizer sync/Http sync/Cloud sync/Dropbox sync/GoogleDrive sync/SyncEngine'.split()]
cp = os.pathsep.join((str(out), str(json)))
subprocess.run([str(j / 'javac'), '-encoding', 'UTF-8', '-nowarn', '-cp', str(json), '-d', str(out), *[x + '.java' for x in S], *map(str, sorted(pathlib.Path('test').glob('*.java')))], check=True)
T = [('CoreTest', out / 'data-core'), ('SyncTest', out / 'data-sync', 'dropbox'), ('SyncTest', out / 'data-sync', 'drive'), ('com.inkdesk.note.rec.RecTest', *sys.argv[1:]), ('LangTest',)]
R = [subprocess.Popen([str(j / 'java'), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', cp, *map(str, t)], stdin=subprocess.DEVNULL) for t in T]
bad = [t[0] for t, r in zip(T, R) if r.wait(120)]
sys.exit('FAILED: ' + ', '.join(bad) if bad else 0)
