using System;
using System.IO;
using System.Reflection;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Threading;
using Microsoft.Win32;

[assembly:AssemblyTitle("RC2 全局手柄激活工具")]
[assembly:AssemblyVersion("1.2.0.0")]
[assembly:AssemblyProduct("RC2 Global Gamepad Activator")]
[assembly:AssemblyCopyright("2026 RC2 Global Gamepad contributors · MIT")]

namespace RC2 {
  internal sealed class App {
    internal readonly Window View;
    readonly Button refresh, activate, select;
    readonly DispatcherTimer timer = new DispatcherTimer();
    string path, installed="待检测", access="待检测";
    bool busy, active;
    internal App() {
      using (Stream xaml = Assembly.GetExecutingAssembly().GetManifestResourceStream("Window.xaml"))
        View = (Window)XamlReader.Load(xaml);
      refresh = (Button)View.FindName("Refresh");
      activate = (Button)View.FindName("Activate");
      select = (Button)View.FindName("SelectAdb");
      timer.Interval = TimeSpan.FromSeconds(2.5);
      timer.Tick += delegate { Check(false); };
      refresh.Click += delegate { Check(false); };
      activate.Click += delegate {
        if (active && MessageBox.Show(View,"重启会短暂中断手柄输入。请确认飞行器已关机，继续吗？",
          "重新激活", MessageBoxButton.YesNo,MessageBoxImage.Question,MessageBoxResult.No) != MessageBoxResult.Yes) return;
        Check(true);
      };
      select.Click += delegate {
        timer.Stop();
        var dlg = new OpenFileDialog { Title="选择 Android SDK 平台工具中的 adb.exe",Filter="安卓调试工具|adb.exe",CheckFileExists=true };
        if (dlg.ShowDialog(View) == true && String.Equals(Path.GetFileName(dlg.FileName),"adb.exe",StringComparison.OrdinalIgnoreCase)) {
          path = dlg.FileName;
        }
        Check(false);
      };
      View.Loaded += delegate { Check(false); };
      View.Closed += delegate { timer.Stop(); };
    }
    [STAThread] static void Main() {
      var application = new Application();
      var app = new App();
      application.Run(app.View);
    }
    void Text(string id, string value) { ((TextBlock)View.FindName(id)).Text = value; }
    internal void Show(Result r) {
      Text("Status",r.Title); Text("Hint",r.Detail);
      Text("Usb",r.Usb); Text("App",r.App); Text("Bridge",r.Bridge);
      Text("Accessibility",r.Accessibility);
      installed = r.App;
      access = r.Accessibility;
      ((TextBlock)View.FindName("Accessibility")).Foreground =
        new SolidColorBrush((Color)ColorConverter.ConvertFromString(r.Accessibility=="未开启" ? "#AA5700" : "#162640"));
      var dot = (System.Windows.Shapes.Ellipse)View.FindName("Dot");
      dot.Fill = new SolidColorBrush((Color)ColorConverter.ConvertFromString(r.Done || r.Ready ? "#14977F" :
        (r.Usb=="未连接" || r.Bridge=="正在启动" ? "#2C74D8" : "#D4841F")));
      active = r.Done;
      activate.Content = r.Done ? "重新激活" : r.Bridge=="正在启动" ? "正在激活…" : "一键激活";
      activate.IsEnabled = r.Ready || r.Done;
      refresh.IsEnabled = select.IsEnabled = !busy;
      select.ToolTip = path ?? "请选择 Android SDK 平台工具目录下的 adb.exe";
    }
    async void Check(bool start) {
      if (busy) return;
      bool restart = start && active;
      busy=true; timer.Stop();
      if (start) Show(new Result("正在启动手柄服务","请保持数据线连接，等待手柄服务启动并完成检查。","已授权",installed,"正在启动",false,false,access));
      refresh.IsEnabled = select.IsEnabled = activate.IsEnabled = false;
      Action<string> step = delegate(string title) {
        if (start) View.Dispatcher.BeginInvoke(new Action(delegate {if (busy) Text("Status","正在" + title + "…");}));
      };
      Result result;
      try {
        if (!File.Exists(path)) path = Adb.Locate();
        if (path == null) result = new Result("未找到 ADB", "请点击下方「选择 ADB」，选择 Android SDK 的 platform-tools 文件夹中的 adb.exe。","缺少 ADB");
        else result = await Task.Run(() => new Device(new Adb(path),step).Check(start, restart));
      } catch (System.ComponentModel.Win32Exception) {
        result = new Result("电脑无法运行 ADB","请确认 adb.exe 及其配套文件完整，点击「选择 ADB」指定正确的程序。","检测失败");
      } catch (UnauthorizedAccessException) {
        result = new Result("电脑拒绝访问文件","请检查当前账户对临时目录和 ADB 工具目录的读写权限。","检测失败");
      } catch (Exception) {
        result = new Result("无法完成检测","请检查 ADB 路径和系统权限，再点击「重新检测」。","检测失败");
      }
      busy=false;
      if (!View.IsLoaded) return;
      Show(result);
      if (!result.Done && !result.Ready && !start && path != null && result.App=="待检测" &&
          result.Usb!="检测失败" && result.Usb!="连接失败" && result.Usb!="型号不符") timer.Start();
    }
  }
}
