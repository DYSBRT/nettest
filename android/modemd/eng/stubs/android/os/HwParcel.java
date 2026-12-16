// Compile-time signatures of the platform's HIDL class (a system API apps cannot see); never packaged: the
// running system has the real one.
package android.os;
import java.util.ArrayList;
public class HwParcel {
    public HwParcel() {}
    public final void writeInterfaceToken(String s) {}
    public final void writeInt32(int v) {}
    public final void writeInt8Vector(ArrayList<Byte> v) {}
    public final void writeStrongBinder(IHwBinder b) {}
    public final void writeStatus(int s) {}
    public final void writeString(String s) {}
    public final void writeStringVector(ArrayList<String> v) {}
    public final void writeBuffer(HwBlob b) {}
    public final void enforceInterface(String s) {}
    public final int readInt32() { return 0; }
    public final ArrayList<Byte> readInt8Vector() { return null; }
    public final HwBlob readBuffer(long size) { return null; }
    public final void verifySuccess() {}
    public final void releaseTemporaryStorage() {}
    public final void release() {}
    public final void send() {}
}
