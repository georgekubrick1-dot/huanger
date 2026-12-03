package ai.xianhuang.agent.cap.phone.shell;
import org.junit.Test;
import static org.junit.Assert.*;
public class UhidKeysTest {
    @Test public void backAndEscapeAreDifferentDevicesAndUsages() {
        assertEquals(0, UhidKeys.keyboardUsage(4));
        assertEquals(0x224, UhidKeys.consumerUsage(4));
        assertArrayEquals(new byte[]{0x24,2}, UhidKeys.consumer(4,true));
        assertArrayEquals(new byte[]{0,0}, UhidKeys.consumer(4,false));
        assertEquals(0x29, UhidKeys.keyboardUsage(111));
        assertEquals(0, UhidKeys.consumerUsage(111));
    }
    @Test public void globalAndTextKeysAreUnsupportedForNavigation() {
        int[] forbidden={3,26,24,25,27,84,85,187,219,29,30,0,-1,0x4fffffff};
        for(int code:forbidden){assertEquals(0,UhidKeys.keyboardUsage(code));assertEquals(0,UhidKeys.consumerUsage(code));}
        try{UhidKeys.keyboard(29,true);fail("text key accepted");}catch(IllegalArgumentException expected){}
        try{UhidKeys.consumer(26,true);fail("power accepted");}catch(IllegalArgumentException expected){}
    }
    @Test public void keyboardReportHasNoModifiersAndReleasesEverything() {
        byte[] down=UhidKeys.keyboard(66,true);
        assertEquals(8,down.length);
        assertEquals(0x28,down[2]);
        for(int i=0;i<8;i++)if(i!=2)assertEquals(0,down[i]);
        assertArrayEquals(new byte[8],UhidKeys.keyboard(66,false));
        assertEquals(0x4a,UhidKeys.keyboardUsage(122));
        assertEquals(0,UhidKeys.keyboardUsage(82)); // Menu requires separate compatibility evidence
    }
    @Test public void restrictedCtrlChordAllowsOnlySelectAllAndPaste() {
        assertEquals(0x04, UhidKeys.ctrlTargetUsage(29)); // KEYCODE_A
        assertEquals(0x19, UhidKeys.ctrlTargetUsage(50)); // KEYCODE_V
        assertEquals(0, UhidKeys.ctrlTargetUsage(31)); // KEYCODE_C rejected
        assertEquals(0, UhidKeys.ctrlTargetUsage(52)); // KEYCODE_X rejected
        assertEquals(0, UhidKeys.ctrlTargetUsage(54)); // KEYCODE_Z rejected

        byte[] modOnly = UhidKeys.ctrlReport(29, true, false);
        assertArrayEquals(new byte[]{1, 0, 0, 0, 0, 0, 0, 0}, modOnly);

        byte[] ctrlV = UhidKeys.ctrlReport(50, true, true);
        assertArrayEquals(new byte[]{1, 0, 0x19, 0, 0, 0, 0, 0}, ctrlV);

        try { UhidKeys.ctrlReport(31, true, true); fail("Ctrl+C accepted"); }
        catch (IllegalArgumentException expected) {}
        try { UhidKeys.ctrlReport(29, false, true); fail("keyDown without Ctrl accepted"); }
        catch (IllegalArgumentException expected) {}
    }
    @Test public void printableAsciiMapsAll95CharsAndRejectsControlsOrUnicode() {
        for (char c = ' '; c <= '~'; c++) {
            int stroke = UhidKeys.asciiStroke(c);
            assertTrue("missing mapping for " + (int) c, (stroke & 0xff) > 0);
            byte[] report = UhidKeys.asciiDown(c);
            assertEquals(8, report.length);
            assertTrue(report[2] != 0);
        }
        assertArrayEquals(new byte[]{0, 0, 0x04, 0, 0, 0, 0, 0}, UhidKeys.asciiDown('a'));
        assertArrayEquals(new byte[]{2, 0, 0x04, 0, 0, 0, 0, 0}, UhidKeys.asciiDown('A'));
        assertArrayEquals(new byte[]{0, 0, 0x27, 0, 0, 0, 0, 0}, UhidKeys.asciiDown('0'));
        assertArrayEquals(new byte[]{2, 0, 0x1f, 0, 0, 0, 0, 0}, UhidKeys.asciiDown('@'));

        assertEquals(0, UhidKeys.asciiStroke('\n'));
        assertEquals(0, UhidKeys.asciiStroke('\t'));
        assertEquals(0, UhidKeys.asciiStroke((char) 0x7f));
        assertEquals(0, UhidKeys.asciiStroke('中'));
    }
}
