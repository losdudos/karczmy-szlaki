package pl.filip.szlaki;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.BiomeTags;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.StructurePlacementData;
import net.minecraft.structure.StructureTemplate;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.Heightmap;
import net.minecraft.world.biome.Biome;

import java.util.Optional;

/** Stawia kawałki dróg i karczmy przy trasach, tylko w załadowanych chunkach. */
final class Builder {
    private static final String[] INNS = {"rowniny", "tundra", "tajga", "pustynia", "sawanna", "gory", "wybrzeze",
            "las", "dzungla", "bagna", "wisnia", "badlands"};
    /** Tyle bloków od środka wioski droga się kończy, żeby nie wchodzić w budynki. */
    private static final double VILLAGE_MARGIN = 40.0;
    private static final double INN_MIN_ROAD = 400.0;

    private Builder() {
    }

    static boolean loaded(ServerWorld world, int chunkX, int chunkZ) {
        return world.getChunkManager().isChunkLoaded(chunkX, chunkZ);
    }

    /** Buduje najwyżej jeden chunk jednej drogi. Zwraca true, gdy coś zbudowano. */
    static boolean buildSomeRoad(ServerWorld world, RoadState state) {
        for (Road road : state.roads) {
            double len = road.length();
            if (len <= VILLAGE_MARGIN * 2) {
                continue;
            }
            double start = VILLAGE_MARGIN / len;
            double step = 0.7 / len;
            for (double t = start; t <= 1.0 - start; t += step) {
                double[] p = road.point(t);
                int cx = ((int) Math.floor(p[0])) >> 4;
                int cz = ((int) Math.floor(p[1])) >> 4;
                long key = (((long) cx) << 32) | (cz & 0xffffffffL);
                if (road.builtChunks.contains(key) || !neighboursLoaded(world, cx, cz, 1)) {
                    continue;
                }
                buildChunk(world, road, cx, cz, start, step);
                road.builtChunks.add(key);
                state.markDirty();
                return true;
            }
        }
        return false;
    }

    private static boolean neighboursLoaded(ServerWorld world, int cx, int cz, int radius) {
        for (int x = cx - radius; x <= cx + radius; x++) {
            for (int z = cz - radius; z <= cz + radius; z++) {
                if (!loaded(world, x, z)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void buildChunk(ServerWorld world, Road road, int cx, int cz, double start, double step) {
        double[] n = road.normal();
        for (double t = start; t <= 1.0 - start; t += step) {
            double[] p = road.point(t);
            if ((((int) Math.floor(p[0])) >> 4) != cx || (((int) Math.floor(p[1])) >> 4) != cz) {
                continue;
            }
            for (int w = -1; w <= 1; w++) {
                placeColumn(world, (int) Math.floor(p[0] + n[0] * w), (int) Math.floor(p[1] + n[1] * w));
            }
        }
    }

    private static void placeColumn(ServerWorld world, int x, int z) {
        int y = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
        BlockPos pos = new BlockPos(x, y, z);
        BlockState ground = world.getBlockState(pos);

        if (!ground.getFluidState().isEmpty()) {
            // Przez rzeki i jeziora idzie kładka, przez morze nie.
            if (!world.getBiome(pos).isIn(BiomeTags.IS_OCEAN)) {
                world.setBlockState(pos.up(), Blocks.SPRUCE_SLAB.getDefaultState(), 2);
            }
            return;
        }
        while (y > world.getBottomY() && (ground.isAir() || ground.isReplaceable() || ground.isIn(BlockTags.LEAVES))) {
            pos = pos.down();
            y--;
            ground = world.getBlockState(pos);
        }
        if (!isNatural(ground)) {
            return; // pnie drzew, domy i inne budowle zostają nietknięte
        }
        int roll = Math.floorMod(x * 31 + z * 17, 10);
        BlockState road = roll < 6 ? Blocks.DIRT_PATH.getDefaultState()
                : roll < 8 ? Blocks.GRAVEL.getDefaultState()
                : Blocks.COARSE_DIRT.getDefaultState();
        if (ground.isIn(BlockTags.SAND)) {
            road = Blocks.SMOOTH_SANDSTONE.getDefaultState();
        }
        for (int up = 1; up <= 3; up++) {
            BlockState above = world.getBlockState(pos.up(up));
            if (!above.isAir() && (above.isReplaceable() || above.isIn(BlockTags.LEAVES)) && above.getFluidState().isEmpty()) {
                world.setBlockState(pos.up(up), Blocks.AIR.getDefaultState(), 2);
            }
        }
        world.setBlockState(pos, road, 2);
    }

    private static boolean isNatural(BlockState s) {
        return s.isIn(BlockTags.DIRT) || s.isIn(BlockTags.SAND) || s.isIn(BlockTags.BASE_STONE_OVERWORLD)
                || s.isIn(BlockTags.TERRACOTTA) || s.isOf(Blocks.GRAVEL) || s.isOf(Blocks.SNOW_BLOCK)
                || s.isOf(Blocks.SANDSTONE) || s.isOf(Blocks.RED_SANDSTONE);
    }

    /** Stawia najwyżej jedną karczmę przy długiej drodze. */
    static void buildSomeInn(ServerWorld world, RoadState state) {
        for (Road road : state.roads) {
            if (road.innDone || road.length() < INN_MIN_ROAD) {
                continue;
            }
            double[] mid = road.point(0.5);
            int mx = (int) mid[0];
            int mz = (int) mid[1];
            if (!neighboursLoaded(world, mx >> 4, mz >> 4, 4)) {
                continue;
            }
            // Najpierw jedna strona drogi, potem druga.
            if (!tryInn(world, road, mx, mz, 1)) {
                tryInn(world, road, mx, mz, -1);
            }
            road.innDone = true;
            state.markDirty();
            return;
        }
    }

    private static boolean tryInn(ServerWorld world, Road road, int mx, int mz, int side) {
        double[] n = road.normal();
        BlockPos probe = new BlockPos(mx, world.getTopY(Heightmap.Type.WORLD_SURFACE, mx, mz), mz);
        String kind = innFor(world, probe);
        Optional<StructureTemplate> found = world.getStructureTemplateManager()
                .getTemplate(new Identifier("karczmy", kind));
        if (found.isEmpty()) {
            return false;
        }
        StructureTemplate template = found.get();
        Vec3i size = template.getSize();

        // Drzwi szablonu patrzą na południe (+z). Obracamy tak, by patrzyły na drogę.
        double toRoadX = -n[0] * side;
        double toRoadZ = -n[1] * side;
        BlockRotation rotation;
        if (Math.abs(toRoadZ) >= Math.abs(toRoadX)) {
            rotation = toRoadZ > 0 ? BlockRotation.NONE : BlockRotation.CLOCKWISE_180;
        } else {
            rotation = toRoadX > 0 ? BlockRotation.COUNTERCLOCKWISE_90 : BlockRotation.CLOCKWISE_90;
        }
        boolean turned = rotation == BlockRotation.CLOCKWISE_90 || rotation == BlockRotation.COUNTERCLOCKWISE_90;
        int sx = turned ? size.getZ() : size.getX();
        int sz = turned ? size.getX() : size.getZ();

        double distance = Math.max(sx, sz) / 2.0 + 8.0;
        int centerX = (int) (mx + n[0] * side * distance);
        int centerZ = (int) (mz + n[1] * side * distance);
        int minX = centerX - sx / 2;
        int minZ = centerZ - sz / 2;

        // Nie stawiamy karczmy na wodzie ani na stromym zboczu (wybrzeże stoi na palach).
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int x : new int[]{minX, centerX, minX + sx - 1}) {
            for (int z : new int[]{minZ, centerZ, minZ + sz - 1}) {
                int h = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
                if (!kind.equals("bagna") && !world.getBlockState(new BlockPos(x, h, z)).getFluidState().isEmpty()) {
                    return false;
                }
                low = Math.min(low, h);
                high = Math.max(high, h);
            }
        }
        if (high - low > 7) {
            return false;
        }

        int surface = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, centerX, centerZ) - 1;
        boolean flush = kind.equals("pustynia") || kind.equals("sawanna") || kind.equals("gory")
                || kind.equals("las") || kind.equals("wisnia") || kind.equals("badlands");
        int y = flush ? surface : surface + 1;

        // Po obrocie szablon "rośnie" w inną stronę, stąd przesunięcie punktu startu.
        int originX = (rotation == BlockRotation.CLOCKWISE_90 || rotation == BlockRotation.CLOCKWISE_180) ? minX + sx - 1 : minX;
        int originZ = (rotation == BlockRotation.COUNTERCLOCKWISE_90 || rotation == BlockRotation.CLOCKWISE_180) ? minZ + sz - 1 : minZ;
        BlockPos origin = new BlockPos(originX, y, originZ);

        StructurePlacementData data = new StructurePlacementData().setRotation(rotation);
        template.place(world, origin, origin, data, world.getRandom(), 2);
        Szlaki.LOG.info("Karczma przy trasie ({}) w {}", kind, origin.toShortString());
        return true;
    }

    private static String innFor(ServerWorld world, BlockPos pos) {
        for (String kind : INNS) {
            TagKey<Biome> tag = TagKey.of(RegistryKeys.BIOME, new Identifier("karczmy", kind));
            if (world.getBiome(pos).isIn(tag)) {
                return kind;
            }
        }
        return "rowniny";
    }
}
