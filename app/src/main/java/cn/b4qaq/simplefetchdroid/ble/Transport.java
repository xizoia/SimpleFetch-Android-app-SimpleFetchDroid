package cn.b4qaq.simplefetchdroid.ble;

import android.bluetooth.BluetoothDevice;

/**
 * 设备传输抽象：BLE GATT 与经典蓝牙 SPP(RFCOMM) 共用同一套 V2Frame 收发语义。
 * <p>
 * DeviceSession 只依赖本接口，认证 / protobuf / Canopus 业务层无需感知底层是 BLE 还是 SPP。
 */
public interface Transport {

    /** 传输方式标识（用于日志与 UI 展示）。 */
    String kind(); // "BLE" / "SPP"

    /** 会话重绑监听（跨 Activity 生命周期复用）。 */
    void setListener(BleClient.Listener l);

    /** 蓝牙适配器是否可用。 */
    boolean isReady();

    /** 发起连接（异步，结果通过 listener.onConnected / onError / onDisconnected 回调）。 */
    void connect(BluetoothDevice device);

    void disconnect();

    void close();

    /** 发送一帧 V2 数据（普通队列）。 */
    void sendFrame(byte[] frame);

    /** 紧急控制帧（插队到队首）。 */
    void sendFrameUrgent(byte[] frame);

    /** Mass 大文件分片（严格 FIFO 追加到控制队列尾）。 */
    void sendMassFrame(byte[] frame);

    void setMtu(int mtu);

    int getMtu();

    /** 待发分片深度（供背压限速）。 */
    int outboundDepth();

    /** 读取设备基础信息（SPP 直接返回已知名称，电量为 -1）。 */
    void readDeviceInfo(BleClient.DeviceInfoListener l);

    /** 当前连接目标（可能为 null）。 */
    BluetoothDevice getDevice();
}
