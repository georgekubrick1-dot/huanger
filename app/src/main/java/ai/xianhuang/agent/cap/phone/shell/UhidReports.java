package ai.xianhuang.agent.cap.phone.shell;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Pure UHID wire encoding, independent of Android and dispatch semantics. */
final class UhidReports {
    private UhidReports() {}

    static byte[] pen(boolean down, float x, float y, int width, int height) {
        if (width < 2 || height < 2 || !Float.isFinite(x) || !Float.isFinite(y)
                || x < 0 || y < 0 || x >= width || y >= height) {
            throw new IllegalArgumentException("Point outside display");
        }
        int hx = (int)Math.round(Math.min((double)x, width - 1) * 32767 / (width - 1));
        int hy = (int)Math.round(Math.min((double)y, height - 1) * 32767 / (height - 1));
        ByteBuffer b = ByteBuffer.allocate(11).order(ByteOrder.nativeOrder());
        b.putInt(12).putShort((short)5).put((byte)(down ? 1 : 0)).putShort((short)hx).putShort((short)hy);
        return b.array();
    }
}
