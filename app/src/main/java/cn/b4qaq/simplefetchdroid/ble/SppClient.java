package cn.b4qaq.simplefetchdroid.ble;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import cn.b4qaq.simplefetchdroid.frame.V2Frame;

/**
 * 经典蓝牙 SPP (RFCOMM) 传输：对齐 OronBox 的 connect 路径。
 *
 * <p>系统配对完成后，手机可凭 MAC 直接建 ACL + RFCOMM 链路，<b>不依赖手环正在发 BLE 广播</b>，
 * 因此无需把设备切到「连接新手机」状态。上层 V2Frame 与认证逻辑与 BLE 完全一致。
 */
@SuppressLint("MissingPermission")
public class SppClient implements Transport {

    private static final String TAG = "SppClient";

    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
    private static final int[] FALLBACK_CHANNELS = {5, 1};
    private static final int CHUNK_SIZE = 512;
    private static final long BOND_TIMEOUT_MS = 10000;
    private static final long CHANNEL_CONNECT_TIMEOUT_MS = 3000;
    private static final long UUID_CONNECT_TIMEOUT_MS = 6000;
    private static final long SDP_TIMEOUT_MS = 8000;

    private final Context context;
    private final BluetoothAdapter adapter;
    private final Handler main;
    private final ExecutorService connectExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spp-connect");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService writeExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spp-write");
        t.setDaemon(true);
        return t;
    });

    private volatile BleClient.Listener listener;
    private final AtomicInteger generation = new AtomicInteger(0);
    private volatile BluetoothDevice device;
    private volatile BluetoothSocket socket;
    private volatile Thread readThread;
    private final List<BluetoothSocket> connectingSockets = new ArrayList<>();
    private final Object stateLock = new Object();

    private final ArrayDeque<byte[]> ctrlQueue = new ArrayDeque<>();
    private final ArrayDeque<byte[]> dataQueue = new ArrayDeque<>();
    private final ByteArrayOutputStream rxBuf = new ByteArrayOutputStream();
    private final AtomicBoolean writing = new AtomicBoolean(false);

    public SppClient(Context context, BleClient.Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        BluetoothManager bm = (BluetoothManager) this.context.getSystemService(Context.BLUETOOTH_SERVICE);
        this.adapter = bm != null ? bm.getAdapter() : null;
        this.main = new Handler(Looper.getMainLooper());
    }

    @Override public String kind() { return "SPP"; }
    @Override public void setListener(BleClient.Listener l) { this.listener = l; }
    @Override public boolean isReady() { return adapter != null && adapter.isEnabled(); }
    @Override public BluetoothDevice getDevice() { return device; }
    @Override public void setMtu(int mtu) { /* RFCOMM 无 ATT MTU 概念 */ }
    @Override public int getMtu() { return 512; }
    @Override public int outboundDepth() { return ctrlQueue.size() + dataQueue.size(); }

    @Override
    public void readDeviceInfo(BleClient.DeviceInfoListener l) {
        BleClient.DeviceInfo info = new BleClient.DeviceInfo();
        BluetoothDevice d = device;
        String name = d != null ? d.getName() : null;
        info.name = name == null ? "" : name;
        info.isWearOs = BleClient.isWearOsName(info.name);
        if (l != null) l.onDeviceInfo(info);
    }

    // ==================== 连接 ====================

    @Override
    public void connect(BluetoothDevice dev) {
        if (dev == null) {
            listener.onError("connect", "设备为空");
            listener.onDisconnected();
            return;
        }
        final int gen = generation.incrementAndGet();
        closeTransport();
        device = dev;
        connectExec.execute(() -> connectBlocking(dev, gen));
    }

    private void connectBlocking(BluetoothDevice dev, int gen) {
        List<String> failures = new ArrayList<>();
        try {
            if (adapter == null) throw new IOException("蓝牙适配器不可用");
            if (adapter.isDiscovering()) adapter.cancelDiscovery();

            ensureBonded(dev, gen);
            checkGen(gen);

            BluetoothSocket connected = null;
            for (int ch : FALLBACK_CHANNELS) {
                connected = tryChannel(dev, ch, gen, failures);
                if (connected != null) break;
                checkGen(gen);
            }
            if (connected == null) {
                connected = tryUuid(dev, SPP_UUID, gen, failures, "标准 SPP UUID");
            }
            checkGen(gen);
            if (connected == null) {
                connected = trySdpUuid(dev, gen, failures);
            }
            checkGen(gen);
            if (connected == null) {
                throw new IOException("无可用 SPP 通道: " + String.join("; ", failures));
            }

            synchronized (stateLock) {
                if (gen != generation.get()) {
                    safeClose(connected);
                    return;
                }
                socket = connected;
            }
            startReadThread(connected, gen);
            Log.i(TAG, "SPP 已连接 " + dev.getAddress());
            main.post(() -> {
                if (gen == generation.get()) {
                    listener.onConnected(dev.getName() != null ? dev.getName() : dev.getAddress());
                }
            });
        } catch (Exception e) {
            if (gen == generation.get()) {
                Log.w(TAG, "SPP 连接失败: " + e.getMessage());
                closeTransport();
                main.post(() -> {
                    if (gen == generation.get()) {
                        listener.onError("connect", "SPP 连接失败: " + describe(e));
                        listener.onDisconnected();
                    }
                });
            }
        }
    }

    private void checkGen(int gen) throws IOException {
        if (gen != generation.get()) throw new IOException("SPP 连接已取消");
    }

    /** 系统级配对：广播 + 轮询验证真实 bondState，容忍 createBond 返回 false 的 ROM。 */
    private void ensureBonded(BluetoothDevice dev, int gen) throws IOException {
        if (dev.getBondState() == BluetoothDevice.BOND_BONDED) return;
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean sawBonding = new AtomicBoolean(false);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (!BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(intent.getAction())) return;
                BluetoothDevice changed = extraDevice(intent);
                if (changed == null || !dev.getAddress().equals(changed.getAddress())) return;
                if (changed.getBondState() == BluetoothDevice.BOND_BONDED) latch.countDown();
            }
        };
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        try {
            registerReceiverSafe(receiver, filter);
            if (dev.getBondState() != BluetoothDevice.BOND_BONDING
                    && dev.getBondState() != BluetoothDevice.BOND_BONDED) {
                try {
                    dev.createBond();
                } catch (Exception ignored) {
                }
            }
            long deadline = System.currentTimeMillis() + BOND_TIMEOUT_MS;
            while (latch.getCount() > 0 && System.currentTimeMillis() < deadline) {
                checkGen(gen);
                int state = dev.getBondState();
                if (state == BluetoothDevice.BOND_BONDED) {
                    latch.countDown();
                } else if (state == BluetoothDevice.BOND_BONDING) {
                    sawBonding.set(true);
                } else if (sawBonding.get()) {
                    throw new IOException("系统配对失败，请在系统蓝牙设置中取消配对后重试");
                }
                if (latch.getCount() > 0) {
                    try { latch.await(150, TimeUnit.MILLISECONDS); }
                    catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new IOException("配对被中断"); }
                }
            }
            if (dev.getBondState() != BluetoothDevice.BOND_BONDED) {
                throw new IOException("系统配对超时（需在弹窗中确认配对）");
            }
        } finally {
            try { context.unregisterReceiver(receiver); } catch (Exception ignored) {}
        }
    }

    private BluetoothSocket tryChannel(BluetoothDevice dev, int channel, int gen, List<String> failures) throws IOException {
        String[] methods = {"createInsecureRfcommSocket", "createRfcommSocket"};
        for (String name : methods) {
            checkGen(gen);
            BluetoothSocket s;
            try {
                Method m = dev.getClass().getMethod(name, int.class);
                s = (BluetoothSocket) m.invoke(dev, channel);
            } catch (Exception e) {
                failures.add("ch" + channel + "/" + name + ": " + describe(e));
                continue;
            }
            try {
                if (connectSocket(s, CHANNEL_CONNECT_TIMEOUT_MS, gen)) return s;
                failures.add("ch" + channel + "/" + name + ": 连接失败");
            } catch (Exception e) {
                failures.add("ch" + channel + "/" + name + ": " + describe(e));
            }
        }
        return null;
    }

    private BluetoothSocket tryUuid(BluetoothDevice dev, UUID uuid, int gen, List<String> failures, String label) throws IOException {
        boolean[] insecure = {true, false};
        for (boolean inc : insecure) {
            checkGen(gen);
            BluetoothSocket s = null;
            try {
                s = inc ? dev.createInsecureRfcommSocketToServiceRecord(uuid)
                        : dev.createRfcommSocketToServiceRecord(uuid);
                if (connectSocket(s, UUID_CONNECT_TIMEOUT_MS, gen)) return s;
                failures.add(label + (inc ? " insecure" : " secure") + ": 连接失败");
            } catch (Exception e) {
                failures.add(label + (inc ? " insecure" : " secure") + ": " + describe(e));
            } finally {
                if (s != null && !s.isConnected()) safeClose(s);
            }
        }
        return null;
    }

    private BluetoothSocket trySdpUuid(BluetoothDevice dev, int gen, List<String> failures) {
        CountDownLatch latch = new CountDownLatch(1);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                if (!BluetoothDevice.ACTION_UUID.equals(intent.getAction())) return;
                BluetoothDevice changed = extraDevice(intent);
                if (changed != null && dev.getAddress().equals(changed.getAddress())) latch.countDown();
            }
        };
        registerReceiverSafe(receiver, new IntentFilter(BluetoothDevice.ACTION_UUID));
        try {
            if (!dev.fetchUuidsWithSdp()) {
                failures.add("SDP 启动失败");
                return null;
            }
            boolean sdpDone;
            try { sdpDone = latch.await(SDP_TIMEOUT_MS, TimeUnit.MILLISECONDS); }
            catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new IOException("SDP 被中断"); }
            if (!sdpDone) failures.add("SDP 查询超时");
            checkGen(gen);
            android.os.ParcelUuid[] uuids = dev.getUuids();
            if (uuids == null) {
                failures.add("SDP 未返回 UUID");
                return null;
            }
            for (android.os.ParcelUuid p : uuids) {
                String u = p.getUuid().toString().toLowerCase(Locale.US);
                if (u.startsWith("00001101") || SPP_UUID.equals(p.getUuid())) {
                    return tryUuid(dev, p.getUuid(), gen, failures, "SDP UUID " + p.getUuid());
                }
            }
            failures.add("SDP 未发现 SPP 服务");
            return null;
        } catch (Exception e) {
            failures.add("SDP: " + describe(e));
            return null;
        } finally {
            try { context.unregisterReceiver(receiver); } catch (Exception ignored) {}
        }
    }


    private boolean connectSocket(BluetoothSocket s, long timeoutMs, int gen) throws IOException {
        synchronized (stateLock) {
            if (gen != generation.get()) { safeClose(s); return false; }
            connectingSockets.add(s);
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean ok = new AtomicBoolean(false);
        AtomicBoolean failed = new AtomicBoolean(false);
        Thread t = new Thread(() -> {
            try {
                s.connect();
                ok.set(true);
            } catch (Exception ignored) {
                failed.set(true);
            } finally {
                latch.countDown();
            }
        }, "spp-socket-connect");
        t.setDaemon(true);
        t.start();
        try {
            boolean done;
            try { done = latch.await(timeoutMs, TimeUnit.MILLISECONDS); }
            catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new IOException("连接被中断"); }
            if (!done) throw new IOException("连接超时 " + timeoutMs + "ms");
            if (failed.get()) throw new IOException("对端拒绝或链路失败");
            if (gen != generation.get()) { safeClose(s); return false; }
            return ok.get() && s.isConnected();
        } finally {
            synchronized (stateLock) { connectingSockets.remove(s); }
            if (!ok.get() || gen != generation.get()) safeClose(s);
        }
    }

    private void startReadThread(BluetoothSocket s, int gen) {
        Thread thread = new Thread(() -> {
            byte[] buf = new byte[1024];
            try {
                InputStream in = s.getInputStream();
                while (!Thread.currentThread().isInterrupted() && gen == generation.get()) {
                    int n = in.read(buf);
                    if (n <= 0) break;
                    handleRx(Arrays.copyOf(buf, n));
                }
            } catch (Exception e) {
                Log.w(TAG, "SPP 读取结束: " + describe(e));
            } finally {
                boolean current = (Thread.currentThread() == readThread)
                        && (s == socket) && (gen == generation.get());
                if (current) {
                    closeTransport();
                    main.post(() -> {
                        if (gen == generation.get()) listener.onDisconnected();
                    });
                }
            }
        }, "spp-read");
        thread.setDaemon(true);
        synchronized (stateLock) {
            if (s != socket || gen != generation.get()) { safeClose(s); return; }
            readThread = thread;
        }
        thread.start();
    }

    // ==================== 接收（与 BleClient 同构的 V2Frame 组帧） ====================

    private void handleRx(byte[] chunk) {
        if (chunk == null || chunk.length == 0) return;
        synchronized (rxBuf) {
            rxBuf.write(chunk, 0, chunk.length);
            while (true) {
                byte[] snapshot = rxBuf.toByteArray();
                if (snapshot.length < 8) return;
                int size = V2Frame.packetSize(snapshot);
                if (size == -1) return;
                if (size == -2) {
                    int next = findPreamble(snapshot, 1);
                    trimBufferLocked(next < 0 ? snapshot.length : next);
                    continue;
                }
                if (snapshot.length < size) return;
                byte[] frameBytes = Arrays.copyOf(snapshot, size);
                trimBufferLocked(size);
                V2Frame.Decoded d = V2Frame.decode(frameBytes);
                if (d == null) continue;
                switch (d.type) {
                    case V2Frame.TYPE_SESSION_CONFIG:
                        listener.onSessionConfig(d.opcode);
                        break;
                    case V2Frame.TYPE_DATA:
                        sendFrame(V2Frame.encodeAck(d.seq));
                        listener.onDataRaw(d.rawChannel, d.opcode, d.data);
                        break;
                    case V2Frame.TYPE_ACK:
                    default:
                        break;
                }
            }
        }
    }

    private void trimBufferLocked(int n) {
        byte[] remain = rxBuf.toByteArray();
        rxBuf.reset();
        if (n >= 0 && n < remain.length) rxBuf.write(remain, n, remain.length - n);
    }

    private static int findPreamble(byte[] buf, int from) {
        for (int i = from; i < buf.length - 1; i++) {
            if (buf[i] == V2Frame.PREAMBLE[0] && buf[i + 1] == V2Frame.PREAMBLE[1]) return i;
        }
        return -1;
    }

    // ==================== 发送 ====================

    @Override
    public void sendFrame(byte[] frame) {
        enqueue(frame, false, false);
    }

    @Override
    public void sendFrameUrgent(byte[] frame) {
        enqueue(frame, true, false);
    }

    @Override
    public void sendMassFrame(byte[] frame) {
        enqueue(frame, true, true);
    }

    /** urgent=true 且 fifo=true → Mass 控制队列正序；urgent=true 且 fifo=false → 控制帧插队。 */
    private void enqueue(byte[] frame, boolean urgent, boolean fifo) {
        if (frame == null || frame.length == 0) return;
        int k = (frame.length + CHUNK_SIZE - 1) / CHUNK_SIZE;
        synchronized (ctrlQueue) {
            if (!urgent) {
                for (int off = 0; off < frame.length; off += CHUNK_SIZE) {
                    dataQueue.addLast(Arrays.copyOfRange(frame, off, Math.min(frame.length, off + CHUNK_SIZE)));
                }
            } else if (fifo) {
                for (int off = 0; off < frame.length; off += CHUNK_SIZE) {
                    ctrlQueue.addLast(Arrays.copyOfRange(frame, off, Math.min(frame.length, off + CHUNK_SIZE)));
                }
            } else {
                for (int i = k - 1; i >= 0; i--) {
                    int start = i * CHUNK_SIZE;
                    ctrlQueue.addFirst(Arrays.copyOfRange(frame, start, Math.min(frame.length, start + CHUNK_SIZE)));
                }
            }
        }
        pumpQueue();
    }

    private void pumpQueue() {
        if (!writing.compareAndSet(false, true)) return;
        writeExec.execute(() -> {
            try {
                BluetoothSocket s = socket;
                if (s == null || !s.isConnected()) return;
                OutputStream out = s.getOutputStream();
                while (true) {
                    byte[] piece;
                    synchronized (ctrlQueue) {
                        piece = !ctrlQueue.isEmpty() ? ctrlQueue.poll() : dataQueue.poll();
                    }
                    if (piece == null) break;
                    out.write(piece);
                }
                out.flush();
            } catch (Exception e) {
                Log.w(TAG, "SPP 写入失败: " + describe(e));
                closeTransport();
                main.post(() -> listener.onDisconnected());
            } finally {
                writing.set(false);
                // 写入期间可能有新帧入队，补抽一次
                if (socket != null && socket.isConnected() && (!ctrlQueue.isEmpty() || !dataQueue.isEmpty())) {
                    pumpQueue();
                }
            }
        });
    }

    // ==================== 生命周期 ====================

    @Override
    public void disconnect() {
        generation.incrementAndGet();
        closeTransport();
    }

    @Override
    public void close() {
        generation.incrementAndGet();
        closeTransport();
        connectExec.shutdownNow();
        writeExec.shutdownNow();
    }

    private void closeTransport() {
        Thread rt;
        BluetoothSocket s;
        List<BluetoothSocket> pending;
        synchronized (stateLock) {
            rt = readThread;
            readThread = null;
            s = socket;
            socket = null;
            pending = new ArrayList<>(connectingSockets);
            connectingSockets.clear();
        }
        if (rt != null && rt != Thread.currentThread()) rt.interrupt();
        for (BluetoothSocket p : pending) safeClose(p);
        safeClose(s);
        synchronized (ctrlQueue) {
            ctrlQueue.clear();
            dataQueue.clear();
        }
        synchronized (rxBuf) { rxBuf.reset(); }
    }

    private static void safeClose(BluetoothSocket s) {
        if (s == null) return;
        try { s.close(); } catch (Exception ignored) {}
    }

    private void registerReceiverSafe(BroadcastReceiver r, IntentFilter f) {
        try {
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
            else context.registerReceiver(r, f);
        } catch (Exception ignored) {}
    }

    private static BluetoothDevice extraDevice(Intent intent) {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
            }
            return intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        } catch (Exception e) {
            return null;
        }
    }

    private static String describe(Throwable e) {
        Throwable cause = (e instanceof java.lang.reflect.InvocationTargetException && e.getCause() != null)
                ? e.getCause() : e;
        String msg = cause.getMessage();
        return msg == null || msg.trim().isEmpty()
                ? cause.getClass().getSimpleName()
                : cause.getClass().getSimpleName() + ": " + msg.replace('\n', ' ').trim();
    }
}
