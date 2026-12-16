package com.efira.modemd;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Binder;
import android.os.HwBinder;
import android.os.HwBlob;
import android.os.HwParcel;
import android.os.IBinder;
import android.os.IHwBinder;
import android.os.IHwInterface;
import android.os.Parcel;
import android.os.RemoteException;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/**
 * efira-engd: the Efira app's root helper for the engineering menu of a Samsung Shannon modem (Pixel 6–10), the
 * modem's own service menu ("Network Setting": band selection, cell and frequency locks, NR mode…) that the vendor's
 * engineering menu (*#*#4412#*#*) shows. GPL-3.0, like the app.
 *
 * It talks to the vendor RIL's HAL vendor.samsung_slsi.telephony.hardware.radioExternal@1.0::IOemSlsiRadioExternal
 * ("rilExternal") as the engineering menu does: raw request 2 opens a part of the menu (1 = Network Setting; 255 closes it),
 * 3 selects a line by number (255 goes back), 6 types text. Every screen comes back as indication 2002: the line
 * count, each line's number and 32 characters, then a title, a mark and the level. SELinux keeps apps (on some builds
 * even the engineering menu) away from the HAL; a root process can reach it. Phones launched with Android 16 (Pixel 10) have
 * no HIDL service: the same HAL is a stable AIDL service there,
 * vendor.samsung_slsi.telephony.hardware.radioExternal.IOemSlsiRadioExternal/default, with the same requests and
 * screens (see {@link Aidl}). Whichever exists is used. Started with app_process from this dex:
 *
 *   CLASSPATH=efira-engd.dex app_process /system/bin --nice-name=efira-engd com.efira.modemd.EngMenu -uid <app uid> -name <socket>
 *
 * The app talks over an abstract socket, one line of JSON each way, from its own uid (or root) only:
 *   {"cmd":"version"}                 → {"ok":true,"version":"1"}
 *   {"cmd":"open","part":1}           → the screen that follows
 *   {"cmd":"select","line":N}         → the screen that follows (a line's number, as the screen gave it)
 *   {"cmd":"back"} / {"cmd":"text","text":"1300"} → the screen that follows
 *   {"cmd":"close"}                   → {"ok":true}
 *   {"cmd":"lock","phone":0}          → {"ok":true,"lock":[mode,rat,ltePci,lteEarfcn,gsmArfcn,wcdmaPsc,wcdmaUarfcn]}
 *   {"cmd":"unlock","phone":0}        → {"ok":true,"result":0}
 * The last two bypass the menu: raw requests 25 and 26 (RILC_REQ_GET_FREQUENCY_LOCK and RILC_REQ_SET_FREQUENCY_LOCK in
 * the RIL's own log), seven 32-bit numbers each way. The menu does not show the lock the modem holds, and its "Freq
 * Lock Reset" leaves an LTE lock in force (mode stays 1, channel and PCI stay), so the lock is read with 25 and
 * released with 26, mode 0; nothing else is set that way. The modem answers 0 when it accepted it.
 *
 * Outside the HAL: Android's manual network selection (what the phone's network list in Settings does), which
 * telephony lets a root process use. The menu has no such option; Android keeps the selection across reboots.
 *   {"cmd":"plmn","sub":3}                    → {"ok":true,"mode":1,"plmn":""}  (1 automatic, 2 manual; its network)
 *   {"cmd":"plmn_set","sub":3,"plmn":"26201"} → {"ok":true,"result":true}, or {"ok":true,"pending":true} when the
 *                                               modem is still at it after "wait" ms (it goes on by itself)
 *   {"cmd":"plmn_auto","sub":3}               → the same
 *
 * A subscription's usage setting (Android 13+), which Android passes to the modem:
 *   {"cmd":"usage_set","sub":3,"usage":2}     → {"ok":true,"result":true}   1 voice-centric, 2 data-centric
 *
 * Two more telephony calls for the lock, which the modem applies only while idle and holds only from its next start:
 *   {"cmd":"restart","phone":0}            → {"ok":true,"result":true}: restarts the modem alone
 *                                            (TelephonyManager.rebootModem); the answer comes at once, the modem
 *                                            goes down 0.5 s later and answers again about 8 s after that
 *   {"cmd":"radio","on":false,"sub":3,"for":20000} → that SIM's radio off, as in airplane mode (no "sub": the
 *                                            default phone's); on again by {"on":true}, or by itself after "for" ms
 *                                            if the app does not return
 *
 * A long screen comes in pieces (indication 2, rilExternalRawIndicationSeg; the engineering menu itself does not join them
 * and shows nothing), joined here. A screen: {"ok":true,"n":<screens so far>,"level":L,"mark":M,
 * "lines":[[number,"text"],…]}, sent once the modem has drawn nothing for "quiet" ms (default 40). With
 * "until":"<text>", only once a screen has that text (a "Done" draws a notice first and its page 300–500 ms later),
 * for at most "until_ms" after the first screen (default: all of "wait"). If no new screen comes within "wait" ms
 * (default 4000), the last one is sent with "stale":true. After a minute without requests the menu is closed and the
 * helper exits.
 */
public final class EngMenu {
    static final String VERSION = "9";
    static final String PREFIX = "vendor.samsung_slsi.telephony.hardware.radioExternal@1.0::";
    static final String HAL = PREFIX + "IOemSlsiRadioExternal";
    static final String IND = PREFIX + "IOemSlsiRadioExternalInd";
    static final String RES = PREFIX + "IOemSlsiRadioExternalRes";
    static final String BASE = "android.hidl.base@1.0::IBase";
    static final int SHOW_SCREEN = 2002;
    static final int GET_FREQUENCY_LOCK = 25;
    static final int SET_FREQUENCY_LOCK = 26;
    static final long IDLE_MS = 60_000;

    static IHwBinder hal;
    static int client = -1;
    static int serial = 1;
    static boolean open;
    static volatile long lastRequest = System.currentTimeMillis();
    /** When the radio this helper switched off comes back on by itself; 0 unless the helper turned it off. */
    static volatile long radioBack;
    /** That radio's subscription, or −1 for the default phone. */
    static volatile int radioSub = -1;
    /** Default wait for a burst of screens to end (the modem draws a screen 5–30 ms after a step). */
    static final long QUIET_MS = 40;

    static final Object screenLock = new Object();
    static long screens;
    static byte[] screen;
    /** Pieces of a screen too long for one indication (indication 2), gathered until whole. */
    static java.io.ByteArrayOutputStream pieces;

    /** Answers worth reading (the lock requests'), by request serial. */
    static final java.util.HashMap<Integer, byte[]> answers = new java.util.HashMap<>();
    static final java.util.HashMap<Integer, Integer> errors = new java.util.HashMap<>();

    /** The HAL's callbacks: responses, indications (screens), and the calls HIDL makes on any object. */
    static final class Callback extends HwBinder {
        final String descriptor;

        Callback(String descriptor) {
            this.descriptor = descriptor;
        }

        @Override
        public IHwInterface queryLocalInterface(String name) {
            return null;
        }

        @Override
        public void onTransact(int code, HwParcel request, HwParcel reply, int flags) {
            try {
                switch (code) {
                    case 256067662: { // interfaceChain
                        request.enforceInterface(BASE);
                        ArrayList<String> chain = new ArrayList<>();
                        chain.add(descriptor);
                        chain.add(BASE);
                        reply.writeStatus(0);
                        reply.writeStringVector(chain);
                        reply.send();
                        return;
                    }
                    case 256136003: // interfaceDescriptor
                        request.enforceInterface(BASE);
                        reply.writeStatus(0);
                        reply.writeString(descriptor);
                        reply.send();
                        return;
                    case 256921159: // ping
                        request.enforceInterface(BASE);
                        reply.writeStatus(0);
                        reply.send();
                        return;
                    case 257049926: { // getDebugInfo
                        request.enforceInterface(BASE);
                        reply.writeStatus(0);
                        HwBlob info = new HwBlob(24);
                        info.putInt32(0, -1);
                        info.putInt64(8, 0);
                        info.putInt32(16, 0);
                        reply.writeBuffer(info);
                        reply.send();
                        return;
                    }
                    default:
                        break;
                }
                if (code == 1 && descriptor.equals(RES)) {
                    // rilExternalRawResponse: {phone, serial, request, length, error} and the answer's bytes.
                    request.enforceInterface(RES);
                    HwBlob info = request.readBuffer(20);
                    answered(info.getInt32(4), info.getInt32(16), bytes(request.readInt8Vector()));
                    return;
                }
                if ((code == 1 || code == 2) && descriptor.equals(IND)) {
                    request.enforceInterface(IND);
                    int id = request.readInt32();
                    request.readInt32(); // the phone
                    ArrayList<Byte> data = request.readInt8Vector();
                    request.readInt32(); // this piece's length
                    if (id != SHOW_SCREEN || data == null) return;
                    if (code == 2) {
                        // rilExternalRawIndicationSeg: the piece's index (from 0) and the whole length.
                        int index = request.readInt32(), total = request.readInt32();
                        drawn(bytes(data), index, total);
                    } else {
                        drawn(bytes(data), -1, 0);
                    }
                }
            } catch (Throwable ignored) {
                // Unreadable callbacks are ignored.
            }
        }
    }

    static byte[] bytes(ArrayList<Byte> data) {
        byte[] bytes = new byte[data == null ? 0 : data.size()];
        for (int i = 0; i < bytes.length; i++) bytes[i] = data.get(i);
        return bytes;
    }

    /** The answer to request [number], kept only when someone waits for it (menu requests return nothing useful). */
    static void answered(int number, int error, byte[] bytes) {
        synchronized (answers) {
            if (answers.containsKey(number)) {
                answers.put(number, bytes);
                errors.put(number, error);
                answers.notifyAll();
            }
        }
    }

    /** A screen, or a piece of a long one ([index] from 0, [total] the whole length; −1 for a whole screen). */
    static void drawn(byte[] bytes, int index, int total) {
        synchronized (screenLock) {
            if (index >= 0) {
                if (index == 0 || pieces == null) pieces = new java.io.ByteArrayOutputStream();
                pieces.write(bytes, 0, bytes.length);
                if (pieces.size() < total) return;
                bytes = pieces.toByteArray();
                pieces = null;
            }
            screen = bytes;
            screens++;
            screenLock.notifyAll();
        }
    }

    static final Callback responses = new Callback(RES);
    static final Callback indications = new Callback(IND);

    /**
     * The same HAL as stable AIDL (phones launched with Android 16: Pixel 10, Exynos 5400), read from the vendor's
     * vendor.samsung_slsi.telephony.hardware.radioExternal-V1-ndk.so and libril_sitril.so. Methods are numbered in name
     * order (1 clearResponseFunctions, 2 sendRequestRaw, 3 sendRequestRawSegment, 4 setIndicationFilter,
     * 5 setResponseFunctions, the only one that returns something: the client number); arguments as in HIDL minus the
     * lengths (sendRequestRaw: serial, client, request, phone, bytes). Answers come as Res 1 sendRequestRawResponse
     * ({phone, serial, request, length, error} as a parcelable, then the bytes), screens as Ind 1
     * rilExternalRawIndication (id, phone, bytes) and Ind 2 …Seg (the same, then the piece's index and total length).
     * The vendor calls the callbacks with FLAG_PRIVATE_VENDOR, so they need VINTF stability, as binders of a
     * @VintfStability interface have.
     */
    static final class Aidl {
        static final String PACKAGE = "vendor.samsung_slsi.telephony.hardware.radioExternal.";
        static final String SERVICE = PACKAGE + "IOemSlsiRadioExternal";
        static final String INSTANCE = SERVICE + "/default";
        static final String RES = PACKAGE + "IOemSlsiRadioExternalRes";
        static final String IND = PACKAGE + "IOemSlsiRadioExternalInd";
        /** Version 1's hash, as in the vendor's library. */
        static final String HASH = "62c86cf5f8f15456f451d2241b4f21b10627e514";
        static final int CLEAR_RESPONSE_FUNCTIONS = 1;
        static final int SEND_REQUEST_RAW = 2;
        static final int SET_RESPONSE_FUNCTIONS = 5;
        static final int GET_INTERFACE_HASH = 0x00fffffe;
        static final int GET_INTERFACE_VERSION = 0x00ffffff;

        /** [INSTANCE], or a stand-in service of the same format for tests (-aidl <name>). */
        static String instance = INSTANCE;

        /** Why the callbacks could not get VINTF stability (then the vendor cannot call them); null if they could. */
        static String unstable;

        /** The service, or null when the phone has none (or this process cannot see it). */
        static IBinder find() {
            try {
                return (IBinder) Class.forName("android.os.ServiceManager").getMethod("checkService", String.class).invoke(null, instance);
            } catch (Throwable notThere) {
                return null;
            }
        }

        static int register(IBinder service) throws Exception {
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(SERVICE);
                data.writeStrongBinder(aidlResponses);
                data.writeStrongBinder(aidlIndications);
                data.writeString("efira");
                service.transact(SET_RESPONSE_FUNCTIONS, data, reply, 0);
                reply.readException();
                return reply.readInt();
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        static void send(IBinder service, int number, int client, int request, int phone, byte[] bytes) throws Exception {
            Parcel data = Parcel.obtain();
            try {
                data.writeInterfaceToken(SERVICE);
                data.writeInt(number);
                data.writeInt(client);
                data.writeInt(request);
                data.writeInt(phone);
                data.writeByteArray(bytes);
                service.transact(SEND_REQUEST_RAW, data, null, IBinder.FLAG_ONEWAY);
            } finally {
                data.recycle();
            }
        }

        static void clear(IBinder service, int client) throws Exception {
            Parcel data = Parcel.obtain();
            try {
                data.writeInterfaceToken(SERVICE);
                data.writeInt(client);
                service.transact(CLEAR_RESPONSE_FUNCTIONS, data, null, IBinder.FLAG_ONEWAY);
            } finally {
                data.recycle();
            }
        }

        static final class Callback extends Binder {
            final String descriptor;

            Callback(String descriptor) {
                this.descriptor = descriptor;
                attachInterface(null, descriptor);
                try {
                    Binder.class.getMethod("markVintfStability").invoke(this);
                } catch (Throwable failure) {
                    unstable = describe(failure instanceof java.lang.reflect.InvocationTargetException ? failure.getCause() : failure);
                }
            }

            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                if (code == GET_INTERFACE_VERSION || code == GET_INTERFACE_HASH) {
                    data.enforceInterface(descriptor);
                    reply.writeNoException();
                    if (code == GET_INTERFACE_VERSION) reply.writeInt(1);
                    else reply.writeString(HASH);
                    return true;
                }
                if (code < FIRST_CALL_TRANSACTION || code > LAST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags);
                try {
                    data.enforceInterface(descriptor);
                    if (code == 1 && descriptor.equals(RES)) {
                        // sendRequestRawResponse: the info (non-null marker, size, five numbers), then the bytes.
                        int[] info = new int[5];
                        if (data.readInt() != 0) {
                            int start = data.dataPosition(), size = data.readInt();
                            for (int i = 0; i < info.length && data.dataPosition() + 4 <= start + size; i++) info[i] = data.readInt();
                            data.setDataPosition(start + size);
                        }
                        answered(info[1], info[4], data.createByteArray());
                    } else if ((code == 1 || code == 2) && descriptor.equals(IND)) {
                        int first = data.readInt(), second = data.readInt();
                        byte[] bytes = data.createByteArray();
                        // The id comes first as in HIDL; checking both is safe, the phone (0, 1) is never 2002.
                        if ((first == SHOW_SCREEN || second == SHOW_SCREEN) && bytes != null) {
                            if (code == 2) {
                                // The piece's index (from 0) and the total length; the length always exceeds the index.
                                int a = data.readInt(), b = data.readInt();
                                drawn(bytes, Math.min(a, b), Math.max(a, b));
                            } else {
                                drawn(bytes, -1, 0);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    // Unreadable callbacks are ignored.
                }
                if (reply != null && (flags & FLAG_ONEWAY) == 0) reply.writeNoException();
                return true;
            }
        }
    }

    static final Aidl.Callback aidlResponses = new Aidl.Callback(Aidl.RES);
    static final Aidl.Callback aidlIndications = new Aidl.Callback(Aidl.IND);
    /** The AIDL HAL when the phone has it ([hal] then stays null). */
    static IBinder aidl;

    /** A failure as text, never "null": its message, else its class. */
    static String describe(Throwable failure) {
        if (failure == null) return "unknown failure";
        String message = failure.getMessage();
        return message != null && !message.isEmpty() ? message : failure.getClass().getSimpleName();
    }

    static void connect() throws Exception {
        if (hal != null || aidl != null) return;
        IBinder service = Aidl.find();
        if (service != null) {
            client = Aidl.register(service);
            aidl = service;
            return;
        }
        IHwBinder binder;
        try {
            binder = HwBinder.getService(HAL, "rilExternal", true);
        } catch (Exception failure) {
            // NoSuchElementException (no message): the phone has no such HIDL service.
            throw new IllegalStateException("the phone has no engineering HAL of the modem (neither " + Aidl.INSTANCE + " nor " + HAL + "/rilExternal: " + describe(failure) + ")");
        }
        if (binder == null) throw new IllegalStateException("no " + HAL);
        HwParcel request = new HwParcel();
        request.writeInterfaceToken(HAL);
        request.writeStrongBinder(responses);
        request.writeStrongBinder(indications);
        HwParcel reply = new HwParcel();
        binder.transact(3, request, reply, 0); // setResponseFunctions
        reply.verifySuccess();
        client = reply.readInt32();
        reply.release();
        hal = binder;
    }

    static void send(int request, byte[] data) throws Exception {
        send(request, data, 0, serial++); // phone 0: the SIM is selected inside the menu
    }

    static void send(int request, byte[] data, int phone, int number) throws Exception {
        connect();
        if (aidl != null) {
            try {
                Aidl.send(aidl, number, client, request, phone, data);
            } catch (Exception failure) {
                aidl = null; // the RIL restarted: register again next time
                throw failure;
            }
            return;
        }
        ArrayList<Byte> vector = new ArrayList<>(data.length);
        for (byte b : data) vector.add(b);
        HwParcel parcel = new HwParcel();
        parcel.writeInterfaceToken(HAL);
        parcel.writeInt32(number);
        parcel.writeInt32(client);
        parcel.writeInt32(request);
        parcel.writeInt32(phone);
        parcel.writeInt32(data.length);
        parcel.writeInt8Vector(vector);
        try {
            hal.transact(1, parcel, new HwParcel(), 1); // sendRequestRaw, one way
        } catch (Exception failure) {
            hal = null; // the HAL went away: reconnect next time
            throw failure;
        }
    }

    /** Sends a request for a SIM (phone from 0) and waits for its answer: the 32-bit numbers it carries. */
    static int[] ask(int request, int[] numbers, int phone, long waitMs) throws Exception {
        java.nio.ByteBuffer data = java.nio.ByteBuffer.allocate(numbers.length * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int number : numbers) data.putInt(number);
        int number = serial++;
        byte[] answer;
        Integer error;
        synchronized (answers) {
            answers.put(number, null);
        }
        try {
            send(request, data.array(), phone, number);
            long until = System.currentTimeMillis() + waitMs;
            synchronized (answers) {
                while (answers.get(number) == null) {
                    long left = until - System.currentTimeMillis();
                    if (left <= 0) break;
                    answers.wait(left);
                }
            }
        } finally {
            synchronized (answers) {
                answer = answers.remove(number);
                error = errors.remove(number);
            }
        }
        if (answer == null) throw new IllegalStateException("the modem did not answer" + (aidl != null && Aidl.unstable != null ? " (AIDL callbacks without VINTF stability: " + Aidl.unstable + ")" : ""));
        if (error != null && error != 0) throw new IllegalStateException("the modem refused (" + error + ")");
        java.nio.ByteBuffer in = java.nio.ByteBuffer.wrap(answer).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int[] out = new int[answer.length / 4];
        for (int i = 0; i < out.length; i++) out[i] = in.getInt();
        return out;
    }

    /**
     * Sends a request and waits for its screen. The modem draws it in milliseconds (up to a second for a "Done" that
     * sets bands or a lock); the last one of a burst counts, once none came for [quietMs]. Some steps draw a notice and
     * then their page a few hundred ms later: with [untilText] the wait continues to a screen containing it (at most
     * [untilMs] after the first screen), so that page is not taken as the next step's answer.
     */
    static JSONObject act(int request, byte[] data, long waitMs, long quietMs, String untilText, long untilMs) throws Exception {
        long before;
        synchronized (screenLock) {
            before = screens;
        }
        send(request, data);
        long until = System.currentTimeMillis() + waitMs;
        synchronized (screenLock) {
            while (screens == before) {
                long left = until - System.currentTimeMillis();
                if (left <= 0) break;
                screenLock.wait(left);
            }
            // The page behind a notice: at most [untilMs] after the first screen (sometimes it never comes).
            long page = Math.min(until, System.currentTimeMillis() + untilMs);
            while (screens != before && untilText != null && !showing(untilText)) {
                long left = page - System.currentTimeMillis();
                if (left <= 0) break;
                screenLock.wait(left);
            }
            // The rest of the burst: until the modem is quiet for [quietMs] (never past the wait).
            long seen = screens, last = System.currentTimeMillis();
            while (screens != before) {
                long left = Math.min(last + quietMs, until + quietMs) - System.currentTimeMillis();
                if (left <= 0) break;
                screenLock.wait(left);
                if (screens != seen) {
                    seen = screens;
                    last = System.currentTimeMillis();
                }
            }
        }
        JSONObject out = render();
        synchronized (screenLock) {
            if (screens == before) out.put("stale", true);
            // No screen at all since the helper started: say why instead of returning an empty menu.
            if (screens == 0) out.put("why", "the modem drew no menu (" + (aidl != null ? "AIDL HAL" + (Aidl.unstable != null ? ", callbacks without VINTF stability: " + Aidl.unstable : "") : "HIDL HAL") + ")");
        }
        return out;
    }

    static JSONObject render() throws Exception {
        byte[] b;
        long n;
        synchronized (screenLock) {
            b = screen;
            n = screens;
        }
        JSONObject out = new JSONObject().put("ok", true).put("n", n);
        JSONArray lines = new JSONArray();
        if (b != null && b.length > 0) {
            int count = b[0] & 0xff, at = 1;
            for (int i = 0; i < count && at + 33 <= b.length; i++, at += 33) {
                lines.put(new JSONArray().put(b[at] & 0xff).put(text(b, at + 1, 32)));
            }
            if (at + 34 <= b.length) out.put("mark", b[at + 32] & 0xff).put("level", b[at + 33] & 0xff);
        }
        return out.put("lines", lines);
    }

    /** Whether a line of the last screen contains [text] (ignoring case). Under [screenLock]. */
    static boolean showing(String text) {
        byte[] b = screen;
        if (b == null || b.length == 0) return false;
        String wanted = text.toLowerCase();
        int count = b[0] & 0xff, at = 1;
        for (int i = 0; i < count && at + 33 <= b.length; i++, at += 33) {
            if (text(b, at + 1, 32).toLowerCase().contains(wanted)) return true;
        }
        return false;
    }

    static String text(byte[] b, int at, int length) {
        int end = at;
        while (end < at + length && b[end] != 0) end++;
        return new String(b, at, end - at, StandardCharsets.US_ASCII).trim();
    }

    static JSONObject handle(JSONObject request) throws Exception {
        long wait = request.optLong("wait", 4000);
        long quiet = request.optLong("quiet", QUIET_MS);
        String until = request.has("until") ? request.getString("until") : null;
        long untilMs = request.optLong("until_ms", wait);
        switch (request.optString("cmd")) {
            case "version":
                // Which HAL is in use (none before the first request to it) and whether AIDL callbacks are VINTF.
                return new JSONObject().put("ok", true).put("version", VERSION).put("hal", aidl != null ? "aidl" : hal != null ? "hidl" : "none")
                    .put("vintf", Aidl.unstable == null ? "ok" : Aidl.unstable);
            case "open":
                open = true;
                return act(2, new byte[]{(byte) request.optInt("part", 1)}, wait, quiet, until, untilMs);
            case "select":
                return act(3, new byte[]{(byte) request.getInt("line")}, wait, quiet, until, untilMs);
            case "back":
                return act(3, new byte[]{(byte) 255}, wait, quiet, until, untilMs);
            case "text":
                return act(6, request.getString("text").toLowerCase().getBytes(StandardCharsets.US_ASCII), wait, quiet, until, untilMs);
            case "screen":
                return render();
            case "close":
                if (open) send(2, new byte[]{(byte) 255});
                open = false;
                return new JSONObject().put("ok", true);
            case "lock": {
                int[] lock = ask(GET_FREQUENCY_LOCK, new int[0], request.optInt("phone", 0), wait);
                if (lock.length != 7) throw new IllegalStateException("a lock of " + lock.length + " numbers");
                JSONArray numbers = new JSONArray();
                for (int number : lock) numbers.put(number);
                return new JSONObject().put("ok", true).put("lock", numbers);
            }
            case "unlock": {
                // Mode 0; the rest as the modem stores them without a lock (it writes its own values anyway).
                int[] answer = ask(SET_FREQUENCY_LOCK, new int[]{0, 3, 65535, -1, 65535, 65535, 0}, request.optInt("phone", 0), wait);
                return new JSONObject().put("ok", true).put("result", answer.length > 0 ? answer[0] : -1);
            }
            case "plmn": {
                int sub = request.getInt("sub");
                Object telephony = telephony();
                Object mode = call(telephony, "getNetworkSelectionMode", new Class<?>[]{int.class}, sub);
                Object plmn = "";
                try {
                    plmn = call(telephony, "getManualNetworkSelectionPlmn", new Class<?>[]{int.class}, sub);
                } catch (NoSuchMethodException older) {
                    // Before Android 11 telephony only says that a network is chosen, not which.
                }
                return new JSONObject().put("ok", true).put("mode", mode).put("plmn", plmn == null ? "" : plmn.toString());
            }
            case "plmn_set": {
                int sub = request.getInt("sub");
                String numeric = request.getString("plmn");
                if (!numeric.matches("[0-9]{5,6}")) throw new IllegalArgumentException("not a network code: " + numeric);
                Object telephony = telephony();
                Class<?> info = Class.forName("com.android.internal.telephony.OperatorInfo");
                Object operator = info.getConstructor(String.class, String.class, String.class).newInstance("", "", numeric);
                // Persisted across reboots (persistSelection), like a selection made in the phone's settings.
                return later(() -> call(telephony, "setNetworkSelectionModeManual", new Class<?>[]{int.class, info, boolean.class}, sub, operator, true), Math.min(wait, 5000));
            }
            case "usage_set": {
                int sub = request.getInt("sub");
                int usage = request.getInt("usage");
                // Never 0 (Android's "default"): Android then tells the modem nothing and it keeps its old setting.
                if (usage != 1 && usage != 2) throw new IllegalArgumentException("not a usage setting: " + usage);
                Object binder = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "isub");
                if (binder == null) throw new IllegalStateException("no subscription service");
                Object subscriptions = Class.forName("com.android.internal.telephony.ISub$Stub").getMethod("asInterface", android.os.IBinder.class).invoke(null, binder);
                Object rows;
                try {
                    rows = call(subscriptions, "setUsageSetting", new Class<?>[]{int.class, int.class, String.class}, usage, sub, "com.android.shell");
                } catch (NoSuchMethodException older) {
                    throw new IllegalStateException("this Android has no usage setting");
                }
                return new JSONObject().put("ok", true).put("result", rows instanceof Integer && (Integer) rows > 0);
            }
            case "restart": {
                int phone = request.optInt("phone", 0);
                Object telephony = telephony();
                return later(() -> call(telephony, "rebootModem", new Class<?>[]{int.class}, phone), Math.min(wait, 5000));
            }
            case "radio": {
                boolean on = request.getBoolean("on");
                int sub = request.optInt("sub", -1);
                if (!on) radioSub = sub;
                radioBack = on ? 0 : System.currentTimeMillis() + request.optLong("for", 20_000);
                Object telephony = telephony();
                return later(() -> setRadio(telephony, sub, on), Math.min(wait, 5000));
            }
            case "plmn_auto": {
                int sub = request.getInt("sub");
                Object telephony = telephony();
                return later(() -> {
                    call(telephony, "setNetworkSelectionModeAutomatic", new Class<?>[]{int.class}, sub);
                    return true;
                }, Math.min(wait, 5000));
            }
            default:
                return new JSONObject().put("ok", false).put("error", "unknown command");
        }
    }

    // ── Android's telephony, for the network selection ─────────────────────

    static Object telephony() throws Exception {
        Object binder = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "phone");
        if (binder == null) throw new IllegalStateException("no telephony service");
        return Class.forName("com.android.internal.telephony.ITelephony$Stub").getMethod("asInterface", android.os.IBinder.class).invoke(null, binder);
    }

    /** Calls a telephony method by name; rethrows what it threw (a refusal in telephony's own words). */
    static Object call(Object telephony, String name, Class<?>[] types, Object... arguments) throws Exception {
        try {
            return telephony.getClass().getMethod(name, types).invoke(telephony, arguments);
        } catch (java.lang.reflect.InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            throw cause instanceof Exception ? (Exception) cause : new IllegalStateException(String.valueOf(cause));
        }
    }

    /**
     * Runs a call that returns only when the modem is done (choosing a network takes a while, an absent one longer).
     * Waits [waitMs], then answers "pending" and lets the call finish by itself.
     */
    static JSONObject later(java.util.concurrent.Callable<Object> work, long waitMs) throws Exception {
        Object[] result = new Object[1];
        Exception[] failed = new Exception[1];
        Thread worker = new Thread(() -> {
            try {
                result[0] = work.call();
            } catch (Exception failure) {
                failed[0] = failure;
            }
        }, "telephony");
        worker.setDaemon(true);
        worker.start();
        worker.join(waitMs);
        if (failed[0] != null) throw failed[0];
        if (worker.isAlive()) return new JSONObject().put("ok", true).put("pending", true);
        return new JSONObject().put("ok", true).put("result", !Boolean.FALSE.equals(result[0]));
    }

    /**
     * Turns one SIM's radio ([sub], its subscription) off or back on, the other SIM staying up. Uses telephony's
     * carrier action, which sets the power for that phone alone and, unlike setRadioForSubscriber, is not a toggle, so
     * an "on" sent while the radio is still going off is not lost. Without a subscription (or where telephony lacks the
     * call) it switches the default phone's radio: SIM 1's on the Pixel, whichever SIM was asked for.
     */
    static Object setRadio(Object telephony, int sub, boolean on) throws Exception {
        if (sub >= 0) {
            try {
                call(telephony, "carrierActionSetRadioEnabled", new Class<?>[]{int.class, boolean.class}, sub, on);
                return true;
            } catch (NoSuchMethodException older) {
                // Before Android 8.1: the default phone's radio below.
            }
        }
        return call(telephony, "setRadioPower", new Class<?>[]{boolean.class}, on);
    }

    /** Turns the radio back on when the app did not (it was killed or failed half-way). */
    static void radioOnWhenDue(boolean now) {
        long due = radioBack;
        if (due == 0 || (!now && System.currentTimeMillis() < due)) return;
        radioBack = 0;
        try {
            setRadio(telephony(), radioSub, true);
        } catch (Throwable ignored) {
            // Toggling airplane mode does the same by hand (it also clears a carrier action).
        }
    }

    static void leave() {
        radioOnWhenDue(true);
        try {
            if (open) send(2, new byte[]{(byte) 255});
            if (aidl != null) Aidl.clear(aidl, client);
            if (hal != null) {
                HwParcel parcel = new HwParcel();
                parcel.writeInterfaceToken(HAL);
                parcel.writeInt32(client);
                hal.transact(4, parcel, new HwParcel(), 0); // clearResponseFunctions
            }
        } catch (Throwable ignored) {
            // Exit anyway.
        }
        System.exit(0);
    }

    public static void main(String[] args) throws Exception {
        long uid = -1;
        String name = "efira_eng";
        for (int i = 0; i + 1 < args.length; i++) {
            if (args[i].equals("-uid")) uid = Long.parseLong(args[i + 1]);
            else if (args[i].equals("-name")) name = args[i + 1];
            else if (args[i].equals("-aidl")) Aidl.instance = args[i + 1];
        }
        if (uid < 0) {
            System.err.println("usage: EngMenu -uid <app uid> [-name <socket>]");
            System.exit(2);
        }
        HwBinder.configureRpcThreadpool(2, true);
        Thread pool = new Thread(HwBinder::joinRpcThreadpool, "hwbinder");
        pool.setDaemon(true);
        pool.start();

        LocalServerSocket server = new LocalServerSocket(name);
        Thread idle = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(2_000);
                } catch (InterruptedException e) {
                    return;
                }
                radioOnWhenDue(false);
                if (System.currentTimeMillis() - lastRequest > IDLE_MS) leave();
            }
        }, "idle");
        idle.setDaemon(true);
        idle.start();

        while (true) {
            LocalSocket socket = server.accept();
            if (socket.getPeerCredentials().getUid() != uid && socket.getPeerCredentials().getUid() != 0) {
                socket.close();
                continue;
            }
            Thread worker = new Thread(() -> serve(socket), "client");
            worker.setDaemon(true);
            worker.start();
        }
    }

    static synchronized void exchange(String line, OutputStream out) throws Exception {
        JSONObject reply;
        try {
            reply = handle(new JSONObject(line));
        } catch (Exception failure) {
            reply = new JSONObject().put("ok", false).put("error", describe(failure));
        }
        out.write((reply.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    static void serve(LocalSocket socket) {
        try (LocalSocket s = socket) {
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            OutputStream out = s.getOutputStream();
            String line;
            while ((line = in.readLine()) != null) {
                lastRequest = System.currentTimeMillis();
                exchange(line, out);
            }
        } catch (Exception ignored) {
            // The app went away; it reconnects when needed.
        }
    }
}
