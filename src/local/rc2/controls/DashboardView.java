package local.rc2.controls;

import android.content.*;
import android.graphics.*;
import android.os.SystemClock;
import android.view.*;
import java.util.*;
import org.json.*;

final class DashboardView extends View {
  interface Actions {
    void action(String id);
  }
  static final int BG = 0xff0b111b, PANEL = 0xff151f2d, BORDER = 0xff29394b, TXT = 0xfff2f7ff,
                   SUB = 0xffa7bad1, MINT = 0xff49e2c2, BLUE = 0xff75abff, GOLD = 0xffffc078,
                   TRACK = 0xff0d1724;
  static final String[] LABELS = {"C1", "C2", "录像", "拍照", "返航/暂停"};
  static final String[] TARGETS = {"A", "B", "X", "Y", "LB", "RB", "LT", "RT", "START", "BACK",
      "GUIDE", "LS", "RS", "UP", "DOWN", "LEFT", "RIGHT", "取消绑定"};
  private final Actions actions;
  private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Typeface medium = Typeface.create("sans-serif-medium", 0);
  private final String[] mapped = new String[5], ids = new String[5];
  private final boolean[] down = new boolean[5];
  private final List<RectF> areas = new ArrayList<>();
  private final List<String> cmds = new ArrayList<>();
  private int hitCount;
  private float scale = 1, ox, oy;
  private String pressed = "", notice = "";
  private long noticeUntil, mark, lastRevision = -1;
  private int lastHz = -1;
  private int[] raw;
  private boolean lastActive, live, connected;
  boolean settings;
  String picker;
  private final Runnable check = new Runnable() {
    public void run() {
      long now = SystemClock.uptimeMillis();
      boolean active = ControlService.output, fresh = ControlService.fresh();
      int[] values = ControlService.channels;
      if (active != lastActive || live != fresh || connected != ControlService.connected
          || (!settings && !Arrays.equals(values, raw)) || ControlService.hz != lastHz
          || lastRevision != ControlService.keyRevision || now - mark > 250) {
        raw = values;
        live = fresh;
        lastActive = active;
        connected = ControlService.connected;
        lastHz = ControlService.hz;
        mark = now;
        invalidate();
      }
      postOnAnimation(this);
    }
  };
  DashboardView(Context context, Actions actions) {
    super(context);
    this.actions = actions;
    setClickable(true);
    setContentDescription("RC2 全局手柄，查看摇杆输入、设置按键与连接");
  }
  void resume() {
    removeCallbacks(check);
    postOnAnimation(check);
  }
  void pause() {
    removeCallbacks(check);
  }
  protected void onDetachedFromWindow() {
    pause();
    super.onDetachedFromWindow();
  }
  void message(String text) {
    notice = text;
    noticeUntil = SystemClock.uptimeMillis() + 3800;
    invalidate();
  }
  private void metadata() {
    if (lastRevision == ControlService.keyRevision)
      return;
    synchronized (ControlService.class) {
      lastRevision = ControlService.keyRevision;
      JSONObject map;
      try {
        map = new JSONObject(
            getContext().getSharedPreferences("controls", 0).getString("buttons", "{}"));
      } catch (Exception e) {
        map = new JSONObject();
      }
      for (int i = 0; i < LABELS.length; i++) {
        String id = ids[i] = ControlService.labelId(getContext(), LABELS[i]);
        mapped[i] = id == null ? "" : map.optString(id);
        down[i] = id != null && ControlService.pressed.contains(id);
      }
    }
  }
  private void box(Canvas c, float x, float y, float w, float h, float r, int col) {
    p.setStyle(Paint.Style.FILL);
    p.setColor(col);
    c.drawRoundRect(x, y, x + w, y + h, r, r, p);
  }
  private void panel(Canvas c, int x, int y, int w, int h) {
    box(c, x, y, w, h, 30, BORDER);
    box(c, x + 2, y + 2, w - 4, h - 4, 28, PANEL);
  }
  private void line(Canvas c, float a, float b, float d, float e, int col, float w) {
    p.setStrokeWidth(w);
    p.setColor(col);
    c.drawLine(a, b, d, e, p);
  }
  private void dot(Canvas c, float x, float y, float r, int col) {
    p.setStyle(Paint.Style.FILL);
    p.setColor(col);
    c.drawCircle(x, y, r, p);
  }
  private void text(Canvas c, String s, float x, float y, float size, int col, int align,
      boolean bold, float limit) {
    p.setStyle(Paint.Style.FILL);
    p.setTypeface(bold ? medium : Typeface.DEFAULT);
    p.setColor(col);
    p.setTextSize(size);
    if (limit > 0 && p.measureText(s) > limit)
      p.setTextSize(size * limit / p.measureText(s));
    p.setTextAlign(align < 0 ? Paint.Align.LEFT
            : align > 0      ? Paint.Align.RIGHT
                             : Paint.Align.CENTER);
    c.drawText(s, x, y - (p.ascent() + p.descent()) / 2, p);
  }
  private void label(Canvas c, String s, float x, float y, int size, int col) {
    text(c, s, x, y, size, col, -1, false, 0);
  }
  private void hit(String id, float x, float y, float w, float h) {
    if (areas.size() == hitCount) {
      areas.add(new RectF());
      cmds.add(id);
    }
    areas.get(hitCount).set(x, y, x + w, y + h);
    cmds.set(hitCount++, id);
  }
  private void button(Canvas c, String id, String name, int x, int y, int w, int h, int accent) {
    int fill = accent == 0 ? 0xff243449 : accent;
    box(c, x, y, w, h, 19, fill);
    if (id.equals(pressed))
      box(c, x, y, w, h, 19, 0x29ffffff);
    text(c, name, x + w / 2, y + h / 2, 32, accent == 0 ? TXT : 0xff0a2230, 0, true, w - 24);
    hit(id, x, y, w, h);
  }
  private void dial(Canvas c, int left, int n, int[] v) {
    int x = left + 290, y = 464, color = n == 0 ? MINT : BLUE;
    int ix = n == 0 ? 3 : 0, iy = n == 0 ? 2 : 1;
    float a = live ? ControlService.norm(v[ix]) : 0, b = live ? -ControlService.norm(v[iy]) : 0;
    float t = live ? Math.abs(ControlService.norm(v[4 + n])) : 0;
    panel(c, left, 158, 580, 750);
    text(c, n == 0 ? "左摇杆" : "右摇杆", left + 38, 217, 38, TXT, -1, true, 0);
    text(c, live ? "原始值  " + v[ix] + " / " + v[iy] : "等待输入", left + 539, 217, 26, SUB, 1,
        false, 308);
    dot(c, x, y, 191, 0xff304157);
    dot(c, x, y, 189, TRACK);
    for (int i = 0; i < 48; i++) {
      double theta = i * Math.PI / 24;
      float u = (float) Math.cos(theta), w = (float) Math.sin(theta);
      float r = i % 6 == 0 ? 166 : 178;
      line(c, x + u * r, y + w * r, x + u * 186, y + w * 186, i % 6 == 0 ? 0xff63819e : 0xff30445a,
          i % 6 == 0 ? 4 : 2);
    }
    p.setStyle(Paint.Style.STROKE);
    p.setStrokeWidth(2);
    p.setColor(0xff243449);
    c.drawCircle(x, y, 88, p);
    line(c, x - 168, y, x + 168, y, 0xff324459, 2);
    line(c, x, y - 168, x, y + 168, 0xff324459, 2);
    // Keep both axis readings independent even near the corners.
    float factor = 162 / Math.max(1f, (float) Math.sqrt(a * a + b * b));
    float xx = x + a * factor, yy = y + b * factor;
    line(c, x, y, xx, yy, color, 4);
    dot(c, xx, yy, 36, (color & 0xffffff) | 0x2c000000);
    dot(c, xx, yy, 22, color);
    dot(c, xx, yy, 8, TRACK);
    text(
        c, "X  " + signed(a) + "      Y  " + signed(b), x, 702, 32, live ? TXT : SUB, 0, true, 450);
    line(c, left + 36, 751, left + 544, 751, BORDER, 2);
    label(c, n == 0 ? "左拨轮   LT" : "右拨轮   RT", left + 40, 803, 31, SUB);
    if (live)
      label(c, "原始值 " + v[4 + n], left + 235, 803, 24, SUB);
    text(c, live ? Math.round(t * 100) + "%" : "—", left + 540, 803, 34, color, 1, true, 0);
    box(c, left + 40, 845, 500, 18, 9, TRACK);
    if (t > 0)
      box(c, left + 40, 845, Math.max(8, t * 500), 18, 9, color);
  }
  private String signed(float f) {
    int v = Math.round(f * 100);
    return (v > 0 ? "+" : "") + v + "%";
  }
  private void home(Canvas c) {
    boolean service = ControlService.instance != null, active = ControlService.output;
    boolean ok = service && live && connected;
    box(c, 48, 37, 69, 69, 20, MINT);
    line(c, 63, 71, 83, 71, BG, 6);
    line(c, 73, 61, 73, 81, BG, 6);
    dot(c, 93, 78, 5, BG);
    dot(c, 102, 65, 5, BG);
    text(c, "RC2 全局手柄", 141, 72, 46, TXT, -1, true, 0);
    line(c, 485, 44, 485, 99, BORDER, 2);
    dot(c, 532, 72, 9, live ? MINT : GOLD);
    label(c, live ? "采样  " + (lastHz > 0 ? lastHz + " Hz" : "测量中") : "等待采样", 557, 72, 31,
        live ? MINT : GOLD);
    button(c, "settings", "连接与设置", 1124, 27, 240, 90, 0);
    button(c, "test", "手柄检测", 1386, 27, 202, 90, 0);
    button(c, "toggle",
        active           ? "暂停输出"
            : !service   ? "开启无障碍"
            : !connected ? "激活帮助"
            : !live      ? "检查采样"
                         : "启用输出",
        1610, 27, 262, 90,
        active   ? GOLD
            : ok ? MINT
                 : BLUE);
    int[] values = ControlService.channels;
    dial(c, 48, 0, values);
    dial(c, 1292, 1, values);
    panel(c, 652, 158, 616, 750);
    text(c, "按键映射", 690, 217, 38, TXT, -1, true, 0);
    text(c, "点击修改", 1229, 217, 28, SUB, 1, false, 0);
    for (int i = 0; i < 5; i++) {
      String key = LABELS[i];
      int y = 276 + i * 121;
      boolean learn = key.equals(ControlService.learnLabel);
      box(c, 684, y, 552, 102, 19,
          down[i]                   ? 0xff214e4c
              : learn               ? 0xff354568
              : key.equals(pressed) ? 0xff304960
                                    : 0xff1f2d40);
      dot(c, 722, y + 51, 8, down[i] ? MINT : 0xff57708c);
      label(c, key, 751, y + 51, 34, down[i] ? MINT : TXT);
      String t = learn ? "待识别" : mapped[i].isEmpty() ? "未绑定" : mapped[i];
      box(c, 1052, y + 16, 158, 70, 15, down[i] ? MINT : TRACK);
      text(c, t, 1131, y + 51, 32, down[i] ? BG : mapped[i].isEmpty() ? SUB : MINT, 0, true, 137);
      hit(key, 684, y, 552, 102);
    }
    long now = SystemClock.uptimeMillis();
    String head = active ? "正在输出"
        : !service       ? "需要权限"
        : !connected     ? "等待激活"
        : !live          ? "采样异常"
                         : "输出已暂停";
    String tip = active ? "现在可以切换到游戏，或打开「手柄检测」检查输入"
        : !service      ? "请先在无障碍设置中开启「RC2 全局手柄」"
        : !connected    ? ControlService.localStatus
        : !live         ? ControlService.samplingIssue()
        : !ControlService.pauseReason.isEmpty()   ? ControlService.pauseReason
        : !ControlService.buttonWarning.isEmpty() ? ControlService.buttonWarning
                                                  : "手柄已连接。请先关闭配对的飞行器，再启用输出";
    boolean learning = ControlService.learnLabel != null;
    if (learning) {
      head = "按键学习";
      tip = "请按下实体按键「" + ControlService.learnLabel + "」   "
          + Math.max(1, (ControlService.learnUntil - now + 999) / 1000) + " 秒后取消";
    } else if (now < noticeUntil)
      tip = notice;
    else if (now - ControlService.lastKeyAt < 1700 && ok && !ControlService.lastButton.isEmpty())
      tip = ControlService.lastButton;
    box(c, 48, 934, 1824, 110, 24, 0xff152232);
    int tone = learning ? BLUE : !ok ? GOLD : active ? MINT : SUB;
    dot(c, 91, 989, 10, tone);
    text(c, head, 117, 989, 34, tone, -1, true, 235);
    line(c, 363, 964, 363, 1014, BORDER, 2);
    text(c, tip, 403, 989, 31, TXT, -1, false, 1225);
    if (learning)
      button(c, "cancel", "取消", 1660, 949, 184, 80, 0);
    else
      text(c, "v1.2", 1823, 989, 27, SUB, 1, true, 0);
  }

  private void row(Canvas c, int y, String title, String value, int color) {
    label(c, title, 94, y, 32, SUB);
    text(c, value, 871, y, 32, color, 1, true, 495);
  }
  private void settings(Canvas c) {
    boolean service = ControlService.instance != null;
    boolean auto = ControlService.autoActivate;
    button(c, "back", "‹  返回", 48, 28, 180, 88, 0);
    text(c, "连接与设置", 268, 72, 45, TXT, -1, true, 0);
    button(c, "about", "关于", 1692, 28, 180, 88, 0);
    panel(c, 48, 153, 875, 746);
    text(c, "连接诊断", 94, 218, 39, TXT, -1, true, 0);
    row(c, 311, "无障碍服务", service ? "已开启" : "未开启", service ? MINT : GOLD);
    row(c, 389, "摇杆采样", live ? (lastHz > 0 ? lastHz + " Hz" : "测量中") : "无数据",
        live ? MINT : GOLD);
    row(c, 467, "虚拟手柄", connected ? ControlService.source : "未连接", connected ? MINT : GOLD);
    line(c, 94, 526, 874, 526, BORDER, 2);
    String issue = !service ? "请开启「RC2 全局手柄」无障碍服务，返回后自动连接。"
        : !connected                              ? ControlService.localStatus
        : !live                                   ? ControlService.samplingIssue()
        : !ControlService.buttonWarning.isEmpty() ? ControlService.buttonWarning
                                                  : ControlService.localStatus + "。"
            + (auto ? "下次启动将自动尝试连接。" : "重新开机后请用电脑激活。");
    if (service && connected && live && ControlService.buttonWarning.isEmpty()) {
      issue = ControlService.source.equals("已激活")
          ? "手柄已就绪。" + (auto ? "支持本机自动激活。" : "重启后需用电脑激活。")
          : "旧版服务仍在运行，请用电脑重新激活。";
      label(c, issue, 94, 586, 31, TXT);
      label(c, "最近一秒最长采样间隔  " + ControlService.gap + " 毫秒", 94, 636, 28, SUB);
    } else {
      int split = Math.min(23, issue.length());
      if (issue.length() > 23)
        for (int i = split - 1; i >= 7; i--) {
          if ("。，。请".indexOf(issue.charAt(i)) >= 0) {
            split = i + (issue.charAt(i) == '请' ? 0 : 1);
            break;
          }
        }
      text(c, issue.substring(0, split), 94, 586, 31, GOLD, -1, false, 770);
      text(c, issue.substring(split), 94, 636, 31, GOLD, -1, false, 770);
    }
    button(c, "access", "无障碍设置", 92, 687, 374, 86, 0);
    button(c, "retry",
        connected  ? "手柄检测"
            : auto ? "重新激活"
                   : "电脑激活说明",
        488, 687, 390, 86, MINT);
    button(c, "auto", "本机自动激活     " + (auto ? "已开启" : "已关闭"), 92, 791, 786, 80, 0);
    panel(c, 949, 153, 923, 746);
    text(c, "摇杆响应", 995, 218, 39, TXT, -1, true, 0);
    text(c, "采样频率上限", 995, 310, 32, SUB, -1, false, 0);
    int q = ControlService.period;
    button(c, "slow", "省电  25 Hz", 993, 359, 265, 95, q == 40 ? BLUE : 0);
    button(c, "mid", "均衡  60 Hz", 1277, 359, 265, 95, q == 16 ? BLUE : 0);
    button(c, "fast", "快速  100 Hz", 1561, 359, 265, 95, q == 10 ? BLUE : 0);
    label(c, "实际采样率见左侧，受硬件响应和系统负载影响。", 995, 509, 30, SUB);
    line(c, 995, 561, 1824, 561, BORDER, 2);
    label(c, "中心死区", 995, 647, 33, TXT);
    button(c, "minus", "−", 1324, 600, 126, 93, 0);
    text(c, ControlService.dead + "%", 1512, 647, 44, MINT, -1, true, 165);
    button(c, "plus", "＋", 1698, 600, 126, 93, 0);
    label(c, "数值越小，轻推越灵敏。松手后仍有偏移时请调高。", 995, 759, 30, SUB);
    label(c, "死区外的行程会连续映射到满量程，不会突然跳变。", 995, 815, 30, SUB);
    button(c, "defaults", "恢复默认映射", 48, 940, 396, 99, 0);
    button(c, "clear", "清空映射", 468, 940, 305, 99, 0);
    button(c, "record", "按键记录", 797, 940, 313, 99, 0);
    button(c, "export", "导出映射", 1134, 940, 315, 99, 0);
    button(c, "back", "完成", 1473, 940, 399, 99, MINT);
  }
  private void overlay(Canvas c) {
    c.drawColor(0xb909101a);
    hitCount = 0;
    panel(c, 288, 94, 1344, 892);
    text(c, picker + "   ·   设置按键", 352, 180, 43, TXT, -1, true, 0);
    text(c, "选择目标按键即可保存，修改时会暂停输出。", 352, 255, 31, SUB, -1, false, 0);
    button(c, "close", "取消", 1375, 139, 197, 84, 0);
    int idx = Arrays.asList(LABELS).indexOf(picker);
    for (int i = 0; i < TARGETS.length; i++) {
      String t = TARGETS[i];
      button(c, "bind:" + t, t, 351 + (i % 6) * 207, 330 + (i / 6) * 135, 184, 110,
          idx >= 0 && mapped[idx].equals(t) ? MINT : 0);
    }
    button(c, "learn", "重新识别实体按键", 352, 793, 530, 107, 0);
    label(c, "仅在实际按键与面板不符时使用。", 922, 846, 31, SUB);
  }
  protected void onDraw(Canvas c) {
    super.onDraw(c);
    metadata();
    scale = Math.min(getWidth() / 1920f, getHeight() / 1080f);
    ox = (getWidth() - 1920 * scale) / 2;
    oy = (getHeight() - 1080 * scale) / 2;
    c.drawColor(BG);
    c.save();
    c.translate(ox, oy);
    c.scale(scale, scale);
    hitCount = 0;
    if (settings)
      settings(c);
    else
      home(c);
    if (picker != null)
      overlay(c);
    c.restore();
  }
  private String locate(float x, float y) {
    for (int i = 0; i < hitCount; i++)
      if (areas.get(i).contains((x - ox) / scale, (y - oy) / scale))
        return cmds.get(i);
    return "";
  }
  public boolean onTouchEvent(MotionEvent e) {
    int action = e.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN)
      pressed = locate(e.getX(), e.getY());
    else if (action == MotionEvent.ACTION_UP) {
      String h = pressed;
      pressed = "";
      if (!h.isEmpty() && h.equals(locate(e.getX(), e.getY()))) {
        performClick();
        actions.action(h);
      }
    } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN)
      pressed = "";
    invalidate();
    return true;
  }
  public boolean performClick() {
    super.performClick();
    return true;
  }
}
