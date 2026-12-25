package pl.filip.szlaki;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.PersistentState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Znane wioski i drogi, zapisywane razem ze światem. */
final class RoadState extends PersistentState {
    final List<BlockPos> villages = new ArrayList<>();
    final List<Road> roads = new ArrayList<>();

    static RoadState get(ServerWorld world) {
        return world.getPersistentStateManager().getOrCreate(RoadState::read, RoadState::new, "karczmy_szlaki2");
    }

    /** Dodaje wioskę i prowadzi drogi do (najwyżej) dwóch najbliższych znanych. */
    void addVillage(BlockPos pos) {
        for (BlockPos other : villages) {
            if (distance(other, pos) < 96.0) {
                return;
            }
        }
        villages.stream()
                .filter(other -> distance(other, pos) < 900.0)
                .sorted(Comparator.comparingDouble((BlockPos other) -> distance(other, pos)))
                .limit(2)
                .forEach(other -> roads.add(new Road(other, pos)));
        villages.add(pos);
        markDirty();
    }

    private static double distance(BlockPos a, BlockPos b) {
        return Math.hypot(a.getX() - b.getX(), a.getZ() - b.getZ());
    }

    private static RoadState read(NbtCompound nbt) {
        RoadState state = new RoadState();
        for (long v : nbt.getLongArray("villages")) {
            state.villages.add(BlockPos.fromLong(v));
        }
        NbtList list = nbt.getList("roads", NbtElement.COMPOUND_TYPE);
        for (int i = 0; i < list.size(); i++) {
            NbtCompound c = list.getCompound(i);
            Road road = new Road(BlockPos.fromLong(c.getLong("a")), BlockPos.fromLong(c.getLong("b")));
            for (long chunk : c.getLongArray("chunks")) {
                road.builtChunks.add(chunk);
            }
            road.innDone = c.getBoolean("inn");
            road.status = c.getInt("status");
            road.bend = c.getInt("bend");
            if (c.contains("innPos")) {
                road.inn = BlockPos.fromLong(c.getLong("innPos"));
            }
            state.roads.add(road);
        }
        return state;
    }

    @Override
    public NbtCompound writeNbt(NbtCompound nbt) {
        nbt.putLongArray("villages", villages.stream().mapToLong(BlockPos::asLong).toArray());
        NbtList list = new NbtList();
        for (Road road : roads) {
            NbtCompound c = new NbtCompound();
            c.putLong("a", road.a.asLong());
            c.putLong("b", road.b.asLong());
            c.putLongArray("chunks", road.builtChunks.stream().mapToLong(Long::longValue).toArray());
            c.putBoolean("inn", road.innDone);
            c.putInt("status", road.status);
            c.putInt("bend", road.bend);
            if (road.inn != null) {
                c.putLong("innPos", road.inn.asLong());
            }
            list.add(c);
        }
        nbt.put("roads", list);
        return nbt;
    }
}
