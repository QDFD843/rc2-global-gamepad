using System;
using System.IO;
using System.Text.RegularExpressions;

namespace RC2 {
  // In-memory ADB responses only. No commands are sent to USB or to the actual ADB server.
  internal sealed class MockAdb : IAdb {
    public int Writes;
    public string ConnectError = "", Model = "rc331", Version = "1.2-global", Pid = "",
      PathType = "pc", LaunchError = "", Log = "", ConnectionUid = "10034";
    public bool Accessibility = true, OldPid, NoStart, BrokenSocket;
    public string Run(string args) {
      if (args == "-d get-serialno") {
        if (ConnectError.Length != 0) throw new IOException(ConnectError);
        return "USB123";
      }
      if (!args.StartsWith("-s USB123 ")) throw new Exception("Wrong USB target");
      string command = args.Substring(10);
      if (command.StartsWith("shell ")) command = command.Substring(6);
      if (command == "getprop ro.product.device") return Model;
      if (command == "dumpsys package local.rc2.xbox")
        return Version.Length == 0 ? "Unable to find package" : "  userId=10034\n versionName=" + Version;
      if (command == "settings get secure enabled_accessibility_services")
        return Accessibility ? "local.rc2.xbox/local.rc2.controls.ControlService" : "null";
      if (command == "cat /data/local/tmp/rc2-xbox.pid") {
        if (Pid.Length == 0) throw new IOException("No such file or directory");
        return Pid;
      }
      if (command == "cat /proc/" + Pid + "/cmdline")
        return OldPid ? "/system/bin/unrelated" :
          "/system/bin/app_process32\0/system/bin\0local.rc2.controls.GamepadBridgeMain\0" + ConnectionUid + "\0";
      if (command.StartsWith("tr ") && command.Contains("environ")) {
        if (PathType == "pc") return "CLASSPATH=/data/local/tmp/rc2-global-activator/bridge.jar";
        if (PathType == "local") return "CLASSPATH=/data/app/local.rc2.xbox-example/base.apk";
        throw new IOException("Permission denied");
      }
      if (command.StartsWith("head -c ") || command.StartsWith("tail -c ")) return Log;
      if (command.StartsWith("grep rc2.xbox")) return BrokenSocket ? "rc2.xbox.uhid.v1" : "rc2.xbox.global.v1";
      Writes++;
      if (command.StartsWith("mkdir ") || command.StartsWith("mv ") || command.StartsWith("chmod ")) return "";
      if (command.StartsWith("push ")) {
        string local = command.Split('"')[1];
        if (!File.Exists(local) || new FileInfo(local).Length < 100) throw new Exception("Missing packaged file");
        return "";
      }
      if (command.StartsWith("sh /data/local/tmp/rc2-global-activator/start.sh 10034")) {
        if (OldPid && command.EndsWith(" " + Pid)) throw new Exception("Unrelated PID selected");
        if (LaunchError.Length != 0) throw new IOException(LaunchError);
        if (!NoStart) {
          Log = "Android dispatcher ready: device=6";
          Pid = "1804";
          ConnectionUid = "10034";
          OldPid = false;
        }
        return "";
      }
      throw new Exception("Unexpected command " + command);
    }
  }

  internal static class Tests {
    static int Count;
    static void Verify(bool ok, string name) {
      if (!ok) throw new Exception("FAILED " + name);
      Console.WriteLine("OK " + name);
      Count++;
    }
    static void CheckOnly(MockAdb adb, string expected) {
      Result r = new Device(adb).Check(false);
      Verify(adb.Writes==0 && (r.Title + r.Detail + r.Bridge).Contains(expected),expected);
    }
    static void TestError(string error, string expected) {
      Result r = new Device(new MockAdb {LaunchError=error}).Check(true);
      Verify(!r.Done && r.Title.Contains(expected),error);
    }
    static void Main() {
      CheckOnly(new MockAdb { ConnectError = "error: no devices found" }, "等待连接");
      CheckOnly(new MockAdb { ConnectError = "unauthorized" }, "允许 USB");
      CheckOnly(new MockAdb { ConnectError = "device offline" }, "离线");
      CheckOnly(new MockAdb { ConnectError = "more than one device" }, "多台");
      CheckOnly(new MockAdb { ConnectError = "ADB 响应超时" }, "响应超时");
      CheckOnly(new MockAdb { ConnectError = "failed to start daemon" }, "服务无法启动");
      CheckOnly(new MockAdb { Model = "not_rc331" }, "当前设备不是");
      CheckOnly(new MockAdb { Version = "" }, "未找到");
      CheckOnly(new MockAdb { Version = "1.0-RC2-local" }, "版本不匹配");
      CheckOnly(new MockAdb { Version = "1.1-global" }, "已就绪");
      CheckOnly(new MockAdb { Version = "1.2-global" }, "已就绪");
      var running = new MockAdb { Pid = "3221", Log = "Android dispatcher ready: device=5" };
      CheckOnly(running,"电脑激活");
      running.PathType = "local";
      CheckOnly(running,"本机激活");
      running.PathType = "unknown";
      CheckOnly(running,"来源未知");
      running.Accessibility = false;
      CheckOnly(running,"无障碍服务");
      running.BrokenSocket = true;
      CheckOnly(running,"待激活");
      running.BrokenSocket = false;
      running.ConnectionUid = "10555";
      CheckOnly(running,"待激活");
      running.ConnectionUid = "10034";
      running.PathType = "pc";
      Result existing = new Device(running).Check(true);
      Verify(existing.Done && running.Writes==0,"already active");
      Result restarted = new Device(running).Check(true,true);
      Verify(restarted.Done && running.Pid=="1804" && running.Writes>0,"restart");
      Result started = new Device(new MockAdb { OldPid=true, Pid="123" }).Check(true);
      Verify(started.Done,"ignore unrelated PID");
      TestError("Permission denied","权限不足");
      TestError("No space left on device","可用空间不足");
      TestError("ClassNotFoundException","无法加载");
      TestError("Address already in use","旧手柄服务");
      TestError("axis dispatch rejected","系统拒绝");
      TestError("device offline","离线");
      TestError("broken pipe","中断");
      var timeout = new MockAdb {NoStart=true, Log="Virtual controller registration timed out"};
      var timed = new Device(timeout).Check(true);
      Verify(!timed.Done && timed.Title.Contains("系统未识别"),"registration timeout");
      Console.WriteLine(Count + " checks passed");
    }
  }
}
