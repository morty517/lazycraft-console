package morty.lazyghost;

import java.io.*;
import java.util.zip.GZIPInputStream;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** Запечённые модели блоков из LazyCraft: форма и средний цвет каждой грани. */
final class Blocks {
    /** Одна грань: точка, нормаль и базис для проверки "попал или нет". */
    static final class Quad {
        int dir, rgb; boolean plant;
        float x, y, z, nx, ny, nz, ux, uy, uz, vx, vy, vz;
    }
    static final class Shape {
        boolean empty = true, cube, glass, water, lava;
        float fluidH;
        int[] face = new int[6];
        Quad[] quads = new Quad[0];
    }

    final Shape[] byState;
    final boolean exact;

    Blocks(InputStream raw) throws IOException {
        int real = Block.BLOCK_STATE_REGISTRY.size();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw)))) {
            Quad[] quads = new Quad[in.readInt()];
            for (int i = 0; i < quads.length; i++) quads[i] = readQuad(in);
            Shape[] sets = new Shape[in.readInt()];
            for (int i = 0; i < sets.length; i++) sets[i] = readShape(in, quads);
            int n = in.readInt();
            byState = new Shape[Math.max(n, real)];
            exact = n == real;
            for (int i = 0; i < n; i++) { Shape s = sets[in.readUnsignedShort()]; if (exact) byState[i] = s; }
        }
        if (!exact) for (int i = 0; i < real; i++) byState[i] = fallback(Block.stateById(i));
    }

    private static Quad readQuad(DataInputStream in) throws IOException {
        Quad q = new Quad();
        q.dir = in.readByte();
        q.rgb = in.readUnsignedByte() << 16 | in.readUnsignedByte() << 8 | in.readUnsignedByte();
        float[] p = new float[12];
        for (int i = 0; i < 12; i++) p[i] = in.readShort() / 256f;
        q.x = p[0]; q.y = p[1]; q.z = p[2];
        float ax = p[3] - p[0], ay = p[4] - p[1], az = p[5] - p[2];
        float bx = p[9] - p[0], by = p[10] - p[1], bz = p[11] - p[2];
        q.nx = ay * bz - az * by; q.ny = az * bx - ax * bz; q.nz = ax * by - ay * bx;
        // Двойственный базис: dot(P-origin, u) даёт координату вдоль первой стороны даже у косых граней
        float nn = q.nx * q.nx + q.ny * q.ny + q.nz * q.nz;
        if (nn < 1e-9f) nn = 1e-9f;
        q.ux = (by * q.nz - bz * q.ny) / nn; q.uy = (bz * q.nx - bx * q.nz) / nn; q.uz = (bx * q.ny - by * q.nx) / nn;
        q.vx = (q.ny * az - q.nz * ay) / nn; q.vy = (q.nz * ax - q.nx * az) / nn; q.vz = (q.nx * ay - q.ny * ax) / nn;
        q.plant = q.dir == -2 && Math.abs(q.nx) > 1e-3 && Math.abs(q.nz) > 1e-3;
        return q;
    }

    private static Shape readShape(DataInputStream in, Quad[] quads) throws IOException {
        Shape s = new Shape();
        int mask = in.readUnsignedByte(), fl = in.readUnsignedShort(), n = in.readUnsignedShort();
        s.quads = new Quad[n];
        int faces = 0; boolean whole = n == 6;
        for (int i = 0; i < n; i++) {
            Quad q = s.quads[i] = quads[in.readUnsignedShort()];
            if (q.dir < 0 || !onSide(q)) { whole = false; continue; }
            faces |= 1 << q.dir; s.face[q.dir] = q.rgb;
        }
        s.glass = (fl & 1) != 0; s.water = (fl & 2) != 0; s.lava = (fl & 4) != 0;
        int lv = fl >> 4;
        s.fluidH = lv >= 8 ? 1 : Math.max(.1f, (8 - lv) / 9f);
        s.cube = whole && faces == 63;
        s.empty = n == 0 && !s.water && !s.lava;
        return s;
    }

    /** Грань лежит ровно на стороне блока и закрывает её целиком. */
    private static boolean onSide(Quad q) {
        float area = (float) Math.sqrt(q.nx * q.nx + q.ny * q.ny + q.nz * q.nz);
        if (Math.abs(area - 1) > .01f) return false;
        return switch (q.dir) {
            case 0 -> q.y == 0; case 1 -> q.y == 1; case 2 -> q.z == 0;
            case 3 -> q.z == 1; case 4 -> q.x == 0; default -> q.x == 1;
        };
    }

    /** Другая версия майна: номера состояний не совпадут, поэтому просто кубики цвета как на карте. */
    private static Shape fallback(BlockState st) {
        Shape s = new Shape();
        if (st.isAir()) return s;
        s.water = !st.getFluidState().isEmpty(); s.fluidH = .89f;
        int c = st.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
        s.cube = c != 0 && !s.water;
        s.empty = !s.cube && !s.water;
        float[] sh = {.55f, 1, .84f, .84f, .7f, .7f};
        for (int i = 0; i < 6; i++) s.face[i] = Renderer.mul(c, sh[i]);
        return s;
    }
}
