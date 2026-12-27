using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;

namespace RC2 {
  internal sealed class Result {
    public readonly string Title, Detail, Usb, App, Bridge, Accessibility;
    public readonly bool Ready, Done;
    public Result(string title, string detail, string usb = "未连接", string app = "待检测",
                  string bridge = "待检测", bool ready = false, bool done = false, string access = "待检测") {
      Title = title; Detail = detail; Usb = usb; App = app; Bridge = bridge; Ready = ready; Done = done;
      Accessibility = access;
    }
  }

  internal interface IAdb { string Run(string args); }

  internal sealed class Adb : IAdb {
    public readonly string PathToAdb;
    public Adb(string file) { PathToAdb = file; }

    public static string Locate() {
      string sdk = Environment.GetEnvironmentVariable("ANDROID_HOME");
      string alt = Environment.GetEnvironmentVariable("ANDROID_SDK_ROOT");
      string local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
      foreach (string root in new [] {sdk, alt, Path.Combine(local,"Android","Sdk"),
          Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),"Android"),
          AppDomain.CurrentDomain.BaseDirectory}) {
        if (String.IsNullOrWhiteSpace(root) || !Path.IsPathRooted(root)) continue;
        string file = Path.Combine(root, "platform-tools", "adb.exe");
        if (File.Exists(file)) return file;
      }
      foreach (string entry in (Environment.GetEnvironmentVariable("PATH") ?? "").Split(';')) {
        string dir = entry.Trim().Trim('"');
        if (dir.Length < 3 || !Regex.IsMatch(dir, @"^[a-zA-Z]:[\\/]")) continue;
        try {
          string file = Path.Combine(dir, "adb.exe");
          if (File.Exists(file)) return file;
        } catch (ArgumentException) {}
      }
      return null;
    }

    public string Run(string args) {
      var info = new ProcessStartInfo(PathToAdb, args) { UseShellExecute = false, CreateNoWindow = true,
         RedirectStandardOutput = true, RedirectStandardError = true, StandardOutputEncoding = Encoding.UTF8,
         StandardErrorEncoding = Encoding.UTF8, WorkingDirectory = Path.GetDirectoryName(PathToAdb) };
      info.EnvironmentVariables.Remove("ANDROID_SERIAL");
      info.EnvironmentVariables.Remove("ADB_SERVER_SOCKET");
      info.EnvironmentVariables.Remove("ANDROID_ADB_SERVER_ADDRESS");
      using (var proc = Process.Start(info)) {
        var output = proc.StandardOutput.ReadToEndAsync();
        var error = proc.StandardError.ReadToEndAsync();
      if (!proc.WaitForExit(args.Contains(" push ") ? 10000 : 6000)) {
          try { proc.Kill(); } catch {}
          throw new IOException("ADB 响应超时");
        }
        if (!Task.WaitAll(new Task[]{output,error},3000)) throw new IOException("ADB 响应超时。");
        if (proc.ExitCode != 0) throw new IOException((error.Result + " " + output.Result).Trim());
        return output.Result.Trim();
      }
    }
  }

  internal sealed class Device {
    const string Remote = "/data/local/tmp/rc2-xbox";
    const string Folder = "/data/local/tmp/rc2-global-activator";
    const string BridgeClass = "local.rc2.controls.GamepadBridgeMain";
    const string AppName = "local.rc2.xbox";
    const string Legacy = "1.1-global";
    const string Latest = "1.2-global";
    readonly IAdb adb;
    readonly Action<string> progress;
    readonly Stopwatch clock = new Stopwatch();
    string prefix, uid, version, access, stage;
    public Device(IAdb adb) : this(adb,delegate {}) {}
    public Device(IAdb adb, Action<string> progress) { this.adb = adb; this.progress = progress; }
    string Run(string cmd) {
      if (clock.ElapsedMilliseconds > 26000) throw new IOException("ADB 响应超时");
      return adb.Run(prefix + cmd);
    }
    string Shell(string cmd) { return Run("shell " + cmd); }
    string Read(string cmd) {
      try { return Shell(cmd); }
      catch (IOException e) {
        // Some files only exist when the bridge is live. A missing file is not a lost USB link.
        if (ConnectionError(e.Message) != null) throw;
        return "";
      }
    }
    void Step(string value) { stage = value; progress(value); }

    static Result ConnectionError(string text) {
      string msg = text.ToLowerInvariant();
      if (msg.Contains("unauthorized") || msg.Contains("authorizing"))
        return new Result("请在遥控器上允许 USB 调试", "解锁 RC 2，在授权窗口中选择「允许」。程序会自动重新检测。","等待授权");
      if (msg.Contains("more than one") || msg.Contains("multiple devices"))
        return new Result("检测到多台 USB 设备", "请只保留一台通过 USB 调试连接的 RC 2。","多台设备");
      if (msg.Contains("offline"))
        return new Result("遥控器处于离线状态", "请解锁遥控器并重新插拔 USB 数据线。","离线");
      if (msg.Contains("no devices") || msg.Contains("no device") || Regex.IsMatch(msg,@"device .+ not found"))
        return new Result("等待连接 RC 2", "请用 USB 数据线连接电脑与遥控器，并在遥控器上允许 USB 调试。");
      if (msg.Contains("超时") || msg.Contains("timeout") || msg.Contains("timed out"))
        return new Result("等待 ADB 响应超时","请检查 USB 连接，关闭占用调试端口的程序，然后点「重新检测」。","响应超时");
      if (msg.Contains("cannot connect to daemon") || msg.Contains("failed to start daemon") || msg.Contains("5037"))
        return new Result("电脑上的 ADB 服务无法启动","请关闭可能占用 5037 端口的程序，选择 Android SDK 中的 adb.exe 后重试。","服务异常");
      if (msg.Contains("closed") || msg.Contains("disconnected") || msg.Contains("connection reset") ||
          msg.Contains("protocol fault") || msg.Contains("broken pipe"))
        return new Result("USB 调试连接中断","请重新插拔 USB 数据线，并在遥控器上确认调试授权。","已断开");
      return null;
    }

    string CurrentPid(bool requireUid = false) {
      string pid = Read("cat " + Remote + ".pid");
      if (!Regex.IsMatch(pid, @"^[1-9][0-9]{1,7}$")) return "";
      string cmd = Read("cat /proc/" + pid + "/cmdline").Replace('\0',' ').Trim();
      string pattern = @"^/system/bin/app_process32 /system/bin " + Regex.Escape(BridgeClass) + " " +
                       (requireUid ? uid : @"\d{4,8}") + "$";
      return Regex.IsMatch(cmd, pattern) ? pid : "";
    }

    string RunningPid() {
      string pid = CurrentPid(true);
      if (pid.Length == 0) return "";
      string log = Read("head -c 4096 " + Remote + ".log");
      if (!log.Contains("Android dispatcher ready:") || log.Contains("FATAL EXCEPTION")) return "";
      string sockets = Read("grep rc2.xbox /proc/net/unix");
      if (sockets.Length > 0 && !sockets.Contains("rc2.xbox.global.v1")) return "";
      return pid;
    }

    Result Success(string pid) {
      string origin = Read("tr '\\000' '\\n' < /proc/" + pid + "/environ | grep '^CLASSPATH='");
      bool local = origin.Contains(AppName) && origin.Contains("/base.apk");
      bool pc = origin.Contains(Folder + "/bridge.jar") || origin.Contains(Remote + "-helper.jar");
      string title = local ? "遥控器已自动激活手柄" : pc ? "电脑已激活手柄" : "手柄服务正在运行";
      string detail = access == "已开启" ?
        "可以拔掉 USB 线。在遥控器上点击「启用输出」，再用「手柄检测」确认按键。" :
        "服务已就绪。请在遥控器上开启「RC2 全局手柄」的无障碍服务，再点击「启用输出」。";
      return new Result(title,detail,"已授权",version,local ? "本机激活" : pc ? "电脑激活" : "来源未知",false,true,access);
    }

    static void Extract(string resource, string to) {
      using (var input = Assembly.GetExecutingAssembly().GetManifestResourceStream(resource))
      using (var output = new FileStream(to, FileMode.CreateNew, FileAccess.Write,FileShare.None)) {
        if (input == null) throw new IOException("Missing resource");
        input.CopyTo(output);
      }
    }

    Result Failure(string reason, string hint) {
      return new Result(reason, hint, "已授权", version ?? "待检测", "未激活", false, false, access ?? "待检测");
    }

    Result Diagnose(string raw) {
      string text = raw.ToLowerInvariant();
      if (text.Contains("registration timed out"))
        return Failure("系统未识别虚拟手柄","注册手柄超时。请先退出其他虚拟手柄工具，重新激活。反复失败时请检查固件是否支持虚拟输入设备。");
      if (text.Contains("dispatch rejected") || text.Contains("inject_events"))
        return Failure("系统拒绝发送手柄输入","当前系统限制了模拟输入。请检查固件兼容性和电脑的 USB 调试授权。");
      if (text.Contains("address already in use") || text.Contains("eaddrinuse") || text.Contains("bridge busy"))
        return Failure("旧手柄服务还在运行","请等待几秒后重新检测。如果问题持续，重启遥控器后再激活。");
      if (text.Contains("no space left") || text.Contains("enospc"))
        return Failure("遥控器可用空间不足","请先释放遥控器的存储空间，然后重新激活。");
      if (text.Contains("permission denied") || text.Contains("not permitted") || text.Contains("securityexception") ||
          text.Contains("avc: denied") || text.Contains("read-only file system"))
        return Failure(stage + "时权限不足","系统拒绝了调试操作。请重新确认电脑授权，并检查固件是否允许启动辅助程序。");
      if (text.Contains("classnotfound") || text.Contains("noclassdeffound") || text.Contains("unable to open dex") ||
          text.Contains("could not find class"))
        return Failure("无法加载手柄程序","请重新激活以传输辅助程序。如果仍然失败，请检查固件的安卓运行环境。");
      if (text.Contains("nosuchmethod") || text.Contains("nosuchfield") || text.Contains("unsupportedoperation"))
        return Failure("当前固件缺少所需的系统接口","请核对遥控器型号和固件版本。该固件可能不支持手柄输入。");
      if (text.Contains("no such file") || text.Contains("not found") || text.Contains("missing tools"))
        return Failure("启动手柄所需的文件不完整","请检查遥控器固件中的输入工具是否齐全，然后重新激活。");
      if (text.Contains("missing resource"))
        return Failure("激活工具不完整","请重新下载或编译电脑端激活工具。");
      if (text.Contains("failed to copy") || text.Contains("cannot stat"))
        return Failure("未能传输手柄程序","请确认 USB 连接稳定，遥控器有可用空间，然后重新激活。");
      return Failure(stage + "未完成","没有收到可确认的启动结果。请保持 USB 连接，重新检测后再试。");
    }

    void Start(bool restart) {
      Step("准备手柄程序");
      string dir = Directory.CreateDirectory(Path.Combine(Path.GetTempPath(),"RC2-"+Guid.NewGuid().ToString("N"))).FullName;
      string jar = Path.Combine(dir,"bridge.jar"), sh = Path.Combine(dir,"start.sh");
      try {
        Extract("bridge.jar",jar);
        Extract("start.sh",sh);
        Step("传输手柄程序");
        Shell("mkdir -p " + Folder);
        Shell("chmod 700 " + Folder);
        Run("push \"" + jar + "\" " + Folder + "/bridge.new");
        Run("push \"" + sh + "\" " + Folder + "/start.new");
        Shell("chmod 400 " + Folder + "/bridge.new " + Folder + "/start.new");
        Shell("mv -f " + Folder + "/bridge.new " + Folder + "/bridge.jar");
        Shell("mv -f " + Folder + "/start.new " + Folder + "/start.sh");
        if (!restart && RunningPid().Length != 0) return;
        Step("启动手柄服务");
        string pid = CurrentPid();
        Shell("sh " + Folder + "/start.sh " + uid + (pid.Length > 0 ? " " + pid : ""));
      } finally {
        try { File.Delete(jar); File.Delete(sh); Directory.Delete(dir); } catch (IOException) {}
      }
    }

    public Result Check(bool activate, bool restart = false) {
      string serial;
      clock.Restart();
      try {
        Step("确认 USB 调试授权");
        serial = adb.Run("-d get-serialno");
        if (!Regex.IsMatch(serial, @"^[A-Za-z0-9_.-]{1,128}$") || serial == "unknown")
          return new Result("无法识别 USB 序列号","请重新连接一台已授权的 RC 2。","无法识别");
        prefix = "-s " + serial + " ";
        Step("核对遥控器型号");
        if (Shell("getprop ro.product.device") != "rc331")
          return new Result("当前设备不是 DJI RC 2", "此工具只支持设备代号为 rc331 的 RC 2，请检查连接。","型号不符");
        Step("检查手柄应用");
        var info = Shell("dumpsys package " + AppName);
        var user = Regex.Match(info, @"(?m)^\s*(?:userId|appId)=(\d{4,8})\b");
        string installed = Regex.Match(info, @"(?m)^\s*versionName=([^\s]+)").Groups[1].Value;
        if (info.Contains("Permission Denial") || info.Contains("SecurityException"))
          return new Result("无法读取应用信息","系统未允许调试接口读取已安装的应用。请重新确认 USB 调试授权。","已授权","无权限");
        if (installed.Length == 0)
          return new Result("未找到 RC2 全局手柄", "请先在遥控器上安装 RC2 全局手柄 1.1 或 1.2 版，然后重新检测。","已授权","未安装");
        if (installed != Legacy && installed != Latest)
          return new Result("手柄应用版本不匹配", "仅支持 RC2 全局手柄 1.1 和 1.2 版。UU 专用版和 RC Plus 2 版不适用。","已授权","版本不符");
        version = installed;
        if (!user.Success) return Failure("获取应用身份失败","请在遥控器上打开「RC2 全局手柄」，然后重新检测。");
        uid = user.Groups[1].Value;
        string services = Read("settings get secure enabled_accessibility_services");
        access = services.Length == 0 ? "未确认" :
          (services.Contains(AppName + "/local.rc2.controls.ControlService") ? "已开启" : "未开启");
        Step("检查手柄服务");
        string pid = RunningPid();
        if (pid.Length != 0 && !(activate && restart)) return Success(pid);
        if (!activate) return new Result("RC 2 已就绪", "请确认配对的飞行器已关机，然后点击「一键激活」。","已授权",version,"待激活",true,false,access);
        Start(restart);
        Step("验证手柄服务");
        var wait = Stopwatch.StartNew();
        while (wait.ElapsedMilliseconds < 9000) {
          Thread.Sleep(350);
          string current = RunningPid();
          if (current.Length > 0 && (!restart || current != pid)) {
            Thread.Sleep(500);
            if (RunningPid() == current) return Success(current);
          }
        }
        return Diagnose(Read("tail -c 4096 " + Remote + ".log"));
      } catch (IOException ex) {
        Result link = ConnectionError(ex.Message);
        if (link != null) return link;
        if (version == null) return new Result(stage + "失败","请检查 USB 数据线和调试授权，或选择 Android SDK 中的 adb.exe。","检测失败");
        return Diagnose(ex.Message);
      }
    }
  }
}
