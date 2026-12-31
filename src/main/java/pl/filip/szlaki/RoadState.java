package pl.filip.szlaki;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.PersistentState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.List;

/** Znane wioski i drogi, zapisywane razem ze światem. */
final class RoadState extends PersistentState {
    final List<BlockPos> villages = new ArrayList<>();
    final List<Road> roads = new ArrayList<>();
    /** Które budynki specjalne ma już wioska (bity wg Workshops.KINDS). */
    final Map<Long, Integer> workshopMask = new HashMap<>();
    final List<String> workshops = new ArrayList<>();
    /** Karczmy z generacji świata: środek -> punkty ścieżki od drogi do drzwi. */
    final Map<Long, Inn> inns = new HashMap<>();

    /** facing: 0 południe (+z), 1 zachód, 2 północ, 3 wschód. */
    record Inn(BlockPos center, BlockPos front, int facing, int halfWidth) {
    }

    static RoadState get(ServerWorld world) {
        return world.getPersistentStateManager().getOrCreate(RoadState::read, RoadState::new, "karczmy_szlaki3");
    }

    /** Dodaje wioskę i prowadzi drogi do najbliższych znanych. */
    void addVillage(BlockPos pos) {
        for (BlockPos other : villages) {
            if (distance(other, pos) < 96.0) {
                return;
            }
        }
        villages.add(pos);
        link(pos);
        markDirty();
    }

    /** Łączy wioskę z maksymalnie czterema najbliższymi (do 2500 bloków), bez powtórek. */
    private void link(BlockPos pos) {
        villages.stream()
                .filter(other -> !other.equals(pos) && distance(other, pos) < 2500.0)
                .sorted(Comparator.comparingDouble((BlockPos other) -> distance(other, pos)))
                .limit(4)
                .filter(other -> roads.stream().noneMatch(r ->
                        (r.a.equals(pos) && r.b.equals(other)) || (r.a.equals(other) && r.b.equals(pos))))
                .forEach(other -> roads.add(new Road(other, pos)));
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
            NbtList gaps = c.getList("canyons", NbtElement.COMPOUND_TYPE);
            for (int k = 0; k < gaps.size(); k++) {
                NbtCompound g = gaps.getCompound(k);
                Bridges.Bridge b = new Bridges.Bridge();
                b.canyon = true;
                b.from = g.getDouble("from");
                b.to = g.getDouble("to");
                b.x0 = g.getDouble("x0");
                b.z0 = g.getDouble("z0");
                b.x1 = g.getDouble("x1");
                b.z1 = g.getDouble("z1");
                b.level = g.getInt("y0");
                b.endLevel = g.getInt("y1");
                road.canyons.add(b);
            }
            // Starsze drogi przechodzimy jeszcze raz, żeby dostały mosty nad wąwozami.
            if (nbt.getInt("v") < 3) {
                road.builtChunks.clear();
            }
            road.status = c.getInt("status");
            // Drogi bez zapisanego przebiegu (starsze wersje) szukamy od nowa.
            int[] path = c.getIntArray("path");
            if (path.length >= 4) {
                road.setPath(path);
            } else {
                road.status = Road.CHECKING;
            }
            // Po wydłużeniu mostów jeszcze raz sprawdzamy odrzucone trasy.
            if (nbt.getInt("v") < 6 && road.status == Road.REJECTED) {
                road.status = Road.CHECKING;
            }
            if (c.contains("innPos")) {
                road.inn = BlockPos.fromLong(c.getLong("innPos"));
            }
            if (c.contains("stop")) {
                road.stop = BlockPos.fromLong(c.getLong("stop"));
                road.door = BlockPos.fromLong(c.getLong("door"));
                road.spur = c.getBoolean("spur");
            }
            // Od v5 droga ma szerszy, oczyszczony z drzew przejazd - kładziemy ją jeszcze raz.
            if (nbt.getInt("v") < 5) {
                road.builtChunks.clear();
            }
            state.roads.add(road);
        }
        long[] inns = nbt.getLongArray("jigsawInns");
        for (int i = 0; i + 3 < inns.length; i += 4) {
            Inn inn = new Inn(BlockPos.fromLong(inns[i]), BlockPos.fromLong(inns[i + 1]),
                    (int) inns[i + 2], (int) inns[i + 3]);
            state.inns.put(inns[i], inn);
        }
        state.villages.forEach(state::link);
        long[] keys = nbt.getLongArray("wsVillages");
        int[] masks = nbt.getIntArray("wsMasks");
        for (int i = 0; i < Math.min(keys.length, masks.length); i++) {
            state.workshopMask.put(keys[i], masks[i]);
        }
        NbtList names = nbt.getList("wsList", NbtElement.STRING_TYPE);
        for (int i = 0; i < names.size(); i++) {
            state.workshops.add(names.getString(i));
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
            NbtList gaps = new NbtList();
            for (Bridges.Bridge b : road.canyons) {
                NbtCompound g = new NbtCompound();
                g.putDouble("from", b.from);
                g.putDouble("to", b.to);
                g.putDouble("x0", b.x0);
                g.putDouble("z0", b.z0);
                g.putDouble("x1", b.x1);
                g.putDouble("z1", b.z1);
                g.putInt("y0", b.level);
                g.putInt("y1", b.endLevel);
                gaps.add(g);
            }
            c.put("canyons", gaps);
            c.putInt("status", road.status);
            c.putIntArray("path", road.path());
            if (road.inn != null) {
                c.putLong("innPos", road.inn.asLong());
            }
            if (road.stop != null) {
                c.putLong("stop", road.stop.asLong());
                c.putLong("door", road.door.asLong());
                c.putBoolean("spur", road.spur);
            }
            list.add(c);
        }
        nbt.put("roads", list);
        nbt.putInt("v", 6);
        nbt.putLongArray("jigsawInns", inns.values().stream().flatMapToLong(i -> java.util.stream.LongStream.of(
                i.center().asLong(), i.front().asLong(), i.facing(), i.halfWidth())).toArray());
        long[] keys = workshopMask.keySet().stream().mapToLong(Long::longValue).toArray();
        int[] masks = new int[keys.length];
        for (int i = 0; i < keys.length; i++) {
            masks[i] = workshopMask.get(keys[i]);
        }
        nbt.putLongArray("wsVillages", keys);
        nbt.putIntArray("wsMasks", masks);
        NbtList names = new NbtList();
        workshops.forEach(w -> names.add(NbtString.of(w)));
        nbt.put("wsList", names);
        return nbt;
    }
}
