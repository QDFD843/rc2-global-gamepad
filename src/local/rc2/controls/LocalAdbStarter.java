package local.rc2.controls;
import android.content.Context;
import android.os.Build;
import android.os.Process;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
/**
 * Uses only this device's already-running loopback ADB. Never changes ADB settings
 * or bypasses authentication. Only launches our fixed local gamepad bridge.
 */
final class LocalAdbStarter {
  private static final int CNXN = 0x4e584e43, OPEN = 0x4e45504f, OKAY = 0x59414b4f,
                           WRTE = 0x45545257, CLSE = 0x45534c43, AUTH = 0x48545541;
  private static final class Packet {
    int cmd, a, b;
    byte[] data;
  }
  static String start(Context context) {
    if (!"rc331".equals(Build.DEVICE))
      return "机型不符，此版本仅支持 DJI RC 2（rc331）";
    try (Socket socket = new Socket()) {
      socket.connect(new InetSocketAddress("127.0.0.1", 5555), 800);
      socket.setSoTimeout(3500);
      InputStream input = socket.getInputStream();
      OutputStream output = socket.getOutputStream();
      send(output, CNXN, 0x01000000, 4096, "host::\0".getBytes(StandardCharsets.UTF_8));
      Packet hello = read(input);
      if (hello.cmd == AUTH)
        return "本机调试需要授权。请用 USB 连接电脑，允许调试后运行电脑激活工具";
      if (hello.cmd != CNXN)
        throw new IOException("Unexpected local ADB response");
      String apk = context.getApplicationInfo().sourceDir;
      String quoted = "'" + apk.replace("'", "'\"'\"'") + "'";
      String command =
          "p=$(cat /data/local/tmp/rc2-xbox.pid 2>/dev/null); case \"$p\" in ''|*[!0-9]*) ;; *) "
          + "c=$(tr '\\000' ' ' < /proc/$p/cmdline 2>/dev/null); case \"$c\" in "
          + "*local.rc2.controls.GamepadBridgeMain*) kill \"$p\";; esac;; esac; "
          + "trap '' HUP; while read -r directive name value; do [ \"$directive\" = export ] || "
          + "continue; case \"$name\" in "
          + "ANDROID_*|BOOTCLASSPATH|DEX2OATBOOTCLASSPATH|SYSTEMSERVERCLASSPATH) export "
          + "\"$name=$value\";; esac; done < /init.environ.rc; unset LD_LIBRARY_PATH; CLASSPATH="
          + quoted
          + (" /system/bin/setsid /system/bin/app_process32 /system/bin "
              + "local.rc2.controls.GamepadBridgeMain ")
          + Process.myUid()
          + (" </dev/null >/data/local/tmp/rc2-xbox.log 2>&1 & sleep 1; head -c 2048 "
             + "/data/local/tmp/rc2-xbox.log");
      send(output, OPEN, 1, 0, ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8));
      StringBuilder response = new StringBuilder();
      for (int i = 0; i < 20; i++) {
        Packet p = read(input);
        if (p.cmd == WRTE) {
          if (response.length() < 4096)
            response.append(new String(p.data, StandardCharsets.UTF_8));
          send(output, OKAY, 1, p.a, new byte[0]);
        } else if (p.cmd == CLSE) {
          send(output, CLSE, 1, p.a, new byte[0]);
          String log = response.toString();
          if (log.contains("No space left"))
            return "遥控器存储空间不足，请清理空间后重试";
          if (log.contains("CANNOT LINK") || log.contains("NoSuchMethod"))
            return "系统运行组件不兼容，请核对遥控器固件";
          if (log.contains("registration timed out"))
            return "系统未注册虚拟手柄，请检查固件兼容性";
          if (log.contains("Permission denied") || log.contains("SecurityException")
              || log.contains("dispatch rejected"))
            return "系统拒绝派发手柄输入，请用电脑重新激活并检查固件兼容性";
          if (log.contains("Address already in use") || log.contains("EADDRINUSE"))
            return "手柄服务已被占用，请在电脑上重新激活";
          if (log.contains("not found") || log.contains("No such file")
              || log.contains("ClassNotFound"))
            return "系统缺少启动组件或应用文件，请检查固件并重新安装全局版";
          if (log.contains("Exception") || log.contains("Error"))
            return "手柄服务启动异常，请用电脑重新激活";
          return "正在等待系统注册虚拟手柄";
        } else if (p.cmd != OKAY)
          throw new IOException("Unexpected shell response");
      }
      return "本机辅助进程启动中";
    } catch (ConnectException e) {
      return "本机调试端口未开放。请用 USB 连接电脑并运行激活工具";
    } catch (SocketTimeoutException e) {
      return "本机调试响应超时。请稍后重试或改用电脑激活";
    } catch (SecurityException e) {
      return "系统拒绝调试连接，请检查权限或改用电脑激活";
    } catch (EOFException e) {
      return "调试连接中断，请重新激活并检查 USB 调试授权";
    } catch (Exception e) {
      return "本机调试响应异常，请用 USB 连接电脑并运行激活工具";
    }
  }
  private static void send(OutputStream out, int cmd, int a, int b, byte[] data)
      throws IOException {
    int sum = 0;
    for (byte v : data) sum += v & 255;
    ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
    header.putInt(cmd).putInt(a).putInt(b).putInt(data.length).putInt(sum).putInt(cmd ^ 0xffffffff);
    out.write(header.array());
    out.write(data);
    out.flush();
  }
  private static byte[] full(InputStream in, int n) throws IOException {
    byte[] b = new byte[n];
    int p = 0;
    while (p < n) {
      int k = in.read(b, p, n - p);
      if (k < 0)
        throw new EOFException();
      p += k;
    }
    return b;
  }
  private static Packet read(InputStream in) throws IOException {
    ByteBuffer h = ByteBuffer.wrap(full(in, 24)).order(ByteOrder.LITTLE_ENDIAN);
    Packet p = new Packet();
    p.cmd = h.getInt();
    p.a = h.getInt();
    p.b = h.getInt();
    int len = h.getInt(), sum = h.getInt(), magic = h.getInt();
    if (len < 0 || len > 65536 || magic != (p.cmd ^ 0xffffffff))
      throw new IOException("Invalid local ADB frame");
    p.data = full(in, len);
    int actual = 0;
    for (byte b : p.data) actual += b & 255;
    if (sum != actual && sum != 0)
      throw new IOException("Local ADB checksum mismatch");
    return p;
  }
}
