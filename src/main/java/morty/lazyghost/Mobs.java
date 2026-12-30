package morty.lazyghost;

import java.awt.Color;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Модельки мобов из коробок, перенесены из LazyCraft (web/mobs.js). Коробка: x0 y0 z0 x1 y1 z1 цвет; у головы ещё высота и вынос шеи. */
final class Mobs {
    private final Map<String, String[]> table = new HashMap<>();
    private final Map<String, float[][]> cache = new HashMap<>();

    Mobs(InputStream in) throws IOException {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) { String[] p = l.trim().split(" "); if (p.length >= 3) table.put(p[0], p); }
        }
    }
    private static float[] b(double x0, double y0, double z0, double x1, double y1, double z1, int c) {
        return new float[]{(float) x0, (float) y0, (float) z0, (float) x1, (float) y1, (float) z1, c};
    }
    float[][] model(String n, String nick, float w, float h) {
        if (cache.size() > 4000) cache.clear();
        return cache.computeIfAbsent(n + w + "|" + h + (nick == null ? "" : nick), k -> build(n, nick, w, h));
    }
    /** Последние коробки списка, начиная с from, крутятся отдельно вокруг шеи. */
    private static void head(List<float[]> B, int from, double y, double z) {
        for (int i = from; i < B.size(); i++) { float[] q = Arrays.copyOf(B.get(i), 9); q[7] = (float) y; q[8] = (float) z; B.set(i, q); }
    }
    private float[][] build(String n, String nick, double w, double h) {
        String[] m = table.get(n);
        if (m == null) m = n.contains("boat") || n.contains("raft") ? new String[]{n, "cart", "9a7444"} : n.contains("minecart") ? new String[]{n, "cart", "6c6c74"} : new String[]{n, "box", "b080d0"};
        int a = Integer.parseInt(m[2], 16), c = m.length > 3 ? Integer.parseInt(m[3], 16) : a, e = 0x18141c;
        if (nick != null) { // тот же цвет по нику, что и в LazyCraft
            float hue = Integer.toUnsignedLong(nick.hashCode()) % 360 / 360f; a = Color.HSBtoRGB(hue, .71f, .775f) & 0xffffff;
        }
        int d = Renderer.mul(a, .72f); List<float[]> B = new ArrayList<>();
        switch (m[1]) {
            case "hum", "thin" -> {
                boolean t = m[1].equals("thin"); double r = t ? .09 : .13, u = h / 2, s = t ? .17 : .25, hd = .25 * Math.min(1.6, h / 1.8);
                B.add(b(-r * 2 + .01, 0, -r * .9, -.01, u * .75, r * .9, d)); B.add(b(.01, 0, -r * .9, r * 2 - .01, u * .75, r * .9, d));
                B.add(b(-s, u * .75, -r, s, h - hd * 2, r, a));
                B.add(b(-s - r * 1.6, u * .8, -r * .8, -s, h - hd * 2, r * .8, c)); B.add(b(s, u * .8, -r * .8, s + r * 1.6, h - hd * 2, r * .8, c));
                B.add(b(-hd, h - hd * 2, -hd, hd, h, hd, c));
                B.add(b(-hd * .65, h - hd * 1.1, -hd - .01, -hd * .25, h - hd * .8, -hd, e)); B.add(b(hd * .25, h - hd * 1.1, -hd - .01, hd * .65, h - hd * .8, -hd, e));
                head(B, 5, h - hd * 2, 0);
            }
            case "quad" -> {
                double L = w * .75, l = h * .38, q = w * .13, x = w * .3, hh = h * .36, z = -L;
                B.add(b(-w * .4, l, -L * .8, w * .4, h * .85, L * .8, a)); B.add(b(-hh / 2, h - hh, z - hh * .55, hh / 2, h, z + hh * .35, c));
                B.add(b(-hh * .36, h - hh * .5, z - hh * .55 - .01, -hh * .14, h - hh * .28, z, e)); B.add(b(hh * .14, h - hh * .5, z - hh * .55 - .01, hh * .36, h - hh * .28, z, e));
                head(B, 1, h - hh * .5, z + hh * .35);
                for (double i : new double[]{-x, x}) for (double j : new double[]{-L * .6, L * .6}) B.add(b(i - q, 0, j - q, i + q, l, j + q, d));
            }
            case "creep" -> {
                B.add(b(-.25, 0, -.36, .25, .36, -.12, d)); B.add(b(-.25, 0, .12, .25, .36, .36, d)); B.add(b(-.24, .36, -.12, .24, 1.15, .12, a)); B.add(b(-.25, 1.15, -.25, .25, 1.65, .25, a));
                B.add(b(-.17, 1.38, -.26, -.05, 1.5, -.25, c)); B.add(b(.05, 1.38, -.26, .17, 1.5, -.25, c)); B.add(b(-.08, 1.2, -.26, .08, 1.38, -.25, c));
                head(B, 3, 1.15, 0);
            }
            case "spid" -> {
                B.add(b(-w * .28, h * .35, 0, w * .28, h, w * .55, a)); B.add(b(-w * .2, h * .35, -w * .45, w * .2, h * .9, 0, a));
                B.add(b(-w * .12, h * .62, -w * .46, -w * .03, h * .78, -w * .45, c)); B.add(b(w * .03, h * .62, -w * .46, w * .12, h * .78, -w * .45, c));
                for (int i = 0; i < 4; i++) B.add(b(-w * .62, h * .25, -w * .22 + i * w * .13, w * .62, h * .36, -w * .18 + i * w * .13, d));
            }
            case "cart" -> {
                double o = w / 2; B.add(b(-o, 0, -o, o, .12, o, d)); B.add(b(-o, .12, -o, o, h, -o + .1, a)); B.add(b(-o, .12, o - .1, o, h, o, a));
                B.add(b(-o, .12, -o, -o + .1, h, o, a)); B.add(b(o - .1, .12, -o, o, h, o, a));
            }
            case "frame" -> B.add(b(-.375, -.375, -.03, .375, .375, .03, a));
            default -> {
                B.add(b(-w / 2, 0, -w / 2, w / 2, h, w / 2, a));
                if (!Set.of("item", "experience_orb", "arrow", "tnt", "lightning_bolt").contains(n)) {
                    B.add(b(-w * .3, h * .55, -w / 2 - .01, -w * .12, h * .72, -w / 2, e)); B.add(b(w * .12, h * .55, -w / 2 - .01, w * .3, h * .72, -w / 2, e));
                }
            }
        }
        return B.toArray(new float[0][]);
    }
}
