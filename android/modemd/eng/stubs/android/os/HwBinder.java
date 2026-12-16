// Compile-time signatures of the platform's HIDL class (a system API apps cannot see); never packaged: the
// running system has the real one.
package android.os;
public abstract class HwBinder implements IHwBinder {
    public HwBinder() {}
    public final void transact(int code, HwParcel request, HwParcel reply, int flags) throws RemoteException {}
    public abstract void onTransact(int code, HwParcel request, HwParcel reply, int flags) throws RemoteException;
    public static IHwBinder getService(String iface, String name, boolean retry) throws RemoteException, java.util.NoSuchElementException { return null; }
    public static void configureRpcThreadpool(long maxThreads, boolean callerWillJoin) {}
    public static void joinRpcThreadpool() {}
    public boolean linkToDeath(DeathRecipient recipient, long cookie) { return false; }
    public boolean unlinkToDeath(DeathRecipient recipient) { return false; }
}
