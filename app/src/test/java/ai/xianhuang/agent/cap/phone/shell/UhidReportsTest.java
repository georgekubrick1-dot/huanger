package ai.xianhuang.agent.cap.phone.shell;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class UhidReportsTest {
    @Test public void exactWireLayoutAndEndpoints() {
        ByteBuffer b = ByteBuffer.wrap(UhidReports.pen(true, 719, 1279, 720, 1280)).order(ByteOrder.nativeOrder());
        assertEquals(11, b.capacity());
        assertEquals(12, b.getInt());
        assertEquals(5, b.getShort());
        assertEquals(1, b.get());
        assertEquals(32767, b.getShort());
        assertEquals(32767, b.getShort());
        byte[] up = UhidReports.pen(false, 0, 0, 720, 1280);
        for (int i = 6; i < up.length; i++) assertEquals(0, up[i]);
    }
    @Test public void invalidCoordinatesNeverProduceReports() {
        float[][] cases = {{-1,0},{0,-1},{720,0},{0,1280},{Float.NaN,1},{1,Float.POSITIVE_INFINITY}};
        for (float[] xy : cases) {
            try { UhidReports.pen(true, xy[0], xy[1], 720,1280); fail("accepted invalid coordinate"); }
            catch (IllegalArgumentException expected) { }
        }
        try { UhidReports.pen(true,0,0,1,1280); fail("invalid geometry"); }
        catch (IllegalArgumentException expected) { }
    }
    @Test public void lastPixelFractionsNeverExceedLogicalMaximum() {
        ByteBuffer b = ByteBuffer.wrap(UhidReports.pen(true,719.9f,1279.9f,720,1280)).order(ByteOrder.nativeOrder());
        assertEquals(32767,b.getShort(7));
        assertEquals(32767,b.getShort(9));
    }
    @Test public void midpointsRoundWithoutOverflow() {
        ByteBuffer b = ByteBuffer.wrap(UhidReports.pen(true,359.5f,639.5f,720,1280)).order(ByteOrder.nativeOrder());
        assertEquals(16384,b.getShort(7));
        assertEquals(16384,b.getShort(9));
    }
}
