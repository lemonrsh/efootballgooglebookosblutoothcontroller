package android.bluetooth;
import java.util.List;
import java.util.concurrent.Executor;
public final class BluetoothHidDevice implements BluetoothProfile {
    public abstract static class Callback {
        public void onAppStatusChanged(BluetoothDevice d, boolean registered) {}
        public void onConnectionStateChanged(BluetoothDevice d, int state) {}
        public void onGetReport(BluetoothDevice d, byte type, byte id, int size) {}
    }
    public boolean registerApp(BluetoothHidDeviceAppSdpSettings s, BluetoothHidDeviceAppQosSettings in, BluetoothHidDeviceAppQosSettings out, Executor e, Callback c) { return false; }
    public boolean unregisterApp() { return false; }
    public boolean sendReport(BluetoothDevice d, int id, byte[] data) { return false; }
    public boolean replyReport(BluetoothDevice d, byte type, byte id, byte[] data) { return false; }
    public boolean connect(BluetoothDevice d) { return false; }
    public List<BluetoothDevice> getConnectedDevices() { return null; }
    public List<BluetoothDevice> getDevicesMatchingConnectionStates(int[] s) { return null; }
    public int getConnectionState(BluetoothDevice d) { return 0; }
}
