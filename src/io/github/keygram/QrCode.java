package io.github.keygram;

import java.nio.charset.Charset;

/**
 * Генератор QR-кода (байтовый режим, уровень коррекции M, версии 1–10) — для входа по QR.
 * Алгоритм по описанию Project Nayuki «QR Code generator» (MIT), упрощён: маска выбирается по сокращённому штрафу.
 */
final class QrCode {
    private static final int[] ECC_PER_BLOCK = {-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26};
    private static final int[] NUM_BLOCKS = {-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5};
    private static final int MAX_VERSION = 10;

    final int size;
    private final boolean[][] mod, fn;
    private final int version;

    /** null, если текст не влезает в версию 10. */
    static QrCode encode(String text) {
        byte[] data = text.getBytes(Charset.forName("UTF-8"));
        for (int v = 1; v <= MAX_VERSION; v++) {
            int cap = dataCodewords(v) * 8;
            int need = 4 + (v <= 9 ? 8 : 16) + data.length * 8;
            if (need <= cap) return new QrCode(v, data);
        }
        return null;
    }

    boolean get(int x, int y) {
        return x >= 0 && y >= 0 && x < size && y < size && mod[y][x];
    }

    private QrCode(int ver, byte[] data) {
        version = ver;
        size = ver * 4 + 17;
        mod = new boolean[size][size];
        fn = new boolean[size][size];
        drawFunctionPatterns();
        byte[] all = addEcc(codewords(ver, data));
        drawCodewords(all);
        int best = 0;
        long bestPen = Long.MAX_VALUE;
        for (int m = 0; m < 8; m++) {
            applyMask(m);
            drawFormat(m);
            long p = penalty();
            if (p < bestPen) { bestPen = p; best = m; }
            applyMask(m); // XOR — снимаем
        }
        applyMask(best);
        drawFormat(best);
    }

    // ---------------- данные ----------------

    private static int rawModules(int ver) {
        int r = (16 * ver + 128) * ver + 64;
        if (ver >= 2) {
            int na = ver / 7 + 2;
            r -= (25 * na - 10) * na - 55;
            if (ver >= 7) r -= 36;
        }
        return r;
    }

    private static int dataCodewords(int ver) {
        return rawModules(ver) / 8 - ECC_PER_BLOCK[ver] * NUM_BLOCKS[ver];
    }

    private static byte[] codewords(int ver, byte[] data) {
        int cap = dataCodewords(ver);
        byte[] out = new byte[cap];
        int[] bit = {0};
        put(out, bit, 4, 4);
        put(out, bit, data.length, ver <= 9 ? 8 : 16);
        for (byte b : data) put(out, bit, b & 0xFF, 8);
        put(out, bit, 0, Math.min(4, cap * 8 - bit[0]));
        bit[0] = (bit[0] + 7) / 8 * 8;
        for (int k = bit[0] / 8, pad = 0xEC; k < cap; k++, pad ^= 0xEC ^ 0x11) out[k] = (byte) pad;
        return out;
    }

    private static void put(byte[] out, int[] bit, int val, int len) {
        for (int i = len - 1; i >= 0; i--, bit[0]++) {
            if (((val >>> i) & 1) != 0) out[bit[0] >>> 3] |= (byte) (0x80 >>> (bit[0] & 7));
        }
    }

    private byte[] addEcc(byte[] data) {
        int nb = NUM_BLOCKS[version], ecc = ECC_PER_BLOCK[version];
        int raw = rawModules(version) / 8;
        int numShort = nb - raw % nb, shortLen = raw / nb;
        byte[] div = divisor(ecc);
        byte[][] blocks = new byte[nb][];
        for (int i = 0, k = 0; i < nb; i++) {
            int dl = shortLen - ecc + (i < numShort ? 0 : 1);
            byte[] dat = new byte[shortLen + 1];
            System.arraycopy(data, k, dat, 0, dl);
            k += dl;
            byte[] e = remainder(data, k - dl, dl, div);
            System.arraycopy(e, 0, dat, shortLen + 1 - ecc, ecc);
            blocks[i] = dat;
        }
        byte[] out = new byte[raw];
        int o = 0;
        for (int i = 0; i < shortLen + 1; i++) {
            for (int j = 0; j < nb; j++) {
                if (i != shortLen - ecc || j >= numShort) out[o++] = blocks[j][i];
            }
        }
        return out;
    }

    private static byte[] divisor(int degree) {
        byte[] r = new byte[degree];
        r[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < degree; j++) {
                r[j] = (byte) mul(r[j] & 0xFF, root);
                if (j + 1 < degree) r[j] ^= r[j + 1];
            }
            root = mul(root, 0x02);
        }
        return r;
    }

    private static byte[] remainder(byte[] data, int off, int len, byte[] div) {
        byte[] r = new byte[div.length];
        for (int k = off; k < off + len; k++) {
            int f = (data[k] ^ r[0]) & 0xFF;
            System.arraycopy(r, 1, r, 0, r.length - 1);
            r[r.length - 1] = 0;
            for (int i = 0; i < r.length; i++) r[i] ^= (byte) mul(div[i] & 0xFF, f);
        }
        return r;
    }

    private static int mul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z & 0xFF;
    }

    // ---------------- рисунок ----------------

    private void set(int x, int y, boolean dark) {
        mod[y][x] = dark;
        fn[y][x] = true;
    }

    private void drawFunctionPatterns() {
        for (int i = 0; i < size; i++) {
            set(6, i, i % 2 == 0);
            set(i, 6, i % 2 == 0);
        }
        finder(3, 3);
        finder(size - 4, 3);
        finder(3, size - 4);
        int[] pos = alignPositions();
        int n = pos.length;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                if ((i == 0 && j == 0) || (i == 0 && j == n - 1) || (i == n - 1 && j == 0)) continue;
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dx = -2; dx <= 2; dx++) set(pos[i] + dx, pos[j] + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
                }
            }
        }
        drawFormat(0);
        if (version >= 7) {
            int rem = version;
            for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
            int bits = version << 12 | rem;
            for (int i = 0; i < 18; i++) {
                boolean b = ((bits >>> i) & 1) != 0;
                int a = size - 11 + i % 3, c = i / 3;
                set(a, c, b);
                set(c, a, b);
            }
        }
    }

    private void finder(int x, int y) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int d = Math.max(Math.abs(dx), Math.abs(dy)), xx = x + dx, yy = y + dy;
                if (xx >= 0 && xx < size && yy >= 0 && yy < size) set(xx, yy, d != 2 && d != 4);
            }
        }
    }

    private int[] alignPositions() {
        if (version == 1) return new int[0];
        int na = version / 7 + 2;
        int step = (version * 4 + na * 2 + 1) / (na * 2 - 2) * 2;
        int[] r = new int[na];
        r[0] = 6;
        for (int i = na - 1, p = size - 7; i >= 1; i--, p -= step) r[i] = p;
        return r;
    }

    private void drawFormat(int mask) {
        int data = (0 << 3) | mask; // уровень M = 0b00
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = (data << 10 | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) set(8, i, bit(bits, i));
        set(8, 7, bit(bits, 6));
        set(8, 8, bit(bits, 7));
        set(7, 8, bit(bits, 8));
        for (int i = 9; i < 15; i++) set(14 - i, 8, bit(bits, i));
        for (int i = 0; i < 8; i++) set(size - 1 - i, 8, bit(bits, i));
        for (int i = 8; i < 15; i++) set(8, size - 15 + i, bit(bits, i));
        set(8, size - 8, true);
    }

    private static boolean bit(int x, int i) {
        return ((x >>> i) & 1) != 0;
    }

    private void drawCodewords(byte[] data) {
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean up = ((right + 1) & 2) == 0;
                    int y = up ? size - 1 - vert : vert;
                    if (!fn[y][x] && i < data.length * 8) {
                        mod[y][x] = bit(data[i >>> 3], 7 - (i & 7));
                        i++;
                    }
                }
            }
        }
    }

    private void applyMask(int m) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                boolean inv;
                switch (m) {
                    case 0: inv = (x + y) % 2 == 0; break;
                    case 1: inv = y % 2 == 0; break;
                    case 2: inv = x % 3 == 0; break;
                    case 3: inv = (x + y) % 3 == 0; break;
                    case 4: inv = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: inv = x * y % 2 + x * y % 3 == 0; break;
                    case 6: inv = (x * y % 2 + x * y % 3) % 2 == 0; break;
                    default: inv = ((x + y) % 2 + x * y % 3) % 2 == 0;
                }
                if (inv && !fn[y][x]) mod[y][x] = !mod[y][x];
            }
        }
    }

    /** Штраф (правила 1, 2 и 4 стандарта): серии, блоки 2×2, баланс тёмных. */
    private long penalty() {
        long p = 0;
        int dark = 0;
        for (int y = 0; y < size; y++) {
            int runX = 1, runY = 1;
            for (int x = 0; x < size; x++) {
                if (mod[y][x]) dark++;
                if (x > 0) {
                    if (mod[y][x] == mod[y][x - 1]) { runX++; if (runX == 5) p += 3; else if (runX > 5) p++; }
                    else runX = 1;
                    if (mod[x][y] == mod[x - 1][y]) { runY++; if (runY == 5) p += 3; else if (runY > 5) p++; }
                    else runY = 1;
                }
                if (x > 0 && y > 0) {
                    boolean c = mod[y][x];
                    if (c == mod[y][x - 1] && c == mod[y - 1][x] && c == mod[y - 1][x - 1]) p += 3;
                }
            }
        }
        int total = size * size;
        int k = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1;
        p += Math.max(0, k) * 10L;
        return p;
    }
}
