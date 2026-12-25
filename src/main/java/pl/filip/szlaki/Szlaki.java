package pl.filip.szlaki;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.registry.tag.StructureTags;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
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
            {500, 500}, {-500, 500}, {500, -500}, {-500, -500}
    };
    private int ticks = 0;
    private int scanIndex = 0;
    private int workshopAttempt = 0;

    @Override
    public void onInitialize() {
        KnightEntity.register();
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
        if (ticks % 2 == 0) {
            Builder.checkSomeRoad(world, state);
        }
        if (ticks % 4 == 0) {
            Builder.buildSomeRoad(world, state);
        }
        if (ticks % 20 == 10) {
            Workshops.tryBuild(world, state, workshopAttempt++);
        }
        if (ticks % 40 == 0) {
            Builder.buildSomeInn(world, state);
        }
    }

    private int list(ServerCommandSource source) {
        RoadState state = RoadState.get(source.getServer().getOverworld());
        source.sendFeedback(() -> Text.literal("Wioski: " + state.villages.size() + ", drogi: " + state.roads.size()), false);
        for (Road road : state.roads) {
            String status = road.status == Road.OK ? "gotowa" : road.status == Road.REJECTED ? "brak przejścia (woda)" : "sprawdzam";
            String inn = road.inn == null ? "" : ", karczma: " + road.inn.getX() + " " + road.inn.getZ();
            String line = String.format("%d %d -> %d %d (%d m): %s%s",
                    road.a.getX(), road.a.getZ(), road.b.getX(), road.b.getZ(), (int) road.length(), status, inn)
                    + ", zbudowane odcinki: " + road.builtChunks.size();
            source.sendFeedback(() -> Text.literal(line), false);
        }
        for (String workshop : state.workshops) {
            source.sendFeedback(() -> Text.literal(workshop), false);
        }
        return state.roads.size();
    }
}
