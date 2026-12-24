package pl.filip.szlaki;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.PersistentState;

import java.util.ArrayList;
import java.util.List;

/** Znane wioski i drogi, zapisywane razem ze światem. */
final class RoadState extends PersistentState {
    final List<BlockPos> villages = new ArrayList<>();
    final List<Road> roads = new ArrayList<>();

    static RoadState get(ServerWorld world) {
        return world.getPersistentStateManager().getOrCreate(RoadState::read, RoadState::new, "karczmy_szlaki");
    }

    /** Dodaje wioskę i łączy ją z najbliższą znaną, jeśli nie jest za daleko. */
    void addVillage(BlockPos pos) {
        BlockPos nearest = null;
        double best = 900.0;
        for (BlockPos other : villages) {
            double d = Math.hypot(other.getX() - pos.getX(), other.getZ() - pos.getZ());
            if (d < 96.0) {
                return;
            }
            if (d < best) {
                best = d;
                nearest = other;
            }
        }
        villages.add(pos);
        if (nearest != null) {
            roads.add(new Road(nearest, pos));
        }
        markDirty();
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
            list.add(c);
        }
        nbt.put("roads", list);
        return nbt;
    }
}
