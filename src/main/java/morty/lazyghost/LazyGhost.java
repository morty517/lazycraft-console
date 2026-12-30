package morty.lazyghost;

import java.util.*;
import net.minecrell.terminalconsole.TerminalConsoleAppender;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.EulerAngle;
import org.jline.reader.*;

public final class LazyGhost extends JavaPlugin {
    /** Настройки из /play set. */
    static final class Settings {
        volatile boolean hasBody, night, loadChunks = true, color256; volatile String name = "CONSOLE";
        volatile int reach = 8, slack = 36, fov = 70, fps = 12, view = 6, speed = 12, threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
        volatile int w, h, con;
    }
    final Settings set = new Settings();
    private ItemStack held; Blocks blocks; Mobs mobs; WorldFeed feed; volatile Game game; ArmorStand body;
    Game.Cam cam;
    final Hands hands = new Hands(this);
    private LineReader hooked; private Widget original;

    @Override public void onEnable() {
        try { blocks = new Blocks(getResource("blocks.bin.gz")); mobs = new Mobs(getResource("mobs.txt")); }
        catch (Exception e) { throw new IllegalStateException("Не прочиталась табличка блоков", e); }
        if (!blocks.exact) getLogger().warning("Версия майна не 1.21.8: блоки будут простыми цветными кубиками.");
        Bukkit.getCommandMap().register("lazyghost", play);
        load(); feed = new WorldFeed(this, mobs);
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 1, 1);
        getLogger().info("Призрак готов. Напиши play в консоли сервера.");
    }

    @Override public void onDisable() {
        play.unregister(Bukkit.getCommandMap()); Bukkit.getCommandMap().getKnownCommands().values().removeIf(c -> c == play);
        Game g = game; if (g != null) g.stopAndWait();
        if (hooked != null && original != null) hooked.getWidgets().put(LineReader.ACCEPT_LINE, original);
        dropBody(); if (feed != null) { feed.close(); save(); }
    }

    /** Консоль появляется позже плагинов, поэтому ловим её в тике и подменяем обработчик Enter. */
    private void hook() {
        LineReader r = TerminalConsoleAppender.getReader();
        if (r == null || r == hooked || java.lang.reflect.Proxy.isProxyClass(r.getClass())) return;
        Widget old = r.getWidgets().get(LineReader.ACCEPT_LINE); if (old == null) return;
        hooked = r; original = old;
        r.getWidgets().put(LineReader.ACCEPT_LINE, () -> {
            String s = r.getBuffer().toString().trim();
            if (!s.equals("play") && !s.equals("/play")) return old.apply();
            r.getHistory().add(s); r.getBuffer().clear();
            new Game(this, r).run(); return true;
        });
    }

    private void tick() {
        if (hooked == null) hook();
        Game g = game;
        if (g == null || !g.active) { if (body != null) dropBody(); return; }
        if (Bukkit.getWorld(cam.world.getUID()) == null) cam = Game.Cam.at(Bukkit.getWorlds().get(0).getSpawnLocation().add(0, 12, 0));
        feed.tick(cam, set.view); moveBody();
    }

    private void moveBody() {
        Location l = cam.loc();
        if (!set.hasBody || !l.isChunkLoaded()) { dropBody(); return; }
        l.setY(l.getY() - 1.62); l.setPitch(0);
        if (body == null || !body.isValid() || body.getWorld() != l.getWorld()) {
            dropBody();
            body = l.getWorld().spawn(l, ArmorStand.class, a -> {
                a.setPersistent(false); a.setInvulnerable(true); a.setGravity(false); a.setBasePlate(false); a.setArms(true); a.setCustomNameVisible(true);
                for (var s : org.bukkit.inventory.EquipmentSlot.values()) try { a.addDisabledSlots(s); } catch (IllegalArgumentException ignored) { }
                a.getEquipment().setHelmet(new ItemStack(Material.OBSERVER)); });
        }
        body.customName(net.kyori.adventure.text.Component.text(set.name)); body.setHeadPose(new EulerAngle(Math.toRadians(cam.pitch), 0, 0)); body.teleport(l);
        ItemStack it = hands.icon(); if (!Objects.equals(it, held) || body.getEquipment().getItemInMainHand().isEmpty() != (it == null)) { held = it; body.getEquipment().setItemInMainHand(it); }
        body.setRightArmPose(new EulerAngle(Math.toRadians(hands.swing > 0 ? -95 : it != null ? -35 : -10), 0, 0)); if (hands.swing > 0) hands.swing--;
    }
    private void dropBody() { if (body != null) { body.remove(); body = null; } }

    /** Команда только для консоли и RCON. Для игроков, даже операторов, её как будто нет: сервер отвечает "неизвестная команда". */
    private final class Play extends Command {
        Play() { super("play", "Призрак в консоли и его настройки", "play | play set <ключ> <значение> | play tp <ник|x y z [мир]> | play block <блок> | play info", List.of()); }
        @Override public boolean testPermissionSilent(CommandSender s) { return s instanceof ConsoleCommandSender || s instanceof RemoteConsoleCommandSender; }
        @Override public boolean testPermission(CommandSender s) { return testPermissionSilent(s); }
        @Override public boolean execute(CommandSender s, String l, String[] a) { if (testPermissionSilent(s) && !command(s, a)) s.sendMessage(getUsage()); return true; }
        @Override public List<String> tabComplete(CommandSender s, String l, String[] a) { return testPermissionSilent(s) ? complete(a) : List.of(); }
    }
    private final Play play = new Play();

    private boolean command(CommandSender s, String[] a) {
        if (a.length == 0) {
            s.sendMessage(game != null ? "Ты уже в игре. Выход: Esc, потом Q."
                : "Сюда не пробиться: эта консоль отдаёт команды целой строкой. В MCSM включи инстансу эмуляцию терминала и перезапусти сервер.");
            return true;
        }
        try {
            if (a[0].equals("set") && a.length >= 3) { String v = String.join(" ", Arrays.copyOfRange(a, 2, a.length)); s.sendMessage(change(a[1], v)); save(); return true; }
            if (a[0].equals("set")) { s.sendMessage(describe()); return true; }
            if (a[0].equals("block")) {
                if (a.length > 1) { hands.take(String.join("", Arrays.copyOfRange(a, 1, a.length))); save(); }
                s.sendMessage(hands.id.isEmpty() ? "Рука пустая." : "В руке: " + hands.id); return true; }
            if (a[0].equals("info")) { Game g = game; s.sendMessage(String.format(Locale.ROOT, "Кадр: %.1f мс. Основной поток: %.3f мс на тик. Чанков: %d, мобов рядом: %d", g == null ? 0 : g.renderMs, feed.spentTicks == 0 ? 0 : feed.spentNs / 1e6 / feed.spentTicks, feed.chunks.size(), feed.ents.size())); feed.spentNs = feed.spentTicks = 0; return true; }
            if (a[0].equals("tp") && a.length >= 2) { s.sendMessage(teleport(a)); return true; }
        } catch (IllegalArgumentException e) { s.sendMessage(e instanceof NumberFormatException ? "Тут нужно число." : e.getMessage()); return true; }
        return false;
    }

    private static final List<String> KEYS = List.of("hasBody", "name", "fov", "fps", "view", "speed", "reach", "nightVision", "loadChunks", "colors", "slack", "threads");
    private static final List<String> BLOCKS = Arrays.stream(Material.values()).filter(m -> !m.isLegacy() && m.isBlock()).map(m -> m.getKey().getKey()).sorted().toList();
    private String describe() {
        return "hasBody=" + set.hasBody + " name=" + set.name + " fov=" + set.fov + " fps=" + set.fps + " view=" + set.view + " speed=" + set.speed
            + " nightVision=" + set.night + " loadChunks=" + set.loadChunks + " colors=" + (set.color256 ? "256" : "full") + " reach=" + set.reach + " slack=" + set.slack + " threads=" + set.threads;
    }
    private static boolean bool(String v) {
        return switch (v.toLowerCase(Locale.ROOT)) { case "true", "on", "1", "да" -> true; case "false", "off", "0", "нет" -> false;
            default -> throw new IllegalArgumentException("Тут нужно true или false."); };
    }
    private static int num(String v, int lo, int hi) {
        int n = Integer.parseInt(v); if (n < lo || n > hi) throw new IllegalArgumentException("Можно от " + lo + " до " + hi + "."); return n;
    }
    private String change(String k, String v) {
        switch (k.toLowerCase(Locale.ROOT)) {
            case "hasbody" -> set.hasBody = bool(v);
            case "name" -> { if (v.length() > 32) throw new IllegalArgumentException("Имя до 32 символов."); set.name = v; }
            case "fov" -> set.fov = num(v, 30, 110);
            case "fps" -> set.fps = num(v, 1, 30);
            case "view" -> set.view = num(v, 2, 16);
            case "speed" -> set.speed = num(v, 1, 100);
            case "nightvision" -> set.night = bool(v);
            case "loadchunks" -> set.loadChunks = bool(v);
            case "colors" -> { if (!v.equals("256") && !v.equals("full")) throw new IllegalArgumentException("Можно full или 256."); set.color256 = v.equals("256"); }
            case "reach" -> set.reach = num(v, 1, 128);
            case "slack" -> set.slack = num(v, 0, 120);
            case "threads" -> { set.threads = num(v, 1, 16); return "threads = " + v + " (со следующего захода)"; }
            default -> throw new IllegalArgumentException("Нет такой настройки. Есть: " + String.join(", ", KEYS));
        }
        return k + " = " + v;
    }
    private String teleport(String[] a) {
        Location l;
        if (a.length == 2) { Player p = Bukkit.getPlayer(a[1]); if (p == null) throw new IllegalArgumentException("Нет такого игрока онлайн."); l = p.getEyeLocation(); }
        else if (a.length >= 4) {
            World w = a.length > 4 ? Bukkit.getWorld(a[4]) : cam.world; if (w == null) throw new IllegalArgumentException("Нет такого мира.");
            double x = Double.parseDouble(a[1]), y = Double.parseDouble(a[2]), z = Double.parseDouble(a[3]);
            if (!(Math.abs(x) < 3e7 && Math.abs(z) < 3e7 && Math.abs(y) < 5000)) throw new IllegalArgumentException("Это за краем мира.");
            l = new Location(w, x, y, z, (float) cam.yaw, (float) cam.pitch);
        } else throw new IllegalArgumentException("play tp <ник> или play tp <x> <y> <z> [мир]");
        cam = Game.Cam.at(l); return "Призрак улетел на " + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ();
    }
    private static List<String> complete(String[] a) {
        List<String> o = a.length == 1 ? List.of("set", "tp", "block", "info") : a.length == 2 && a[0].equals("block") ? BLOCKS : a.length == 2 && a[0].equals("set") ? KEYS
            : a.length == 3 && a[0].equals("set") ? (a[1].equals("colors") ? List.of("full", "256") : List.of("hasBody", "nightVision", "loadChunks").contains(a[1]) ? List.of("true", "false") : List.of())
            : a.length == 2 && a[0].equals("tp") ? Bukkit.getOnlinePlayers().stream().map(Player::getName).toList() : List.of();
        String p = a[a.length - 1].toLowerCase(Locale.ROOT); return o.stream().filter(x -> x.toLowerCase(Locale.ROOT).startsWith(p)).toList();
    }

    private void load() {
        FileConfiguration c = getConfig();
        set.hasBody = c.getBoolean("hasBody"); set.name = c.getString("name", set.name); set.night = c.getBoolean("nightVision"); set.loadChunks = c.getBoolean("loadChunks", true);
        set.color256 = "256".equals(c.getString("colors")); set.reach = clamp(c.getInt("reach", 8), 1, 128); try { hands.take(c.getString("block", "")); } catch (IllegalArgumentException ignored) { } set.slack = clamp(c.getInt("slack", 36), 0, 120); set.fov = clamp(c.getInt("fov", 70), 30, 110); set.fps = clamp(c.getInt("fps", 12), 1, 30); set.view = clamp(c.getInt("view", 6), 2, 16);
        set.speed = clamp(c.getInt("speed", 12), 1, 100); set.threads = clamp(c.getInt("threads", set.threads), 1, 16); set.w = c.getInt("screen.w"); set.h = c.getInt("screen.h"); set.con = c.getInt("screen.console");
        World w = c.getString("cam.world") == null ? null : Bukkit.getWorld(c.getString("cam.world"));
        if (w == null) { cam = Game.Cam.at(Bukkit.getWorlds().get(0).getSpawnLocation().add(.5, 14, .5)); cam.pitch = 25; }
        else cam = Game.Cam.at(new Location(w, c.getDouble("cam.x"), c.getDouble("cam.y"), c.getDouble("cam.z"), (float) c.getDouble("cam.yaw"), (float) c.getDouble("cam.pitch")));
    }
    private static int clamp(int v, int a, int b) { return Math.max(a, Math.min(b, v)); }
    synchronized void save() {
        FileConfiguration c = getConfig();
        c.set("hasBody", set.hasBody); c.set("name", set.name); c.set("nightVision", set.night); c.set("loadChunks", set.loadChunks); c.set("colors", set.color256 ? "256" : "full");
        c.set("reach", set.reach); c.set("block", hands.id); c.set("slack", set.slack); c.set("fov", set.fov); c.set("fps", set.fps); c.set("view", set.view); c.set("speed", set.speed); c.set("threads", set.threads);
        c.set("screen.w", set.w); c.set("screen.h", set.h); c.set("screen.console", set.con);
        c.set("cam.world", cam.world.getName()); c.set("cam.x", cam.x); c.set("cam.y", cam.y); c.set("cam.z", cam.z); c.set("cam.yaw", cam.yaw); c.set("cam.pitch", cam.pitch);
        saveConfig();
    }
}
