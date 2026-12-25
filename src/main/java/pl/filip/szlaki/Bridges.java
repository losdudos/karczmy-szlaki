package pl.filip.szlaki;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.Heightmap;
import net.minecraft.world.gen.chunk.ChunkGenerator;
import net.minecraft.world.gen.noise.NoiseConfig;

import java.util.ArrayList;
import java.util.List;

/** Kamienne mosty łukowe: prosto od brzegu do brzegu, z filarami, murkami i latarniami. */
final class Bridges {
    private static final double SPAN = 12.0;
    private static final double HALF_WIDTH = 2.5;

    /** Jeden most: odcinek drogi [from, to] (w blokach od początku) i poziom nad wodą. */
    static final class Bridge {
        double from, to;
        double x0, z0, x1, z1;
        int level;

        double length() {
            return Math.hypot(x1 - x0, z1 - z0);
        }
    }

    private Bridges() {
    }

    /** Znajduje przeprawy na drodze (z generatora, bez ładowania chunków). */
    static List<Bridge> find(ServerWorld world, Road road) {
        ChunkGenerator generator = world.getChunkManager().getChunkGenerator();
        NoiseConfig noise = world.getChunkManager().getNoiseConfig();
        List<double[]> stretches = new ArrayList<>();
        double len = road.length();
        double[] current = null;
        for (double d = 0; d <= len; d += 2.0) {
            double[] p = road.point(d / len);
            int x = (int) Math.floor(p[0]);
            int z = (int) Math.floor(p[1]);
            boolean wet = generator.getHeight(x, z, Heightmap.Type.WORLD_SURFACE_WG, world, noise)
                    > generator.getHeight(x, z, Heightmap.Type.OCEAN_FLOOR_WG, world, noise);
            if (!wet) {
                continue;
            }
            if (current != null && d - current[1] <= 8.0) {
                current[1] = d;
            } else {
                current = new double[]{d, d};
                stretches.add(current);
            }
        }
        List<Bridge> bridges = new ArrayList<>();
        for (double[] s : stretches) {
            Bridge b = new Bridge();
            b.from = Math.max(0, s[0] - 4);
            b.to = Math.min(len, s[1] + 4);
            double[] p = road.point(b.from / len);
            double[] q = road.point(b.to / len);
            double[] mid = road.point((s[0] + s[1]) / 2 / len);
            b.x0 = p[0];
            b.z0 = p[1];
            b.x1 = q[0];
            b.z1 = q[1];
            b.level = generator.getHeight((int) Math.floor(mid[0]), (int) Math.floor(mid[1]),
                    Heightmap.Type.WORLD_SURFACE_WG, world, noise);
            bridges.add(b);
        }
        return bridges;
    }

    /** Czy wszystkie chunki pod mostem są załadowane. */
    static boolean loaded(ServerWorld world, Bridge b) {
        double len = b.length();
        for (double u = 0; u <= len + 8; u += 8) {
            double f = Math.min(1, u / len);
            int cx = ((int) Math.floor(b.x0 + (b.x1 - b.x0) * f)) >> 4;
            int cz = ((int) Math.floor(b.z0 + (b.z1 - b.z0) * f)) >> 4;
            for (int x = cx - 1; x <= cx + 1; x++) {
                for (int z = cz - 1; z <= cz + 1; z++) {
                    if (!Builder.loaded(world, x, z)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    static void build(ServerWorld world, Bridge b) {
        double len = b.length();
        if (len < 1) {
            return;
        }
        double ux = (b.x1 - b.x0) / len;
        double uz = (b.z1 - b.z0) / len;
        double rise = Math.min(5.0, len / 7.0);
        int spans = Math.max(1, (int) Math.round(len / SPAN));
        double span = len / spans;
        int minX = (int) Math.floor(Math.min(b.x0, b.x1) - 3);
        int maxX = (int) Math.ceil(Math.max(b.x0, b.x1) + 3);
        int minZ = (int) Math.floor(Math.min(b.z0, b.z1) - 3);
        int maxZ = (int) Math.ceil(Math.max(b.z0, b.z1) + 3);
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                double dx = x + 0.5 - b.x0;
                double dz = z + 0.5 - b.z0;
                double u = dx * ux + dz * uz;
                double side = Math.abs(dz * ux - dx * uz);
                if (u < 0 || u > len || side > HALF_WIDTH) {
                    continue;
                }
                column(world, x, z, b.level, u, side, len, rise, span);
            }
        }
    }

    private static void column(ServerWorld world, int x, int z, int level, double u, double side,
                               double len, double rise, double span) {
        // Wysokość pomostu w połówkach bloku: łagodny łuk, wejście tuż nad wodą.
        int half = (int) Math.round(2 * (level + 0.5 + rise * Math.sin(Math.PI * u / len)));
        boolean slab = half % 2 != 0;
        int top = slab ? half / 2 : half / 2 - 1;   // y najwyższego bloku pomostu
        BlockPos deck = new BlockPos(x, top, z);
        if (!free(world.getBlockState(deck))) {
            return;   // brzeg wyższy niż most albo cudza budowla
        }
        boolean edge = side > 1.5;
        double phase = (u % span) / span;
        double fromPier = Math.min(phase, 1 - phase) * span;
        boolean pier = fromPier < 1.0;

        // Pod pomostem: filar do dna albo łuk.
        int bottom;
        if (pier) {
            bottom = top - 24;
        } else {
            bottom = (int) Math.floor(level + (top - level) * Math.sqrt(Math.sin(Math.PI * phase)));
        }
        for (int y = top - 1; y >= bottom; y--) {
            BlockPos pos = new BlockPos(x, y, z);
            if (!free(world.getBlockState(pos))) {
                break;
            }
            Block block = y <= level ? Blocks.MOSSY_STONE_BRICKS : Blocks.STONE_BRICKS;
            world.setBlockState(pos, block.getDefaultState(), 3);
        }

        BlockState surface;
        if (slab) {
            surface = (edge ? Blocks.STONE_BRICK_SLAB : Blocks.COBBLESTONE_SLAB).getDefaultState();
        } else {
            surface = (edge ? Blocks.STONE_BRICKS : Blocks.COBBLESTONE).getDefaultState();
        }
        world.setBlockState(deck, surface, 3);
        for (int up = 1; up <= 3; up++) {
            BlockState above = world.getBlockState(deck.up(up));
            if (!above.isAir() && free(above)) {
                world.setBlockState(deck.up(up), Blocks.AIR.getDefaultState(), 3);
            }
        }
        if (!edge) {
            return;
        }

        // Murek; na filarach słupki z latarnią.
        BlockPos rail = deck.up();
        if (slab) {
            world.setBlockState(deck, Blocks.STONE_BRICKS.getDefaultState(), 3);
        }
        if (fromPier < 0.6) {
            world.setBlockState(rail, Blocks.STONE_BRICKS.getDefaultState(), 3);
            world.setBlockState(rail.up(), Blocks.STONE_BRICK_WALL.getDefaultState(), 3);
            world.setBlockState(rail.up(2), Blocks.LANTERN.getDefaultState(), 3);
        } else {
            BlockState wall = Block.postProcessState(Blocks.STONE_BRICK_WALL.getDefaultState(), world, rail);
            world.setBlockState(rail, wall, 3);
        }
    }

    private static boolean free(BlockState s) {
        return s.isAir() || s.isReplaceable() || !s.getFluidState().isEmpty()
                || s.isIn(BlockTags.ICE) || s.isIn(BlockTags.LEAVES);
    }
}
