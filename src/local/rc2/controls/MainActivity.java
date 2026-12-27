package local.rc2.controls;

import android.app.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.Toast;
import java.io.*;
import java.util.*;
import org.json.*;

public class MainActivity extends Activity {
  private DashboardView ui;
  private SharedPreferences prefs;
  private final Handler clock = new Handler(Looper.getMainLooper());
  private boolean learning;
  private final Runnable countdown = new Runnable() {
    public void run() {
      if (!learning)
        return;
      if (ControlService.learnLabel == null) {
        ui.message(ControlService.learnUntil == 0 ? "已完成按键识别，请核对映射" : "识别已取消");
        learning = false;
      } else if (SystemClock.uptimeMillis() >= ControlService.learnUntil) {
        cancelLearn();
        ui.message("识别超时，请重新选择按键");
      } else
        clock.postDelayed(this, 150);
    }
  };
  public void onCreate(Bundle b) {
    super.onCreate(b);
    prefs = getSharedPreferences("controls", 0);
    ControlService.refreshConfig(this);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    getWindow().setBackgroundDrawable(
        new android.graphics.drawable.ColorDrawable(DashboardView.BG));
    ui = new DashboardView(this, this::action);
    setContentView(ui);
  }
  public void onWindowFocusChanged(boolean has) {
    super.onWindowFocusChanged(has);
    if (has)
      getWindow().getDecorView().setSystemUiVisibility(5894);
  }
  private void info(String title, String text) {
    new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(title)
        .setMessage(text)
        .setPositiveButton("知道了", null)
        .show();
  }
  private void cancelLearn() {
    learning = false;
    clock.removeCallbacks(countdown);
    synchronized (ControlService.class) {
      ControlService.learnLabel = ControlService.learnTarget = null;
      ControlService.learnUntil = 0;
    }
  }
  private void learn(String label, String target) {
    if (ControlService.instance == null) {
      access();
      return;
    }
    ControlService.pause("已暂停输出，请确认绑定后再启用");
    synchronized (ControlService.class) {
      ControlService.learnUntil = SystemClock.uptimeMillis() + 10000;
      ControlService.learnTarget = target;
      ControlService.learnLabel = label;
    }
    learning = true;
    clock.post(countdown);
  }
  private void bind(String label, String t) {
    ControlService.pause("映射已修改，请确认后重新启用输出");
    String id = ControlService.labelId(this, label);
    if (id == null && !t.equals("取消绑定")) {
      learn(label, t);
      return;
    }
    try {
      JSONObject map = new JSONObject(prefs.getString("buttons", "{}"));
      if (t.equals("取消绑定")) {
        if (id != null)
          map.remove(id);
        ui.message(label + " 已取消绑定");
      } else {
        map.put(id, t);
        ui.message(label + " 已绑定到 " + t + "，请重新启用输出");
      }
      prefs.edit().putString("buttons", map.toString()).apply();
      ControlService.refreshConfig(this);
    } catch (Exception e) {
      info("映射保存失败", "无法读取原有按键设置。请先导出记录，再恢复默认映射。");
    }
  }
  private void reset(boolean clear) {
    new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
        .setTitle(clear ? "清空按键映射？" : "恢复默认按键？")
        .setMessage(clear ? "保留摇杆和拨轮输入，清除全部按键绑定。"
                          : "将覆盖自定义绑定。C1 对应 A，C2 对应 B，录像对应 LB，拍照对应 "
                            + "RB，返航/暂停对应 START。")
        .setNegativeButton("取消", null)
        .setPositiveButton("确认",
            (d, w) -> {
              ControlService.pause("映射已修改，请重新启用输出");
              SharedPreferences.Editor edit = prefs.edit();
              if (clear)
                edit.putString("buttons", "{}");
              else {
                JSONObject labels = new JSONObject(), map = new JSONObject();
                String[] keys = {"A", "B", "LB", "RB", "START"};
                try {
                  for (int i = 0; i < keys.length; i++) {
                    String label = DashboardView.LABELS[i];
                    labels.put("mcu:" + label, label);
                    map.put("mcu:" + label, keys[i]);
                  }
                } catch (Exception e) {
                  return;
                }
                edit.putString("labels", labels.toString()).putString("buttons", map.toString());
              }
              edit.apply();
              ControlService.refreshConfig(this);
              ui.settings = false;
              ui.message(clear ? "按键绑定已清空" : "已恢复默认按键");
            })
        .show();
  }
  private void access() {
    try {
      startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
    } catch (Exception e) {
      info("无法打开系统设置", "请手动进入系统设置，找到无障碍服务并开启「RC2 全局手柄」。");
    }
  }
  private void action(String id) {
    if (id.equals("cancel")) {
      cancelLearn();
      ui.message("已取消识别");
      return;
    }
    if (learning)
      cancelLearn();
    String key = ui.picker;
    ui.picker = null;
    if (id.startsWith("bind:") && key != null) {
      bind(key, id.substring(5));
      return;
    }
    switch (id) {
      case "close":
        return;
      case "settings":
        ui.settings = true;
        break;
      case "back":
        ui.settings = false;
        break;
      case "learn":
        learn(key, null);
        break;
      case "access":
        access();
        break;
      case "test":
        startActivity(new Intent(this, GamepadTestActivity.class));
        break;
      case "toggle":
        if (ControlService.output) {
          ControlService.pause("");
          ui.message("已暂停输出，所有通道已归零");
        } else if (ControlService.instance == null)
          access();
        else if (!ControlService.enable())
          ui.settings = true;
        else
          ui.message("已启用输出，请勿同时操作飞行器");
        break;
      case "retry":
        if (ControlService.connected)
          action("test");
        else if (ControlService.instance == null)
          access();
        else if (ControlService.autoActivate)
          ControlService.requestRetry();
        else
          info("电脑激活",
              "用 USB 数据线连接电脑和 RC 2，允许 USB 调试。在电脑打开 "
              + "RC2-Activator.exe，点击「一键激活」。完成后返回首页启用输出。");
        break;
      case "auto":
        prefs.edit().putBoolean("autoActivate", !ControlService.autoActivate).apply();
        ControlService.refreshConfig(this);
        ControlService.requestRetry();
        toast(ControlService.autoActivate ? "本机自动激活已开启"
                                          : "已关闭自动激活，当前连接不受影响");
        break;
      case "slow":
      case "mid":
      case "fast":
        prefs.edit().putInt("period", id.equals("fast") ? 10 : id.equals("mid") ? 16 : 40).apply();
        ControlService.refreshConfig(this);
        break;
      case "plus":
      case "minus":
        int d = Math.min(12, Math.max(0, ControlService.dead + (id.equals("plus") ? 1 : -1)));
        prefs.edit().putInt("dead", d).apply();
        ControlService.refreshConfig(this);
        break;
      case "clear":
      case "defaults":
        reset(id.equals("clear"));
        break;
      case "about":
        info("RC2 全局手柄  1.2",
            "仅用于地面游戏与模拟器，请先关闭配对的飞行器。\n\n应用在本机使用无障碍服务处理按键，按"
            + "键记录保存在本机。不使用时可关闭服务。\n\nMIT 许可证 · 社区独立项目");
        break;
      case "record":
        StringBuilder lines = new StringBuilder();
        synchronized (ControlService.class) {
          for (JSONObject row : ControlService.observed.values())
            lines.append(row.optString("keyName"))
                .append("    扫描码 ")
                .append(row.optInt("scanCode"))
                .append('\n');
        }
        info("已识别的按键", lines.length() == 0 ? "请先按一下遥控器实体按键" : lines.toString());
        break;
      case "export":
        try {
          Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
          i.setType("application/json");
          i.putExtra(Intent.EXTRA_TITLE, "RC2-Xbox-mapping.json");
          startActivityForResult(i, 1);
        } catch (Exception ex) {
          info("无法导出", "系统缺少文件选择器，请检查系统文件管理服务。");
        }
        break;
      default:
        if (Arrays.asList(DashboardView.LABELS).contains(id))
          ui.picker = id;
    }
    ui.invalidate();
  }
  private void toast(String s) {
    Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
  }
  protected void onActivityResult(int req, int result, Intent data) {
    super.onActivityResult(req, result, data);
    if (req == 1 && result == RESULT_OK && data != null) {
      new Thread(() -> {
        try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
          out.write(ControlService.export(this).toString(2).getBytes("UTF-8"));
          runOnUiThread(() -> toast("已导出按键和通道记录"));
        } catch (Exception e) {
          runOnUiThread(() -> toast("导出失败，请检查存储空间和目录权限"));
        }
      }, "export").start();
    }
  }
  public void onBackPressed() {
    if (learning)
      action("cancel");
    else if (ui.picker != null)
      action("close");
    else if (ui.settings)
      action("back");
    else
      super.onBackPressed();
  }
  protected void onResume() {
    super.onResume();
    ControlService.foreground = true;
    ui.resume();
  }
  protected void onPause() {
    cancelLearn();
    ControlService.foreground = false;
    ui.pause();
    super.onPause();
  }
}
