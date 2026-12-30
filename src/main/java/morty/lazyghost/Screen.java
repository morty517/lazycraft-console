package morty.lazyghost;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.jline.terminal.Terminal;
import org.jline.utils.WCWidth;

/** Экран из символов. В терминал улетают только изменившиеся клетки. */
final class Screen {
    final int w, h; final char[] ch; final int[] fg, bg;
    private final char[] och; private final int[] ofg, obg;
    private final Terminal term; private final boolean win;
    boolean c256; long sent;
    /** Насколько цвет может врать на лету. 0 = точная картинка (когда камера стоит). */
    int slack;

    Screen(Terminal t, int w, int h) {
        term = t; win = File.separatorChar == '\\'; this.w = w; this.h = h; int n = w * h;
        ch = new char[n]; fg = new int[n]; bg = new int[n]; och = new char[n]; ofg = new int[n]; obg = new int[n];
    }
    static void raw(Terminal t, String s) throws IOException {
        if (File.separatorChar == '\\') { t.writer().write(s); t.writer().flush(); }
        else { t.output().write(s.getBytes(StandardCharsets.UTF_8)); t.output().flush(); } // локаль докера может быть POSIX, а нам нужен UTF-8
    }
    void invalidate() { Arrays.fill(och, '\0'); }
    void fill(int y0, int y1, int color) { for (int i = y0 * w; i < y1 * w; i++) { ch[i] = ' '; fg[i] = 0xffffff; bg[i] = color; } }
    void put(int x, int y, char c, int f) { if (x >= 0 && y >= 0 && x < w && y < h) { int i = y * w + x; ch[i] = safe(c); fg[i] = f; } }
    void put(int x, int y, char c, int f, int b) { if (x >= 0 && y >= 0 && x < w && y < h) { int i = y * w + x; ch[i] = safe(c); fg[i] = f; bg[i] = b; } }
    int text(int x, int y, String s, int f, int b) { for (int i = 0; i < s.length(); i++) put(x + i, y, s.charAt(i), f, b); return x + s.length(); }
    static char safe(char c) { return c < 32 || Character.isSurrogate(c) || WCWidth.wcwidth(c) != 1 ? '·' : c; }
    private boolean near(int a, int b) {
        if (a == b) return true; if (slack == 0 || c256 || a < 0 || b < 0) return false;
        return Math.abs((a >> 16 & 255) - (b >> 16 & 255)) + Math.abs((a >> 8 & 255) - (b >> 8 & 255)) + Math.abs((a & 255) - (b & 255)) <= slack;
    }
    private int q(int c) { return c256 ? c : c & 0xfcfcfc; }

    void flush() throws IOException {
        StringBuilder o = new StringBuilder(4096); int cf = -1, cb = -1, px = -1, py = -1;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int i = y * w + x; char c = ch[i]; int f = q(fg[i]), b = q(bg[i]);
            if (c256) { f = to256(f); b = to256(b); }
            if (c == '▀' && f == b) c = ' ';
            if (c == ' ') f = b;
            if (c == och[i] && near(f, ofg[i]) && near(b, obg[i])) continue;
            if (near(b, cb)) b = cb; if (near(f, cf)) f = cf; // чужой, но почти такой же цвет дешевле нового
            if (c == '▀' && near(f, cb) && near(b, cf)) { f = cb; b = cf; }
            if (c == ' ') f = b;
            och[i] = c; ofg[i] = f; obg[i] = b;
            if (py != y || px != x) o.append("\033[").append(y + 1).append(';').append(x + 1).append('H');
            if (c == '▀' && f == cb && b == cf) { c = '▄'; int t = f; f = b; b = t; }
            if (c != ' ' && f != cf) { sgr(o, 38, f); cf = f; }
            if (b != cb) { sgr(o, 48, b); cb = b; }
            o.append(c); px = x + 1; py = y;
        }
        if (o.length() == 0) return;
        String s = o.append("\033[0m").toString(); sent += s.getBytes(StandardCharsets.UTF_8).length; raw(term, s);
    }
    private void sgr(StringBuilder o, int k, int c) {
        o.append("\033[").append(k);
        if (c256) o.append(";5;").append(c); else o.append(";2;").append(c >> 16 & 255).append(';').append(c >> 8 & 255).append(';').append(c & 255);
        o.append('m');
    }
    private static int to256(int c) {
        int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
        if (Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) < 10) { int v = (r + g + b) / 3; return v < 5 ? 16 : v > 243 ? 231 : 232 + Math.min(23, Math.max(0, (v - 3) / 10)); }
        return 16 + 36 * lv(r) + 6 * lv(g) + lv(b);
    }
    private static int lv(int v) { return v < 48 ? 0 : v < 115 ? 1 : (v - 35) / 40; }
}
