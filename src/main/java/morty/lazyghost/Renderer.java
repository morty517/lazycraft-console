package morty.lazyghost;

import java.util.*;
import java.util.concurrent.*;

/** Пускает по лучу на пиксель. Читает только снимки мира, поэтому живёт вне основного потока. */
final class Renderer {
    /** Табличка: центр доски, куда смотрит лицо, строки и цвет обеих сторон. */
    record Sign(double x, double y, double z, double nx, double nz, String[] front, String[] back, int frontColor, int backColor) { }
    static final class ChunkData {
        List<Sign> signs = List.of();
        final int cx, cz, minSec;
        final char[][] ids; final byte[][] block, sky;
        ChunkData(int cx, int cz, int minSec, int n) {
            this.cx = cx; this.cz = cz; this.minSec = minSec;
            ids = new char[n][]; block = new byte[n][]; sky = new byte[n][];
        }
    }
    static final class Ent {
        int id; String type, label; boolean player; float[][] boxes;
        double x, y, z, px, py, pz; float w, h, yaw, head, pitch, pyaw, phead, ppitch;
    }
    static final class Scene {
        double x, y, z, yaw, pitch, fov, dayAngle; int view; float day; boolean night, hasSky;
        int fogColor; boolean sel; int selX, selY, selZ; Map<Long, ChunkData> chunks; List<Ent> ents = List.of(); double entLerp;
    }

    final Blocks blocks;
    int w, h; int[] px = new int[0]; float[] depth = new float[0];
    /** Что под прицелом: номер состояния, -1 если небо. */
    volatile int aimState = -1; volatile float aimDist; volatile String aimEnt;
    /** Блок под прицелом: сначала стекло, и только потом то, что за ним. */
    int aimX, aimY, aimZ, aimFace; float aimT;
    private final ExecutorService pool; private final int threads;

    private ChunkData[] grid; private int gx, gz, gn;
    private Scene s; private double fx, fy, fz, rx, rz, ux, uy, uz, tan; private float far, dayLight;
    private int skyTop, skyLow; private double sunX, sunY;

    Renderer(Blocks b, int threads) {
        blocks = b; this.threads = threads;
        pool = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, "LazyGhost-render"); t.setDaemon(true); t.setPriority(Thread.MIN_PRIORITY + 1); return t; });
    }
    void close() { pool.shutdownNow(); }

    static long key(int x, int z) { return (long) x << 32 | z & 0xffffffffL; }
    static int mul(int c, float k) {
        int r = Math.min(255, (int) ((c >> 16 & 255) * k)), g = Math.min(255, (int) ((c >> 8 & 255) * k)), b = Math.min(255, (int) ((c & 255) * k));
        return r << 16 | g << 8 | b;
    }
    static int mix(int a, int b, float t) {
        t = t < 0 ? 0 : t > 1 ? 1 : t; float o = 1 - t;
        return (int) ((a >> 16 & 255) * o + (b >> 16 & 255) * t) << 16 | (int) ((a >> 8 & 255) * o + (b >> 8 & 255) * t) << 8 | (int) ((a & 255) * o + (b & 255) * t);
    }
    private static int hash(int a, int b, int c) {
        int h = a * 0x1f1f1f1f ^ b * 0x27d4eb2d ^ c * 0x165667b1; h ^= h >>> 15; h *= 0x2c1b3c6d; return h ^ h >>> 13;
    }

    void render(Scene sc, int w, int h) throws InterruptedException {
        if (this.w != w || this.h != h) { this.w = w; this.h = h; px = new int[w * h]; depth = new float[w * h]; }
        s = sc; far = sc.view * 16;
        gn = sc.view * 2 + 1; gx = ((int) Math.floor(sc.x) >> 4) - sc.view; gz = ((int) Math.floor(sc.z) >> 4) - sc.view;
        grid = new ChunkData[gn * gn];
        for (int i = 0; i < gn; i++) for (int j = 0; j < gn; j++) grid[i * gn + j] = sc.chunks.get(key(gx + i, gz + j));
        double yaw = Math.toRadians(sc.yaw), p = Math.toRadians(sc.pitch);
        fx = -Math.sin(yaw) * Math.cos(p); fy = -Math.sin(p); fz = Math.cos(yaw) * Math.cos(p);
        rx = -Math.cos(yaw); rz = -Math.sin(yaw);
        ux = -rz * fy; uy = rz * fx - rx * fz; uz = rx * fy;
        tan = Math.tan(Math.toRadians(sc.fov) / 2);
        dayLight = sc.day;
        if (sc.hasSky) { skyTop = mix(0x05060f, 0x5f92ec, sc.day); skyLow = mix(0x0d1020, 0xb4cff8, sc.day);
            float dusk = (float) Math.max(0, 1 - Math.abs(Math.cos(sc.dayAngle)) * 3.2); skyLow = mix(skyLow, 0xe08850, dusk * .6f);
        } else skyTop = skyLow = sc.fogColor;
        sunX = -Math.sin(sc.dayAngle); sunY = Math.cos(sc.dayAngle);

        List<Callable<Void>> jobs = new ArrayList<>();
        for (int t = 0; t < threads; t++) { int from = t; jobs.add(() -> { for (int y = from; y < h; y += threads) row(y); return null; }); }
        for (Future<Void> f : pool.invokeAll(jobs)) try { f.get(); } catch (ExecutionException e) { throw new RuntimeException(e.getCause()); }
        aimEnt = null; aimDist = depth[h / 2 * w + w / 2];
        for (Ent e : sc.ents) drawEnt(e);
    }

    private void row(int y) {
        double k = tan / (h / 2.0), v = (h / 2.0 - y - .5) * k;
        for (int x = 0; x < w; x++) {
            double u = (x + .5 - w / 2.0) * k;
            double dx = fx + rx * u + ux * v, dy = fy + uy * v, dz = fz + rz * u + uz * v;
            double l = 1 / Math.sqrt(dx * dx + dy * dy + dz * dz);
            int i = y * w + x;
            px[i] = trace((float) (dx * l), (float) (dy * l), (float) (dz * l), i, y == h / 2 && x == w / 2);
        }
    }

    private int skyColor(float dx, float dy, float dz) {
        int c = mix(skyLow, skyTop, Math.max(0, dy) * 1.6f);
        if (!s.hasSky) return c;
        double d = dx * sunX + dy * sunY;
        double side = Math.max(Math.abs(dz), Math.abs(dx * sunY - dy * sunX));
        if (side < .085) return d > 0 ? 0xfff6c8 : 0xd8dce8;
        if (dayLight < .5f && dy > 0 && (hash((int) (dx * 90), (int) (dy * 90), (int) (dz * 90)) & 511) == 0) return mix(0xffffff, c, dayLight * 2);
        return c;
    }

    private int trace(float dx, float dy, float dz, int out, boolean aim) {
        int ix = (int) Math.floor(s.x), iy = (int) Math.floor(s.y), iz = (int) Math.floor(s.z);
        float ox = (float) (s.x - ix), oy = (float) (s.y - iy), oz = (float) (s.z - iz);
        int sx = dx > 0 ? 1 : -1, sy = dy > 0 ? 1 : -1, sz = dz > 0 ? 1 : -1;
        float ddx = Math.abs(1 / dx), ddy = Math.abs(1 / dy), ddz = Math.abs(1 / dz);
        float tx = (dx > 0 ? 1 - ox : ox) * ddx, ty = (dy > 0 ? 1 - oy : oy) * ddy, tz = (dz > 0 ? 1 - oz : oz) * ddz;
        if (tx != tx) tx = Float.MAX_VALUE; if (ty != ty) ty = Float.MAX_VALUE; if (tz != tz) tz = Float.MAX_VALUE;
        int bx = ix, by = iy, bz = iz, face = -1; float t = 0;
        boolean marked = false; if (aim) aimState = -1;
        float left = 1; float ar = 0, ag = 0, ab = 0; int prevId = 0; boolean inWater = false; int state = -1, hit = 0; boolean got = false;
        boolean inside = true; // камера в толще породы: смотрим насквозь до ближайшей пещеры
        while (t < far) {
            int gi = (bx >> 4) - gx, gj = (bz >> 4) - gz;
            if (gi < 0 || gj < 0 || gi >= gn || gj >= gn) break;
            ChunkData c = grid[gi * gn + gj]; int id = 0;
            if (c != null) {
                int sec = (by >> 4) - c.minSec;
                if (sec < 0 ? dy <= 0 : sec >= c.ids.length && dy >= 0) break;
                if (sec >= 0 && sec < c.ids.length) { char[] a = c.ids[sec]; if (a != null) id = a[(by & 15) << 8 | (bz & 15) << 4 | bx & 15]; }
            }
            float tn = Math.min(tx, Math.min(ty, tz));
            Blocks.Shape sh = id == 0 ? null : blocks.byState[id];
            boolean waterHere = false;
            if (inside && (sh == null || !sh.cube || sh.glass)) inside = false;
            if (!inside && sh != null && !sh.empty) {
                // координаты камеры относительно этого блока
                float lx = ox - (bx - ix), ly = oy - (by - iy), lz = oz - (bz - iz);
                if (sh.water || sh.lava) {
                    int up = idAt(bx, by + 1, bz); Blocks.Shape us = blocks.byState[up];
                    float H = us != null && (sh.water ? us.water : us.lava) ? 1 : sh.fluidH;
                    float ya = ly + dy * t, yb = ly + dy * tn;
                    if (Math.min(ya, yb) < H) {
                        boolean top = ya > H;
                        if (sh.lava) { float gl = .86f + (hash(bx, by, bz) & 7) * .02f; hit = mul(top || face != 1 ? 0xf0781c : 0xff9a30, gl); state = id; got = true; break; }
                        waterHere = true;
                        float a = inWater ? Math.min(.5f, (tn - t) * .07f) : .55f;
                        int wc = light(top ? 0x4a78e0 : 0x3a62c8, bx, by, bz, bx, by + 1, bz);
                        ar += (wc >> 16 & 255) * a * left; ag += (wc >> 8 & 255) * a * left; ab += (wc & 255) * a * left; left *= 1 - a;
                        if (left < .04f) { state = id; got = true; hit = wc; break; }
                    }
                }
                if (aim && !marked && !sh.cube && outline(id, lx, ly, lz, dx, dy, dz, bx, by, bz)) marked = true;
                int col = -1; float th = t; int axis = face;
                if (sh.cube) { if (face >= 0) col = sh.face[face]; }
                else {
                    float best = tn + 1e-4f;
                    for (Blocks.Quad q : sh.quads) {
                        float nd = q.nx * dx + q.ny * dy + q.nz * dz; if (nd > -1e-6f && nd < 1e-6f) continue;
                        float tt = (q.nx * (q.x - lx) + q.ny * (q.y - ly) + q.nz * (q.z - lz)) / nd;
                        if (tt <= .01f || tt >= best) continue;
                        float hx = lx + dx * tt - q.x, hy = ly + dy * tt - q.y, hz = lz + dz * tt - q.z;
                        float u = hx * q.ux + hy * q.uy + hz * q.uz, v = hx * q.vx + hy * q.vy + hz * q.vz;
                        if (u < -1e-3f || v < -1e-3f || u > 1.001f || v > 1.001f) continue;
                        if (q.plant && !aim) { // у травы и цветов рваный верх, а не сплошная карточка
                            int hs = hash((int) ((lx + dx * tt) * 9) + bx * 31, bz, (int) ((lz + dz * tt) * 9));
                            if (hy + q.y > .3f + (hs & 63) / 90f) continue;
                        }
                        best = tt; col = q.rgb; th = tt;
                        float X = Math.abs(q.nx), Y = Math.abs(q.ny), Z = Math.abs(q.nz);
                        axis = Y >= X && Y >= Z ? 1 : Z >= X ? 2 : 4;
                    }
                }
                if (col >= 0 && !(sh.glass && prevId == id)) {
                    if (aim && !marked) { marked = true; aimState = id; aimX = bx; aimY = by; aimZ = bz; aimT = th;
                        aimFace = sh.cube ? face : axis <= 1 ? (dy > 0 ? 0 : 1) : axis <= 3 ? (dz > 0 ? 2 : 3) : dx > 0 ? 4 : 5; }
                    if (s.sel && bx == s.selX && by == s.selY && bz == s.selZ) col = mix(col, 0xffffff, .22f);
                    int nx = bx, ny = by, nz = bz;
                    if (face >= 0) switch (face) { case 0 -> ny--; case 1 -> ny++; case 2 -> nz--; case 3 -> nz++; case 4 -> nx--; default -> nx++; }
                    float X = lx + dx * th, Y = ly + dy * th, Z = lz + dz * th;
                    float a = axis <= 1 ? X : axis <= 3 ? X : Z, b = axis <= 1 ? Z : Y;
                    float k = .97f + (hash(bx, by, bz) & 7) * .008f;
                    if (th < 28) k += ((hash((int) (a * 8) + bx * 8, (int) (b * 8) + by * 8, bz * 8 + axis) & 15) - 7.5f) * .009f * Math.min(1, (28 - th) / 14);
                    if (th < 14 && sh.cube && (a < .05f || b < .05f || a > .95f || b > .95f)) k *= .9f;
                    int lit = light(mul(col, k), bx, by, bz, nx, ny, nz);
                    if (sh.glass) { ar += (lit >> 16 & 255) * .37f * left; ag += (lit >> 8 & 255) * .37f * left; ab += (lit & 255) * .37f * left; left *= .63f; }
                    else { hit = lit; t = th; state = id; got = true; break; }
                }
            }
            inWater = waterHere; prevId = id;
            t = tn;
            if (tx <= ty && tx <= tz) { bx += sx; tx += ddx; face = sx > 0 ? 4 : 5; }
            else if (ty <= tz) { by += sy; ty += ddy; face = sy > 0 ? 0 : 1; }
            else { bz += sz; tz += ddz; face = sz > 0 ? 2 : 3; }
        }
        if (aim && !marked && got) { aimState = state; aimT = 1e9f; } // вода и лава: видно, но рукой не взять
        depth[out] = got ? t : 1e9f;
        int base = got ? hit : skyColor(dx, dy, dz);
        if (got && t > far * .65f) base = mix(base, mix(skyLow, skyTop, Math.max(0, dy) * 1.6f), (t - far * .65f) / (far * .35f));
        if (left >= .999f) return base;
        return Math.min(255, (int) (ar + (base >> 16 & 255) * left)) << 16 | Math.min(255, (int) (ag + (base >> 8 & 255) * left)) << 8 | Math.min(255, (int) (ab + (base & 255) * left));
    }

    /** Прицел целится в хитбокс, как в майне: иначе луч пролетает между досок калитки. */
    private boolean outline(int id, float lx, float ly, float lz, float dx, float dy, float dz, int bx, int by, int bz) {
        try {
            var shape = net.minecraft.world.level.block.Block.stateById(id).getShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
            if (shape.isEmpty()) return false;
            var from = new net.minecraft.world.phys.Vec3(lx, ly, lz); var hit = shape.clip(from, from.add(dx * far, dy * far, dz * far), net.minecraft.core.BlockPos.ZERO);
            if (hit == null) return false;
            aimState = id; aimX = bx; aimY = by; aimZ = bz; aimFace = hit.getDirection().get3DDataValue(); aimT = (float) hit.getLocation().distanceTo(from); return true;
        } catch (RuntimeException e) { return false; } // блоку нужен настоящий мир, тогда целимся по картинке
    }
    private ChunkData chunk(int x, int z) {
        int i = (x >> 4) - gx, j = (z >> 4) - gz;
        return i < 0 || j < 0 || i >= gn || j >= gn ? null : grid[i * gn + j];
    }
    private int idAt(int x, int y, int z) {
        ChunkData c = chunk(x, z); if (c == null) return 0;
        int sec = (y >> 4) - c.minSec; if (sec < 0 || sec >= c.ids.length || c.ids[sec] == null) return 0;
        return c.ids[sec][(y & 15) << 8 | (z & 15) << 4 | x & 15];
    }
    /** Свет в клетке: небо в старших 4 битах, факелы в младших. */
    private int lightAt(int x, int y, int z) {
        ChunkData c = chunk(x, z); if (c == null) return 0xf0;
        int sec = (y >> 4) - c.minSec; if (sec < 0) return 0; if (sec >= c.ids.length) return 0xf0;
        int i = (y & 15) << 8 | (z & 15) << 4 | x & 15, sh = (i & 1) << 2;
        int sk = c.sky[sec] == null ? (s.hasSky ? 15 : 0) : c.sky[sec][i >> 1] >> sh & 15;
        int bl = c.block[sec] == null ? 0 : c.block[sec][i >> 1] >> sh & 15;
        return sk << 4 | bl;
    }
    private int light(int col, int x, int y, int z, int nx, int ny, int nz) {
        if (s.night) return col;
        int a = lightAt(x, y, z), b = lightAt(nx, ny, nz);
        float sk = Math.max(a >> 4, b >> 4) / 15f * (.18f + .82f * dayLight), bl = Math.max(a & 15, b & 15) / 15f;
        float amb = s.hasSky ? .07f : .38f;
        float S = amb + (1 - amb) * sk * (.45f + .55f * sk), B = bl * (.4f + .6f * bl);
        float R = Math.max(S, B), G = Math.max(S, B * .86f), L = Math.max(S * (dayLight < .4f ? 1.12f : 1), B * .66f);
        return Math.min(255, (int) ((col >> 16 & 255) * R)) << 16 | Math.min(255, (int) ((col >> 8 & 255) * G)) << 8 | Math.min(255, (int) ((col & 255) * L));
    }

    static float wrap(float a) { a %= 360; return a >= 180 ? a - 360 : a < -180 ? a + 360 : a; }
    /** Таблички не дальше radius от камеры, от дальних к ближним. */
    List<Sign> signsNear(double radius) {
        List<Sign> l = new ArrayList<>(); int cx = (int) Math.floor(s.x) >> 4, cz = (int) Math.floor(s.z) >> 4;
        for (int x = cx - 1; x <= cx + 1; x++) for (int z = cz - 1; z <= cz + 1; z++) { ChunkData c = chunk(x << 4, z << 4); if (c != null) for (Sign q : c.signs) if (dist(q) <= radius) l.add(q); }
        l.sort((a, b) -> Double.compare(dist(b), dist(a))); return l;
    }
    double dist(Sign q) { double a = q.x - s.x, b = q.y - s.y, c = q.z - s.z; return Math.sqrt(a * a + b * b + c * c); }
    boolean seesFront(Sign q) { return (s.x - q.x) * q.nx + (s.z - q.z) * q.nz >= 0; }
    double[] entPos(Ent e, double lerp) {
        double k = Math.min(1, lerp);
        return new double[]{e.px + (e.x - e.px) * k, e.py + (e.y - e.py) * k, e.pz + (e.z - e.pz) * k};
    }
    /** Точка мира в пиксели экрана: x, y, расстояние; null если за спиной. */
    double[] project(double X, double Y, double Z) {
        double a = X - s.x, b = Y - s.y, c = Z - s.z, f = a * fx + b * fy + c * fz;
        if (f < .05) return null;
        double k = h / 2.0 / tan / f;
        return new double[]{w / 2.0 + (a * rx + c * rz) * k, h / 2.0 - (a * ux + b * uy + c * uz) * k, Math.sqrt(a * a + b * b + c * c)};
    }

    private void drawEnt(Ent e) {
        double[] p = entPos(e, s.entLerp); double hw = Math.max(e.w, .6) * .95;
        double x0 = p[0] - hw - s.x, x1 = p[0] + hw - s.x, y0 = p[1] - .4 - s.y, y1 = p[1] + e.h - s.y, z0 = p[2] - hw - s.z, z1 = p[2] + hw - s.z;
        if (x0 < 0 && x1 > 0 && y0 < 0 && y1 > 0 && z0 < 0 && z1 > 0) return;
        double ax = 1e9, ay = 1e9, bx = -1e9, by = -1e9; int seen = 0;
        for (int i = 0; i < 8; i++) {
            double[] q = project(((i & 1) == 0 ? x0 : x1) + s.x, ((i & 2) == 0 ? y0 : y1) + s.y, ((i & 4) == 0 ? z0 : z1) + s.z);
            if (q == null) continue; seen++;
            ax = Math.min(ax, q[0]); bx = Math.max(bx, q[0]); ay = Math.min(ay, q[1]); by = Math.max(by, q[1]);
        }
        if (seen == 0) return;
        if (seen < 8) { ax = ay = 0; bx = w; by = h; }
        int X0 = (int) Math.max(0, Math.floor(ax)), X1 = (int) Math.min(w - 1, Math.ceil(bx)), Y0 = (int) Math.max(0, Math.floor(ay)), Y1 = (int) Math.min(h - 1, Math.ceil(by));
        // луч переводим в систему моба: модельки LazyCraft смотрят в -Z
        double lk = Math.min(1, s.entLerp), yaw = Math.toRadians(e.pyaw + wrap(e.yaw - e.pyaw) * lk), sn = Math.sin(yaw), cs = Math.cos(yaw), k = tan / (h / 2.0);
        double wx = s.x - p[0], oy = s.y - p[1], wz = s.z - p[2], ox = -wx * cs - wz * sn, oz = wx * sn - wz * cs;
        // голова живёт в своей системе: свой поворот, свой наклон, центр в шее
        double hy = Math.toRadians(e.phead + wrap(e.head - e.phead) * lk), hp = Math.toRadians(e.ppitch + (e.pitch - e.ppitch) * lk);
        double Xx = -Math.cos(hy), Xz = -Math.sin(hy), Zx = Math.sin(hy) * Math.cos(hp), Zy = Math.sin(hp), Zz = -Math.cos(hy) * Math.cos(hp);
        double Yx = Zy * Xz, Yy = Zz * Xx - Zx * Xz, Yz = -Zy * Xx, hox = 0, hoy = 0, hoz = 0; boolean hasHead = false;
        for (float[] q : e.boxes) if (q.length > 7) { double ax0 = wx - sn * q[8], ay0 = oy - q[7], az0 = wz + cs * q[8];
            hox = ax0 * Xx + az0 * Xz; hoy = ax0 * Yx + ay0 * Yy + az0 * Yz + q[7]; hoz = ax0 * Zx + ay0 * Zy + az0 * Zz + q[8]; hasHead = true; break; }
        int lx = (int) Math.floor(p[0]), ly = (int) Math.floor(p[1] + e.h * .6), lz = (int) Math.floor(p[2]);
        for (int y = Y0; y <= Y1; y++) for (int x = X0; x <= X1; x++) {
            double u = (x + .5 - w / 2.0) * k, v = (h / 2.0 - y - .5) * k;
            double vx = fx + rx * u + ux * v, dy = fy + uy * v, vz = fz + rz * u + uz * v, l = 1 / Math.sqrt(vx * vx + dy * dy + vz * vz);
            vx *= l; double vy = dy * l; vz *= l; double bdx = -vx * cs - vz * sn, bdz = vx * sn - vz * cs, hdx = 0, hdy = 0, hdz = 0;
            if (hasHead) { hdx = vx * Xx + vz * Xz; hdy = vx * Yx + vy * Yy + vz * Yz; hdz = vx * Zx + vy * Zy + vz * Zz; }
            int i = y * w + x, c = -1; double best = Math.min(depth[i], far);
            for (float[] q : e.boxes) {
                boolean hd = q.length > 7; double Ox = hd ? hox : ox, Oy = hd ? hoy : oy, Oz = hd ? hoz : oz, dx = hd ? hdx : bdx, dz = hd ? hdz : bdz; dy = hd ? hdy : vy;
                double a1 = (q[0] - Ox) / dx, a2 = (q[3] - Ox) / dx, b1 = (q[1] - Oy) / dy, b2 = (q[4] - Oy) / dy, c1 = (q[2] - Oz) / dz, c2 = (q[5] - Oz) / dz;
                double ta = Math.min(a1, a2), tb = Math.min(b1, b2), tc = Math.min(c1, c2), t = Math.max(ta, Math.max(tb, tc));
                if (t < 0 || t >= best || t > Math.min(Math.max(a1, a2), Math.min(Math.max(b1, b2), Math.max(c1, c2)))) continue;
                best = t; c = mul((int) q[6], t == tb ? (dy < 0 ? 1 : .55f) : t == ta ? .7f : .84f);
            }
            if (c < 0) continue;
            c = light(c, lx, ly, lz, lx, ly, lz);
            if (best > far * .65) c = mix(c, skyLow, (float) ((best - far * .65) / (far * .35)));
            px[i] = c; depth[i] = (float) best;
            if (y == h / 2 && x == w / 2) { aimEnt = e.label != null ? e.label : e.type; aimDist = (float) best; }
        }
    }
}
