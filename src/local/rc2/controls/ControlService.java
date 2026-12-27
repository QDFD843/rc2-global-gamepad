package local.rc2.controls;
import android.accessibilityservice.*;
import android.content.*;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.*;
import android.view.*;
import android.view.accessibility.*;
import java.io.*;
import java.util.*;
import org.json.*;

public class ControlService extends AccessibilityService {
  public static volatile ControlService instance;
  public static volatile int[] channels = {1024, 1024, 1024, 1024, 1024, 1024};
  public static volatile long sampleAt, samples;
  public static volatile boolean output;
  public static volatile String status = "等待开启本工具无障碍服务", localStatus = "未连接";
  public static volatile String learnTarget, learnLabel;
  public static volatile long learnUntil, keyRevision;
  private final HandlerThread archiveThread = new HandlerThread("rc2-key-archive");
  private Handler archiveHandler;
  private final Runnable archive = () -> persistRecords();
  public static final LinkedHashMap<String, JSONObject> observed = new LinkedHashMap<>();
  public static final HashSet<String> pressed = new HashSet<>();
  public static final ArrayList<JSONObject> history = new ArrayList<>();
  private final HashSet<String> captured = new HashSet<>();
  static volatile boolean connected, foreground, autoActivate = true;
  static volatile int period = 10, dead = 3, hz, retries;
  static volatile long gap;
  static volatile String buttonWarning = "", pauseReason = "", source = "";
  static volatile long lastKeyAt;
  static volatile String lastButton = "";
  private static final ArrayDeque<Integer> edges = new ArrayDeque<>();
  private static int heldMask;
  private static JSONObject bindings = new JSONObject();
  private static long revision;
  private volatile boolean retry;
  private long window, count, maxGap;
  private static final String[] MCU_NAMES = {"C1", "C2", "拍照", "录像", "返航/暂停"};
  private static final int[] MASKS = {0x400, 0x800, 0x40, 0x10000, 0x30};
  private static final String[] NAMES = {"UP", "DOWN", "LEFT", "RIGHT", "START", "BACK", "LS", "RS",
      "LB", "RB", "GUIDE", "", "A", "B", "X", "Y", "LT", "RT"};
  static int interval() {
    return (output || foreground) ? period : 40;
  }
  static String samplingIssue() {
    if (instance == null)
      return "请先开启无障碍服务";
    if (!fresh() && status.equals("摇杆数据正常"))
      return "采样已中断，请检查连接，必要时重开无障碍服务";
    return status;
  }
  static boolean fresh() {
    return instance != null && sampleAt > 0 && SystemClock.uptimeMillis() - sampleAt < 300;
  }
  static synchronized void refreshConfig(Context ctx) {
    SharedPreferences pref = ctx.getSharedPreferences("controls", 0);
    int value = pref.getInt("period", 10);
    period = (value == 40 || value == 16) ? value : 10;
    dead = Math.min(12, Math.max(0, pref.getInt("dead", 3)));
    autoActivate = pref.getBoolean("autoActivate", true);
    try {
      bindings = new JSONObject(pref.getString("buttons", "{}"));
    } catch (Exception e) {
      bindings = new JSONObject();
    }
    keyRevision++;
    signal();
  }
  static synchronized void signal() {
    revision++;
    ControlService.class.notifyAll();
  }
  static synchronized void requestRetry() {
    if (instance != null && !connected) {
      instance.retry = true;
      localStatus = "正在重新检查连接";
      signal();
    }
  }
  private int priorMcu = -1;
  private volatile long mcuButtonsAt;
  private McuReader reader;
  private volatile boolean running;
  private Thread sender;
  public void onServiceConnected() {
    if (running)
      return;
    instance = this;
    running = true;
    archiveThread.start();
    archiveHandler = new Handler(archiveThread.getLooper());
    status = "正在等待第一组摇杆数据";
    connected = output = false;
    sampleAt = samples = hz = retries = 0;
    window = SystemClock.uptimeMillis();
    pauseReason = buttonWarning = source = "";
    localStatus = "正在连接手柄服务";
    clear();
    keyRevision++;
    if (!getSharedPreferences("controls", 0).contains("rc2Defaults"))
      getSharedPreferences("controls", 0)
          .edit()
          .putString("buttons",
              "{\"mcu:C1\":\"A\",\"mcu:C2\":\"B\",\"mcu:拍照\":\"RB\",\"mcu:录像\":\"LB\",\"mcu:"
                  + "返航/暂停\":\"START\"}")
          .putString("labels",
              "{\"mcu:C1\":\"C1\",\"mcu:C2\":\"C2\",\"mcu:拍照\":\"拍照\",\"mcu:录像\":\"录像\","
                  + "\"mcu:返航/暂停\":\"返航/暂停\"}")
          .putBoolean("rc2Defaults", true)
          .apply();
    synchronized (ControlService.class) {
      try {
        JSONArray saved =
            new JSONArray(getSharedPreferences("controls", 0).getString("observed", "[]"));
        for (int i = 0; i < saved.length(); i++) {
          JSONObject row = saved.getJSONObject(i);
          observed.put(row.getString("id"), row);
        }
      } catch (Exception ignored) {
      }
    }

    refreshConfig(this);
    reader = new McuReader(new McuReader.Listener() {
      public void values(int[] c) {
        if (!running)
          return;
        long now = SystemClock.uptimeMillis();
        if (sampleAt > 0)
          maxGap = Math.max(maxGap, now - sampleAt);
        boolean changed = !Arrays.equals(c, channels);
        channels = c;
        sampleAt = now;
        status = "摇杆数据正常";
        samples++;
        count++;
        if (now - window >= 1000) {
          gap = maxGap;
          hz = Math.round(count * 1000f / (now - window));
          if (foreground || output)
            android.util.Log.i(
                "RC2Frames", "input_hz=" + hz + " max_gap_ms=" + maxGap + " retries=" + retries);
          window = now;
          count = 0;
          maxGap = 0;
        }
        if (output && changed)
          signal();
      }
      public void buttons(byte[] b) {
        mcuButtons(b);
      }
      public void error(String e) {
        status = e;
        retries++;
      }
    });
    sender = new Thread(() -> sendLoop(), "rc2-gamepad-output");
    sender.start();
  }
  // RC2 button state is delivered by the MCU, including C1/C2 and the combined return key.
  private synchronized void mcuButtons(byte[] b) {
    if (b.length < 5)
      return;
    mcuButtonsAt = SystemClock.uptimeMillis();
    int bits = (b[0] & 0x70) | ((b[2] & 0x0c) << 8) | ((b[1] & 1) << 16);
    int before = priorMcu;
    priorMcu = bits;
    if (before == bits)
      return;
    if (before < 0)
      before = 0;
    String[] names = MCU_NAMES;
    int[] masks = MASKS;
    for (int i = 0; i < names.length; i++)
      if ((before & masks[i]) != (bits & masks[i]))
        mcuRecord(names[i], (bits & masks[i]) != 0);
  }
  private void mcuRecord(String label, boolean down) {
    synchronized (ControlService.class) {
      try {
        String id = "mcu:" + label;
        JSONObject row = new JSONObject()
                             .put("id", id)
                             .put("keyCode", -1)
                             .put("keyName", label)
                             .put("scanCode", 0)
                             .put("device", "RC2 MCU")
                             .put("action", down ? 0 : 1)
                             .put("repeat", 0)
                             .put("uptime", SystemClock.uptimeMillis());
        observed.put(id, row);
        history.add(row);
        if (history.size() > 500)
          history.remove(0);
        if (down)
          pressed.add(id);
        else
          pressed.remove(id);
        expireLearn();
        if (down && learnLabel != null) {
          JSONObject labels =
              new JSONObject(getSharedPreferences("controls", 0).getString("labels", "{}"));
          java.util.Iterator<String> it = labels.keys();
          while (it.hasNext()) {
            String k = it.next();
            if (learnLabel.equals(labels.optString(k)))
              it.remove();
          }
          labels.put(id, learnLabel);
          getSharedPreferences("controls", 0).edit().putString("labels", labels.toString()).apply();
          learnLabel = null;
        }
        if (down && learnTarget != null) {
          JSONObject map = mapping();
          map.put(id, learnTarget);
          getSharedPreferences("controls", 0).edit().putString("buttons", map.toString()).apply();
          learnTarget = null;
        }
        refreshButton(this, label, down);
        if (archiveHandler != null) {
          archiveHandler.removeCallbacks(archive);
          archiveHandler.postDelayed(archive, 600);
        }
      } catch (Exception e) {
        android.util.Log.e("RC2Uu", "MCU button", e);
      }
    }
  }
  public void onAccessibilityEvent(AccessibilityEvent e) {}
  public void onInterrupt() {
    output = false;
    clear();
  }
  public void onDestroy() {
    output = false;
    running = false;
    if (archiveHandler != null) {
      archiveHandler.removeCallbacksAndMessages(null);
      archiveHandler.post(() -> {
        persistRecords();
        archiveThread.quitSafely();
      });
    }
    if (reader != null)
      reader.stop();
    clear();
    connected = false;
    instance = null;
    localStatus = "请开启无障碍服务";
    signal();
    super.onDestroy();
  }
  public static String identity(KeyEvent e) {
    return e.getScanCode() > 0 ? "scan:" + e.getScanCode() : "key:" + e.getKeyCode();
  }
  public static boolean safe(KeyEvent e) {
    return e.getKeyCode() != KeyEvent.KEYCODE_POWER && e.getKeyCode() != KeyEvent.KEYCODE_HOME
        && e.getKeyCode() != KeyEvent.KEYCODE_BACK && e.getKeyCode() != KeyEvent.KEYCODE_VOLUME_UP
        && e.getKeyCode() != KeyEvent.KEYCODE_VOLUME_DOWN;
  }
  public static synchronized void clear() {
    pressed.clear();
    edges.clear();
    heldMask = 0;
    keyRevision++;
    signal();
  }
  public static synchronized void record(Context ctx, KeyEvent e) {
    if (e.getDevice() == null || e.getRepeatCount() > 0)
      return;
    String deviceName = e.getDevice().getName();
    if (!deviceName.contains("DJI") && !deviceName.equals("gpio-keys")
        && !deviceName.contains("qpnp"))
      return;
    String id = identity(e);
    try {
      JSONObject row =
          new JSONObject()
              .put("id", id)
              .put("keyCode", e.getKeyCode())
              .put("keyName", KeyEvent.keyCodeToString(e.getKeyCode()))
              .put("scanCode", e.getScanCode())
              .put("device", e.getDevice() == null ? "unknown" : e.getDevice().getName())
              .put("action", e.getAction())
              .put("repeat", e.getRepeatCount())
              .put("uptime", SystemClock.uptimeMillis());
      observed.put(id, row);
      history.add(row);
      if (history.size() > 500)
        history.remove(0);
      if (e.getAction() == KeyEvent.ACTION_DOWN)
        pressed.add(id);
      else if (e.getAction() == KeyEvent.ACTION_UP)
        pressed.remove(id);
      if (learnLabel != null && e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0
          && safe(e)) {
        JSONObject labels =
            new JSONObject(ctx.getSharedPreferences("controls", 0).getString("labels", "{}"));
        Iterator<String> oldLabels = labels.keys();
        while (oldLabels.hasNext()) {
          String oldId = oldLabels.next();
          if (learnLabel.equals(labels.optString(oldId)))
            oldLabels.remove();
        }
        labels.put(id, learnLabel);
        ctx.getSharedPreferences("controls", 0)
            .edit()
            .putString("labels", labels.toString())
            .apply();
        learnLabel = null;
      }
      if (BuildMode.MAPPER && learnTarget != null && e.getAction() == KeyEvent.ACTION_DOWN
          && e.getRepeatCount() == 0 && safe(e)) {
        JSONObject map =
            new JSONObject(ctx.getSharedPreferences("controls", 0).getString("buttons", "{}"));
        map.put(id, learnTarget);
        ctx.getSharedPreferences("controls", 0).edit().putString("buttons", map.toString()).apply();
        learnTarget = null;
      }
      refreshButton(ctx, defaultLabel(e.getKeyCode()), e.getAction() == KeyEvent.ACTION_DOWN);
      if (instance != null && instance.archiveHandler != null) {
        instance.archiveHandler.removeCallbacks(instance.archive);
        instance.archiveHandler.postDelayed(instance.archive, 600);
      }

    } catch (Exception ignored) {
    }
  }
  private void persistRecords() {
    try {
      JSONObject snapshot = export(this);
      getSharedPreferences("controls", 0)
          .edit()
          .putString("observed", snapshot.getJSONArray("buttons").toString())
          .apply();
      File folder = getExternalFilesDir(null);
      if (folder != null) {
        try (FileOutputStream out = new FileOutputStream(new File(folder, "latest-input.json"))) {
          out.write(snapshot.toString(2).getBytes("UTF-8"));
        }
      }
    } catch (Exception ignored) {
    }
  }
  protected boolean onKeyEvent(KeyEvent e) {
    // These two keys also have MCU state; avoid forwarding duplicate LB/RB events.
    if ((e.getScanCode() == 310 || e.getScanCode() == 311) && BuildMode.MAPPER)
      return output;
    if (e.getDevice() == null)
      return false;
    String name = e.getDevice().getName();
    if (!name.contains("DJI") && !name.equals("gpio-keys") && !name.contains("qpnp"))
      return false;
    if (learnUntil > 0 && SystemClock.uptimeMillis() > learnUntil) {
      learnLabel = null;
      learnTarget = null;
      learnUntil = 0;
    }
    boolean learn = (learnTarget != null || learnLabel != null) && safe(e);
    String id = identity(e);
    record(this, e);
    boolean consume = safe(e)
        && (learn || (BuildMode.MAPPER && output && bindings.has(id)) || captured.contains(id));
    if (consume && e.getAction() == KeyEvent.ACTION_DOWN)
      captured.add(id);
    if (e.getAction() == KeyEvent.ACTION_UP)
      captured.remove(id);
    return consume;
  }
  public JSONObject mapping() {
    try {
      return new JSONObject(getSharedPreferences("controls", 0).getString("buttons", "{}"));
    } catch (Exception e) {
      return new JSONObject();
    }
  }
  public static synchronized JSONObject export(Context ctx) throws Exception {
    return new JSONObject()
        .put("device", Build.DEVICE)
        .put("timestamp", System.currentTimeMillis())
        .put("channels", new JSONArray(channels))
        .put("buttons", new JSONArray(observed.values()))
        .put("events", new JSONArray(history))
        .put("mapping",
            new JSONObject(ctx.getSharedPreferences("controls", 0).getString("buttons", "{}")))
        .put("labels",
            new JSONObject(ctx.getSharedPreferences("controls", 0).getString("labels", "{}")));
  }
  public static String defaultLabel(int code) {
    switch (code) {
      case KeyEvent.KEYCODE_BUTTON_L1:
        return "L1";
      case KeyEvent.KEYCODE_BUTTON_L2:
        return "L2";
      case KeyEvent.KEYCODE_BUTTON_THUMBL:
        return "L3";
      case KeyEvent.KEYCODE_BUTTON_R1:
        return "R1";
      case KeyEvent.KEYCODE_BUTTON_R2:
        return "R2";
      case KeyEvent.KEYCODE_BUTTON_THUMBR:
        return "R3";
      case KeyEvent.KEYCODE_CAMERA:
        return "拍照";
      case KeyEvent.KEYCODE_MEDIA_RECORD:
        return "录像";
      case KeyEvent.KEYCODE_DPAD_UP:
        return "上";
      case KeyEvent.KEYCODE_DPAD_DOWN:
        return "下";
      case KeyEvent.KEYCODE_DPAD_LEFT:
        return "左";
      case KeyEvent.KEYCODE_DPAD_RIGHT:
        return "右";
      case KeyEvent.KEYCODE_DPAD_CENTER:
        return "中";
      default:
        return "";
    }
  }
  public static synchronized String labelId(Context ctx, String label) {
    try {
      JSONObject labels =
          new JSONObject(ctx.getSharedPreferences("controls", 0).getString("labels", "{}"));
      Iterator<String> it = labels.keys();
      while (it.hasNext()) {
        String id = it.next();
        if (label.equals(labels.optString(id)))
          return id;
      }
      for (Map.Entry<String, JSONObject> entry : observed.entrySet())
        if (label.equals(defaultLabel(entry.getValue().optInt("keyCode", -1))))
          return entry.getKey();
    } catch (Exception ignored) {
    }
    return null;
  }
  public static synchronized boolean labelDown(Context ctx, String label) {
    String id = labelId(ctx, label);
    return id != null && pressed.contains(id);
  }
  public static synchronized String lastKey() {
    if (history.isEmpty())
      return "等待按下实体按键";
    JSONObject row = history.get(history.size() - 1);
    return (row.optInt("action") == 0 ? "按下  " : "松开  ") + row.optString("id") + "  ·  "
        + row.optString("keyName");
  }

  static synchronized void expireLearn() {
    if (learnUntil > 0 && SystemClock.uptimeMillis() >= learnUntil) {
      learnTarget = learnLabel = null;
      learnUntil = 0;
    }
  }
  private static void refreshButton(Context c, String label, boolean down) {
    if (learnUntil > 0 && learnLabel == null && learnTarget == null) {
      learnUntil = 0;
      refreshConfig(c);
    }
    keyRevision++;
    lastKeyAt = SystemClock.uptimeMillis();
    lastButton = (label.isEmpty() ? "实体按键" : label) + (down ? " 已按下" : " 已松开");
    updateMask();
  }
  // Keep edges even if a press and release arrive during the same USB/display frame.
  private static void updateMask() {
    int mask = 0;
    for (String id : pressed) {
      String target = bindings.optString(id, "");
      if (!target.isEmpty())
        for (int n = 0; n < NAMES.length; n++)
          if (NAMES[n].equals(target)) {
            mask |= 1 << n;
            break;
          }
    }
    if (mask == heldMask)
      return;
    heldMask = mask;
    if (output && connected) {
      if (edges.size() >= 32) {
        edges.clear();
        edges.addLast(0);
      }
      edges.addLast(mask);
      signal();
    }
  }
  static float norm(int raw) {
    float v = Math.min(1f, Math.abs(raw - 1024) / 660f);
    float d = dead * .01f;
    return v <= d ? 0f : Math.copySign((v - d) / (1 - d), raw - 1024);
  }
  static synchronized void pause(String why) {
    output = false;
    pauseReason = why;
    clear();
  }
  static synchronized boolean enable() {
    if (!connected || !fresh() || learnLabel != null)
      return false;
    clear();
    output = true;
    pauseReason = "";
    signal();
    return true;
  }
  private static String report(int b, int[] c) {
    if (!output || !fresh())
      return "{\"active\":false}\n";
    boolean up = (b & 1) != 0, down = (b & 2) != 0, left = (b & 4) != 0, right = (b & 8) != 0;
    int x = (right ? 1 : 0) - (left ? 1 : 0), y = (down ? 1 : 0) - (up ? 1 : 0);
    int hat = y < 0 ? (x < 0          ? 7
                              : x > 0 ? 1
                                      : 0)
        : y > 0     ? (x < 0          ? 5
                              : x > 0 ? 3
                                      : 4)
        : x < 0     ? 6
        : x > 0     ? 2
                    : 8;
    float lt = (b & (1 << 16)) != 0 ? 1f : Math.abs(norm(c[4]));
    float rt = (b & (1 << 17)) != 0 ? 1f : Math.abs(norm(c[5]));
    return "{\"active\":true,\"lx\":" + norm(c[3]) + ",\"ly\":" + (-norm(c[2]))
        + ",\"rx\":" + norm(c[0]) + ",\"ry\":" + (-norm(c[1])) + ",\"lt\":" + lt + ",\"rt\":" + rt
        + ",\"hat\":" + hat + ",\"buttons\":" + (b & 65535) + "}\n";
  }
  private static boolean devicePresent() {
    for (int id : InputDevice.getDeviceIds()) {
      InputDevice d = InputDevice.getDevice(id);
      if (d != null && "RC2 Virtual Xbox Layout".equals(d.getName()))
        return true;
    }
    return false;
  }
  private void idle(int ms) {
    synchronized (ControlService.class) {
      if (running && !retry)
        try {
          ControlService.class.wait(ms);
        } catch (InterruptedException ignored) {
        }
    }
  }
  private String answer(InputStream stream) throws IOException {
    int count = Math.min(120, stream.available());
    if (count <= 0)
      return "";
    byte[] data = new byte[count];
    int n = stream.read(data);
    if (n < 0)
      throw new EOFException();
    return new String(data, 0, n, "UTF-8").trim();
  }
  private void transmit(LocalSocket socket) throws Exception {
    InputStream replies = socket.getInputStream();
    BufferedWriter out =
        new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), "UTF-8"));
    out.write("{\"active\":false,\"hello\":true}\n");
    out.flush();
    long start = SystemClock.uptimeMillis();
    boolean ack = false;
    while (running && SystemClock.uptimeMillis() - start < 4800) {
      String reply = answer(replies);
      if (reply.contains("REJECTED"))
        throw new IOException("DISPATCH");
      if (reply.contains("RC2_READY_12")) {
        ack = true;
        break;
      }
      if (SystemClock.uptimeMillis() - start > 350 && devicePresent())
        break; // legacy 1.1
      Thread.sleep(35);
    }
    if (!running)
      return;
    if (!ack && !devicePresent())
      throw new IOException("REGISTER");
    localStatus = ack ? "手柄服务已就绪" : "旧版服务已连接，建议重新激活";
    source = ack ? "已激活" : "已连接旧版服务";
    connected = true;
    long seen = -1, due = 0;
    while (running) {
      int b;
      synchronized (ControlService.class) {
        long now = SystemClock.uptimeMillis();
        if (output && !fresh())
          pause("摇杆采样中断，已暂停输出。数据恢复后请重新启用");
        if (!pressed.isEmpty() && now - mcuButtonsAt > 700
            && pressed.removeIf(k -> k.startsWith("mcu:"))) {
          keyRevision++;
          updateMask();
        }
        if (edges.isEmpty() && seen == revision && now < due) {
          ControlService.class.wait(due - now);
          continue;
        }
        seen = revision;
        b = edges.isEmpty() ? heldMask : edges.removeFirst();
        due = now + (output ? 85 : 450);
      }
      String error = answer(replies);
      if (error.contains("REJECTED"))
        throw new IOException("DISPATCH");
      out.write(report(b, channels));
      out.flush();
    }
    out.write("{\"active\":false}\n");
    out.flush();
  }
  private void sendLoop() {
    long last = -30000;
    boolean attempted = false;
    while (running) {
      boolean manual = retry;
      retry = false;
      boolean linked = false;
      try (LocalSocket s = new LocalSocket()) {
        s.connect(
            new LocalSocketAddress("rc2.xbox.global.v1", LocalSocketAddress.Namespace.ABSTRACT));
        linked = true;
        transmit(s);
      } catch (Exception e) {
        if (!running)
          break;
        if (linked || connected) {
          connected = false;
          source = "";
          pause("手柄连接中断，恢复后需重新启用输出");
          localStatus = "REGISTER".equals(e.getMessage())
              ? "虚拟手柄注册超时，请检查固件或用电脑激活"
              : "DISPATCH".equals(e.getMessage()) ? "系统拒绝手柄事件，请检查固件并重新激活"
                                                    : "手柄服务已断开，请重新激活";
          last = SystemClock.uptimeMillis();
          attempted = false;
        } else if (!autoActivate) {
          localStatus = "已关闭本机自动激活，请用 USB 连接电脑运行激活工具";
        } else if (manual || SystemClock.uptimeMillis() - last >= 15000) {
          last = SystemClock.uptimeMillis();
          localStatus = "正在尝试本机激活";
          localStatus = LocalAdbStarter.start(this);
          attempted = true;
        } else if (attempted && SystemClock.uptimeMillis() - last > 6000
            && localStatus.startsWith("正在")) {
          localStatus = "启动后未收到手柄应答，请用 USB 连接电脑重新激活";
        }
        idle(700);
      }
    }
  }
}
