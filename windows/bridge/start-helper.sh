#!/system/bin/sh
trap '' HUP
case "$1" in ''|*[!0-9]*) exit 1 ;; esac
for util in /system/bin/app_process32 /system/bin/setsid /system/bin/hid; do
  [ -f "$util" ] || { echo 'missing tools' >&2; exit 2; }
done
jar=/data/local/tmp/rc2-global-activator/bridge.jar
[ -r "$jar" ] || { echo 'missing tools' >&2; exit 2; }

# Only stop a previously verified process belonging to the RC2 bridge.
# Recheck both its PID file and exact command line immediately before the signal.
if [ -n "$2" ]; then
  case "$2" in *[!0-9]*|0|1) exit 3 ;; esac
  pidfile=/data/local/tmp/rc2-xbox.pid
  [ "$(cat "$pidfile" 2>/dev/null)" = "$2" ] || exit 0
  cmd="$(tr '\000' ' ' < "/proc/$2/cmdline" 2>/dev/null)"
  echo "$cmd" | grep -Eq '^/system/bin/app_process32 /system/bin local\.rc2\.controls\.GamepadBridgeMain [0-9]+ *$' || exit 0
  kill "$2" || exit 3
  i=0
  while [ -d "/proc/$2" ]; do
    [ "$i" -lt 50 ] || { echo 'bridge busy' >&2; exit 4; }
    sleep 0.03
    i=$((i+1))
  done
  [ "$(cat "$pidfile" 2>/dev/null)" = "$2" ] || exit 0
fi
while read -r directive name value; do
 [ "$directive" = export ] || continue
 case "$name" in ANDROID_*|BOOTCLASSPATH|DEX2OATBOOTCLASSPATH|SYSTEMSERVERCLASSPATH) export "$name=$value";; esac
done < /init.environ.rc
unset LD_LIBRARY_PATH
export CLASSPATH="$jar"
/system/bin/setsid /system/bin/app_process32 /system/bin local.rc2.controls.GamepadBridgeMain "$1" </dev/null >/data/local/tmp/rc2-xbox.log 2>&1 &
