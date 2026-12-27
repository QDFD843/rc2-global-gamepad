package local.rc2.controls;
import android.os.*;

/** Read-only MCU query matching McuStickActivity: receiver 6, command 6/4. */
final class McuReader {
  interface Listener {
    void values(int[] channels);
    void buttons(byte[] bytes);
    void error(String message);
  }
  private final Handler worker;
  private final HandlerThread thread =
      new HandlerThread("rc2-mcu-reader", android.os.Process.THREAD_PRIORITY_FOREGROUND);
  private final Listener listener;
  private volatile boolean running = true;
  private boolean waiting;
  private int failures;
  private final Runnable next = this::poll;
  private final Runnable timeout = () -> {
    if (!running || !waiting)
      return;
    callback = new Callback(); // A delayed reply to the old request must not replace new data.
    finish(null, "摇杆响应超时，正在重新采集");
  };
  private long sentAt;
  private IBinder service;
  private final Binder pushes = new Binder() {
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
        throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        if (reply != null)
          reply.writeString("com.dji.protocol.IPackListener");
        return true;
      }
      if (code == 1) {
        data.enforceInterface("com.dji.protocol.IPackListener");
        try {
          if (data.readInt() != 0) {
            int[] f = new int[15];
            for (int i = 0; i < 15; i++) f[i] = data.readInt();
            int size = data.readInt();
            byte[] b = size > 0 ? data.createByteArray() : null;
            if (running && b != null && f[13] == 6 && f[14] == 174 && f[5] == 2) {
              listener.buttons(b);
            }
          }
        } catch (Exception e) {
          android.util.Log.e("RC2Buttons", "Push decode", e);
        }
        return true;
      }
      return true;
    }
  };
  private Callback callback = new Callback();
  private final class Callback extends Binder {
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
        throws RemoteException {
      if (code == INTERFACE_TRANSACTION) {
        if (reply != null)
          reply.writeString("com.dji.protocol.IPackListener");
        return true;
      }
      if (code == 1 || code == 2) {
        data.enforceInterface("com.dji.protocol.IPackListener");
        try {
          if (code == 1 && data.readInt() != 0) {
            // Exact Pack.writeToParcel order: 15 scalar fields followed by data length/array.
            for (int i = 0; i < 15; i++) data.readInt();
            int size = data.readInt();
            byte[] bytes = size > 0 ? data.createByteArray() : null;
            if (bytes != null && bytes.length >= 12) {
              int[] result = new int[6];
              for (int i = 0; i < 6; i++)
                result[i] = (bytes[i * 2] & 255) | ((bytes[i * 2 + 1] & 255) << 8);
              deliver(result, "");
            } else
              deliver(null, "摇杆数据不完整，正在重试");
          } else
            deliver(null, "遥控器暂未返回通道数据，正在重试");
        } catch (Exception e) {
          deliver(null, "无法解析遥控器数据，请检查固件版本");
        }
        return true;
      }
      return super.onTransact(code, data, reply, flags);
    }
    private void deliver(int[] values, String error) {
      if (running)
        worker.post(() -> {
          if (running && this == callback && waiting)
            finish(values, error);
        });
    }
  }
  private void finish(int[] values, String error) {
    waiting = false;
    worker.removeCallbacks(timeout);
    if (values == null) {
      failures++;
      listener.error(error);
      if (failures >= 4) {
        failures = 0;
        unsubscribe();
        worker.postDelayed(this::init, 800);
      } else
        worker.postDelayed(next, 40L * failures);
      return;
    }
    failures = 0;
    listener.values(values);
    // One in-flight query. Enforce a minimum start-to-start interval, not a post-response delay.
    worker.postAtTime(
        next, Math.max(SystemClock.uptimeMillis(), sentAt + ControlService.interval()));
  }
  McuReader(Listener listener) {
    this.listener = listener;
    thread.start();
    worker = new Handler(thread.getLooper());
    worker.post(() -> init());
  }
  private void init() {
    if (!running)
      return;
    try {
      service = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class)
                    .invoke(null, "protocol");
      if (service == null)
        throw new Exception("protocol service unavailable");
      subscribe();
      poll();
    } catch (Exception e) {
      listener.error("系统遥控服务不可用，请检查机型和固件。正在重试");
      if (running)
        worker.postDelayed(this::init, 2000);
    }
  }
  private void poll() {
    if (!running)
      return;
    try {
      if (!waiting) {
        Parcel request = Parcel.obtain(), reply = Parcel.obtain();
        try {
          request.writeInterfaceToken("com.dji.protocol.IProtocolManager");
          request.writeInt(1);
          int[] fields = {85, 1, 0, 0, 4, 2, 0, 6, -1, 0, 2, 0, 0, 6, 4, 0, 0, 0, 300, 0};
          for (int v : fields) request.writeInt(v);
          request.writeStrongBinder(callback);
          waiting = true;
          sentAt = SystemClock.uptimeMillis();
          if (!service.transact(4, request, reply, 0))
            throw new Exception("query transaction rejected");
          reply.readException();
          worker.postDelayed(timeout, 380);
        } finally {
          request.recycle();
          reply.recycle();
        }
      }
    } catch (SecurityException e) {
      listener.error("系统拒绝读取摇杆。请检查固件与应用权限，重新开启无障碍服务");
      return;
    } catch (Exception e) {
      callback = new Callback();
      finish(null, "无法向遥控器请求数据，正在重新连接");
    }
  }
  private void subscribe() {
    Parcel p = Parcel.obtain(), r = Parcel.obtain();
    try {
      p.writeInterfaceToken("com.dji.protocol.IProtocolManager");
      p.writeInt(1);
      p.writeInt(1);
      for (int n : new int[] {4, 2, 0, 6, 6, 174}) p.writeInt(n);
      p.writeStrongBinder(pushes);
      if (!service.transact(2, p, r, 0))
        throw new RemoteException();
      r.readException();
      ControlService.buttonWarning = "";
    } catch (Exception e) {
      ControlService.buttonWarning = "无法监听机身按键，请重开无障碍服务";
    } finally {
      p.recycle();
      r.recycle();
    }
  }
  void stop() {
    running = false;
    worker.removeCallbacksAndMessages(null);
    worker.post(this::unsubscribe);
    thread.quitSafely();
  }
  private void unsubscribe() {
    if (service != null) {
      Parcel p = Parcel.obtain(), r = Parcel.obtain();
      try {
        p.writeInterfaceToken("com.dji.protocol.IProtocolManager");
        p.writeStrongBinder(pushes);
        service.transact(5, p, r, 0);
        r.readException();
      } catch (Exception ignored) {
      } finally {
        p.recycle();
        r.recycle();
      }
    }
  }
}
