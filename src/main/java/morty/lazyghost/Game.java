package morty.lazyghost;

import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecrell.terminalconsole.TerminalConsoleAppender;
import org.bukkit.*;
import org.jline.reader.LineReader;
import org.jline.reader.impl.LineReaderImpl;
import org.jline.terminal.Terminal;
import org.jline.utils.NonBlockingInputStream;

/** Один заход в игру. Крутится прямо в потоке консоли, внутри обработчика Enter. */
final class Game {
    static final class Cam {
        volatile World world; volatile double x, y, z, yaw, pitch;
        static Cam at(Location l) { Cam c = new Cam(); c.world = l.getWorld(); c.x = l.getX(); c.y = l.getY(); c.z = l.getZ(); c.yaw = l.getYaw(); c.pitch = Math.max(-89, Math.min(89, l.getPitch())); return c; }
        Location loc() { return new Location(world, x, y, z, (float) yaw, (float) pitch); }
    }
    private static final int ESC = 27, UP = 1000, DOWN = 1001, RIGHT = 1002, LEFT = 1003, PGUP = 1004, PGDN = 1005, DEL = 1006, HOME = 1007, END = 1008, NONE = -2, BIG = 2000;
    private static final int C_BG = 0x101014, C_BAR = 0x26203a, C_IN = 0x18181f, C_TXT = 0xd0d0d8, C_DIM = 0x7a7a8a, C_ACC = 0xb48cff;
    private static final double SIGN_RADIUS = 5;
    private record Line(char[] ch, int[] fg) { }

    private final LazyGhost pl; private final LineReader reader; private final Terminal term;
    volatile boolean active; private volatile boolean quit; private final CountDownLatch done = new CountDownLatch(1);
    private final ArrayDeque<Line> log = new ArrayDeque<>(); private final ArrayDeque<String> missed = new ArrayDeque<>(); private int missedCount;
    private Screen scr; private int W, H, con; private boolean typing, menu; private final StringBuilder in = new StringBuilder(); private int cur, scroll, histI; private final List<String> hist = new ArrayList<>();
    volatile double renderMs; private double still; private volatile List<String> tips = List.of();
    private final long[] hold = new long[6], lastPress = new long[6]; private boolean auto; private double vx, vy, vz, tYaw, tPitch; private Cam seen; private int mx = -1, my;
    private Renderer view; private long nextHand; private NonBlockingInputStream raw; private InputStream avail; private int pushed = -3;

    Game(LazyGhost p, LineReader r) { pl = p; reader = r; term = r.getTerminal(); if (term.input() instanceof NonBlockingInputStream n && File.separatorChar != '\\') raw = n;
        if (raw != null) try { Field f = raw.getClass().getDeclaredField("in"); f.setAccessible(true); avail = (InputStream) f.get(raw); } catch (ReflectiveOperationException | RuntimeException ignored) { } }

    void stopAndWait() { quit = true; if (Thread.currentThread() != null) try { done.await(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }

    void run() {
        ReentrantLock lock = null; int holds = 0;
        try { Field f = LineReaderImpl.class.getDeclaredField("lock"); f.setAccessible(true); lock = (ReentrantLock) f.get(reader); } catch (ReflectiveOperationException | ClassCastException e) { pl.getLogger().warning("Не та версия JLine, призрак не запустится: " + e); done.countDown(); return; }
        // JLine держит замок, пока работает виджет. Не отпустить его = логгер зависнет вместе с сервером.
        while (lock.isHeldByCurrentThread()) { lock.unlock(); holds++; }
        Terminal.SignalHandler i0 = term.handle(Terminal.Signal.INT, s -> quit = true), w0 = term.handle(Terminal.Signal.WINCH, s -> { Screen x = scr; if (x != null) x.invalidate(); });
        Renderer ren = null;
        try {
            pl.game = this; Thread.sleep(40);
            TerminalConsoleAppender.setReader(proxy());
            Screen.raw(term, "\033[?1049h\033[?25l\033[?7l\033[0m\033[2J");
            if (frame()) { active = true; ren = new Renderer(pl.blocks, pl.set.threads); play(ren); }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (Throwable e) { pl.getLogger().log(java.util.logging.Level.SEVERE, "Призрак упал", e); }
        finally {
            active = false; if (ren != null) ren.close();
            try { mouse(false); Screen.raw(term, "\033[0m\033[?7h\033[?25h\033[?1049l"); } catch (IOException ignored) { }
            TerminalConsoleAppender.setReader(reader); term.handle(Terminal.Signal.INT, i0); term.handle(Terminal.Signal.WINCH, w0);
            pl.game = null; for (int i = 0; i < holds; i++) lock.lock();
            synchronized (missed) { // то, что нападало в консоль, пока мы летали
                if (missedCount > missed.size()) reader.printAbove("... пропущено строк: " + (missedCount - missed.size()) + ", они есть в logs/latest.log");
                for (String s : missed) reader.printAbove(s); }
            done.countDown();
        }
        if (pl.isEnabled()) try { Bukkit.getScheduler().runTask(pl, () -> { pl.save(); pl.feed.reset(); }); } catch (RuntimeException ignored) { }
    }

    private LineReader proxy() {
        return (LineReader) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{LineReader.class}, (p, m, a) -> {
            if (m.getName().equals("printAbove")) { String s = a[0] instanceof String x ? x : ((org.jline.utils.AttributedString) a[0]).toAnsi(); addLog(s); return null; }
            try { return m.invoke(reader, a); } catch (InvocationTargetException e) { throw e.getCause(); } });
    }

    // ---------- лог ----------
    private void addLog(String s) {
        while (s.endsWith("\n") || s.endsWith("\r")) s = s.substring(0, s.length() - 1);
        synchronized (missed) { missed.add(s); missedCount++; if (missed.size() > 200) missed.poll(); }
        synchronized (log) { int fg = C_TXT; for (String l : s.split("\r?\n", -1)) fg = parse(l, fg); while (log.size() > 600) log.poll(); }
    }
    private static final int[] ANSI = {0x3a3a42, 0xe05555, 0x5ec26a, 0xe0b84a, 0x5a86e8, 0xc070d8, 0x4fc4c8, 0xd0d0d8, 0x7a7a8a, 0xff7a7a, 0x86e890, 0xffe07a, 0x88aaff, 0xe89cff, 0x86f0f4, 0xffffff};
    private int parse(String s, int fg) {
        char[] c = new char[s.length()]; int[] f = new int[s.length()]; int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char k = s.charAt(i);
            if (k == 27) { int j = i + 1; if (j < s.length() && s.charAt(j) == '[') { j++; int b = j; while (j < s.length() && (s.charAt(j) < 64 || s.charAt(j) > 126)) j++; if (j < s.length() && s.charAt(j) == 'm') fg = sgr(s.substring(b, j), fg); } i = j; continue; }
            if (k == '\t') k = ' '; if (k < 32) continue; if (Character.isLowSurrogate(k)) continue;
            c[n] = k; f[n++] = fg;
        }
        log.add(new Line(Arrays.copyOf(c, n), Arrays.copyOf(f, n))); return fg;
    }
    private static int sgr(String s, int fg) {
        String[] p = s.split(";");
        try { for (int i = 0; i < p.length; i++) { int v = p[i].isEmpty() ? 0 : Integer.parseInt(p[i]);
            if (v == 0 || v == 39) fg = C_TXT; else if (v >= 30 && v <= 37) fg = ANSI[v - 30]; else if (v >= 90 && v <= 97) fg = ANSI[v - 82];
            else if (v == 38 || v == 48) { if (i + 4 < p.length && p[i + 1].equals("2")) { if (v == 38) fg = Integer.parseInt(p[i + 2]) << 16 | Integer.parseInt(p[i + 3]) << 8 | Integer.parseInt(p[i + 4]); i += 4; } else i += 2; } }
        } catch (NumberFormatException ignored) { }
        return fg;
    }

    // ---------- ввод ----------
    /** Байты читаем сами и сами собираем UTF-8: в докере локаль часто POSIX, и русские буквы иначе бьются. */
    private int readByte(long ms) throws IOException {
        if (avail != null) { // JLine ждёт ввода кусками по 100 мс, для игры это слишком грубо
            long end = System.nanoTime() + ms * 1_000_000;
            while (avail.available() <= 0) { if (quit || System.nanoTime() >= end) return -2; try { Thread.sleep(2); } catch (InterruptedException e) { quit = true; return -2; } } }
        if (raw != null) return raw.read(Math.max(1, ms)); return term.reader().read(Math.max(1, ms));
    }
    private int readCh(long ms) throws IOException {
        if (pushed != -3) { int p = pushed; pushed = -3; return p; }
        int a = readByte(ms); if (a == -1) { quit = true; return NONE; } if (raw == null || a < 0x80) return a;
        int n = a >= 0xF0 ? 3 : a >= 0xE0 ? 2 : a >= 0xC0 ? 1 : 0, v = a & (0x3F >> n);
        for (int i = 0; i < n; i++) { int b = readByte(50); if (b < 0) return '?'; v = v << 6 | b & 0x3F; } return v > 0xFFFF ? '?' : v;
    }
    /** Одна клавиша; мышь обрабатывается по дороге. NONE, если ничего не нажали. */
    private int key(long ms) throws IOException {
        int c = readCh(ms); if (c < 0) return NONE; if (c != ESC) return c;
        int d = readCh(35); if (d < 0) return ESC;
        if (d == ESC) { pushed = ESC; return ESC; }
        if (d != '[' && d != 'O') return NONE;
        StringBuilder s = new StringBuilder(); int e;
        while (true) { e = readCh(50); if (e < 0) return NONE; if (d == '[' && s.isEmpty() && e == 'M') { int b = readCh(50) - 32, x = readCh(50) - 33, y = readCh(50) - 33; boolean up = (b & 3) == 3;
                if (mx >= 0 && !up && (b & 64) == 0) b |= 32; // JLine на винде не помечает движение: кнопка уже зажата, значит тащат
                mouse(b, x, y, up); return NONE; }
            if (e >= 64 && e <= 126) break; s.append((char) e); if (s.length() > 24) return NONE; }
        String p = s.toString(); if ((e == 'M' || e == 'm') && p.startsWith("<")) { String[] q = p.substring(1).split(";");
            try { if (q.length == 3) mouse(Integer.parseInt(q[0]), Integer.parseInt(q[1]) - 1, Integer.parseInt(q[2]) - 1, e == 'm'); } catch (NumberFormatException ignored) { } return NONE; }
        int k = switch (e) { case 'A' -> UP; case 'B' -> DOWN; case 'C' -> RIGHT; case 'D' -> LEFT; case 'H' -> HOME; case 'F' -> END;
            case '~' -> switch (p.split(";")[0]) { case "5" -> PGUP; case "6" -> PGDN; case "3" -> DEL; case "1", "7" -> HOME; case "4", "8" -> END; default -> NONE; }; default -> NONE; };
        return k <= LEFT && k >= UP && p.contains(";") ? k + BIG : k; // с Shift/Ctrl шаг крупнее
    }
    private void mouse(boolean on) throws IOException {
        if (File.separatorChar == '\\') term.trackMouse(on ? Terminal.MouseTracking.Button : Terminal.MouseTracking.Off);
        else Screen.raw(term, on ? "\033[?1002h\033[?1006h" : "\033[?1006l\033[?1002l");
    }
    private void mouse(int b, int x, int y, boolean up) {
        if ((b & 64) != 0) { int dir = (b & 1) == 0 ? 1 : -1; if (y >= H - con) scroll = Math.max(0, scroll + dir * 3); else pl.set.speed = Math.max(1, Math.min(100, (int) Math.round(pl.set.speed * (dir > 0 ? 1.25 : .8) + dir * .5))); return; }
        if (up || typing || menu) { mx = -1; return; }
        if ((b & 32) != 0 && mx >= 0) { double k = pl.set.fov * 1.3 / Math.max(20, (H - con) * 2); tYaw += (x - mx) * k; tPitch = clampP(tPitch + (y - my) * k * 2); }
        mx = x; my = y;
    }
    private static double clampP(double p) { return Math.max(-89, Math.min(89, p)); }

    // ---------- рамка ----------
    /** Стрелки растягивают рамку, Enter принимает. Переносы строк выключены, поэтому лишняя ширина просто не видна. */
    private boolean frame() throws IOException {
        mouse(false); W = pl.set.w > 0 ? pl.set.w : term.getWidth() > 20 ? term.getWidth() : 80; H = pl.set.h > 0 ? pl.set.h : term.getHeight() > 10 ? term.getHeight() : 24; con = pl.set.con > 0 ? pl.set.con : Math.max(6, H / 4);
        boolean draw = true;
        while (!quit) {
            if (draw) { limit(); drawFrame(); draw = false; }
            int k = key(100); if (k == NONE) continue;
            do { switch (k) {
                case LEFT -> W--; case RIGHT -> W++; case UP -> H--; case DOWN -> H++;
                case LEFT + BIG -> W -= 10; case RIGHT + BIG -> W += 10; case UP + BIG -> H -= 5; case DOWN + BIG -> H += 5;
                case '[', 'х' -> con--; case ']', 'ъ' -> con++;
                case '0' -> { if (term.getWidth() > 20) { W = term.getWidth(); H = term.getHeight(); } }
                case '\r', '\n' -> { limit(); pl.set.w = W; pl.set.h = H; pl.set.con = con; scr = new Screen(term, W, H); Screen.raw(term, "\033[0m\033[2J"); return true; }
                case ESC, 'q', 'й' -> { return false; } default -> { } }
                limit(); } while ((k = key(1)) != NONE); // пачку повторов съедаем разом, чтобы рамка не отставала
            draw = true;
        }
        return false;
    }
    private void limit() { W = Math.max(40, Math.min(400, W)); H = Math.max(14, Math.min(160, H)); con = Math.max(4, Math.min(H - 8, con)); }
    private void drawFrame() throws IOException {
        Screen.raw(term, "\033[0m\033[2J"); Screen s = new Screen(term, W, H); s.c256 = pl.set.color256; s.fill(0, H, C_BG); int v = H - con;
        for (int x = 0; x < W; x++) { s.put(x, 0, '═', C_ACC); s.put(x, H - 1, '═', C_ACC); s.put(x, v, '─', C_DIM); }
        for (int y = 0; y < H; y++) { s.put(0, y, '║', C_ACC); s.put(W - 1, y, '║', C_ACC); }
        s.put(0, 0, '╔', 0xffe07a); s.put(W - 1, 0, '╗', 0xffe07a); s.put(0, H - 1, '╚', 0xffe07a); s.put(W - 1, H - 1, '╝', 0xffe07a);
        String[] t = {"LazyGhost: " + W + " x " + H, "", "← →  ширина", "↑ ↓  высота", "[ ]  консолька снизу: " + con, "Enter  погнали    Esc  назад"};
        int y0 = Math.max(1, (v - t.length) / 2); for (int i = 0; i < t.length && y0 + i < v; i++) s.text((W - t[i].length()) / 2, y0 + i, t[i], i == 0 ? 0xffe07a : C_TXT, C_BG);
        String b = "Крути, пока не увидишь все 4 угла"; if (con > 3) s.text((W - b.length()) / 2, v + con / 2, b, C_DIM, C_BG);
        s.flush();
    }

    // ---------- игра ----------
    private void play(Renderer ren) throws IOException, InterruptedException {
        view = ren; mouse(true); long last = System.nanoTime(), statAt = last, statB = 0; int frames = 0; String stat = ""; Renderer.Scene sc = new Renderer.Scene();
        while (!quit) {
            long now = System.nanoTime(); double dt = Math.min(.25, (now - last) / 1e9); last = now;
            Cam c = pl.cam; if (c != seen) { seen = c; tYaw = c.yaw; tPitch = c.pitch; vx = vy = vz = 0; }
            fly(c, dt);
            sc.x = c.x; sc.y = c.y; sc.z = c.z; sc.yaw = c.yaw; sc.pitch = c.pitch; sc.fov = pl.set.fov; sc.view = pl.set.view; sc.night = pl.set.night;
            sc.sel = canReach(ren) && !menu; sc.selX = ren.aimX; sc.selY = ren.aimY; sc.selZ = ren.aimZ;
            WorldFeed f = pl.feed; sc.chunks = f.chunks; sc.ents = f.ents; sc.entLerp = (System.nanoTime() - f.entsAt) / 1e8; sc.day = f.day; sc.dayAngle = f.dayAngle; sc.hasSky = f.hasSky; sc.fogColor = f.fog;
            int vh = H - con; long r0 = System.nanoTime(); ren.render(sc, W, vh * 2); renderMs = renderMs * .9 + (System.nanoTime() - r0) / 1e7;
            boolean moving = vx != 0 || vy != 0 || vz != 0 || Math.abs(tYaw - c.yaw) + Math.abs(tPitch - c.pitch) > .3; still = moving ? 0 : still + dt; draw(ren, sc, vh, stat); scr.c256 = pl.set.color256; scr.slack = still > .4 ? 0 : pl.set.slack; scr.flush(); frames++;
            now = System.nanoTime(); if (now - statAt > 1_000_000_000L) { double s = (now - statAt) / 1e9; stat = Math.round(frames / s) + " фпс " + Math.round((scr.sent - statB) / 1024.0 / s) + " КБ/с"; statAt = now; statB = scr.sent; frames = 0; }
            long until = last + 1_000_000_000L / pl.set.fps;
            do { int k = key(Math.max(1, (until - System.nanoTime()) / 1_000_000)); if (k != NONE) press(k); } while (System.nanoTime() < until && !quit);
        }
    }
    private boolean canReach(Renderer r) { return r.aimEnt == null && r.aimState > 0 && r.aimT <= pl.set.reach; }
    /** Q ломает, E нажимает или ставит, Shift+E только ставит. Зажатая кнопка повторяет в темпе обычного майна. */
    private void hand(int what) {
        long n = System.nanoTime(); Renderer r = view; if (r == null || n < nextHand || !canReach(r) || !pl.isEnabled()) return; nextHand = n + 180_000_000L;
        Cam c = pl.cam; double y = Math.toRadians(c.yaw), p = Math.toRadians(c.pitch), t = r.aimT - .001;
        Hands.Aim a = new Hands.Aim(c.world, r.aimX, r.aimY, r.aimZ, r.aimFace, r.aimState, c.x - Math.sin(y) * Math.cos(p) * t, c.y - Math.sin(p) * t, c.z + Math.cos(y) * Math.cos(p) * t, (float) c.yaw, (float) c.pitch);
        Bukkit.getScheduler().runTask(pl, () -> pl.hands.use(a, what));
    }
    /** V: взять в руку блок из-под прицела. */
    private void pick() {
        Renderer r = view; if (r == null || !canReach(r)) return;
        String id = BuiltInRegistries.BLOCK.getKey(Block.stateById(r.aimState).getBlock()).toString(); Bukkit.getScheduler().runTask(pl, () -> pl.hands.take(id));
    }
    private void fly(Cam c, double dt) {
        long now = System.nanoTime(); boolean[] on = new boolean[6]; for (int i = 0; i < 6; i++) on[i] = hold[i] > now;
        double k = 1 - Math.exp(-dt * 16), y = Math.toRadians(c.yaw); c.yaw += (tYaw - c.yaw) * k; c.pitch += (tPitch - c.pitch) * k;
        double f = (on[0] || auto ? 1 : 0) - (on[1] ? 1 : 0), r = (on[3] ? 1 : 0) - (on[2] ? 1 : 0), u = (on[4] ? 1 : 0) - (on[5] ? 1 : 0), sp = pl.set.speed, e = 1 - Math.exp(-dt * 7);
        vx += ((-Math.sin(y) * f - Math.cos(y) * r) * sp - vx) * e; vz += ((Math.cos(y) * f - Math.sin(y) * r) * sp - vz) * e; vy += (u * sp * .8 - vy) * e;
        if (Math.abs(vx) + Math.abs(vy) + Math.abs(vz) < .02) vx = vy = vz = 0;
        c.x = Math.max(-2.9e7, Math.min(2.9e7, c.x + vx * dt)); c.z = Math.max(-2.9e7, Math.min(2.9e7, c.z + vz * dt)); c.y = Math.max(-200, Math.min(1000, c.y + vy * dt));
    }
    /** Терминал не сообщает об отпускании, только шлёт повторы: держим кнопку нажатой, пока они идут. */
    private void hold(int i) { long n = System.nanoTime(); hold[i] = n + (n - lastPress[i] < 700_000_000L ? 140_000_000L : 220_000_000L); lastPress[i] = n; if (i <= 1) auto = false; }

    private void press(int k) {
        if (typing) { type(k); return; }
        if (menu) { switch (k) { case 'q', 'Q', 'й', 'Й' -> quit = true; case 'r', 'R', 'к', 'К' -> reframe(); case ESC, '\r', '\n', 'h', 'р' -> menu = false; default -> { } } return; }
        switch (k) {
            case 'w', 'W', 'ц', 'Ц' -> hold(0); case 's', 'S', 'ы', 'Ы' -> hold(1); case 'a', 'A', 'ф', 'Ф' -> hold(2); case 'd', 'D', 'в', 'В' -> hold(3);
            case ' ' -> hold(4); case 'c', 'C', 'с', 'С', 'z', 'я' -> hold(5); case 'f', 'F', 'а', 'А' -> auto = !auto;
            case LEFT -> tYaw -= 6; case RIGHT -> tYaw += 6; case UP -> tPitch = clampP(tPitch - 5); case DOWN -> tPitch = clampP(tPitch + 5);
            case LEFT + BIG -> tYaw -= 30; case RIGHT + BIG -> tYaw += 30; case UP + BIG -> tPitch = clampP(tPitch - 20); case DOWN + BIG -> tPitch = clampP(tPitch + 20);
            case '+', '=' -> pl.set.speed = Math.min(100, pl.set.speed + 2); case '-' -> pl.set.speed = Math.max(1, pl.set.speed - 2);
            case 'q', 'Q', 'й', 'Й' -> hand(Hands.BREAK); case 'e', 'у' -> hand(Hands.USE); case 'E', 'У' -> hand(Hands.PLACE); case 'v', 'V', 'м', 'М' -> pick();
            case 'n', 'N', 'т' -> pl.set.night = !pl.set.night; case 'r', 'R', 'к', 'К' -> reframe();
            case 't', 'T', 'е', 'Е', '/', '.', '\r', '\n' -> { typing = true; histI = hist.size(); in.setLength(0); cur = 0; tips = List.of(); }
            case PGUP -> scroll += con - 3; case PGDN -> scroll = Math.max(0, scroll - con + 3);
            case ESC, 'h', 'H', 'р', 'Р' -> menu = true; default -> { } }
    }
    private void reframe() { menu = false; try { boolean ok = frame(); if (!ok && !quit) { W = pl.set.w; H = pl.set.h; con = pl.set.con; scr = new Screen(term, W, H); Screen.raw(term, "\033[0m\033[2J"); } mouse(true); } catch (IOException e) { quit = true; } }

    private void type(int k) {
        if (k != '\t') tips = List.of();
        switch (k) {
            case ESC -> typing = false;
            case '\r', '\n' -> { String s = in.toString().trim(); if (s.startsWith("/")) s = s.substring(1); in.setLength(0); cur = 0; scroll = 0; typing = false; if (!s.isEmpty()) { hist.remove(s); hist.add(s); command(s); } }
            case 127, 8 -> { if (cur > 0) in.deleteCharAt(--cur); } case DEL -> { if (cur < in.length()) in.deleteCharAt(cur); }
            case LEFT -> cur = Math.max(0, cur - 1); case RIGHT -> cur = Math.min(in.length(), cur + 1); case HOME, 1 -> cur = 0; case END, 5 -> cur = in.length(); case 21 -> { in.setLength(0); cur = 0; }
            case UP -> { if (histI > 0) recall(--histI); } case DOWN -> { if (histI < hist.size()) recall(++histI); }
            case PGUP -> scroll += con - 3; case PGDN -> scroll = Math.max(0, scroll - con + 3); case '\t' -> complete();
            default -> { if (k >= 32 && k < 1000 || k >= 0x400 && k < 0x530) { if (in.length() < 2000) in.insert(cur++, (char) k); } } }
    }
    private void recall(int i) { in.setLength(0); if (i < hist.size()) in.append(hist.get(i)); cur = in.length(); }
    private void command(String s) {
        addLog("\033[95m> " + s + "\033[0m"); if (!pl.isEnabled()) return;
        Bukkit.getScheduler().runTask(pl, () -> { try { if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), s)) pl.getLogger().info("Не знаю такую команду: " + s); } catch (Exception e) { pl.getLogger().log(java.util.logging.Level.WARNING, "Команда упала", e); } });
    }
    private void complete() {
        String full = in.substring(0, cur), s = full.startsWith("/") ? full.substring(1) : full; if (!pl.isEnabled()) return;
        try {
            List<String> l = Bukkit.getScheduler().callSyncMethod(pl, () -> Bukkit.getCommandMap().tabComplete(Bukkit.getConsoleSender(), s)).get(1, TimeUnit.SECONDS); if (l == null || l.isEmpty()) return;
            l = l.stream().map(x -> x.startsWith("/") ? x.substring(1) : x).distinct().toList();
            String p = l.get(0); for (String x : l) { int i = 0; while (i < Math.min(p.length(), x.length()) && p.charAt(i) == x.charAt(i)) i++; p = p.substring(0, i); }
            int a = full.lastIndexOf(' ') + 1; if (a == 0 && full.startsWith("/")) a = 1; if (l.size() == 1) p += " ";
            if (p.length() >= cur - a) { in.replace(a, cur, p); cur = a + p.length(); } tips = l.size() > 1 ? l : List.of();
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); quit = true; } catch (Exception ignored) { }
    }

    /** Вблизи пишем текст табличек буквами поверх доски: пикселями его не прочитать. */
    private void signs(Renderer r, int vh) {
        for (Renderer.Sign q : r.signsNear(SIGN_RADIUS)) {
            boolean front = r.seesFront(q); String[] l = front ? q.front() : q.back(); int c = front ? q.frontColor() : q.backColor(); if (l.length == 0) continue;
            double[] p = r.project(q.x(), q.y(), q.z()); if (p == null) continue; int x = (int) p[0], y = (int) p[1];
            if (x < 0 || y < 0 || x >= W || y >= vh * 2 || r.depth[y * W + x] < p[2] - .6) continue;
            if ((c >> 16 & 255) * 3 + (c >> 8 & 255) * 6 + (c & 255) < 1100) c = 0xffffff; // чёрный по тёмному не видно
            int w = 0; for (String s : l) w = Math.max(w, Math.min(48, s.length()));
            for (int i = 0; i < l.length; i++) { String s = l[i].length() > 48 ? l[i].substring(0, 48) : l[i]; int yy = (int) Math.round(p[1] / 2 - l.length / 2.0) + i, x0 = x - w / 2; if (yy < 0 || yy >= vh) continue;
                int pad = (w - s.length()) / 2;
                for (int k = -1; k <= w; k++) { if (x0 + k < 0 || x0 + k >= W) continue; int j = yy * W + x0 + k, t = k - pad;
                    scr.put(x0 + k, yy, t >= 0 && t < s.length() ? s.charAt(t) : ' ', c, Renderer.mul(Renderer.mix(scr.fg[j], scr.bg[j], .5f), .35f)); } }
        }
    }
    private void draw(Renderer r, Renderer.Scene sc, int vh, String stat) {
        for (int y = 0; y < vh; y++) for (int x = 0; x < W; x++) { int i = y * W + x; scr.ch[i] = '▀'; scr.fg[i] = r.px[y * 2 * W + x]; scr.bg[i] = r.px[(y * 2 + 1) * W + x]; }
        signs(r, vh);
        for (Renderer.Ent e : sc.ents) { if (e.label == null) continue; double[] p = r.entPos(e, sc.entLerp), q = r.project(p[0], p[1] + e.h + .35, p[2]); if (q == null || q[2] > sc.view * 16) continue;
            int x = (int) q[0], y = (int) q[1]; if (x < 0 || y < 0 || x >= W || y >= vh * 2 || r.depth[y * W + x] < q[2] - .6) continue; String n = e.label.length() > 32 ? e.label.substring(0, 32) : e.label;
            for (int i = 0, x0 = x - n.length() / 2; i < n.length(); i++) if (x0 + i >= 0 && x0 + i < W) { int j = y / 2 * W + x0 + i; scr.put(x0 + i, y / 2, n.charAt(i), e.player ? 0xffffff : 0xffe07a, Renderer.mul(Renderer.mix(scr.fg[j], scr.bg[j], .5f), .4f)); } }
        int cx = W / 2, cy = vh / 2, m = Renderer.mix(scr.fg[cy * W + cx], scr.bg[cy * W + cx], .5f); scr.put(cx, cy, '+', ((m >> 16 & 255) + (m >> 8 & 255) * 2 + (m & 255)) > 520 ? 0 : 0xffffff, m);

        scr.fill(vh, vh + 1, C_BAR); Cam c = pl.cam; String aim = r.aimEnt != null ? r.aimEnt : r.aimState >= 0 ? BuiltInRegistries.BLOCK.getKey(Block.stateById(r.aimState).getBlock()).getPath() : "небо";
        int e = scr.text(1, vh, String.format(Locale.ROOT, "%.0f %.0f %.0f", c.x, c.y, c.z), 0xffe07a, C_BAR);
        e = scr.text(e + 2, vh, "◎ " + aim, C_ACC, C_BAR); e = scr.text(e + 2, vh, pl.feed.time + "  онлайн " + pl.feed.online + "  скор " + pl.set.speed + (auto ? " АВТО" : "") + (pl.hands.id.isEmpty() ? "" : "  ■ " + pl.hands.id), C_TXT, C_BAR);
        String right = stat + "  Esc меню"; if (e + right.length() + 2 < W) scr.text(W - right.length() - 1, vh, right, C_DIM, C_BAR);

        scr.fill(vh + 1, H - 1, C_BG); int rows = H - vh - 2; List<Line> l = new ArrayList<>(); int[] from = new int[rows + 1];
        synchronized (log) { int need = rows + scroll, got = 0; Iterator<Line> it = log.descendingIterator(); List<int[]> seg = new ArrayList<>(); List<Line> src = new ArrayList<>();
            while (it.hasNext() && got < need) { Line x = it.next(); int parts = Math.max(1, (x.ch.length + W - 1) / W); for (int i = parts - 1; i >= 0; i--) { seg.add(new int[]{i * W}); src.add(x); got++; } }
            scroll = Math.max(0, Math.min(scroll, got - rows));
            for (int i = 0; i < rows && i + scroll < got; i++) { Line x = src.get(i + scroll); int a = seg.get(i + scroll)[0]; for (int j = 0; j < W && a + j < x.ch.length; j++) scr.put(j, H - 2 - i, x.ch[a + j], x.fg[a + j], C_BG); } }
        if (!tips.isEmpty()) { String t = String.join("  ", tips); if (t.length() > W - 2) t = t.substring(0, W - 5) + "..."; scr.fill(H - 2, H - 1, C_BAR); scr.text(1, H - 2, t, C_ACC, C_BAR); }
        scr.fill(H - 1, H, C_IN);
        if (typing) { scr.text(0, H - 1, "> ", C_ACC, C_IN); int vis = W - 3, a = Math.max(0, cur - vis); for (int i = 0; i < vis && a + i <= in.length(); i++) { char k = a + i < in.length() ? in.charAt(a + i) : ' '; boolean here = a + i == cur; scr.put(2 + i, H - 1, k == ' ' && here ? '█' : k, here && k != ' ' ? 0 : 0xffffff, here && k != ' ' ? 0xffffff : C_IN); } }
        else scr.text(0, H - 1, scroll > 0 ? "> листаешь лог, PgDn вниз" : "> T или / чтобы написать команду", C_DIM, C_IN);

        if (menu) { String[] t = {"ПРИЗРАК В КОНСОЛИ", "", "WASD       лететь", "Пробел / C вверх / вниз", "Стрелки    вертеть головой", "Мышь       тащи с зажатой кнопкой", "Колесо +-  скорость", "F          лететь само", "Q          сломать", "E          нажать / поставить", "Shift+E    только поставить", "V          взять блок под прицелом", "N          ночное зрение", "T или /    команда серверу", "PgUp PgDn  листать лог", "R          рамка экрана", "", "Esc назад        Q выйти"};
            int w = 38, x0 = (W - w) / 2, y0 = Math.max(0, (vh - t.length) / 2); for (int i = 0; i < t.length && y0 + i < vh; i++) { for (int x = 0; x < w; x++) scr.put(x0 + x, y0 + i, ' ', 0, C_BAR); scr.text(x0 + 2, y0 + i, t[i], i == 0 ? 0xffe07a : C_TXT, C_BAR); } }
    }
}
