package ai.xianhuang.agent.cap.phone.shell;

/** Explicit Android navigation/edit key -> USB HID mapping, plus restricted Ctrl+A/V
 * and printable US-ASCII keystrokes for owned secondary displays. No arbitrary usages,
 * Unicode, global device controls, or untargeted credential text. Unsupported means NOT SENT.
 * Android's PressKeys whitelist must still be enforced by the caller for navigation keys.
 */
final class UhidKeys {
    static final byte MOD_LEFT_CTRL = 0x01;
    static final byte MOD_LEFT_SHIFT = 0x02;

    private UhidKeys() {}

    static int keyboardUsage(int androidKey) {
        switch (androidKey) {
            case 19: return 0x52; // up
            case 20: return 0x51; // down
            case 21: return 0x50; // left
            case 22: return 0x4f; // right
            case 23: case 66: return 0x28; // enter
            case 160: return 0x58; // numpad enter
            case 67: return 0x2a; // backspace
            case 112: return 0x4c; // forward delete
            case 61: return 0x2b; // tab
            case 62: return 0x2c; // space
            case 111: return 0x29; // Escape is NOT Android Back
            case 92: return 0x4b; // page up
            case 93: return 0x4e; // page down
            case 122: return 0x4a; // editor Home, not Android global Home
            case 123: return 0x4d; // editor End
            default: return 0;
        }
    }

    static int consumerUsage(int androidKey) {
        return androidKey == 4 ? 0x224 : 0; // AC Back only; no media/power controls
    }

    /** Restricted Ctrl chord: only Android KEYCODE_A (29) and KEYCODE_V (50) are allowed. */
    static int ctrlTargetUsage(int androidKey) {
        switch (androidKey) {
            case 29: return 0x04; // HID 'a'
            case 50: return 0x19; // HID 'v'
            default: return 0;
        }
    }

    static byte[] keyboard(int androidKey, boolean down) {
        int usage = keyboardUsage(androidKey);
        if (usage == 0) throw new IllegalArgumentException("Unsupported keyboard key");
        return keyReport((byte) 0, down ? (byte) usage : 0);
    }

    static byte[] ctrlReport(int androidKey, boolean ctrlDown, boolean keyDown) {
        int usage = ctrlTargetUsage(androidKey);
        if (usage == 0) throw new IllegalArgumentException("Unsupported ctrl key");
        if (keyDown && !ctrlDown) throw new IllegalArgumentException("Ctrl target requires modifier");
        return keyReport(ctrlDown ? MOD_LEFT_CTRL : 0, keyDown ? (byte) usage : 0);
    }

    static byte[] releaseAllReport() {
        return new byte[8];
    }

    static byte[] keyReport(byte modifiers, byte usage) {
        byte[] report = new byte[8];
        report[0] = modifiers;
        report[2] = usage;
        return report;
    }

    /** Printable US-ASCII (' '..'~') -> (modifier << 8) | usage, or 0 if unsupported. */
    static int asciiStroke(char ch) {
        if (ch >= 'a' && ch <= 'z') return 0x04 + (ch - 'a');
        if (ch >= 'A' && ch <= 'Z') return (MOD_LEFT_SHIFT << 8) | (0x04 + (ch - 'A'));
        if (ch >= '1' && ch <= '9') return 0x1e + (ch - '1');
        if (ch == '0') return 0x27;
        switch (ch) {
            case ' ': return 0x2c;
            case '!': return (MOD_LEFT_SHIFT << 8) | 0x1e;
            case '@': return (MOD_LEFT_SHIFT << 8) | 0x1f;
            case '#': return (MOD_LEFT_SHIFT << 8) | 0x20;
            case '$': return (MOD_LEFT_SHIFT << 8) | 0x21;
            case '%': return (MOD_LEFT_SHIFT << 8) | 0x22;
            case '^': return (MOD_LEFT_SHIFT << 8) | 0x23;
            case '&': return (MOD_LEFT_SHIFT << 8) | 0x24;
            case '*': return (MOD_LEFT_SHIFT << 8) | 0x25;
            case '(': return (MOD_LEFT_SHIFT << 8) | 0x26;
            case ')': return (MOD_LEFT_SHIFT << 8) | 0x27;
            case '-': return 0x2d;
            case '_': return (MOD_LEFT_SHIFT << 8) | 0x2d;
            case '=': return 0x2e;
            case '+': return (MOD_LEFT_SHIFT << 8) | 0x2e;
            case '[': return 0x2f;
            case '{': return (MOD_LEFT_SHIFT << 8) | 0x2f;
            case ']': return 0x30;
            case '}': return (MOD_LEFT_SHIFT << 8) | 0x30;
            case '\\': return 0x31;
            case '|': return (MOD_LEFT_SHIFT << 8) | 0x31;
            case ';': return 0x33;
            case ':': return (MOD_LEFT_SHIFT << 8) | 0x33;
            case '\'': return 0x34;
            case '"': return (MOD_LEFT_SHIFT << 8) | 0x34;
            case '`': return 0x35;
            case '~': return (MOD_LEFT_SHIFT << 8) | 0x35;
            case ',': return 0x36;
            case '<': return (MOD_LEFT_SHIFT << 8) | 0x36;
            case '.': return 0x37;
            case '>': return (MOD_LEFT_SHIFT << 8) | 0x37;
            case '/': return 0x38;
            case '?': return (MOD_LEFT_SHIFT << 8) | 0x38;
            default: return 0;
        }
    }

    static byte[] asciiDown(char ch) {
        int stroke = asciiStroke(ch);
        if (stroke == 0) throw new IllegalArgumentException("Unsupported ASCII char");
        return keyReport((byte) ((stroke >> 8) & 0xff), (byte) (stroke & 0xff));
    }

    static byte[] consumer(int androidKey, boolean down) {
        int usage = consumerUsage(androidKey);
        if (usage == 0) throw new IllegalArgumentException("Unsupported consumer key");
        return new byte[]{(byte)(down ? usage : 0), (byte)(down ? usage >> 8 : 0)};
    }
}
