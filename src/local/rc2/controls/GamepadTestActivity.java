package local.rc2.controls;

import android.app.Activity;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.SparseBooleanArray;
import android.view.*;
import android.widget.Button;
import android.widget.FrameLayout;
import java.util.Arrays;

/** Only Android-delivered events enter this view. No polling of the MCU or mapped channels. */
public final class GamepadTestActivity extends Activity {
  private static final int BG = 0xff0b111b, PANEL = 0xff151f2d, EDGE = 0xff27374a;
  private static final int MINT = 0xff49e2c2, BLUE = 0xff75abff, GOLD = 0xffffc078;
  private static final int WHITE = 0xfff2f7ff, SOFT = 0xffa8bbd2, DARK = 0xff0e1724;
  private static final int[] AXES = {MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z,
      MotionEvent.AXIS_RZ, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER,
      MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y};
  private static final int[] KEYS = {KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
      KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_L1,
      KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR,
      KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_MODE,
      KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
      KeyEvent.KEYCODE_DPAD_RIGHT};
  private static final String[] NAMES = {
      "A", "B", "X", "Y", "LB", "RB", "LS", "RS", "BACK", "START", "GUIDE", "左", "上", "下", "右"};
  private final float[] axes = new float[8];
  private final String[] values = new String[6];
  private final SparseBooleanArray held = new SparseBooleanArray();
  private String recent = "尚未收到按键", device = "—", source = "—";
  private long motions, keys, lastInput, periodStart, base;
  private int rate = -1;
  private boolean enabled, stale;
  private int lastDevice = Integer.MIN_VALUE, lastSource = Integer.MIN_VALUE;
  private Screen screen;

  // Idle checks update the surface only when the visible state actually changes.
  private final Runnable inspect = new Runnable() {
    @Override
    public void run() {
      long now = SystemClock.uptimeMillis();
      boolean redraw = false;
      if (now - periodStart >= 1000) {
        int hz = Math.round((motions - base) * 1000f / (now - periodStart));
        redraw = true;
        rate = hz;
        periodStart = now;
        base = motions;
      }
      boolean old = lastInput != 0 && now - lastInput > 1600;
      if (enabled != ControlService.output || old != stale)
        redraw = true;
      enabled = ControlService.output;
      stale = old;
      if (redraw)
        screen.postInvalidateOnAnimation();
      screen.postDelayed(this, 250);
    }
  };

  @Override
  public void onCreate(Bundle saved) {
    super.onCreate(saved);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
    FrameLayout root = new FrameLayout(this);
    screen = new Screen();
    root.addView(screen, new FrameLayout.LayoutParams(-1, -1));
    Button back = new Button(this);
    back.setText("‹  返回");
    back.setContentDescription("返回手柄面板");
    back.setTextColor(WHITE);
    back.setPadding(0, 0, 0, 0);
    back.setMinWidth(0);
    back.setMinHeight(0);
    back.setStateListAnimator(null);
    back.setOnClickListener(v -> finish());
    root.addView(back, new FrameLayout.LayoutParams(164, 84));
    root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
      if (r == or && b == ob && l == ol && t == ot)
        return;
      float s = Math.min((r - l) / 1920f, (b - t) / 1080f);
      FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) back.getLayoutParams();
      lp.width = Math.round(164 * s);
      lp.height = Math.round(84 * s);
      lp.leftMargin = Math.round((r - l - 1920 * s) / 2 + 48 * s);
      lp.topMargin = Math.round((b - t - 1080 * s) / 2 + 30 * s);
      back.setLayoutParams(lp);
      back.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 34 * s);
      GradientDrawable fill = new GradientDrawable();
      fill.setColor(EDGE);
      fill.setCornerRadius(22 * s);
      back.setBackground(new android.graphics.drawable.RippleDrawable(
          android.content.res.ColorStateList.valueOf(0x5575abff), fill, null));
    });
    setContentView(root);
  }

  @Override
  public void onWindowFocusChanged(boolean focus) {
    super.onWindowFocusChanged(focus);
    if (focus)
      getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
          | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
          | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
          | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
  }

  private void received(InputEvent e) {
    if (lastDevice != e.getDeviceId()) {
      lastDevice = e.getDeviceId();
      device = Integer.toString(lastDevice);
    }
    if (lastSource != e.getSource()) {
      lastSource = e.getSource();
      source = "0x" + Integer.toHexString(lastSource);
    }
    lastInput = SystemClock.uptimeMillis();
    stale = false;
  }

  @Override
  public boolean dispatchGenericMotionEvent(MotionEvent e) {
    if (e.isFromSource(InputDevice.SOURCE_JOYSTICK)
        && e.getActionMasked() == MotionEvent.ACTION_MOVE) {
      boolean redraw = motions == 0 || stale;
      for (int i = 0; i < axes.length; i++) {
        float f = e.getAxisValue(AXES[i]);
        if (motions == 0 || f != axes[i]) {
          axes[i] = f;
          if (i < 4)
            values[i] = signed(f);
          else if (i < 6)
            values[i] = Math.round(f * 100) + "%";
          redraw = true;
        }
      }
      motions++;
      received(e);
      if (redraw)
        screen.postInvalidateOnAnimation();
      return true;
    }
    return super.dispatchGenericMotionEvent(e);
  }

  @Override
  public boolean dispatchKeyEvent(KeyEvent e) {
    int key = e.getKeyCode();
    if (key != KeyEvent.KEYCODE_BACK
        && (e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_DPAD))
        && (e.getAction() == KeyEvent.ACTION_DOWN || e.getAction() == KeyEvent.ACTION_UP)) {
      boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
      if (down)
        held.put(key, true);
      else
        held.delete(key);
      String label = "键码 " + key;
      for (int i = 0; i < KEYS.length; i++)
        if (KEYS[i] == key)
          label = NAMES[i];
      recent = label + (down ? "  按下" : "  松开");
      keys++;
      received(e);
      screen.postInvalidateOnAnimation();
      return true;
    }
    return super.dispatchKeyEvent(e);
  }

  private static String signed(float f) {
    int n = Math.round(Math.abs(f) * 1000);
    String frac = Integer.toString(1000 + n % 1000).substring(1);
    return (n == 0 ? "" : f < 0 ? "−" : "+") + n / 1000 + "." + frac;
  }

  @Override
  protected void onResume() {
    super.onResume();
    ControlService.foreground = true;
    enabled = ControlService.output;
    periodStart = SystemClock.uptimeMillis();
    base = motions;
    screen.removeCallbacks(inspect);
    screen.post(inspect);
    screen.invalidate();
  }

  @Override
  protected void onPause() {
    ControlService.foreground = false;
    screen.removeCallbacks(inspect);
    held.clear();
    Arrays.fill(axes, 0);
    Arrays.fill(values, null);
    recent = "尚未收到按键";
    device = source = "—";
    lastDevice = lastSource = Integer.MIN_VALUE;
    lastInput = motions = keys = 0;
    rate = -1;
    stale = false;
    super.onPause();
  }

  private final class Screen extends View {
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Typeface bold = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    final Paint.Align left = Paint.Align.LEFT, mid = Paint.Align.CENTER, right = Paint.Align.RIGHT;
    Screen() {
      super(GamepadTestActivity.this);
    }

    void pen(int color, float width) {
      p.setStyle(width == 0 ? Paint.Style.FILL : Paint.Style.STROKE);
      p.setStrokeWidth(width);
      p.setColor(color);
    }

    void text(Canvas c, String s, float x, float y, int size, int color, Paint.Align align) {
      pen(color, 0);
      p.setTypeface(size >= 32 ? bold : Typeface.DEFAULT);
      p.setTextSize(size);
      p.setTextAlign(align);
      c.drawText(s, x, y, p);
    }

    void box(Canvas c, float x, float y, float w, float h, float r, int color) {
      pen(color, 0);
      c.drawRoundRect(x, y, x + w, y + h, r, r, p);
    }

    void panel(Canvas c, float x, float y, float w, float h) {
      box(c, x, y, w, h, 30, PANEL);
      pen(EDGE, 2);
      c.drawRoundRect(x, y, x + w, y + h, 30, 30, p);
    }

    void stick(Canvas c, int x, int index, int tint) {
      panel(c, x, 148, 592, 656);
      int cx = x + 296, cy = 410, radius = 145;
      text(c, index == 0 ? "左摇杆" : "右摇杆", x + 36, 216, 38, WHITE, left);
      text(c, index == 0 ? "LX  /  LY" : "RX  /  RY", x + 556, 213, 28, tint, right);
      box(c, cx - 159, cy - 159, 318, 318, 30, DARK);
      pen(EDGE, 2);
      c.drawCircle(cx, cy, radius, p);
      c.drawCircle(cx, cy, radius / 2f, p);
      c.drawLine(cx, cy - 154, cx, cy + 154, p);
      c.drawLine(cx - 154, cy, cx + 154, cy, p);
      pen(0xff45617e, 4);
      for (int k = 0; k < 4; k++) {
        c.drawLine(cx, cy - radius - 5, cx, cy - radius + 10, p);
        c.rotate(90, cx, cy);
      }
      if (motions > 0) {
        float hx = cx + Math.min(1, Math.max(-1, axes[index])) * radius;
        float hy = cy + Math.min(1, Math.max(-1, axes[index + 1])) * radius;
        pen(tint, 5);
        c.drawLine(cx, cy, hx, hy, p);
        pen((tint & 0xffffff) | 0x33000000, 0);
        c.drawCircle(hx, hy, 32, p);
        pen(tint, 0);
        c.drawCircle(hx, hy, 18, p);
        pen(DARK, 0);
        c.drawCircle(hx, hy, 6, p);
      }
      text(c, "X", x + 80, 627, 30, SOFT, left);
      text(c, motions == 0 ? "—" : values[index], x + 266, 627, 36, WHITE, right);
      text(c, "Y", x + 326, 627, 30, SOFT, left);
      text(c, motions == 0 ? "—" : values[index + 1], x + 512, 627, 36, WHITE, right);
      pen(EDGE, 2);
      c.drawLine(x + 36, 663, x + 556, 663, p);
      int trigger = 4 + index / 2;
      text(c, index == 0 ? "LT" : "RT", x + 36, 743, 36, tint, left);
      box(c, x + 110, 716, 314, 20, 10, EDGE);
      float progress = Math.max(0, Math.min(1, axes[trigger]));
      if (progress > 0)
        box(c, x + 110, 716, 314 * progress, 20, 10, tint);
      text(c, motions == 0 ? "—" : values[trigger], x + 556, 742, 34, WHITE, right);
    }

    void chip(Canvas c, int i, int x, int y, int w, boolean directional) {
      boolean on = held.get(KEYS[i]) || directional;
      box(c, x, y, w, 76, 18, on ? MINT : DARK);
      text(c, NAMES[i], x + w / 2f, y + 51, 33, on ? DARK : WHITE, mid);
    }

    void buttons(Canvas c) {
      panel(c, 1280, 148, 592, 656);
      text(c, "按键与方向", 1316, 216, 38, WHITE, left);
      text(c, held.size() == 0 ? "无按键按下" : "按住 " + held.size() + " 键", 1836, 213, 28,
          held.size() == 0 ? SOFT : MINT, right);
      for (int i = 0; i < 8; i++) chip(c, i, 1316 + (i % 4) * 134, 256 + (i / 4) * 92, 118, false);
      for (int i = 0; i < 3; i++) chip(c, 8 + i, 1316 + i * 179, 440, 162, false);
      chip(c, 11, 1316, 550, 118, axes[6] < -0.5f);
      chip(c, 12, 1450, 550, 118, axes[7] < -0.5f);
      chip(c, 13, 1584, 550, 118, axes[7] > 0.5f);
      chip(c, 14, 1718, 550, 118, axes[6] > 0.5f);
      pen(EDGE, 2);
      c.drawLine(1316, 663, 1836, 663, p);
      text(c, "最近按键", 1316, 740, 30, SOFT, left);
      text(c, recent, 1836, 742, 34, keys == 0 ? SOFT : WHITE, right);
    }

    void metric(Canvas c, int x, String label, String value, int tint) {
      text(c, label, x, 906, 28, SOFT, mid);
      text(c, value, x, 971, 36, tint, mid);
    }

    @Override
    protected void onDraw(Canvas c) {
      c.drawColor(BG);
      float s = Math.min(getWidth() / 1920f, getHeight() / 1080f);
      c.save();
      c.translate((getWidth() - 1920 * s) / 2, (getHeight() - 1080 * s) / 2);
      c.scale(s, s);
      text(c, "手柄检测", 250, 90, 48, WHITE, left);
      text(c, "摇杆和按键显示系统实际收到的输入", 490, 86, 29, SOFT, left);
      text(c, ControlService.fresh() ? "硬件采样  " + ControlService.hz + " Hz" : "硬件采样中断",
          1530, 86, 31, ControlService.fresh() ? MINT : GOLD, right);
      box(c, 1598, 36, 274, 72, 36, enabled ? 0xff143936 : 0xff352c24);
      pen(enabled ? MINT : GOLD, 0);
      c.drawCircle(1640, 72, 8, p);
      text(c, enabled ? "输出已启用" : "输出已暂停", 1752, 84, 31, enabled ? MINT : GOLD, mid);
      stick(c, 48, 0, MINT);
      stick(c, 664, 2, BLUE);
      buttons(c);
      panel(c, 48, 830, 1824, 202);
      String status, hint;
      int color;
      if (!enabled) {
        status = "手柄输出已暂停";
        hint = "返回主面板，检查连接并启用输出。";
        color = GOLD;
      } else if (lastInput == 0 || stale) {
        status = stale ? "输入中断，保留上次读数" : "等待系统输入";
        hint = "轻推摇杆。如无响应，请返回检查激活状态。";
        color = GOLD;
      } else {
        status = "已收到系统输入";
        hint = "静止时仅定期保活，移动摇杆会增加轴事件。";
        color = MINT;
      }
      text(c, status, 86, 914, 38, color, left);
      text(c, hint, 86, 972, 27, SOFT, left);
      pen(EDGE, 2);
      c.drawLine(734, 866, 734, 996, p);
      metric(c, 854, "系统轴事件/秒", rate < 0 ? "—" : Integer.toString(rate), BLUE);
      metric(c, 1078, "轴事件总数", Long.toString(motions), WHITE);
      metric(c, 1290, "按键事件", Long.toString(keys), WHITE);
      metric(c, 1492, "设备 ID", device, WHITE);
      metric(c, 1724, "事件来源", source, WHITE);
      c.restore();
    }
  }
}
