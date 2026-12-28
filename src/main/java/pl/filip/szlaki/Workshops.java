package pl.filip.szlaki;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.minecraft.block.BlockState;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.entity.ai.NoPenaltyTargeting;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.block.Blocks;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.BiomeTags;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.StructureTags;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.StructurePlacementData;
import net.minecraft.structure.StructureTemplate;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.Heightmap;
import net.minecraft.world.biome.BiomeKeys;
import net.minecraft.world.gen.chunk.ChunkGenerator;
import net.minecraft.world.gen.noise.NoiseConfig;

import java.util.Optional;
import java.util.Set;

/** Budynki specjalne obok wiosek: młyn, przystań rybaka, kopalnia, chata łowcy. */
final class Workshops {
    static final String[] KINDS = {"rybak", "kopalnia", "lowca", "mlyn",
            "tartak", "huta", "tkalnia", "wedzarnia"};
    private static final int MAX_PER_VILLAGE = 2;
    private static final int MINE_DEPTH = 10; // tyle warstw szablonu "kopalnia" leży pod ziemią

    private Workshops() {
    }

    private static final Set<String> NAMES = Set.of("Młynarz", "Rybak", "Sztygar", "Drwal", "Szklarz",
            "Tkaczka", "Wędzarz", "Łowca");

    /** Mieszkańcy postawieni przez starsze wersje mieli wyłączone AI. */
    static void register() {
        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (entity instanceof VillagerEntity villager && villager.isAiDisabled() && villager.isInvulnerable()
                    && villager.getCustomName() != null && NAMES.contains(villager.getCustomName().getString())) {
                villager.setAiDisabled(false);
            }
        });
    }

    /** Mieszkańcy budynków: włącza AI i co jakiś czas każe się przejść po domu. */
    static void stir(ServerWorld world) {
        for (ServerPlayerEntity player : world.getPlayers()) {
            for (VillagerEntity villager : world.getEntitiesByClass(VillagerEntity.class,
                    player.getBoundingBox().expand(64), v -> v.isInvulnerable() && v.getCustomName() != null
                            && NAMES.contains(v.getCustomName().getString()))) {
                villager.setAiDisabled(false);
                if (villager.isSleeping() || villager.getCustomer() != null || !villager.getNavigation().isIdle()
                        || !villager.getMainHandStack().isEmpty() || world.getRandom().nextInt(3) != 0) {
                    continue;
                }
                Vec3d target = NoPenaltyTargeting.find(villager, 6, 2);
                if (target != null) {
                    villager.getNavigation().startMovingTo(target.x, target.y, target.z, 0.5);
                }
            }
        }
    }

    /** Sprawdza jedną parę (wioska, rodzaj budynku) i w miarę możliwości stawia budynek. */
    static void tryBuild(ServerWorld world, RoadState state, int attempt) {
        if (state.villages.isEmpty()) {
            return;
        }
        int index = Math.floorMod(attempt, state.villages.size() * KINDS.length);
        BlockPos village = state.villages.get(index / KINDS.length);
        int k = index % KINDS.length;
        String kind = KINDS[k];
        int mask = state.workshopMask.getOrDefault(village.asLong(), 0);
        if ((mask & (1 << k)) != 0 || Integer.bitCount(mask) >= MAX_PER_VILLAGE
                || !loaded(world, village.getX(), village.getZ())) {
            return;
        }
        boolean desert = kind.equals("rybak") && desert(world, village);
        Optional<StructureTemplate> template = world.getStructureTemplateManager()
                .getTemplate(new Identifier("karczmy", desert ? "rybak_pustynny" : kind));
        if (template.isEmpty() || !fitsVillage(world, village, kind)) {
            return;
        }
        BlockPos placed = kind.equals("rybak")
                ? placeHarbor(world, template.get(), village, desert ? DESERT_HARBOR : HARBOR)
                : placeOnLand(world, template.get(), village, depth(kind));
        if (placed != null) {
            state.workshopMask.put(village.asLong(), mask | (1 << k));
            state.workshops.add(kind + ": " + placed.getX() + " " + placed.getY() + " " + placed.getZ());
            state.markDirty();
            Szlaki.LOG.info("Budynek {} w {}", kind, placed.toShortString());
        }
    }

    /** Ile dolnych warstw szablonu leży w ziemi. */
    private static int depth(String kind) {
        return kind.equals("kopalnia") ? MINE_DEPTH : kind.equals("mlyn") ? 1 : 0;
    }

    private static boolean desert(ServerWorld world, BlockPos village) {
        var biome = world.getBiome(new BlockPos(village.getX(), 70, village.getZ()));
        return biome.matchesKey(BiomeKeys.DESERT) || biome.isIn(BiomeTags.IS_BADLANDS);
    }

    private static boolean loaded(ServerWorld world, int x, int z) {
        return Builder.loaded(world, x >> 4, z >> 4);
    }

    private static boolean fitsVillage(ServerWorld world, BlockPos village, String kind) {
        if (kind.equals("rybak")) {
            return true; // decyduje to, czy w pobliżu jest brzeg
        }
        int y = world.getTopY(Heightmap.Type.WORLD_SURFACE, village.getX(), village.getZ());
        TagKey<net.minecraft.world.biome.Biome> tag =
                TagKey.of(RegistryKeys.BIOME, new Identifier("karczmy", "ws_" + kind));
        if (world.getBiome(new BlockPos(village.getX(), y, village.getZ())).isIn(tag)) {
            return true;
        }
        return kind.equals("kopalnia") && relief(world, village) >= 18;
    }

    /** Różnica wysokości terenu wokół wioski. */
    private static int relief(ServerWorld world, BlockPos c) {
        ChunkGenerator generator = world.getChunkManager().getChunkGenerator();
        NoiseConfig noise = world.getChunkManager().getNoiseConfig();
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int i = 0; i < 8; i++) {
            double angle = Math.PI * i / 4;
            int h = generator.getHeight(c.getX() + (int) (110 * Math.cos(angle)), c.getZ() + (int) (110 * Math.sin(angle)),
                    Heightmap.Type.OCEAN_FLOOR_WG, world, noise);
            low = Math.min(low, h);
            high = Math.max(high, h);
        }
        return high - low;
    }

    // --- pozycjonowanie (front szablonu to +z) ---

    private static BlockRotation facing(double dx, double dz) {
        if (Math.abs(dz) >= Math.abs(dx)) {
            return dz > 0 ? BlockRotation.NONE : BlockRotation.CLOCKWISE_180;
        }
        return dx > 0 ? BlockRotation.COUNTERCLOCKWISE_90 : BlockRotation.CLOCKWISE_90;
    }

    /** Przesunięcie punktu szablonu względem początku po obrocie. */
    private static int[] turn(BlockRotation r, int x, int z) {
        return switch (r) {
            case CLOCKWISE_90 -> new int[]{-z, x};
            case CLOCKWISE_180 -> new int[]{-x, -z};
            case COUNTERCLOCKWISE_90 -> new int[]{z, -x};
            default -> new int[]{x, z};
        };
    }

    private static void place(ServerWorld world, StructureTemplate template, BlockPos origin, BlockRotation rotation) {
        StructurePlacementData data = new StructurePlacementData().setRotation(rotation);
        template.place(world, origin, origin, data, world.getRandom(), 2);
    }

    private static BlockPos placeOnLand(ServerWorld world, StructureTemplate template, BlockPos village, int depth) {
        Vec3i size = template.getSize();
        for (int radius = 72; radius <= 168; radius += 16) {
            for (int i = 0; i < 16; i++) {
                double angle = Math.PI * i / 8;
                int cx = village.getX() + (int) (radius * Math.cos(angle));
                int cz = village.getZ() + (int) (radius * Math.sin(angle));
                BlockRotation rotation = facing(village.getX() - cx, village.getZ() - cz);
                int[] half = turn(rotation, size.getX() / 2, size.getZ() / 2);
                int ox = cx - half[0];
                int oz = cz - half[1];
                int[] far = turn(rotation, size.getX() - 1, size.getZ() - 1);
                int y = flatGround(world, Math.min(ox, ox + far[0]), Math.min(oz, oz + far[1]),
                        Math.max(ox, ox + far[0]), Math.max(oz, oz + far[1]), depth == MINE_DEPTH ? 9 : 6);
                if (y != Integer.MIN_VALUE && clearSite(world, Math.min(ox, ox + far[0]), y - 2, Math.min(oz, oz + far[1]),
                        Math.max(ox, ox + far[0]), y + size.getY() - depth, Math.max(oz, oz + far[1]))) {
                    fill(world, Math.min(ox, ox + far[0]), Math.min(oz, oz + far[1]),
                            Math.max(ox, ox + far[0]), Math.max(oz, oz + far[1]), y);
                    BlockPos origin = new BlockPos(ox, y - depth, oz);
                    place(world, template, origin, rotation);
                    return new BlockPos(cx, y, cz);
                }
            }
        }
        return null;
    }

    /** Zwraca wysokość posadowienia albo MIN_VALUE, gdy teren się nie nadaje. */
    private static int flatGround(ServerWorld world, int minX, int minZ, int maxX, int maxZ, int tolerance) {
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                if (!Builder.loaded(world, cx, cz)) {
                    return Integer.MIN_VALUE;
                }
            }
        }
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int x = minX; x <= maxX; x += 3) {
            for (int z = minZ; z <= maxZ; z += 3) {
                int h = naturalHeight(world, x, z);
                if (h == Integer.MIN_VALUE) {
                    return Integer.MIN_VALUE;
                }
                low = Math.min(low, h);
                high = Math.max(high, h);
                if (high - low > tolerance) {
                    return Integer.MIN_VALUE;
                }
            }
        }
        return (low + high + 1) / 2 + 1;
    }

    /** Wysokość naturalnego gruntu; MIN_VALUE dla wody, dróg i budowli. */
    private static int naturalHeight(ServerWorld world, int x, int z) {
        BlockPos pos = new BlockPos(x, world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z) - 1, z);
        BlockState s = world.getBlockState(pos);
        while (pos.getY() > world.getBottomY() && s.getFluidState().isEmpty()
                && (s.isAir() || s.isReplaceable() || s.isIn(BlockTags.LEAVES) || s.isIn(BlockTags.LOGS) || s.isIn(BlockTags.FLOWERS) || s.isOf(Blocks.CACTUS) || s.isOf(Blocks.SUGAR_CANE)
                || s.isOf(Blocks.BAMBOO))) {
            pos = pos.down();
            s = world.getBlockState(pos);
        }
        boolean natural = s.getFluidState().isEmpty() && (s.isIn(BlockTags.DIRT) || s.isIn(BlockTags.SAND)
                || s.isIn(BlockTags.BASE_STONE_OVERWORLD) || s.isIn(BlockTags.TERRACOTTA)
                || s.isOf(Blocks.SNOW_BLOCK) || s.isOf(Blocks.SANDSTONE));
        return natural ? pos.getY() : Integer.MIN_VALUE;
    }

    /** Czy w miejscu budowy nie ma niczego zbudowanego (domów, ścieżek, pól) ani części wioski. */
    private static boolean clearSite(ServerWorld world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        BlockPos.Mutable pos = new BlockPos.Mutable();
        for (int x = minX - 2; x <= maxX + 2; x++) {
            for (int z = minZ - 2; z <= maxZ + 2; z++) {
                if (!loaded(world, x, z)) {
                    return false;
                }
                if ((x & 3) == 0 && (z & 3) == 0 && world.getStructureAccessor()
                        .getStructureContaining(new BlockPos(x, minY + 3, z), StructureTags.VILLAGE).hasChildren()) {
                    return false;
                }
                for (int y = minY; y <= maxY; y++) {
                    BlockState s = world.getBlockState(pos.set(x, y, z));
                    if (!wild(s)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean wild(BlockState s) {
        return s.isAir() || s.isReplaceable() || !s.getFluidState().isEmpty() || s.isIn(BlockTags.LEAVES)
                || s.isIn(BlockTags.LOGS) || s.isIn(BlockTags.FLOWERS) || s.isIn(BlockTags.DIRT) || s.isIn(BlockTags.SAND)
                || s.isIn(BlockTags.BASE_STONE_OVERWORLD) || s.isIn(BlockTags.TERRACOTTA) || s.isIn(BlockTags.ICE)
                || s.isOf(Blocks.SNOW) || s.isOf(Blocks.SNOW_BLOCK) || s.isOf(Blocks.SANDSTONE) || s.isOf(Blocks.GRAVEL)
                || s.isOf(Blocks.CLAY) || s.isOf(Blocks.CACTUS) || s.isOf(Blocks.SUGAR_CANE) || s.isOf(Blocks.BAMBOO)
                || s.isOf(Blocks.LILY_PAD);
    }

    /** Podsypka pod niższymi miejscami działki. */
    private static void fill(ServerWorld world, int minX, int minZ, int maxX, int maxZ, int y) {
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                int h = Builder.soilHeight(world, x, z);
                BlockState top = world.getBlockState(new BlockPos(x, h, z));
                if (!top.getFluidState().isEmpty()) {
                    continue;
                }
                for (int fy = h + 1; fy < y; fy++) {
                    world.setBlockState(new BlockPos(x, fy, z), top, 2);
                }
            }
        }
    }

    // --- przystań: tył na lądzie, pomost nad wodą ---

    /** Punkty we współrzędnych szablonu przystani: ląd, woda i punkt zakotwiczenia. */
    private record Harbor(int[][] land, int[][] water, int anchorX, int anchorZ) {
    }

    private static final Harbor HARBOR = new Harbor(new int[][]{{3, 2}, {9, 2}, {6, 5}},
            new int[][]{{2, 13}, {10, 13}, {6, 17}, {1, 15}, {12, 15}}, 6, 13);
    private static final Harbor DESERT_HARBOR = new Harbor(new int[][]{{6, 1}, {12, 1}, {9, 4}},
            new int[][]{{5, 12}, {13, 12}, {9, 14}, {4, 13}, {15, 13}}, 9, 12);
    private static final int POSTS_DEPTH = 4;

    private static BlockPos placeHarbor(ServerWorld world, StructureTemplate template, BlockPos village, Harbor harbor) {
        for (int radius = 40; radius <= 140; radius += 8) {
            for (int i = 0; i < 24; i++) {
                double angle = Math.PI * i / 12;
                int x = village.getX() + (int) (radius * Math.cos(angle));
                int z = village.getZ() + (int) (radius * Math.sin(angle));
                if (!loaded(world, x, z)) {
                    continue;
                }
                int waterY = waterSurface(world, x, z);
                if (waterY == Integer.MIN_VALUE) {
                    continue;
                }
                for (BlockRotation rotation : BlockRotation.values()) {
                    int[] anchor = turn(rotation, harbor.anchorX(), harbor.anchorZ());
                    BlockPos origin = new BlockPos(x - anchor[0], waterY + 1 - POSTS_DEPTH, z - anchor[1]);
                    Vec3i size = template.getSize();
                    int[] far = turn(rotation, size.getX() - 1, size.getZ() - 1);
                    if (harborFits(world, origin, rotation, waterY, harbor)
                            && clearSite(world, Math.min(origin.getX(), origin.getX() + far[0]), waterY,
                            Math.min(origin.getZ(), origin.getZ() + far[1]),
                            Math.max(origin.getX(), origin.getX() + far[0]), origin.getY() + size.getY(),
                            Math.max(origin.getZ(), origin.getZ() + far[1]))) {
                        place(world, template, origin, rotation);
                        return new BlockPos(x, waterY + 1, z);
                    }
                }
            }
        }
        return null;
    }

    /** Wysokość bloku wody na powierzchni albo MIN_VALUE, gdy tu nie ma wody. */
    private static int waterSurface(ServerWorld world, int x, int z) {
        int y = world.getTopY(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
        return world.getBlockState(new BlockPos(x, y, z)).isOf(Blocks.WATER) ? y : Integer.MIN_VALUE;
    }

    private static boolean harborFits(ServerWorld world, BlockPos origin, BlockRotation rotation, int waterY, Harbor harbor) {
        for (int[] p : harbor.water()) {
            int[] t = turn(rotation, p[0], p[1]);
            int x = origin.getX() + t[0];
            int z = origin.getZ() + t[1];
            if (!loaded(world, x, z) || waterSurface(world, x, z) != waterY) {
                return false;
            }
        }
        for (int[] p : harbor.land()) {
            int[] t = turn(rotation, p[0], p[1]);
            int x = origin.getX() + t[0];
            int z = origin.getZ() + t[1];
            if (!loaded(world, x, z)) {
                return false;
            }
            int h = naturalHeight(world, x, z);
            if (h == Integer.MIN_VALUE || h < waterY - 1 || h > waterY + 2) {
                return false;
            }
        }
        return true;
    }
}
