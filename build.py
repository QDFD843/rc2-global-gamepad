"""Build a locally signed debug APK using the Android SDK and a JDK."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "build"
WINDOWS = os.name == "nt"


def run(*command):
    subprocess.run([str(arg) for arg in command], cwd=ROOT, check=True)


def main():
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
    java = os.getenv("JAVA_HOME")
    if not sdk or not java:
        raise SystemExit("Set ANDROID_HOME and JAVA_HOME first.")
    java_bin = Path(java) / "bin"
    platform = Path(sdk) / "platforms/android-35/android.jar"
    tools = Path(sdk) / "build-tools/35.0.0"
    exe = ".exe" if WINDOWS else ""
    script = ".bat" if WINDOWS else ""
    javac = java_bin / ("javac" + exe)
    keytool = java_bin / ("keytool" + exe)
    d8 = tools / ("d8" + script)
    aapt = tools / ("aapt" + exe)
    align = tools / ("zipalign" + exe)
    signer = tools / ("apksigner" + script)
    for path in (platform, javac, keytool, d8, aapt, align, signer):
        if not path.is_file():
            raise SystemExit(f"Required file missing: {path}")

    OUT.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=OUT) as temp:
        tmp = Path(temp)
        classes = tmp / "classes"
        classes.mkdir()
        dex = tmp / "dex"
        dex.mkdir()
        sources = sorted((ROOT / "src").rglob("*.java"))
        run(javac, "-encoding", "UTF-8", "-source", "8", "-target", "8",
            "-classpath", platform, "-d", classes, *sources)
        with ZipFile(tmp / "input.jar", "w") as jar:
            for item in sorted(classes.rglob("*.class")):
                jar.write(item, item.relative_to(classes).as_posix())
        run(d8, "--lib", platform, "--min-api", "29", "--output", dex, tmp / "input.jar")
        apk = tmp / "unsigned.apk"
        run(aapt, "package", "-f", "-M", "AndroidManifest.xml", "-I", platform,
            "-S", "res", "-F", apk)
        with ZipFile(apk, "a") as archive:
            archive.write(dex / "classes.dex", "classes.dex")
            archive.write(ROOT / "LICENSE", "assets/LICENSE")
        with ZipFile(tmp / "rc2-xbox-helper.jar", "w", ZIP_DEFLATED) as jar:
            jar.write(dex / "classes.dex", "classes.dex")
            jar.write(ROOT / "LICENSE", "META-INF/LICENSE")
        run(align, "-f", "-p", "4", apk, tmp / "aligned.apk")

        # A disposable debug identity for this checkout only. Never use it for releases.
        key = OUT / "debug.keystore"
        os.environ["RC2_DEBUG_PASS"] = "android"
        if not key.exists():
            run(keytool, "-genkeypair", "-keystore", key, "-alias", "androiddebugkey",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
                "-dname", "CN=Android Debug,O=Android,C=US",
                "-storepass:env", "RC2_DEBUG_PASS", "-keypass:env", "RC2_DEBUG_PASS")
        signed = tmp / "RC2-Global-Gamepad-debug.apk"
        run(signer, "sign", "--ks", key, "--ks-key-alias", "androiddebugkey",
            "--ks-pass", "env:RC2_DEBUG_PASS", "--key-pass", "env:RC2_DEBUG_PASS",
            "--out", signed, tmp / "aligned.apk")
        run(signer, "verify", "--verbose", signed)
        for item in (signed, tmp / "rc2-xbox-helper.jar"):
            shutil.copyfile(item, OUT / item.name)
        for item in ("Activate-Local-Gamepad.ps1", "start-helper.sh"):
            shutil.copyfile(ROOT / "tools" / item, OUT / item)
        print(f"Verified debug build: {OUT / signed.name}")


if __name__ == "__main__":
    main()
