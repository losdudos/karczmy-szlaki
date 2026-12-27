package pl.filip.szlaki;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.StructureTags;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.StructurePiece;
import net.minecraft.structure.StructureStart;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockBox;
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

    private static final Queue<RoadState.Inn> INNS = new ArrayDeque<>();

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
                Identifier id = registry.getId(entry.getKey());
                if (entry.getValue().hasChildren() && id != null && id.getNamespace().equals("karczmy")) {
                    INNS.add(inn(entry.getValue()));
                }
            }
        });
    }

    /** Środek karczmy i punkt przed drzwiami (drzwi szablonu patrzą na +z). */
    private static RoadState.Inn inn(StructureStart start) {
        StructurePiece piece = start.getChildren().get(0);
        BlockBox box = piece.getBoundingBox();
        BlockRotation rotation = piece.getRotation();
        int facing = rotation == BlockRotation.CLOCKWISE_90 ? 1 : rotation == BlockRotation.CLOCKWISE_180 ? 2
                : rotation == BlockRotation.COUNTERCLOCKWISE_90 ? 3 : 0;
        int cx = (box.getMinX() + box.getMaxX()) / 2;
        int cz = (box.getMinZ() + box.getMaxZ()) / 2;
        BlockPos center = new BlockPos(cx, box.getMinY(), cz);
        BlockPos front = switch (facing) {
            case 1 -> new BlockPos(box.getMinX() - 1, box.getMinY(), cz);
            case 2 -> new BlockPos(cx, box.getMinY(), box.getMinZ() - 1);
            case 3 -> new BlockPos(box.getMaxX() + 1, box.getMinY(), cz);
            default -> new BlockPos(cx, box.getMinY(), box.getMaxZ() + 1);
        };
        int width = facing % 2 == 0 ? box.getBlockCountX() : box.getBlockCountZ();
        return new RoadState.Inn(center, front, facing, width / 2);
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
        RoadState.Inn inn;
        while ((inn = INNS.poll()) != null) {
            if (state.inns.putIfAbsent(inn.center().asLong(), inn) == null) {
                state.markDirty();
            }
        }
    }
}
