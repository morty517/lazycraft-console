package morty.lazyghost;

import java.util.*;
import java.util.concurrent.*;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import org.bukkit.*;
import org.bukkit.craftbukkit.CraftChunk;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.*;

/** Снимает мир для рендера. Тик работает в основном потоке и делает понемногу, распаковка идёт отдельно. */
final class WorldFeed {
    private static final int NEAR = 5, FAR = 4, LOADS = 8;
    private final LazyGhost pl; private final Mobs mobs;
    private final ExecutorService unpack = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "LazyGhost-chunks"); t.setDaemon(true); return t; });
    volatile Map<Long, Renderer.ChunkData> chunks = new ConcurrentHashMap<>();
    volatile List<Renderer.Ent> ents = List.of(); volatile long entsAt;
    volatile double dayAngle; volatile float day = 1; volatile boolean hasSky = true; volatile int fog = 0x301010; volatile int online; volatile String time = "";
    private final Set<Long> pending = new HashSet<>(), missing = new HashSet<>();
    private Map<Integer, Renderer.Ent> last = new HashMap<>();
    private World world; private int offView = -1, nearI, farI, ticks; private int[][] off = {};
    long spentNs, spentTicks;

    WorldFeed(LazyGhost p, Mobs m) { pl = p; mobs = m; }
    void close() { unpack.shutdownNow(); }
    void reset() { world = null; }

    void tick(Game.Cam cam, int view) {
        long t0 = System.nanoTime(); World w = cam.world;
        if (w != world) { world = w; chunks = new ConcurrentHashMap<>(); pending.clear(); missing.clear(); last.clear(); ents = List.of(); }
        if (view != offView) { offView = view; List<int[]> l = new ArrayList<>();
            for (int x = -view; x <= view; x++) for (int z = -view; z <= view; z++) l.add(new int[]{x, z});
            l.sort(Comparator.comparingInt(a -> a[0] * a[0] + a[1] * a[1])); off = l.toArray(new int[0][]); }
        int cx = (int) Math.floor(cam.x) >> 4, cz = (int) Math.floor(cam.z) >> 4, nearN = Math.min(25, off.length);
        for (int i = 0; i < NEAR; i++) refresh(cx, cz, off[nearI++ % nearN]);
        if (off.length > nearN) for (int i = 0; i < FAR; i++) refresh(cx, cz, off[nearN + farI++ % (off.length - nearN)]);
        int started = 0;
        for (int[] o : off) {
            if (pending.size() >= LOADS || started >= 4) break;
            int x = cx + o[0], z = cz + o[1]; long k = Renderer.key(x, z);
            if (chunks.containsKey(k) || missing.contains(k) || !pending.add(k)) continue;
            started++;
            if (w.isChunkLoaded(x, z)) { snap(w.getChunkAt(x, z)); pending.remove(k); }
            else if (!pl.set.loadChunks) pending.remove(k);
            else w.getChunkAtAsync(x, z, false).whenComplete((c, e) -> { // false: новые чанки призрак не генерит
                if (world != w) return; pending.remove(k);
                if (c != null) snap(c); else missing.add(k); });
        }
        if (++ticks % 40 == 0) { missing.clear(); int lim = view + 3;
            chunks.values().removeIf(c -> Math.abs(c.cx - cx) > lim || Math.abs(c.cz - cz) > lim); }
        if (ticks % 2 == 0) entities(cam, view);
        ServerLevel lvl = ((CraftWorld) w).getHandle(); hasSky = lvl.dimensionType().hasSkyLight();
        double f = w.getTime() / 24000.0 - .25; f -= Math.floor(f); double a = (f * 2 + .5 - Math.cos(f * Math.PI) / 2) / 3 * Math.PI * 2;
        dayAngle = a; day = (float) Math.max(0, Math.min(1, Math.cos(a) * 2 + .5)) * (w.hasStorm() ? .75f : 1);
        fog = w.getEnvironment() == World.Environment.THE_END ? 0x18121f : 0x3a1512;
        online = Bukkit.getOnlinePlayers().size(); long m = (w.getTime() + 6000) % 24000; time = String.format("%02d:%02d", m / 1000, m % 1000 * 60 / 1000);
        spentNs += System.nanoTime() - t0; spentTicks++;
    }

    /** Блок только что поменяли: показать сразу, не дожидаясь очереди. */
    void touch(World w, int x, int z) { if (w == world && w.isChunkLoaded(x, z)) snap(w.getChunkAt(x, z)); }

    private void refresh(int cx, int cz, int[] o) {
        int x = cx + o[0], z = cz + o[1];
        if (chunks.containsKey(Renderer.key(x, z)) && world.isChunkLoaded(x, z)) snap(world.getChunkAt(x, z));
    }

    @SuppressWarnings("unchecked")
    private void snap(Chunk c) {
        if (!(((CraftChunk) c).getHandle(ChunkStatus.FULL) instanceof LevelChunk lc)) return;
        ServerLevel lvl = ((CraftWorld) c.getWorld()).getHandle(); LevelChunkSection[] ss = lc.getSections(); int n = ss.length, top = -1;
        PalettedContainer<BlockState>[] copy = new PalettedContainer[n];
        for (int i = 0; i < n; i++) if (!ss[i].hasOnlyAir()) { copy[i] = ss[i].getStates().copy(); top = i; }
        Renderer.ChunkData d = new Renderer.ChunkData(c.getX(), c.getZ(), lvl.getMinSectionY(), n);
        LayerLightEventListener bl = lvl.getLightEngine().getLayerListener(LightLayer.BLOCK), sl = lvl.getLightEngine().getLayerListener(LightLayer.SKY);
        for (int i = 0; i <= Math.min(n - 1, top + 1); i++) { SectionPos p = SectionPos.of(d.cx, d.minSec + i, d.cz);
            DataLayer b = bl.getDataLayerData(p), s = sl.getDataLayerData(p);
            if (b != null) d.block[i] = b.getData().clone(); if (s != null) d.sky[i] = s.getData().clone(); }
        d.signs = signs(lc);
        Map<Long, Renderer.ChunkData> to = chunks;
        unpack.execute(() -> {
            for (int i = 0; i < n; i++) if (copy[i] != null) { char[] a = new char[4096]; for (int j = 0; j < 4096; j++) a[j] = (char) Block.getId(copy[i].get(j)); d.ids[i] = a; }
            to.put(Renderer.key(d.cx, d.cz), d); });
    }

    private static List<Renderer.Sign> signs(LevelChunk c) {
        List<Renderer.Sign> l = null;
        for (BlockEntity e : c.getBlockEntities().values()) {
            if (!(e instanceof SignBlockEntity s) || !(s.getBlockState().getBlock() instanceof SignBlock b)) continue;
            String[] f = lines(s.getFrontText()), k = lines(s.getBackText()); if (f.length == 0 && k.length == 0) continue;
            BlockState st = s.getBlockState(); double yaw = Math.toRadians(b.getYRotationDegrees(st)); var p = s.getBlockPos(); var m = b.getSignHitboxCenterPosition(st);
            // хитбокс у табличек на ножке и подвесных не совпадает с самой доской
            double y = b instanceof StandingSignBlock ? .83 : b instanceof CeilingHangingSignBlock || b instanceof WallHangingSignBlock ? .31 : m.y;
            if (l == null) l = new ArrayList<>();
            l.add(new Renderer.Sign(p.getX() + m.x, p.getY() + y, p.getZ() + m.z, -Math.sin(yaw), Math.cos(yaw), f, k, s.getFrontText().getColor().getTextColor() & 0xffffff, s.getBackText().getColor().getTextColor() & 0xffffff));
        }
        return l == null ? List.of() : l;
    }
    /** Пустые строки сверху и снизу выкидываем, внутри оставляем. */
    private static String[] lines(SignText t) {
        var m = t.getMessages(false); int a = 0, b = m.length; String[] o = new String[b];
        for (int i = 0; i < b; i++) o[i] = m[i].getString().strip();
        while (a < b && o[a].isEmpty()) a++; while (b > a && o[b - 1].isEmpty()) b--; return Arrays.copyOfRange(o, a, b);
    }

    /** Поворот тела игрока считает сам клиент, у сервера он неточный. Повторяем клиентские правила (зовётся раз в 2 тика). */
    private static float playerBody(float body, float head, double dx, double dz) {
        float to = body; dx /= 2; dz /= 2;
        if (dx * dx + dz * dz > .0025) { float mv = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90; to = Math.abs(Renderer.wrap(head - mv)) > 95 ? mv - 180 : mv; }
        for (int i = 0; i < 2; i++) { body += Renderer.wrap(to - body) * .3f; float d = Renderer.wrap(head - body); if (Math.abs(d) > 50) body += d - Math.signum(d) * 50; }
        return body;
    }

    private void entities(Game.Cam cam, int view) {
        double r = Math.min(view * 16, 96); Map<Integer, Renderer.Ent> now = new HashMap<>();
        for (Entity e : world.getNearbyEntities(new Location(world, cam.x, cam.y, cam.z), r, r, r)) {
            if (e instanceof Display || e instanceof Interaction || e instanceof Marker || e instanceof AreaEffectCloud || e == pl.body) continue;
            if (e instanceof LivingEntity le && !(e instanceof Player) && le.isInvisible()) continue;
            Renderer.Ent t = new Renderer.Ent(); t.id = e.getEntityId(); t.type = e.getType().getKey().getKey(); t.player = e instanceof Player;
            Location l = e.getLocation(); t.x = l.getX(); t.y = l.getY(); t.z = l.getZ(); t.w = (float) e.getWidth(); t.h = (float) e.getHeight();
            t.label = t.player ? e.getName() : e.customName() != null ? net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(e.customName()) : null;
            t.boxes = mobs.model(t.type, t.player ? t.label : null, t.w, t.h);
            Renderer.Ent p = last.get(t.id); boolean jump = p == null || Math.abs(p.x - t.x) + Math.abs(p.y - t.y) + Math.abs(p.z - t.z) > 8;
            t.px = jump ? t.x : p.x; t.py = jump ? t.y : p.y; t.pz = jump ? t.z : p.z; 
            t.pitch = l.getPitch(); t.head = t.yaw = l.getYaw();
            if (e instanceof LivingEntity le) { t.head = ((org.bukkit.craftbukkit.entity.CraftLivingEntity) le).getHandle().getYHeadRot(); t.yaw = le.getBodyYaw(); }
            if (t.player) t.yaw = playerBody(p == null || jump ? t.head : p.yaw, t.head, t.x - t.px, t.z - t.pz);
            t.pyaw = p == null ? t.yaw : p.yaw; t.phead = p == null ? t.head : p.head; t.ppitch = p == null ? t.pitch : p.pitch; now.put(t.id, t);
        }
        last = now; ents = List.copyOf(now.values()); entsAt = System.nanoTime();
    }
}
