#!/system/bin/sh
trap '' HUP
while read -r directive name value; do
 [ "$directive" = export ] || continue
 case "$name" in ANDROID_*|BOOTCLASSPATH|DEX2OATBOOTCLASSPATH|SYSTEMSERVERCLASSPATH) export "$name=$value";; esac
done < /init.environ.rc
unset LD_LIBRARY_PATH
export CLASSPATH=/data/local/tmp/rc2-xbox-helper.jar
/system/bin/setsid /system/bin/app_process32 /system/bin local.rc2.controls.GamepadBridgeMain "$1" </dev/null >/data/local/tmp/rc2-xbox.log 2>&1 &
