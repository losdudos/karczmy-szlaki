package pl.filip.szlaki;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.StructureTags;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.StructureStart;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.gen.structure.Structure;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;

/** Zapamiętuje każdą wioskę, której chunk się wczytał - także z modów. */
final class Villages {
    private static final Queue<BlockPos> FOUND = new ArrayDeque<>();

    private Villages() {
    }

    static void register() {
        ServerChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
            if (world.getRegistryKey() != World.OVERWORLD) {
                return;
            }
            Registry<Structure> registry = world.getRegistryManager().get(RegistryKeys.STRUCTURE);
            for (Map.Entry<Structure, StructureStart> entry : chunk.getStructureStarts().entrySet()) {
                if (entry.getValue().hasChildren() && isVillage(registry, entry.getKey())) {
                    FOUND.add(chunk.getPos().getStartPos());
                }
            }
        });
    }

    private static boolean isVillage(Registry<Structure> registry, Structure structure) {
        if (registry.getEntry(structure).isIn(StructureTags.VILLAGE)) {
            return true;
        }
        Identifier id = registry.getId(structure);
        if (id == null) {
            return false;
        }
        String path = id.getPath();
        return (path.contains("village") || path.contains("capital")) && !path.contains("pillager")
                && !path.contains("outpost");
    }

    static void drain(ServerWorld world, RoadState state) {
        BlockPos pos;
        while ((pos = FOUND.poll()) != null) {
            state.addVillage(pos);
        }
    }
}
