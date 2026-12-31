package pl.filip.szlaki;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.registry.tag.StructureTags;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.ClickEvent;
import net.minecraft.util.Formatting;
import net.minecraft.world.Heightmap;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Szlaki implements ModInitializer {
    static final Logger LOG = LoggerFactory.getLogger("karczmy");

    /** Punkty wokół gracza, w których szukamy wiosek (po jednym co 5 sekund). */
    private static final int[][] SCAN = {
            {0, 0}, {500, 0}, {-500, 0}, {0, 500}, {0, -500},
            {500, 500}, {-500, 500}, {500, -500}, {-500, -500},
            {1000, 0}, {-1000, 0}, {0, 1000}, {0, -1000},
            {1000, 1000}, {-1000, 1000}, {1000, -1000}, {-1000, -1000}
    };
    private int ticks = 0;
    private int scanIndex = 0;
    private int workshopAttempt = 0;

    @Override
    public void onInitialize() {
        KnightEntity.register();
        CaravanVillager.register();
        Caravans.register();
        Workshops.register();
        Jobs.register();
        Villages.register();
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> Planner.cancelAll());
        ServerTickEvents.END_WORLD_TICK.register(this::tick);
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(CommandManager.literal("szlaki")
                        .requires(source -> source.hasPermissionLevel(2))
                        .executes(context -> list(context.getSource()))));
    }

    private void tick(ServerWorld world) {
        if (world.getRegistryKey() != World.OVERWORLD || world.getPlayers().isEmpty()) {
            return;
        }
        ticks++;
        RoadState state = RoadState.get(world);
        Villages.drain(world, state);
        if (ticks % 100 == 0) {
            int[] offset = SCAN[scanIndex++ % SCAN.length];
            for (ServerPlayerEntity player : world.getPlayers()) {
                BlockPos center = player.getBlockPos().add(offset[0], 0, offset[1]);
                BlockPos village = world.locateStructure(StructureTags.VILLAGE, center, 2, false);
                if (village != null) {
                    state.addVillage(village);
                }
            }
        }
        Caravans.tick(world, state, ticks);
        SeaCaravans.tick(world, state, ticks);
        Builder.checkSomeRoad(world, state);
        if (ticks % 4 == 0) {
            Builder.buildSomeRoad(world, state);
        }
        if (ticks % 10 == 3) {
            Jobs.tick(world);
        }
        if (ticks % 40 == 5) {
            Workshops.stir(world);
        }
        if (ticks % 20 == 10) {
            Workshops.tryBuild(world, state, workshopAttempt++);
        }
        if (ticks % 40 == 0) {
            Builder.buildSomeInn(world, state);
                Builder.connectInns(world, state);
        }
    }

    private int list(ServerCommandSource source) {
        RoadState state = RoadState.get(source.getServer().getOverworld());
        source.sendFeedback(() -> Text.literal("Wioski: " + state.villages.size() + ", drogi: " + state.roads.size()), false);
        for (Road road : state.roads) {
            String status = road.status == Road.OK ? "gotowa" : road.status == Road.REJECTED ? "brak przejścia (woda)"
                    : road.finder != null ? "szukam trasy (sprawdzone punkty: " + road.finder.expanded() + ")" : "w kolejce";
            String inn = road.inn == null ? "" : ", karczma: " + road.inn.getX() + " " + road.inn.getZ();
            String line = String.format("%d %d -> %d %d (%d m): %s%s, odcinki: %d",
                    road.a.getX(), road.a.getZ(), road.b.getX(), road.b.getZ(), (int) road.length(), status, inn,
                    road.builtChunks.size());
            if (road.status != Road.OK) {
                source.sendFeedback(() -> Text.literal(line), false);
                continue;
            }
            // Kliknięcie teleportuje na drogę, kawałek za pierwszą wioską.
            double[] p = road.point(Math.min(0.5, 80.0 / road.length()));
            ServerWorld world = source.getServer().getOverworld();
            int x = (int) Math.floor(p[0]);
            int z = (int) Math.floor(p[1]);
            int y = world.getChunkManager().getChunkGenerator().getHeight(x, z, Heightmap.Type.WORLD_SURFACE_WG,
                    world, world.getChunkManager().getNoiseConfig()) + 8;
            String command = "/tp @s " + x + " " + y + " " + z;
            source.sendFeedback(() -> Text.literal(line + "  [TELEPORT]").styled(style -> style
                    .withColor(Formatting.GREEN)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))), false);
        }
        ServerWorld overworld = source.getServer().getOverworld();
        for (Road road : state.roads) {
            double[] p = Caravans.position(overworld, road);
            if (p == null) {
                continue;
            }
            int x = (int) Math.floor(p[0]);
            int z = (int) Math.floor(p[1]);
            int y = overworld.getChunkManager().getChunkGenerator().getHeight(x, z, Heightmap.Type.WORLD_SURFACE_WG,
                    overworld, overworld.getChunkManager().getNoiseConfig()) + 8;
            String command = "/tp @s " + x + " " + y + " " + z;
            source.sendFeedback(() -> Text.literal("Karawana: " + x + " " + z + "  [TELEPORT]").styled(style -> style
                    .withColor(Formatting.GOLD)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))), false);
        }
        SeaCaravans.list(source, overworld);
        for (String workshop : state.workshops) {
            source.sendFeedback(() -> Text.literal(workshop), false);
        }
        long ready = state.roads.stream().filter(r -> r.status == Road.OK).count();
        long rejected = state.roads.stream().filter(r -> r.status == Road.REJECTED).count();
        source.sendFeedback(() -> Text.literal("Drogi gotowe: " + ready + ", odrzucone: " + rejected
                + ", jeszcze liczone: " + (state.roads.size() - ready - rejected)
                + (Planner.lastError == null ? "" : ", BŁĄD: " + Planner.lastError)), false);
        return state.roads.size();
    }
}
