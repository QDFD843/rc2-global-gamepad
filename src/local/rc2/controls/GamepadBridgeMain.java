package local.rc2.controls;
import android.net.*;
import android.os.*;
import android.view.*;
import java.io.*;
import java.nio.*;
import java.lang.reflect.Method;
import java.util.Arrays;
import org.json.*;
public final class GamepadBridgeMain {
  private static BufferedWriter hid;
  private static volatile long last;
  private static volatile boolean active;
  private static final Object lock = new Object();
  private static Object inputManager;
  private static Method inject;
  private static int deviceId = -1, priorButtons;
  private static float[] priorAxes;
  private static long lastAxisSend;
  private static final long[] keyDownAt = new long[16];
  private static final int[] XBOX_BITS = {12, 13, 14, 15, 8, 9, 5, 4, 10, 6, 7};
  private static final int[] KEY_CODES = {KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
      KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_L1,
      KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START,
      KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR};
  private static final int[] DESC = {5, 1, 9, 5, 161, 1, 21, 0, 38, 255, 127, 22, 1, 128, 117, 16,
      149, 4, 9, 48, 9, 49, 9, 51, 9, 52, 129, 2, 21, 0, 38, 255, 0, 117, 8, 149, 2, 9, 50, 9, 53,
      129, 2, 21, 0, 37, 7, 53, 0, 70, 59, 1, 101, 20, 9, 57, 149, 1, 117, 8, 129, 66, 101, 0, 5, 9,
      25, 1, 41, 16, 21, 0, 37, 1, 149, 16, 117, 1, 129, 2, 192};
  public static void main(String[] args) throws Exception {
    int uid = Integer.parseInt(args[0]);
    LocalServerSocket server = new LocalServerSocket("rc2.xbox.global.v1");
    new FileOutputStream("/data/local/tmp/rc2-xbox.pid")
        .write(Integer.toString(android.os.Process.myPid()).getBytes("UTF-8"));
    ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "/system/bin/hid", "-");
    pb.redirectErrorStream(true);
    final java.lang.Process process = pb.start();
    new Thread(() -> {
      try {
        BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream()));
        String l;
        while ((l = r.readLine()) != null) System.err.println(l);
      } catch (Exception ignored) {
      }
    }).start();
    hid = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), "UTF-8"));
    JSONArray desc = new JSONArray();
    for (int x : DESC) desc.put(x);
    write(new JSONObject()
              .put("id", 1)
              .put("command", "register")
              .put("name", "RC2 Virtual Xbox Layout")
              .put("vid", 1118)
              .put("pid", 654)
              .put("bus", "usb")
              .put("descriptor", desc));
    Class<?> inputClass = Class.forName("android.hardware.input.InputManager");
    inputManager = inputClass.getMethod("getInstance").invoke(null);
    inject = inputClass.getMethod("injectInputEvent", InputEvent.class, int.class);
    // UHID advertises the device and Xbox layout. This firmware does not reliably dispatch
    // its raw virtual-axis events to target apps, so reports use Android's standard input
    // dispatcher.
    for (int tries = 0; tries < 40 && deviceId < 0; tries++) {
      for (int id : InputDevice.getDeviceIds()) {
        InputDevice d = InputDevice.getDevice(id);
        if (d != null && d.getName().equals("RC2 Virtual Xbox Layout"))
          deviceId = id;
      }
      if (deviceId < 0)
        SystemClock.sleep(100);
    }
    if (deviceId < 0)
      throw new IOException("Virtual controller registration timed out");
    report(new JSONObject());
    System.out.println("Android dispatcher ready: device=" + deviceId);
    new Thread(() -> {
      while (true) {
        try {
          if (active && SystemClock.uptimeMillis() - last > 250) {
            report(new JSONObject());
            active = false;
          }
          Thread.sleep(25);
        } catch (Exception e) {
          System.err.println(e);
        }
      }
    }, "neutral-watchdog").start();
    while (true) {
      LocalSocket c = server.accept();
      if (c.getPeerCredentials().getUid() != uid && c.getPeerCredentials().getUid() != 2000) {
        c.close();
        continue;
      }
      try {
        BufferedReader input =
            new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
        String line;
        while ((line = input.readLine()) != null) {
          if (line.length() > 2048)
            break;
          JSONObject value = new JSONObject(line);
          last = SystemClock.uptimeMillis();
          active = value.optBoolean("active", false);
          report(value);
          if (value.optBoolean("hello")) {
            c.getOutputStream().write("RC2_READY_12\n".getBytes("UTF-8"));
          }
        }
      } catch (Exception e) {
        System.err.println(e);
        try {
          String code = String.valueOf(e.getMessage()).contains("Key dispatch") ?
              "KEY_REJECTED" : "AXIS_REJECTED";
          c.getOutputStream().write((code + "\n").getBytes("UTF-8"));
        } catch (IOException ignored) {}
      } finally {
        report(new JSONObject());
        active = false;
        c.close();
      }
    }
  }
  private static void write(JSONObject v) throws Exception {
    synchronized (lock) {
      hid.write(v.toString() + "\n");
      hid.flush();
    }
  }
  private static float val(JSONObject p, String k) {
    double x = p.optDouble(k, 0);
    return Double.isNaN(x) ? 0 : (float) Math.max(-1, Math.min(1, x));
  }
  private static synchronized void report(JSONObject p) throws Exception {
    boolean on = p.optBoolean("active", false);
    int buttons = on ? p.optInt("buttons", 0) : 0;
    int hat = on ? p.optInt("hat", 8) : 8;
    float hx = (hat == 1 || hat == 2 || hat == 3) ? 1 : (hat == 5 || hat == 6 || hat == 7) ? -1 : 0;
    float hy = (hat == 3 || hat == 4 || hat == 5) ? 1 : (hat == 7 || hat == 0 || hat == 1) ? -1 : 0;
    float[] axes = {on ? val(p, "lx") : 0, on ? val(p, "ly") : 0, on ? val(p, "rx") : 0,
        on ? val(p, "ry") : 0, on ? Math.max(0, val(p, "lt")) : 0,
        on ? Math.max(0, val(p, "rt")) : 0, hx, hy};
    long now = SystemClock.uptimeMillis();
    for (int i = 0; i < XBOX_BITS.length; i++) {
      int bit = 1 << XBOX_BITS[i];
      if ((buttons & bit) == (priorButtons & bit))
        continue;
      boolean down = (buttons & bit) != 0;
      if (down)
        keyDownAt[i] = now;
      KeyEvent e = new KeyEvent(keyDownAt[i], now, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP,
          KEY_CODES[i], 0, 0, deviceId, 0, 0, InputDevice.SOURCE_GAMEPAD);
      if (!Boolean.TRUE.equals(inject.invoke(inputManager, e, 0)))
        throw new IOException("Key dispatch rejected");
    }
    priorButtons = buttons;
    // Refresh active state after a foreground app switch, even while a stick is held.
    if (priorAxes == null || !Arrays.equals(priorAxes, axes) || (on && now - lastAxisSend >= 75)) {
      MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
      pp.id = 0;
      pp.toolType = MotionEvent.TOOL_TYPE_UNKNOWN;
      MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
      int[] ids = {MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
          MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_HAT_X,
          MotionEvent.AXIS_HAT_Y};
      for (int i = 0; i < ids.length; i++) pc.setAxisValue(ids[i], axes[i]);
      pc.setAxisValue(MotionEvent.AXIS_BRAKE, axes[4]);
      pc.setAxisValue(MotionEvent.AXIS_GAS, axes[5]);
      MotionEvent e = MotionEvent.obtain(now, now, MotionEvent.ACTION_MOVE, 1,
          new MotionEvent.PointerProperties[] {pp}, new MotionEvent.PointerCoords[] {pc}, 0, 0, 1,
          1, deviceId, 0, InputDevice.SOURCE_JOYSTICK, 0);
      try {
        if (!Boolean.TRUE.equals(inject.invoke(inputManager, e, 0)))
          throw new IOException("Axis dispatch rejected");
        priorAxes = axes;
        lastAxisSend = now;
      } finally {
        e.recycle();
      }
    }
  }
}
