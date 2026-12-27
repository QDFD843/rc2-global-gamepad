param([string]$Serial)
$ErrorActionPreference='Stop'
$adb = (Get-Command adb -CommandType Application -ErrorAction Stop).Source
if(-not $Serial){$devices=@(& $adb devices | Select-String '^([^\s]+)\s+device$' | ForEach-Object {$_.Matches[0].Groups[1].Value});if($devices.Count -ne 1){throw 'Connect exactly one authorized RC2.'};$Serial=$devices[0]}
function Invoke-RC {& $adb -s $Serial @args;if($LASTEXITCODE){throw "ADB failed: $args"}}
if((Invoke-RC shell getprop ro.product.device).Trim() -ne 'rc331'){throw 'Expected rc331'}
$pidText=(& $adb -s $Serial shell cat /data/local/tmp/rc2-xbox.pid 2>$null | Out-String).Trim()
if($pidText -match '^\d+$'){$commandText=(& $adb -s $Serial shell cat "/proc/$pidText/cmdline" 2>$null | Out-String);if($commandText.Contains('local.rc2.controls.GamepadBridgeMain')){Invoke-RC shell kill $pidText}}
$info=Invoke-RC shell dumpsys package local.rc2.xbox | Out-String
$uidMatch=[regex]::Match($info,'userId=(\d+)');if(-not $uidMatch.Success){throw 'Install RC2-Global-Gamepad-debug.apk first'}
Invoke-RC push (Join-Path $PSScriptRoot 'rc2-xbox-helper.jar') /data/local/tmp/rc2-xbox-helper.jar
Invoke-RC push (Join-Path $PSScriptRoot 'start-helper.sh') /data/local/tmp/rc2-xbox-start.sh
Invoke-RC shell sh /data/local/tmp/rc2-xbox-start.sh $uidMatch.Groups[1].Value
$ready=$false
for($attempt=0;$attempt -lt 30;$attempt++){
 $bridgeLog=(& $adb -s $Serial shell cat /data/local/tmp/rc2-xbox.log 2>$null | Out-String)
 $runningPid=(& $adb -s $Serial shell cat /data/local/tmp/rc2-xbox.pid 2>$null | Out-String).Trim()
 if($runningPid -match '^\d+$' -and $bridgeLog.Contains('Android dispatcher ready:')){
  $liveCommand=(& $adb -s $Serial shell cat "/proc/$runningPid/cmdline" 2>$null | Out-String)
  if($liveCommand.Contains('local.rc2.controls.GamepadBridgeMain')){$ready=$true;break}
 }
 Start-Sleep -Milliseconds 100
}
if(-not $ready){throw "Local bridge did not become ready. $bridgeLog"}
Write-Host 'Local virtual controller activated. USB can be disconnected. Reactivate after RC reboot.'
