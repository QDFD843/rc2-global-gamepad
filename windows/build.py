"""Build the standalone Windows launcher. Requires Windows, JDK and Android SDK 35."""
import os
from pathlib import Path
import subprocess
from zipfile import ZipFile, ZIP_DEFLATED
import tempfile
import sys

root = Path(__file__).resolve().parent
fx = Path(os.environ['WINDIR']) / 'Microsoft.NET/Framework64/v4.0.30319'
sdk = Path(os.environ['ANDROID_HOME'])
jdk = Path(os.environ['JAVA_HOME']) / 'bin'
android = sdk / 'platforms/android-35/android.jar'
d8 = sdk / 'build-tools/35.0.0/d8.bat'
out = root / 'bin'
out.mkdir(exist_ok=True)


def run(*cmd):
    subprocess.run([str(arg) for arg in cmd], cwd=root, check=True)


def build():
    with tempfile.TemporaryDirectory(dir=out) as temp:
        tmp = Path(temp)
        classes = tmp / 'classes'
        classes.mkdir()
        run(jdk / 'javac.exe', '-encoding', 'UTF-8', '-source', '8', '-target', '8',
            '-classpath', android, '-d', classes, 'bridge/GamepadBridgeMain.java')
        with ZipFile(tmp / 'classes.jar', 'w') as jar:
            for f in sorted(classes.rglob('*.class')):
                jar.write(f, f.relative_to(classes).as_posix())
        run(d8, '--lib', android, '--min-api', '29', '--output', tmp, tmp / 'classes.jar')
        with ZipFile(out / 'bridge.jar', 'w', ZIP_DEFLATED) as jar:
            jar.write(tmp / 'classes.dex', 'classes.dex')
            jar.write(root / 'LICENSE', 'META-INF/LICENSE')
        (tmp/'start.sh').write_bytes((root/'bridge/start-helper.sh').read_bytes().replace(b'\r\n',b'\n'))
        refs = ['/r:' + str(fx / 'WPF' / (name + '.dll')) for name in
                ('PresentationCore','PresentationFramework','WindowsBase')]
        common = [fx / 'csc.exe', '/nologo', '/codepage:65001', '/optimize+',
                  '/resource:bin/bridge.jar,bridge.jar',
                  '/resource:' + str(tmp/'start.sh') + ',start.sh', '/resource:LICENSE,LICENSE']
        run(*common, '/target:winexe', '/out:bin/RC2-Activator.exe', '/r:System.Xaml.dll',
            *refs, '/resource:Window.xaml,Window.xaml', 'App.cs', 'Device.cs')
        if '--test' in sys.argv:
            run(*common, '/target:exe', '/out:bin/Tests.exe', 'Tests.cs', 'Device.cs')
            run(out / 'Tests.exe')


if __name__ == '__main__':
    build()
