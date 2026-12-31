package pl.filip.szlaki;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.registry.Registries;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;
import net.minecraft.world.PersistentState;
import net.minecraft.world.gen.chunk.ChunkGenerator;
import net.minecraft.world.gen.noise.NoiseConfig;

import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.List;
import java.util.Optional;

/**
 * Morskie karawany (prototyp): koga z modu Small Ships pływa między dwiema nadwodnymi wioskami.
 * Bez Small Ships nic się nie dzieje. Statek prowadzimy sami, bez żagli i wiatru.
 */
final class SeaCaravans extends PersistentState {
    private static final Identifier SHIP = new Identifier("smallships", "cog");
    private static final double SPEED = 0.12;            // bloki na tick
    private static final double SPAWN_RANGE = 160.0;
    private static final double DESPAWN_RANGE = 208.0;
    private static final int STAY = 1200;                // minuta postoju w porcie
    private static final int MAX_ROUTES = 24;

    private static final class Route {
        BlockPos a, b;               // wioski
        Road line;                   // przebieg po wodzie; null = nie da się dopłynąć
    }

    private final List<Route> routes = new ArrayList<>();
    private final Set<Long> inland = ConcurrentHashMap.newKeySet();  // wioski bez portu

    // --- stan chwilowy ---
    private final Map<Long, BlockPos> docks = new ConcurrentHashMap<>();
    private Future<?> task;
    private volatile Route found;
    private Entity ship;
    private Route sailing;
    private final List<MobEntity> crew = new ArrayList<>();
    private double d;
    private int dir = 1;
    private int rest = 0;
    private float yaw;

    static SeaCaravans get(ServerWorld world) {
        return world.getPersistentStateManager().getOrCreate(SeaCaravans::read, SeaCaravans::new, "karczmy_morskie4");
    }

    private static Optional<EntityType<?>> shipType() {
        return Registries.ENTITY_TYPE.getOrEmpty(SHIP);
    }

    static void tick(ServerWorld world, RoadState roads, int ticks) {
        if (shipType().isEmpty()) {
            return;
        }
        SeaCaravans sea = get(world);
        if (ticks % 4 == 2) {
            sea.plan(world, roads);
        }
        if (sea.ship != null) {
            sea.sail(world);
        } else if (ticks % 40 == 30) {
            sea.spawnNear(world);
        }
    }

    // --- wyznaczanie tras ---

    private static SeaRoute.Sea seaOf(ServerWorld world) {
        ChunkGenerator generator = world.getChunkManager().getChunkGenerator();
        NoiseConfig noise = world.getChunkManager().getNoiseConfig();
        int level = world.getSeaLevel();
        Map<Long, Boolean> cache = new ConcurrentHashMap<>();
        SeaRoute.Sea raw = (x, z) -> {
            // tylko woda na poziomie morza (bez jezior wyżej i suchych dołów)
            if (generator.getHeight(x, z, Heightmap.Type.WORLD_SURFACE_WG, world, noise) != level) {
                return false;
            }
            for (int[] o : new int[][]{{0, 0}, {6, 0}, {-6, 0}, {0, 6}, {0, -6}}) {
                // dno co najmniej 3 bloki pod poziomem morza
                if (generator.getHeight(x + o[0], z + o[1], Heightmap.Type.OCEAN_FLOOR_WG, world, noise) > level - 3) {
                    return false;
                }
            }
            return true;
        };
        return (x, z) -> cache.computeIfAbsent(((long) x << 32) | (z & 0xffffffffL), k -> raw.navigable(x, z));
    }

    /** Miejsce na port: najbliższa wiosce głęboka woda (do 256 bloków) albo null. */
    private static BlockPos dock(ServerWorld world, SeaRoute.Sea sea, BlockPos village) {
        for (int radius = 32; radius <= 256; radius += 16) {
            for (int i = 0; i < 24; i++) {
                double angle = Math.PI * i / 12;
                int x = village.getX() + (int) (radius * Math.cos(angle));
                int z = village.getZ() + (int) (radius * Math.sin(angle));
                if (sea.navigable(x, z) && openWater(sea, x, z)) {
                    return new BlockPos(x, world.getSeaLevel(), z);
                }
            }
        }
        return null;
    }

    /** Czy to większy akwen, a nie staw czy zatoczka bez wyjścia. */
    private static boolean openWater(SeaRoute.Sea sea, int x, int z) {
        java.util.ArrayDeque<int[]> queue = new java.util.ArrayDeque<>();
        java.util.HashSet<Long> seen = new java.util.HashSet<>();
        queue.add(new int[]{0, 0});
        seen.add(0L);
        while (!queue.isEmpty()) {
            int[] c = queue.poll();
            // Daleko od startu - jest dokąd płynąć.
            if (Math.abs(c[0]) >= 20 || Math.abs(c[1]) >= 20) {
                return true;
            }
            for (int[] o : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int i = c[0] + o[0];
                int j = c[1] + o[1];
                if (seen.add(((long) i << 32) | (j & 0xffffffffL))
                        && sea.navigable(x + i * SeaRoute.STEP, z + j * SeaRoute.STEP)) {
                    queue.add(new int[]{i, j});
                }
            }
        }
        return false;
    }

    private void plan(ServerWorld world, RoadState state) {
        if (task != null) {
            if (!task.isDone()) {
                return;
            }
            task = null;
            if (found != null) {
                routes.add(found);
                found = null;
            }
            markDirty();
            return;
        }
        if (routes.stream().filter(r -> r.line != null).count() >= MAX_ROUTES) {
            return;
        }
        List<BlockPos> nearest = new ArrayList<>(state.villages);
        nearest.sort(java.util.Comparator.comparingDouble((BlockPos v) -> world.getPlayers().stream()
                .mapToDouble(pl -> Math.hypot(v.getX() - pl.getX(), v.getZ() - pl.getZ()))
                .min().orElse(0)));
        for (BlockPos a : nearest) {
            if (inland.contains(a.asLong())) {
                continue;
            }
            List<BlockPos> others = new ArrayList<>(state.villages);
            others.sort(java.util.Comparator.comparingDouble((BlockPos v) ->
                    Math.hypot(v.getX() - a.getX(), v.getZ() - a.getZ())));
            for (BlockPos b : others) {
                double distance = Math.hypot(a.getX() - b.getX(), a.getZ() - b.getZ());
                if (a.equals(b) || distance > 2500 || inland.contains(b.asLong())
                        || routes.stream().anyMatch(r -> (r.a.equals(a) && r.b.equals(b)) || (r.a.equals(b) && r.b.equals(a)))) {
                    continue;
                }
                search(world, a, b);
                return;
            }
        }
    }

    /** Porty i trasa między parą wiosek, liczone w osobnym wątku. */
    private void search(ServerWorld world, BlockPos a, BlockPos b) {
        SeaRoute.Sea sea = seaOf(world);
        task = Planner.submitSea(cancelled -> {
            BlockPos from = docks.computeIfAbsent(a.asLong(), k -> dock(world, sea, a));
            BlockPos to = from == null ? null : docks.computeIfAbsent(b.asLong(), k -> dock(world, sea, b));
            if (from == null || to == null) {
                inland.add((from == null ? a : b).asLong());
                return;
            }
            SeaRoute finder = new SeaRoute(from.getX(), from.getZ(), to.getX(), to.getZ(), sea);
            while (!finder.done() && !cancelled.get()) {
                finder.work(200_000_000L);
            }
            if (cancelled.get()) {
                return;
            }
            Route route = new Route();
            route.a = a;
            route.b = b;
            List<int[]> path = finder.path();
            if (path != null && path.size() >= 3) {
                route.line = new Road(a, b);
                route.line.setPath(path);
            }
            found = route;
        });
    }

    // --- statek ---

    private static double virtual(ServerWorld world, Road line) {
        double phase = (world.getTime() * SPEED + Math.floorMod(line.a.asLong() ^ line.b.asLong(), 100000L))
                % (line.length() * 2);
        return phase < 0 ? phase + line.length() * 2 : phase;
    }

    private static double[] where(ServerWorld world, Road line) {
        double phase = virtual(world, line);
        double d = phase <= line.length() ? phase : line.length() * 2 - phase;
        return new double[]{d, phase <= line.length() ? 1 : -1};
    }

    private static boolean playerWithin(ServerWorld world, double[] p, double range) {
        for (ServerPlayerEntity player : world.getPlayers()) {
            if (Math.hypot(player.getX() - p[0], player.getZ() - p[1]) < range) {
                return true;
            }
        }
        return false;
    }

    private void spawnNear(ServerWorld world) {
        for (Route route : routes) {
            if (route.line == null) {
                continue;
            }
            double[] at = where(world, route.line);
            double[] p = route.line.point(at[0] / route.line.length());
            // Gracz przy porcie: statek stoi tam na postoju, zamiast czekać aż przypłynie.
            boolean moored = false;
            for (int end = 0; end <= 1; end++) {
                double[] port = route.line.point(end);
                if (playerWithin(world, port, SPAWN_RANGE)) {
                    p = port;
                    at = new double[]{end * route.line.length(), end == 0 ? 1 : -1};
                    moored = true;
                    break;
                }
            }
            int x = MathHelper.floor(p[0]);
            int z = MathHelper.floor(p[1]);
            if (!playerWithin(world, p, SPAWN_RANGE) || !Builder.loaded(world, x >> 4, z >> 4)
                    || world.getBlockState(new BlockPos(x, world.getSeaLevel() - 1, z)).getFluidState().isEmpty()) {
                continue;
            }
            Entity entity = shipType().get().create(world);
            if (entity == null) {
                return;
            }
            sailing = route;
            d = at[0];
            dir = (int) at[1];
            rest = moored ? STAY : 0;
            yaw = heading();
            entity.refreshPositionAndAngles(p[0] + 0.5, world.getSeaLevel() - 0.3, p[1] + 0.5, yaw, 0);
            Caravans.mark(entity);
            world.spawnEntity(entity);
            ship = entity;
            board(world);
            return;
        }
    }

    private void board(ServerWorld world) {
        BlockPos home = dir > 0 ? sailing.a : sailing.b;
        for (int i = 0; i < 2; i++) {
            seat(world, Caravans.seaMerchant(world, home));
        }
        for (int i = 0; i < 2; i++) {
            KnightEntity knight = KnightEntity.TYPE.create(world);
            if (knight != null) {
                knight.joinCaravan();
                knight.setCustomName(Text.literal("Strażnik statku"));
                seat(world, knight);
            }
        }
    }

    private void seat(ServerWorld world, MobEntity mob) {
        if (mob == null) {
            return;
        }
        mob.refreshPositionAndAngles(ship.getX(), ship.getY() + 1, ship.getZ(), yaw, 0);
        mob.setPersistent();
        Caravans.mark(mob);
        world.spawnEntity(mob);
        if (mob.startRiding(ship)) {
            crew.add(mob);
        } else {
            Szlaki.LOG.warn("Nie udało się posadzić załogi na statku: {}", mob.getName().getString());
            mob.discard();
        }
    }

    private float heading() {
        double t = d / sailing.line.length();
        double ahead = 12.0 / sailing.line.length();
        double[] p = sailing.line.point(t - dir * ahead * 0.5);
        double[] q = sailing.line.point(t + dir * ahead);
        return (float) Math.toDegrees(Math.atan2(-(q[0] - p[0]), q[1] - p[1]));
    }

    private void sail(ServerWorld world) {
        if (ship.isRemoved()) {
            release(true);
            return;
        }
        // Gracz przy sterze przejmuje statek - przestajemy nim sterować.
        if (ship.getControllingPassenger() instanceof PlayerEntity) {
            release(false);
            return;
        }
        double[] p = sailing.line.point(d / sailing.line.length());
        boolean aboard = ship.getPassengerList().stream().anyMatch(e -> e instanceof PlayerEntity);
        if (!aboard && !playerWithin(world, p, DESPAWN_RANGE)) {
            release(true);
            return;
        }
        int ahead = MathHelper.floor(p[0]) >> 4;
        boolean loaded = Builder.loaded(world, ahead, MathHelper.floor(p[1]) >> 4);
        if (rest > 0) {
            rest--;
        } else if (loaded) {
            d += dir * SPEED;
            if (d >= sailing.line.length() || d <= 0) {
                d = MathHelper.clamp(d, 0, sailing.line.length());
                dir = -dir;
                rest = STAY;
            }
        }
        // Obrót najwyżej o 1,5 stopnia na tick, żeby statek nie szarpał.
        if (rest == 0) {
            yaw += MathHelper.clamp(MathHelper.wrapDegrees(heading() - yaw), -1.5f, 1.5f);
        }
        p = sailing.line.point(d / sailing.line.length());
        ship.updatePositionAndAngles(p[0] + 0.5, world.getSeaLevel() - 0.3, p[1] + 0.5, yaw, 0);
        ship.setVelocity(Vec3d.ZERO);
        sails((byte) (rest > 0 ? 0 : 2));
    }

    /** Żagle są tylko dla wyglądu; metoda należy do Small Ships, więc wołamy ją przez refleksję. */
    private void sails(byte state) {
        try {
            ship.getClass().getMethod("setSailState", byte.class).invoke(ship, state);
        } catch (ReflectiveOperationException ignored) {
            // inna wersja moda - statek płynie ze zwiniętymi żaglami
        }
    }

    private void release(boolean discard) {
        if (discard) {
            for (MobEntity mob : crew) {
                mob.stopRiding();
                Caravans.unmark(mob);
                mob.discard();
            }
            Caravans.unmark(ship);
            ship.discard();
        }
        crew.clear();
        ship = null;
        // Po przejęciu przez gracza nie tworzymy drugiego statku na tej samej trasie.
        if (!discard) {
            routes.remove(sailing);
            sailing.line = null;
            routes.add(sailing);
            markDirty();
        }
        sailing = null;
    }

    // --- komenda /szlaki ---

    static void list(ServerCommandSource source, ServerWorld world) {
        if (shipType().isEmpty()) {
            source.sendFeedback(() -> Text.literal("Morskie karawany: brak modu Small Ships"), false);
            return;
        }
        SeaCaravans sea = get(world);
        long ok = sea.routes.stream().filter(r -> r.line != null).count();
        source.sendFeedback(() -> Text.literal("Szlaki morskie: " + ok
                + (sea.task != null ? " (szukam kolejnego)" : "")
                + ", sprawdzone pary wiosek: " + sea.routes.size()
                + " (bez przejścia wodą: " + (sea.routes.size() - ok) + "), wioski bez portu: " + sea.inland.size()), false);
        for (Route route : sea.routes) {
            if (route.line == null) {
                continue;
            }
            double d = route == sea.sailing ? sea.d : where(world, route.line)[0];
            double[] p = route.line.point(d / route.line.length());
            int x = MathHelper.floor(p[0]);
            int z = MathHelper.floor(p[1]);
            String line = String.format("Statek: %d %d -> %d %d, teraz %d %d", route.a.getX(), route.a.getZ(),
                    route.b.getX(), route.b.getZ(), x, z);
            String command = "/tp @s " + x + " " + (world.getSeaLevel() + 14) + " " + z;
            source.sendFeedback(() -> Text.literal(line + "  [TELEPORT]").styled(style -> style
                    .withColor(Formatting.AQUA)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))), false);
        }
    }

    // --- zapis ---

    private static SeaCaravans read(NbtCompound nbt) {
        SeaCaravans sea = new SeaCaravans();
        NbtList list = nbt.getList("routes", NbtElement.COMPOUND_TYPE);
        for (int i = 0; i < list.size(); i++) {
            NbtCompound c = list.getCompound(i);
            Route route = new Route();
            route.a = BlockPos.fromLong(c.getLong("a"));
            route.b = BlockPos.fromLong(c.getLong("b"));
            int[] path = c.getIntArray("path");
            if (path.length >= 4) {
                route.line = new Road(route.a, route.b);
                route.line.setPath(path);
            }
            sea.routes.add(route);
        }
        for (long v : nbt.getLongArray("inland")) {
            sea.inland.add(v);
        }
        return sea;
    }

    @Override
    public NbtCompound writeNbt(NbtCompound nbt) {
        NbtList list = new NbtList();
        for (Route route : routes) {
            NbtCompound c = new NbtCompound();
            c.putLong("a", route.a.asLong());
            c.putLong("b", route.b.asLong());
            if (route.line != null) {
                c.putIntArray("path", route.line.path());
            }
            list.add(c);
        }
        nbt.put("routes", list);
        nbt.putLongArray("inland", inland.stream().mapToLong(Long::longValue).toArray());
        return nbt;
    }
}
