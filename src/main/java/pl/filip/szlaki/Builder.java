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
import net.minecraft.world.gen.chunk.ChunkGenerator;
import net.minecraft.world.gen.noise.NoiseConfig;
import net.minecraft.world.gen.structure.Structure;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/** Stawia kawałki dróg i karczmy przy trasach, tylko w załadowanych chunkach. */
final class Builder {
    private static final String[] INNS = {"rowniny", "tundra", "tajga", "pustynia", "sawanna", "gory", "wybrzeze",
            "las", "dzungla", "bagna", "wisnia", "badlands"};
    /** Tyle bloków od środka wioski droga się kończy, żeby nie wchodzić w budynki. */
    private static final double VILLAGE_MARGIN = 40.0;
    private static final double INN_MIN_ROAD = 300.0;
    private static final int LANTERN_EVERY = 24;
    private static final double INN_SPACING = 800.0;

    private Builder() {
    }

    static boolean loaded(ServerWorld world, int chunkX, int chunkZ) {
        return world.getChunkManager().isChunkLoaded(chunkX, chunkZ);
    }

    /** Szuka trasy dla jednej drogi (porcja do 3 ms). Teren liczy generator, bez ładowania chunków. */
    static void checkSomeRoad(ServerWorld world, RoadState state) {
        // Jedna trasa naraz, liczona w osobnym wątku.
        for (Road road : state.roads) {
            if (road.status != Road.CHECKING || road.finder == null) {
                continue;
            }
            if (!road.task.isDone()) {
                return;
            }
            if (road.finder.path() == null && !road.longBridges && Math.hypot(road.a.getX() - road.b.getX(),
                    road.a.getZ() - road.b.getZ()) < 900) {
                road.longBridges = true;   // bliskie wioski: spróbuj jeszcze z długim mostem
            } else if (road.finder.path() == null) {
                road.status = Road.REJECTED;
            } else {
                road.setPath(road.finder.path());
                road.status = Road.OK;
            }
            road.finder = null;
            road.task = null;
            state.markDirty();
            return;
        }
        // Najpierw drogi najbliżej gracza.
        Road next = null;
        double best = Double.MAX_VALUE;
        for (Road road : state.roads) {
            if (road.status != Road.CHECKING) {
                continue;
            }
            for (var player : world.getPlayers()) {
                double distance = Math.min(
                        Math.hypot(road.a.getX() - player.getX(), road.a.getZ() - player.getZ()),
                        Math.hypot(road.b.getX() - player.getX(), road.b.getZ() - player.getZ()))
                        + 0.1 * road.length();
                if (distance < best) {
                    best = distance;
                    next = road;
                }
            }
        }
        if (next == null) {
            return;
        }
        ChunkGenerator generator = world.getChunkManager().getChunkGenerator();
        NoiseConfig noise = world.getChunkManager().getNoiseConfig();
        RouteFinder.Terrain terrain = new RouteFinder.Terrain() {
            @Override
            public boolean isWater(int x, int z) {
                return generator.getHeight(x, z, Heightmap.Type.WORLD_SURFACE_WG, world, noise)
                        > height(x, z);
            }

            @Override
            public int height(int x, int z) {
                return generator.getHeight(x, z, Heightmap.Type.OCEAN_FLOOR_WG, world, noise);
            }
        };
        RouteFinder finder = new RouteFinder(next.a.getX(), next.a.getZ(), next.b.getX(), next.b.getZ(), terrain);
        if (next.longBridges) {
            finder.maxWater = 160;
        }
        next.finder = finder;
        next.task = Planner.submit(cancelled -> {
            while (!finder.done() && !cancelled.get()) {
                finder.work(200_000_000L);
            }
        });
    }

    /** Buduje najwyżej jeden chunk jednej drogi. */
    static void buildSomeRoad(ServerWorld world, RoadState state) {
        for (Road road : state.roads) {
            double len = road.length();
            if (road.status != Road.OK || len <= VILLAGE_MARGIN * 2) {
                continue;
            }
            if (road.bridges == null) {
                road.bridges = Bridges.find(world, road);
                road.bridges.addAll(road.canyons);
            }
            for (int i = 0; i < road.bridges.size(); i++) {
                Bridges.Bridge bridge = road.bridges.get(i);
                long done = Long.MIN_VALUE + i;   // znacznik zbudowanego mostu
                if (!road.builtChunks.contains(done) && Bridges.loaded(world, bridge)) {
                    Bridges.build(world, bridge);
                    road.builtChunks.add(done);
                    state.markDirty();
                    return;
                }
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
                List<Bridges.Bridge> gaps = Bridges.canyons(world, road, t * len, t * len + 24);
                if (gaps == null) {
                    continue;   // poczekaj, aż okolica się załaduje
                }
                boolean waiting = false;
                for (Bridges.Bridge gap : gaps) {
                    if (road.bridges.stream().anyMatch(b -> gap.from < b.to && gap.to > b.from)) {
                        continue;
                    }
                    if (!Bridges.loaded(world, gap)) {
                        waiting = true;
                        continue;
                    }
                    Bridges.build(world, gap);
                    road.bridges.add(gap);
                    road.canyons.add(gap);
                    state.markDirty();
                }
                if (waiting) {
                    continue;
                }
                buildChunk(world, road, cx, cz, start, step);
                road.builtChunks.add(key);
                state.markDirty();
                return;
            }
        }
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
        double len = road.length();
        for (double t = start; t <= 1.0 - start; t += step) {
            double[] p = road.point(t);
            if ((((int) Math.floor(p[0])) >> 4) != cx || (((int) Math.floor(p[1])) >> 4) != cz) {
                continue;
            }
            if (onBridge(road, t * len)) {
                continue;
            }
            double[] n = road.normal(t);
            for (int w = 0; w <= 1; w++) {
                placeColumn(world, (int) Math.floor(p[0] + n[0] * w), (int) Math.floor(p[1] + n[1] * w));
            }
        }
        for (double d = VILLAGE_MARGIN; d <= len - VILLAGE_MARGIN; d += LANTERN_EVERY) {
            double[] p = road.point(d / len);
            if (!onBridge(road, d) && (((int) Math.floor(p[0])) >> 4) == cx && (((int) Math.floor(p[1])) >> 4) == cz) {
                double[] n = road.normal(d / len);
                placeLantern(world, (int) Math.floor(p[0] - n[0] * 2), (int) Math.floor(p[1] - n[1] * 2));
            }
        }
    }

    private static boolean onBridge(Road road, double d) {
        for (Bridges.Bridge b : road.bridges) {
            if (d >= b.from && d <= b.to) {
                return true;
            }
        }
        return false;
    }

    /** Najwyższy blok gruntu (bez liści i roślin). */
    private static BlockPos ground(ServerWorld world, int x, int z) {
        BlockPos pos = new BlockPos(x, world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z) - 1, z);
        BlockState state = world.getBlockState(pos);
        while (pos.getY() > world.getBottomY() && state.getFluidState().isEmpty()
                && (state.isAir() || state.isReplaceable() || state.isIn(BlockTags.LEAVES))) {
            pos = pos.down();
            state = world.getBlockState(pos);
        }
        return pos;
    }

    private static void placeColumn(ServerWorld world, int x, int z) {
        BlockPos pos = ground(world, x, z);
        BlockState state = world.getBlockState(pos);
        if (!state.getFluidState().isEmpty() || state.isIn(BlockTags.ICE)) {
            // Kałuże poza mostami.
            world.setBlockState(pos.up(), Blocks.COBBLESTONE_SLAB.getDefaultState(), 2);
            return;
        }
        if (!isNatural(state)) {
            return; // pnie drzew, domy i inne budowle zostają nietknięte
        }
        for (int up = 1; up <= 3; up++) {
            BlockState above = world.getBlockState(pos.up(up));
            if (!above.isAir() && (above.isReplaceable() || above.isIn(BlockTags.LEAVES)) && above.getFluidState().isEmpty()) {
                world.setBlockState(pos.up(up), Blocks.AIR.getDefaultState(), 2);
            }
        }
        world.setBlockState(pos, Blocks.GRAVEL.getDefaultState(), 2);
    }

    private static void placeLantern(ServerWorld world, int x, int z) {
        BlockPos pos = ground(world, x, z);
        if (!isNatural(world.getBlockState(pos)) || !world.getBlockState(pos.up(2)).isReplaceable()) {
            return;
        }
        world.setBlockState(pos.up(), Blocks.SPRUCE_FENCE.getDefaultState(), 2);
        world.setBlockState(pos.up(2), Blocks.LANTERN.getDefaultState(), 2);
    }

    private static boolean isNatural(BlockState s) {
        return s.isIn(BlockTags.DIRT) || s.isIn(BlockTags.SAND) || s.isIn(BlockTags.BASE_STONE_OVERWORLD)
                || s.isIn(BlockTags.TERRACOTTA) || s.isOf(Blocks.GRAVEL) || s.isOf(Blocks.SNOW_BLOCK)
                || s.isOf(Blocks.SANDSTONE) || s.isOf(Blocks.RED_SANDSTONE);
    }

    /** Stawia najwyżej jedną karczmę przy długiej drodze; próbuje kilku miejsc po obu stronach. */
    static void buildSomeInn(ServerWorld world, RoadState state) {
        for (Road road : state.roads) {
            if (road.status != Road.OK || road.innDone || road.length() < INN_MIN_ROAD) {
                continue;
            }
            if (innNearby(world, state, road.point(0.5))) {
                road.innDone = true;
                state.markDirty();
                continue;
            }
            for (double t : new double[]{0.5, 0.4, 0.6, 0.3, 0.7}) {
                double[] p = road.point(t);
                int x = (int) p[0];
                int z = (int) p[1];
                if (!neighboursLoaded(world, x >> 4, z >> 4, 4)) {
                    continue;
                }
                double[] n = road.normal(t);
                if (tryInn(world, x, z, n, 1, road) || tryInn(world, x, z, n, -1, road)) {
                    road.innDone = true;
                    state.markDirty();
                    return;
                }
            }
        }
    }

    /** Czy w promieniu INN_SPACING jest już karczma (z generacji świata lub przy innej drodze). */
    private static boolean innNearby(ServerWorld world, RoadState state, double[] p) {
        for (Road road : state.roads) {
            if (road.inn != null && Math.hypot(road.inn.getX() - p[0], road.inn.getZ() - p[1]) < INN_SPACING) {
                return true;
            }
        }
        TagKey<Structure> inns = TagKey.of(RegistryKeys.STRUCTURE, new Identifier("karczmy", "karczmy"));
        BlockPos from = new BlockPos((int) p[0], 64, (int) p[1]);
        BlockPos found = world.locateStructure(inns, from, 1, false);
        return found != null && Math.hypot(found.getX() - p[0], found.getZ() - p[1]) < INN_SPACING;
    }

    private static boolean tryInn(ServerWorld world, int mx, int mz, double[] n, int side, Road road) {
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
        int[] heights = new int[9];
        int i = 0;
        for (int x : new int[]{minX, centerX, minX + sx - 1}) {
            for (int z : new int[]{minZ, centerZ, minZ + sz - 1}) {
                int h = soilHeight(world, x, z);
                if (!kind.equals("bagna") && !world.getBlockState(new BlockPos(x, h, z)).getFluidState().isEmpty()) {
                    return false;
                }
                heights[i++] = h;
            }
        }
        Arrays.sort(heights);
        if (heights[8] - heights[0] > 9) {
            return false;
        }

        // Poziom wg wyższej części terenu (nie samego środka), żeby karczma nie tonęła w zboczu.
        int surface = heights[6];
        boolean flush = kind.equals("pustynia") || kind.equals("sawanna") || kind.equals("gory")
                || kind.equals("las") || kind.equals("bagna") || kind.equals("badlands");
        int y = flush ? surface : surface + 1;

        // Podsypka pod niższą częścią, żeby budynek nie wisiał.
        if (flush && !kind.equals("bagna")) {
            for (int x = minX; x < minX + sx; x++) {
                for (int z = minZ; z < minZ + sz; z++) {
                    for (int fy = soilHeight(world, x, z) + 1; fy < y; fy++) {
                        world.setBlockState(new BlockPos(x, fy, z), Blocks.DIRT.getDefaultState(), 2);
                    }
                }
            }
        }

        // Po obrocie szablon "rośnie" w inną stronę, stąd przesunięcie punktu startu.
        int originX = (rotation == BlockRotation.CLOCKWISE_90 || rotation == BlockRotation.CLOCKWISE_180) ? minX + sx - 1 : minX;
        int originZ = (rotation == BlockRotation.COUNTERCLOCKWISE_90 || rotation == BlockRotation.CLOCKWISE_180) ? minZ + sz - 1 : minZ;
        BlockPos origin = new BlockPos(originX, y, originZ);

        StructurePlacementData data = new StructurePlacementData().setRotation(rotation);
        template.place(world, origin, origin, data, world.getRandom(), 2);
        road.inn = new BlockPos(centerX, y, centerZ);
        Szlaki.LOG.info("Karczma przy trasie ({}) w {}", kind, origin.toShortString());
        return true;
    }

    /** Wysokość gruntu: pomija liście, rośliny i pnie drzew. */
    static int soilHeight(ServerWorld world, int x, int z) {
        BlockPos pos = ground(world, x, z);
        while (pos.getY() > world.getBottomY() && world.getBlockState(pos).isIn(BlockTags.LOGS)) {
            pos = pos.down();
            BlockState state = world.getBlockState(pos);
            while (state.isAir() || state.isIn(BlockTags.LEAVES)) {
                pos = pos.down();
                state = world.getBlockState(pos);
            }
        }
        return pos.getY();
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
