package ai.xianhuang.agent.cap.phone.shell;

import org.junit.Test;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class UhidPenFaultTest {

    private static final class FakeTransport implements UhidPen.Transport {
        int sdkInt = 36;
        int uid = 2000;
        int pid = 4242;
        long nowMs = 1000L;
        long nano = 999L;
        boolean owned = true;
        UhidPen.DisplaySnapshot display = new UhidPen.DisplaySnapshot("virtual:huanger-1", 720, 1280, 0);
        boolean registered = true;
        boolean failAwaitOpen = false;
        boolean failClose = false;
        boolean failDisassociate = false;
        int failWriteAtCall = -1;
        boolean partialWriteAtCall = false;

        final List<String> ops = new ArrayList<>();
        final List<byte[]> writes = new ArrayList<>();
        int writeCalls = 0;

        @Override public int sdkInt() { return sdkInt; }
        @Override public int myUid() { return uid; }
        @Override public int myPid() { return pid; }
        @Override public long nanoTime() { return nano++; }
        @Override public long uptimeMillis() { return nowMs; }
        @Override public void sleep(long ms) { nowMs += Math.max(1, ms); }

        @Override public UhidPen.DisplaySnapshot inspectDisplay(int displayId) {
            return display;
        }

        @Override public void associate(String port, String uniqueId) {
            ops.add("associate:" + port + "->" + uniqueId);
        }

        @Override public void disassociate(String port) throws Exception {
            ops.add("disassociate:" + port);
            if (failDisassociate) throw new RuntimeException("disassociate failed");
        }

        @Override public Object openUhid() {
            ops.add("open");
            return new Object();
        }

        @Override public int writeUhid(Object handle, byte[] bytes) throws Exception {
            writeCalls++;
            ops.add("write#" + writeCalls + ":len=" + bytes.length);
            if (writeCalls == failWriteAtCall) {
                if (partialWriteAtCall) return bytes.length - 1;
                throw new IOException("EIO");
            }
            writes.add(bytes.clone());
            return bytes.length;
        }

        @Override public void awaitUhidOpen(Object handle, long timeoutMs) throws Exception {
            ops.add("awaitOpen");
            if (failAwaitOpen) throw new IllegalStateException("UHID consumer did not open");
        }

        @Override public void closeUhid(Object handle) throws Exception {
            ops.add("close");
            if (failClose) throw new IOException("EBADF");
        }

        @Override public boolean isDeviceRegistered(String port, int displayId, int requiredSource) {
            return registered;
        }
    }

    @Test public void rejectsMainDisplayNonShellOrLowSdkBeforeAssociating() {
        FakeTransport t1 = new FakeTransport();
        try {
            UhidPen.penForTest(t1, id -> true, 0);
            fail("accepted main display 0");
        } catch (Exception expected) {}
        assertTrue(t1.ops.isEmpty());

        FakeTransport t2 = new FakeTransport();
        t2.uid = 10123;
        try {
            UhidPen.penForTest(t2, id -> true, 5);
            fail("accepted non-shell uid");
        } catch (Exception expected) {}
        assertTrue(t2.ops.isEmpty());

        FakeTransport t3 = new FakeTransport();
        t3.sdkInt = 34;
        try {
            UhidPen.penForTest(t3, id -> true, 5);
            fail("accepted SDK 34");
        } catch (Exception expected) {}
        assertTrue(t3.ops.isEmpty());
    }

    @Test public void openTimeoutCleansFdBeforeRemovingAssociation() throws Exception {
        FakeTransport t = new FakeTransport();
        t.failAwaitOpen = true;
        try {
            UhidPen.penForTest(t, id -> t.owned, 7);
            fail("expected open timeout");
        } catch (IllegalStateException expected) {}
        int closeIdx = t.ops.indexOf("close");
        int disIdx = -1;
        for (int i = 0; i < t.ops.size(); i++) {
            if (t.ops.get(i).startsWith("disassociate:")) disIdx = i;
        }
        assertTrue("close must run", closeIdx >= 0);
        assertTrue("disassociate must run AFTER close", disIdx > closeIdx);
    }

    @Test public void closeFailureRetainsAssociationPermanentlyEvenAcrossIdempotentClose() throws Exception {
        FakeTransport t = new FakeTransport();
        UhidPen pen = UhidPen.penForTest(t, id -> t.owned, 7);
        assertTrue(pen.isAssociated());
        assertTrue(pen.isOpen());

        t.failClose = true;
        pen.close();
        assertFalse(pen.isOpen());
        assertTrue(pen.isCloseUncertain());
        assertTrue("binding must be kept when close fails", pen.isAssociated());

        // Second idempotent close must NOT remove the association either.
        t.failClose = false;
        pen.close();
        assertTrue("idempotent close must still retain uncertain binding", pen.isAssociated());
        for (String op : t.ops) {
            assertFalse("must never disassociate when closeUncertain", op.startsWith("disassociate:"));
        }

        // Subsequent reports must fail closed without writing.
        int writesBefore = t.writeCalls;
        try {
            pen.report(true, 100, 100);
            fail("report after uncertain close must fail");
        } catch (IllegalStateException expected) {}
        assertEquals(writesBefore, t.writeCalls);
    }

    @Test public void partialWriteProducesWriteUncertainAndClosesDevice() throws Exception {
        FakeTransport t = new FakeTransport();
        UhidPen pen = UhidPen.penForTest(t, id -> t.owned, 7);
        // Call #1 was UHID_CREATE2; call #2 is the first pen report.
        t.failWriteAtCall = 2;
        t.partialWriteAtCall = true;
        try {
            pen.report(true, 300, 210);
            fail("partial write must throw WriteUncertain");
        } catch (UhidPen.WriteUncertain expected) {}
        assertFalse(pen.isOpen());
        assertFalse(pen.isAssociated());
    }

    @Test public void geometryOrRotationOrUniqueIdDriftClosesWithoutSendingReport() throws Exception {
        FakeTransport t = new FakeTransport();
        UhidPen pen = UhidPen.penForTest(t, id -> t.owned, 7);
        pen.report(true, 100, 200);
        pen.report(false, 100, 200);
        assertEquals(3, t.writeCalls); // create + down + up

        // Rotation changes from 0 -> 1
        t.display = new UhidPen.DisplaySnapshot("virtual:huanger-1", 1280, 720, 1);
        try {
            pen.report(true, 100, 200);
            fail("rotation change must reject");
        } catch (IllegalStateException expected) {}
        assertEquals("no kernel write after geometry drift", 3, t.writeCalls);
        assertFalse(pen.isOpen());
    }

    @Test public void ctrlChordDistinguishesPreTargetRejectionFromMidChordUncertain() throws Exception {
        // 1. Disallowed key Ctrl+C -> NOT_SENT, zero writes, device stays open
        FakeTransport t1 = new FakeTransport();
        UhidPen kbd1 = UhidPen.navigation(t1, id -> t1.owned, 9, false);
        assertEquals(AsciiTextKeys.NOT_SENT, kbd1.ctrlChord(31)); // KEYCODE_C
        assertEquals(1, t1.writeCalls); // only create
        assertTrue(kbd1.isOpen());

        // 2. Modifier write fails before 'V' down -> NOT_SENT, device closed
        FakeTransport t2 = new FakeTransport();
        UhidPen kbd2 = UhidPen.navigation(t2, id -> t2.owned, 9, false);
        t2.failWriteAtCall = 2; // modOnly write
        assertEquals(AsciiTextKeys.NOT_SENT, kbd2.ctrlChord(50)); // KEYCODE_V
        assertFalse(kbd2.isOpen());

        // 3. Chord target key-down write fails -> UNCONFIRMED, device closed
        FakeTransport t3 = new FakeTransport();
        UhidPen kbd3 = UhidPen.navigation(t3, id -> t3.owned, 9, false);
        t3.failWriteAtCall = 3; // chordDown write
        assertEquals(AsciiTextKeys.UNCONFIRMED, kbd3.ctrlChord(50));
        assertFalse(kbd3.isOpen());

        // 4. Clean Ctrl+A -> DISPATCHED (create + modOnly + chordDown + modOnly + releaseAll = 5 writes)
        FakeTransport t4 = new FakeTransport();
        UhidPen kbd4 = UhidPen.navigation(t4, id -> t4.owned, 9, false);
        assertEquals(AsciiTextKeys.DISPATCHED, kbd4.ctrlChord(29));
        assertEquals(5, t4.writeCalls);
        assertTrue(kbd4.isOpen());
    }

    @Test public void typeAsciiEnforcesPrecheckAndGuardSwitchStopsWithUnconfirmed() throws Exception {
        FakeTransport t = new FakeTransport();
        UhidPen kbd = UhidPen.navigation(t, id -> t.owned, 9, false);

        // Non-ASCII rejected up front without writing or closing
        assertEquals(AsciiTextKeys.NOT_SENT, kbd.typeAscii("中文", () -> true));
        assertEquals(1, t.writeCalls);
        assertTrue(kbd.isOpen());

        // Guard false before first char -> NOT_SENT, zero char writes
        assertEquals(AsciiTextKeys.NOT_SENT, kbd.typeAscii("usb", () -> false));
        assertEquals(1, t.writeCalls);

        // Guard flips false after 1st char -> UNCONFIRMED (prefix 'u' already sent)
        final int[] checks = {0};
        int res = kbd.typeAscii("usb", () -> ++checks[0] <= 2); // initial check + char 0 check pass; char 1 fails
        assertEquals(AsciiTextKeys.UNCONFIRMED, res);
        assertEquals(3, t.writeCalls); // create + 'u' down + 'u' up

        // Full ASCII dispatch on fresh keyboard
        FakeTransport tOk = new FakeTransport();
        UhidPen kbdOk = UhidPen.navigation(tOk, id -> tOk.owned, 9, false);
        assertEquals(AsciiTextKeys.DISPATCHED, kbdOk.typeAscii("Ab1!", () -> true));
        assertEquals(1 + 4 * 2, tOk.writeCalls);
    }
}
