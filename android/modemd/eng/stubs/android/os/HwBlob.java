// Compile-time signatures of the platform's HIDL class (a system API apps cannot see); never packaged: the
// running system has the real one.
package android.os;
public class HwBlob {
    public HwBlob(int size) {}
    public final int getInt32(long offset) { return 0; }
    public final void putInt32(long offset, int x) {}
    public final void putInt64(long offset, long x) {}
}
