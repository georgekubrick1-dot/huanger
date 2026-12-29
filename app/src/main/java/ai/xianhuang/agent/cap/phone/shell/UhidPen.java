package ai.xianhuang.agent.cap.phone.shell;

import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Process;
import android.system.Os;
import android.system.OsConstants;
import android.view.Display;
import java.io.Closeable;
import java.io.FileDescriptor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Experimental, honest single-pen and restricted-keyboard HID. Shell-only; never routes to the default display.
 * Writing a report is NOT evidence that a target application handled the action.
 * Caller must serialize display release with this object's close and all reports.
 */
final class UhidPen implements Closeable {
    interface Owner { boolean owns(int displayId); }

    static final class DisplaySnapshot {
        final String uniqueId;
        final int width;
        final int height;
        final int rotation;
        DisplaySnapshot(String uniqueId, int width, int height, int rotation) {
            this.uniqueId = uniqueId;
            this.width = width;
            this.height = height;
            this.rotation = rotation;
        }
    }

    /** Package-private kernel/framework boundary so JVM fault-injection tests exercise real UhidPen state logic. */
    interface Transport {
        int sdkInt();
        int myUid();
        int myPid();
        long nanoTime();
        long uptimeMillis();
        void sleep(long ms);
        DisplaySnapshot inspectDisplay(int displayId) throws Exception;
        void associate(String port, String uniqueId) throws Exception;
        void disassociate(String port) throws Exception;
        Object openUhid() throws Exception;
        int writeUhid(Object handle, byte[] bytes) throws Exception;
        void awaitUhidOpen(Object handle, long timeoutMs) throws Exception;
        void closeUhid(Object handle) throws Exception;
        boolean isDeviceRegistered(String port, int displayId, int requiredSource);
    }

    private static final class AndroidTransport implements Transport {
        private final DisplayManager displays;
        private Object manager;

        AndroidTransport(DisplayManager displays) {
            this.displays = displays;
        }

        private Object inputManager() throws Exception {
            if (manager == null) {
                manager = Class.forName("android.hardware.input.InputManagerGlobal")
                    .getMethod("getInstance").invoke(null);
            }
            return manager;
        }

        @Override public int sdkInt() { return Build.VERSION.SDK_INT; }
        @Override public int myUid() { return Process.myUid(); }
        @Override public int myPid() { return Process.myPid(); }
        @Override public long nanoTime() { return System.nanoTime(); }
        @Override public long uptimeMillis() { return android.os.SystemClock.uptimeMillis(); }
        @Override public void sleep(long ms) { if (ms > 0) android.os.SystemClock.sleep(ms); }

        @Override public DisplaySnapshot inspectDisplay(int displayId) throws Exception {
            Display display = displays.getDisplay(displayId);
            if (display == null || !display.isValid()) return null;
            String uid = (String) Display.class.getMethod("getUniqueId").invoke(display);
            android.graphics.Point size = new android.graphics.Point();
            display.getRealSize(size);
            return new DisplaySnapshot(uid, size.x, size.y, display.getRotation());
        }

        @Override public void associate(String port, String uniqueId) throws Exception {
            Object im = inputManager();
            im.getClass().getMethod("addUniqueIdAssociationByPort", String.class, String.class)
                .invoke(im, port, uniqueId);
        }

        @Override public void disassociate(String port) throws Exception {
            Object im = inputManager();
            im.getClass().getMethod("removeUniqueIdAssociationByPort", String.class)
                .invoke(im, port);
        }

        @Override public Object openUhid() throws Exception {
            return Os.open("/dev/uhid", OsConstants.O_RDWR | OsConstants.O_CLOEXEC, 0);
        }

        @Override public int writeUhid(Object handle, byte[] bytes) throws Exception {
            return Os.write((FileDescriptor) handle, bytes, 0, bytes.length);
        }

        @Override public void awaitUhidOpen(Object handle, long timeoutMs) throws Exception {
            FileDescriptor fd = (FileDescriptor) handle;
            android.system.StructPollfd poll = new android.system.StructPollfd();
            poll.fd = fd;
            poll.events = (short) OsConstants.POLLIN;
            long deadline = uptimeMillis() + timeoutMs;
            byte[] event = new byte[4380];
            while (uptimeMillis() < deadline) {
                int remaining = (int) (deadline - uptimeMillis());
                if (Os.poll(new android.system.StructPollfd[]{poll}, Math.max(1, remaining)) <= 0) continue;
                if ((poll.revents & (OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0) break;
                int n = Os.read(fd, event, 0, event.length);
                if (n >= 4 && ByteBuffer.wrap(event).order(ByteOrder.nativeOrder()).getInt() == 4) return; // UHID_OPEN
            }
            throw new IllegalStateException("UHID consumer did not open");
        }

        @Override public void closeUhid(Object handle) throws Exception {
            Os.close((FileDescriptor) handle);
        }

        @Override public boolean isDeviceRegistered(String port, int displayId, int requiredSource) {
            for (int id : android.view.InputDevice.getDeviceIds()) {
                android.view.InputDevice device = android.view.InputDevice.getDevice(id);
                if (device == null || !port.equals(device.getName())) continue;
                try {
                    int associatedDisplay = (int) device.getClass().getMethod("getAssociatedDisplayId").invoke(device);
                    if (associatedDisplay == displayId && device.supportsSource(requiredSource)) return true;
                } catch (Exception ignored) { return false; }
            }
            return false;
        }
    }

    static final int PRODUCT_PEN = 2;
    static final int PRODUCT_KEYBOARD = 3;
    static final int PRODUCT_CONSUMER = 4;

    private static final byte[] DESCRIPTOR = new byte[]{
        5, 0x0d, 9, 2, (byte)0xa1, 1, 9, 0x20, (byte)0xa1, 0,
        9, 0x42, 0x15, 0, 0x25, 1, 0x75, 1, (byte)0x95, 1, (byte)0x81, 2,
        0x75, 7, (byte)0x95, 1, (byte)0x81, 3,
        5, 1, 9, 0x30, 0x15, 0, 0x26, (byte)0xff, 0x7f,
        0x75, 0x10, (byte)0x95, 1, (byte)0x81, 2,
        9, 0x31, (byte)0x81, 2, (byte)0xc0, (byte)0xc0
    };
    private static final byte[] KEYBOARD = new byte[]{5,1,9,6,(byte)0xa1,1,5,7,0x19,(byte)0xe0,0x29,(byte)0xe7,0x15,0,0x25,1,0x75,1,(byte)0x95,8,(byte)0x81,2,(byte)0x95,1,0x75,8,(byte)0x81,1,(byte)0x95,6,0x75,8,0x15,0,0x25,0x65,5,7,0x19,0,0x29,0x65,(byte)0x81,0,(byte)0xc0};
    private static final byte[] CONSUMER = new byte[]{5,0x0c,9,1,(byte)0xa1,1,0x15,0,0x26,(byte)0xff,3,0x19,0,0x2a,(byte)0xff,3,0x75,0x10,(byte)0x95,1,(byte)0x81,0,(byte)0xc0};

    private final Transport transport;
    private final int requiredSource;
    private final int product;
    private final Owner owner;
    private final int displayId;
    private final String uniqueId;
    private final String port;
    private Object handle;
    private boolean associated;
    private boolean closeUncertain;
    private int width, height, rotation;
    private boolean ready;

    UhidPen(DisplayManager displays, Owner owner, int displayId) throws Exception {
        this(new AndroidTransport(displays), owner, displayId, DESCRIPTOR, PRODUCT_PEN, android.view.InputDevice.SOURCE_TOUCHSCREEN);
    }

    static UhidPen navigation(DisplayManager displays, Owner owner, int displayId, boolean consumer) throws Exception {
        return navigation(new AndroidTransport(displays), owner, displayId, consumer);
    }

    static UhidPen penForTest(Transport transport, Owner owner, int displayId) throws Exception {
        return new UhidPen(transport, owner, displayId, DESCRIPTOR, PRODUCT_PEN, android.view.InputDevice.SOURCE_TOUCHSCREEN);
    }

    static UhidPen navigation(Transport transport, Owner owner, int displayId, boolean consumer) throws Exception {
        return new UhidPen(transport, owner, displayId, consumer ? CONSUMER : KEYBOARD,
            consumer ? PRODUCT_CONSUMER : PRODUCT_KEYBOARD, android.view.InputDevice.SOURCE_KEYBOARD);
    }

    private UhidPen(Transport transport, Owner owner, int displayId, byte[] descriptor, int product, int source) throws Exception {
        this.transport = transport;
        requiredSource = source;
        this.product = product;
        if (transport.sdkInt() < 35 || transport.myUid() != 2000 || displayId <= 0 || !owner.owns(displayId)) {
            throw new IllegalStateException("UHID requires shell and an owned secondary display on API 35+");
        }
        this.owner = owner;
        this.displayId = displayId;
        DisplaySnapshot snap = transport.inspectDisplay(displayId);
        if (snap == null) throw new IllegalStateException("Display unavailable");
        uniqueId = snap.uniqueId;
        if (uniqueId == null || uniqueId.isEmpty()) throw new IllegalStateException("Missing display identity");
        port = "huanger-uhid:" + transport.myPid() + ":" + displayId + ":" + transport.nanoTime();
        try {
            transport.associate(port, uniqueId);
            associated = true;
            handle = transport.openUhid();
            byte[] request = createReport(descriptor, port, product);
            write(request);
            transport.awaitUhidOpen(handle, 3000);
            long deadline = transport.uptimeMillis() + 3000;
            while (!registered() && transport.uptimeMillis() < deadline) transport.sleep(25);
            if (!registered() || !valid()) throw new IllegalStateException("UHID display binding unverified");
            ready = true;
        } catch (Exception e) {
            close();
            throw e;
        }
    }

    private boolean registered() {
        return transport.isDeviceRegistered(port, displayId, requiredSource);
    }

    String port() { return port; }
    boolean isAssociated() { return associated; }
    boolean isCloseUncertain() { return closeUncertain; }
    boolean isOpen() { return handle != null; }

    static byte[] createReport(byte[] descriptor, String port, int product) throws Exception {
        byte[] location = port.getBytes("UTF-8");
        if (location.length >= 64 || descriptor.length > 4096) throw new IllegalArgumentException("UHID payload too large");
        ByteBuffer b = ByteBuffer.allocate(280 + descriptor.length).order(ByteOrder.nativeOrder());
        b.putInt(11).put(location);
        b.position(132); b.put(location);
        b.position(260);
        b.putShort((short)descriptor.length).putShort((short)3)
            .putInt(0).putInt(product).putInt(0).putInt(0).put(descriptor);
        return b.array();
    }

    static final class WriteUncertain extends Exception {
        WriteUncertain(Throwable cause) { super("UHID write outcome unknown", cause); }
    }

    private void write(byte[] bytes) throws WriteUncertain {
        try {
            // One event per write. Neither partial writes nor errno prove no input was consumed.
            int count = transport.writeUhid(handle, bytes);
            if (count != bytes.length) throw new IllegalStateException("Incomplete UHID event");
        } catch (Exception e) {
            throw new WriteUncertain(e);
        }
    }

    private byte[] inputEventPacket(byte[] payload) {
        ByteBuffer b = ByteBuffer.allocate(6 + payload.length).order(ByteOrder.nativeOrder());
        b.putInt(12).putShort((short) payload.length).put(payload);
        return b.array();
    }

    private boolean valid() throws Exception {
        if (handle == null || closeUncertain || !owner.owns(displayId)) return false;
        DisplaySnapshot snap = transport.inspectDisplay(displayId);
        if (snap == null || !uniqueId.equals(snap.uniqueId)) return false;
        if (ready && (width != snap.width || height != snap.height || rotation != snap.rotation || !registered())) return false;
        width = snap.width; height = snap.height; rotation = snap.rotation;
        return width > 1 && height > 1;
    }

    synchronized void report(boolean down, float x, float y) throws Exception {
        if (product != PRODUCT_PEN || !Float.isFinite(x) || !Float.isFinite(y) || !valid()) {
            close();
            throw new IllegalStateException("Owned UHID display no longer available");
        }
        byte[] packet = UhidReports.pen(down, x, y, width, height);
        try { write(packet); }
        catch (Exception e) { close(); throw e; }
    }

    synchronized void navigationReport(int keyCode, boolean down, boolean consumer) throws Exception {
        if (product != (consumer ? PRODUCT_CONSUMER : PRODUCT_KEYBOARD)
                || requiredSource != android.view.InputDevice.SOURCE_KEYBOARD || !valid()) {
            close();
            throw new IllegalStateException("Navigation device unavailable");
        }
        byte[] payload = consumer ? UhidKeys.consumer(keyCode, down) : UhidKeys.keyboard(keyCode, down);
        byte[] packet = inputEventPacket(payload);
        try { write(packet); } catch (Exception e) { close(); throw e; }
    }

    /**
     * Restricted Ctrl+A / Ctrl+V chord on the owned secondary display's UHID keyboard.
     * Returns AsciiTextKeys.NOT_SENT (0) only when rejected before the target key-down write is attempted;
     * returns DISPATCHED (1) when target key-down + key-up completed; returns UNCONFIRMED (2) once any
     * write fails or target key-down was attempted without clean completion. Never replays.
     */
    synchronized int ctrlChord(int androidKey) {
        if (UhidKeys.ctrlTargetUsage(androidKey) == 0) return AsciiTextKeys.NOT_SENT;
        if (product != PRODUCT_KEYBOARD || requiredSource != android.view.InputDevice.SOURCE_KEYBOARD) {
            close();
            return AsciiTextKeys.NOT_SENT;
        }
        boolean ok;
        try { ok = valid(); } catch (Exception ignored) { ok = false; }
        if (!ok) {
            close();
            return AsciiTextKeys.NOT_SENT;
        }
        byte[] modOnly = inputEventPacket(UhidKeys.ctrlReport(androidKey, true, false));
        byte[] chordDown = inputEventPacket(UhidKeys.ctrlReport(androidKey, true, true));
        byte[] releaseAll = inputEventPacket(UhidKeys.releaseAllReport());
        try {
            write(modOnly);
        } catch (WriteUncertain e) {
            close();
            // Only bare Left-Ctrl was attempted; target key 'A'/'V' was never written.
            return AsciiTextKeys.NOT_SENT;
        }
        transport.sleep(15);
        try {
            if (!valid()) {
                close();
                return AsciiTextKeys.NOT_SENT;
            }
            write(chordDown);
        } catch (Exception e) {
            close();
            return AsciiTextKeys.UNCONFIRMED;
        }
        transport.sleep(35);
        try {
            if (!valid()) {
                close();
                return AsciiTextKeys.UNCONFIRMED;
            }
            write(modOnly);
            transport.sleep(10);
            write(releaseAll);
            return AsciiTextKeys.DISPATCHED;
        } catch (Exception e) {
            close();
            return AsciiTextKeys.UNCONFIRMED;
        }
    }

    public interface Guard { boolean stillValid(); }

    /**
     * Type printable US-ASCII characters sequentially via the owned secondary display's UHID keyboard.
     * Pre-validates every character before any write. Once the first character's write begins, any
     * failure or guard mismatch closes the device and returns AsciiTextKeys.UNCONFIRMED so callers never replay.
     */
    synchronized int typeAscii(String text, Guard guard) {
        if (text == null || !AsciiTextKeys.INSTANCE.supports(text)) return AsciiTextKeys.NOT_SENT;
        byte[][] downs = new byte[text.length()][];
        for (int i = 0; i < text.length(); i++) {
            int stroke = UhidKeys.asciiStroke(text.charAt(i));
            if (stroke == 0) return AsciiTextKeys.NOT_SENT;
            downs[i] = inputEventPacket(UhidKeys.asciiDown(text.charAt(i)));
        }
        if (product != PRODUCT_KEYBOARD || requiredSource != android.view.InputDevice.SOURCE_KEYBOARD) {
            close();
            return AsciiTextKeys.NOT_SENT;
        }
        boolean ok;
        try { ok = valid() && (guard == null || guard.stillValid()); } catch (Exception ignored) { ok = false; }
        if (!ok) {
            if (!validQuiet()) close();
            return AsciiTextKeys.NOT_SENT;
        }
        byte[] up = inputEventPacket(UhidKeys.releaseAllReport());
        boolean anyAttempted = false;
        for (int i = 0; i < downs.length; i++) {
            try {
                if (!valid() || (guard != null && !guard.stillValid())) {
                    if (!validQuiet()) close();
                    return anyAttempted ? AsciiTextKeys.UNCONFIRMED : AsciiTextKeys.NOT_SENT;
                }
                anyAttempted = true;
                write(downs[i]);
                transport.sleep(20);
                write(up);
                if (i + 1 < downs.length) transport.sleep(15);
            } catch (Exception e) {
                close();
                return AsciiTextKeys.UNCONFIRMED;
            }
        }
        return AsciiTextKeys.DISPATCHED;
    }

    private boolean validQuiet() {
        try { return valid(); } catch (Exception ignored) { return false; }
    }

    @Override public synchronized void close() {
        // Destroying the HID releases its contact. Do not send a release report to a display
        // which may already have disappeared, and remove the association only AFTER closing fd.
        if (handle != null) {
            try { transport.closeUhid(handle); } catch (Exception ignored) { closeUncertain = true; }
            handle = null;
        }
        if (associated && !closeUncertain) {
            try { transport.disassociate(port); }
            catch (Exception ignored) { /* Keep the stale binding rather than rerouting input. */ }
            associated = false;
        }
    }
}
