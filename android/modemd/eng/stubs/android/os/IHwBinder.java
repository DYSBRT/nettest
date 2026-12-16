// Compile-time signatures of the platform's HIDL class (a system API apps cannot see); never packaged: the
// running system has the real one.
package android.os;
public interface IHwBinder {
    void transact(int code, HwParcel request, HwParcel reply, int flags) throws RemoteException;
    IHwInterface queryLocalInterface(String descriptor);
    interface DeathRecipient { void serviceDied(long cookie); }
    boolean linkToDeath(DeathRecipient recipient, long cookie);
    boolean unlinkToDeath(DeathRecipient recipient);
}
