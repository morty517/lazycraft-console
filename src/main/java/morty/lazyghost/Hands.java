package morty.lazyghost;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.sounds.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.*;
import org.bukkit.*;
import org.bukkit.block.data.BlockData;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.block.data.CraftBlockData;

/** Руки призрака: ломать и ставить блоки. Всё в основном потоке. */
final class Hands {
    /** Куда смотрел прицел в момент нажатия. */
    record Aim(World world, int x, int y, int z, int face, int state, double hx, double hy, double hz, float yaw, float pitch) { }
    private final LazyGhost pl;
    volatile String id = ""; private BlockData data; private boolean exact;
    int swing;

    Hands(LazyGhost p) { pl = p; }

    /** "oak_stairs" ставится по-игроцки, "oak_stairs[facing=east]" ровно как написано, пусто или air: убрать из руки. */
    void take(String s) {
        s = s.trim(); if (s.isEmpty() || s.equals("air")) { id = ""; data = null; return; }
        BlockData d;
        try { d = Bukkit.createBlockData(s); } catch (IllegalArgumentException e) { throw new IllegalArgumentException("Нет такого блока: " + s); }
        if (d.getMaterial().isAir()) { id = ""; data = null; return; }
        data = d; exact = s.contains("["); id = s.startsWith("minecraft:") ? s.substring(10) : s;
    }
    org.bukkit.inventory.ItemStack icon() {
        BlockData d = data; if (d == null) return null; Material m = d.getPlacementMaterial();
        return m.isItem() && !m.isAir() ? new org.bukkit.inventory.ItemStack(m) : null;
    }

    static final int BREAK = 0, USE = 1, PLACE = 2;

    /** USE сначала пробует нажать на блок, а если он не нажимается, ставит. PLACE ставит всегда, как с приседанием. */
    void use(Aim a, int what) {
        swing = 4; World w = a.world; int cx = a.x >> 4, cz = a.z >> 4;
        if (w.isChunkLoaded(cx, cz)) { act(a, what); return; }
        w.getChunkAtAsync(cx, cz, false).whenComplete((c, e) -> { if (c != null && pl.isEnabled()) act(a, what); });
    }

    private void act(Aim a, int what) {
        ServerLevel lvl = ((CraftWorld) a.world).getHandle(); BlockPos pos = new BlockPos(a.x, a.y, a.z); BlockState now = lvl.getBlockState(pos);
        if (now.isAir()) return; // картинка чуть отстала, блока уже нет
        if (what == BREAK) lvl.destroyBlock(pos, false, null, 512);
        else if (what == USE && press(lvl, pos, now, a)) { touch(a.world, pos); return; }
        else if (data == null) { pl.getLogger().info("Рука пустая. Возьми блок: play block stone"); return; }
        else {
            Direction f = Direction.from3DDataValue(a.face); BlockState st = ((CraftBlockData) data).getState(); Item item = st.getBlock().asItem();
            Ctx c = new Ctx(lvl, new ItemStack(item == Items.AIR ? Items.STONE : item), new BlockHitResult(new Vec3(a.hx, a.hy, a.hz), f, pos, false), a.yaw, a.pitch);
            if (!exact && item instanceof BlockItem b) b.place(c);
            else { BlockPos p = c.getClickedPos(); if (lvl.isInWorldBounds(p) && lvl.getBlockState(p).canBeReplaced()) lvl.setBlock(p, st, 3); }
            touch(a.world, c.getClickedPos());
        }
        touch(a.world, pos);
    }
    /** Нажать на блок. Игрока нет, а ванильный код местами его требует, поэтому список того, что умеем, свой. */
    private boolean press(ServerLevel l, BlockPos p, BlockState s, Aim a) {
        switch (s.getBlock()) {
            case DoorBlock d -> { if (!d.type().canOpenByHand()) return false; d.setOpen(null, l, s, p, !s.getValue(DoorBlock.OPEN)); }
            case TrapDoorBlock d -> { return s.useWithoutItem(l, null, new BlockHitResult(new Vec3(a.hx, a.hy, a.hz), Direction.from3DDataValue(a.face), p, false)).consumesAction(); }
            case FenceGateBlock g -> {
                boolean open = !s.getValue(FenceGateBlock.OPEN); Direction look = Direction.fromYRot(a.yaw);
                if (open && s.getValue(FenceGateBlock.FACING) == look.getOpposite()) s = s.setValue(FenceGateBlock.FACING, look); // створки открываются от себя
                l.setBlock(p, s.setValue(FenceGateBlock.OPEN, open), 10);
                l.playSound(null, p, open ? SoundEvents.FENCE_GATE_OPEN : SoundEvents.FENCE_GATE_CLOSE, SoundSource.BLOCKS, 1, l.random.nextFloat() * .1f + .9f);
            }
            case LeverBlock b -> b.pull(s, l, p, null);
            case ButtonBlock b -> { if (!s.getValue(ButtonBlock.POWERED)) b.press(s, l, p, null); }
            case BellBlock b -> b.attemptToRing(l, p, Direction.fromYRot(a.yaw).getOpposite());
            case NoteBlock b -> { l.setBlock(p, s.cycle(NoteBlock.NOTE), 3); l.blockEvent(p, b, 0, 0); }
            case RepeaterBlock b -> l.setBlock(p, s.cycle(RepeaterBlock.DELAY), 3);
            case ChestBlock b -> lid(l, p, b, SoundEvents.CHEST_OPEN, SoundEvents.CHEST_CLOSE);
            case EnderChestBlock b -> lid(l, p, b, SoundEvents.ENDER_CHEST_OPEN, SoundEvents.ENDER_CHEST_CLOSE);
            default -> { return false; }
        }
        return true;
    }
    /** Крышка сундука просто поднимается и через полторы секунды хлопает. Вещи не трогаем. */
    private void lid(ServerLevel l, BlockPos p, Block b, SoundEvent open, SoundEvent close) {
        if (ChestBlockEntity.getOpenCount(l, p) > 0) return; // внутри кто-то живой, не мешаем
        l.blockEvent(p, b, 1, 1); l.playSound(null, p, open, SoundSource.BLOCKS, .5f, .95f);
        Bukkit.getScheduler().runTaskLater(pl, () -> {
            if (!l.isLoaded(p) || !l.getBlockState(p).is(b) || ChestBlockEntity.getOpenCount(l, p) > 0) return;
            l.blockEvent(p, b, 1, 0); l.playSound(null, p, close, SoundSource.BLOCKS, .5f, .95f);
        }, 30);
    }
    private void touch(World w, BlockPos p) { pl.feed.touch(w, p.getX() >> 4, p.getZ() >> 4); }

    /** Игрока нет, поэтому сами отвечаем, куда он "смотрит": от этого зависит поворот ступенек, дверей и поршней. */
    private static final class Ctx extends BlockPlaceContext {
        private final float yaw, pitch;
        Ctx(ServerLevel l, ItemStack s, BlockHitResult h, float yaw, float pitch) { super(l, null, InteractionHand.MAIN_HAND, s, h); this.yaw = yaw; this.pitch = pitch; }
        @Override public Direction getHorizontalDirection() { return Direction.fromYRot(yaw); }
        @Override public float getRotation() { return yaw; }
        @Override public Direction getNearestLookingVerticalDirection() { return pitch < 0 ? Direction.UP : Direction.DOWN; }
        @Override public Direction getNearestLookingDirection() { return getNearestLookingDirections()[0]; }
        @Override public Direction[] getNearestLookingDirections() {
            double y = Math.toRadians(yaw), p = Math.toRadians(pitch); Vec3 v = new Vec3(-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p));
            Direction[] d = Direction.values(); java.util.Arrays.sort(d, java.util.Comparator.comparingDouble(q -> -(v.x * q.getStepX() + v.y * q.getStepY() + v.z * q.getStepZ())));
            if (replaceClicked) return d;
            Direction c = getClickedFace().getOpposite(); int i = 0; while (d[i] != c) i++; if (i > 0) { System.arraycopy(d, 0, d, 1, i); d[0] = c; }
            return d;
        }
    }
}
