package android.bluetooth;
public final class BluetoothAdapter {
    public static boolean checkBluetoothAddress(String value) {
        return value != null && value.matches("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}");
    }
}
