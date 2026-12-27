"""Build and test both programs from the repository root on Windows."""
import os
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parent


def main():
    if os.name != "nt":
        raise SystemExit("Windows is required to compile the WPF activator.")
    main_bridge = ROOT / "src/local/rc2/controls/GamepadBridgeMain.java"
    win_bridge = ROOT / "windows/bridge/GamepadBridgeMain.java"
    if main_bridge.read_text(encoding="utf-8") != win_bridge.read_text(encoding="utf-8"):
        raise SystemExit("The Android and Windows bridge sources differ. Sync them before building.")
    for script, args in [("build.py", []), ("windows/build.py", ["--test"])]:
        subprocess.run([sys.executable, ROOT / script, *args], cwd=ROOT, check=True)
    print("Android: build/RC2-Global-Gamepad-debug.apk")
    print("Windows: windows/bin/RC2-Activator.exe")


if __name__ == "__main__":
    main()
