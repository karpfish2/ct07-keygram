package io.github.keygram;

/** Кадр камеры NV21 → центральный квадрат I420 S×S с поворотом по часовой и зеркалом (без Android API — проверяется на ПК). */
final class Yuv {
    private Yuv() {
    }

    /** Центральный квадрат NV21 → I420 в y/u/v с поворотом по часовой на rot и зеркалом. */
    static void squareI420(byte[] src, int w, int h, int rot, boolean mirror, byte[] y, byte[] u, byte[] v, int S) {
        int s = Math.min(w, h);
        int x0 = ((w - s) / 2) & ~1, y0 = ((h - s) / 2) & ~1;
        // индекс источника = c0 + dx*a + dy*b (для яркости), см. обратный поворот
        int[] k = map(s, w, x0, y0, rot, mirror);
        int c0 = k[0], a = k[1], b = k[2];
        if (s != S) { scaled(src, w, h, s, x0, y0, rot, mirror, y, u, v, S); return; }
        for (int dy = 0, di = 0; dy < S; dy++) {
            int row = c0 + dy * b;
            for (int dx = 0; dx < S; dx++, di++) y[di] = src[row + dx * a];
        }
        int cs = S / 2, cw = w; // строка VU — w байт, на пиксель цветности 2 байта
        int[] q = map(cs, w / 2, x0 / 2, y0 / 2, rot, mirror);
        int base = w * h;
        for (int dy = 0, di = 0; dy < cs; dy++) {
            int row = q[0] + dy * q[2];
            for (int dx = 0; dx < cs; dx++, di++) {
                int p = row + dx * q[1];
                int px = p % (w / 2), py = p / (w / 2);
                int idx = base + py * cw + px * 2;
                v[di] = src[idx];
                u[di] = src[idx + 1];
            }
        }
    }

    /** Коэффициенты линейного отображения (dx, dy) → индекс источника в плоскости шириной stride. */
    private static int[] map(int s, int stride, int x0, int y0, int rot, boolean mirror) {
        // (ux, uy) после зеркала; источник (sx, sy) по обратному повороту
        int ax, ay, bx, by, cx, cy; // sx = cx + ax*dx + bx*dy, sy = cy + ay*dx + by*dy
        int mx = mirror ? -1 : 1, mc = mirror ? s - 1 : 0; // ux = mc + mx*dx, uy = dy
        switch (rot) {
            case 90: // sx = uy, sy = s-1-ux
                cx = 0; ax = 0; bx = 1;
                cy = s - 1 - mc; ay = -mx; by = 0;
                break;
            case 270: // sx = s-1-uy, sy = ux
                cx = s - 1; ax = 0; bx = -1;
                cy = mc; ay = mx; by = 0;
                break;
            case 180: // sx = s-1-ux, sy = s-1-uy
                cx = s - 1 - mc; ax = -mx; bx = 0;
                cy = s - 1; ay = 0; by = -1;
                break;
            default: // sx = ux, sy = uy
                cx = mc; ax = mx; bx = 0;
                cy = 0; ay = 0; by = 1;
        }
        int c0 = (y0 + cy) * stride + x0 + cx;
        return new int[]{c0, ax + ay * stride, bx + by * stride};
    }

    /** Запасной путь для других размеров превью: ближайший сосед. */
    private static void scaled(byte[] src, int w, int h, int s, int x0, int y0, int rot, boolean mirror, byte[] y, byte[] u, byte[] v, int S) {
        int[] k = map(s, w, x0, y0, rot, mirror);
        for (int dy = 0, di = 0; dy < S; dy++) {
            int sy = dy * s / S;
            for (int dx = 0; dx < S; dx++, di++) y[di] = src[k[0] + (dx * s / S) * k[1] + sy * k[2]];
        }
        int cs = s / 2;
        int[] q = map(cs, w / 2, x0 / 2, y0 / 2, rot, mirror);
        int base = w * h;
        for (int dy = 0, di = 0; dy < S / 2; dy++) {
            int sy = dy * cs / (S / 2);
            for (int dx = 0; dx < S / 2; dx++, di++) {
                int p = q[0] + (dx * cs / (S / 2)) * q[1] + sy * q[2];
                int idx = base + (p / (w / 2)) * w + (p % (w / 2)) * 2;
                v[di] = src[idx];
                u[di] = src[idx + 1];
            }
        }
    }
}
