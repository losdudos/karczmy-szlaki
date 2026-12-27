package pl.filip.szlaki;

import net.minecraft.block.BlockState;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Szuka w karczmie drzwi i miejsc wewnątrz dla kupców z karawany. */
final class InnNight {
    /** outside: punkt przed drzwiami; beds: miejsca w środku. */
    record Place(BlockPos outside, List<BlockPos> beds) {
    }

    private InnNight() {
    }

    static Place find(ServerWorld world, Road road) {
        BlockPos inn = road.inn;
        for (int x = inn.getX() - 32; x <= inn.getX() + 32; x += 16) {
            for (int z = inn.getZ() - 32; z <= inn.getZ() + 32; z += 16) {
                if (!Builder.loaded(world, x >> 4, z >> 4)) {
                    return null;
                }
            }
        }
        // Drzwi najbliższe drodze, za którymi jest wnętrze.
        List<BlockPos> doors = new ArrayList<>();
        for (BlockPos pos : BlockPos.iterate(inn.add(-24, -2, -24), inn.add(24, 12, 24))) {
            BlockState state = world.getBlockState(pos);
            if (state.getBlock() instanceof DoorBlock && state.get(DoorBlock.HALF) == DoubleBlockHalf.LOWER) {
                doors.add(pos.toImmutable());
            }
        }
        doors.sort(java.util.Comparator.comparingDouble(d -> d.getSquaredDistance(road.stop.getX(), d.getY(),
                road.stop.getZ())));
        for (BlockPos door : doors) {
            List<BlockPos> beds = inside(world, door);
            if (beds.size() < 4) {
                continue;
            }
            Direction facing = world.getBlockState(door).get(DoorBlock.FACING);
            BlockPos one = door.offset(facing);
            BlockPos two = door.offset(facing.getOpposite());
            BlockPos out = one.getSquaredDistance(road.stop.getX(), one.getY(), road.stop.getZ())
                    < two.getSquaredDistance(road.stop.getX(), two.getY(), road.stop.getZ()) ? one : two;
            int dx = out.getX() - door.getX();
            int dz = out.getZ() - door.getZ();
            BlockPos far = door.add(dx * 5, 0, dz * 5);
            BlockPos yard = new BlockPos(far.getX(), Builder.soilHeight(world, far.getX(), far.getZ()) + 1, far.getZ());
            return new Place(yard, beds);
        }
        return null;
    }

    /** Miejsce przed karczmą dla strażników i zwierząt. */
    static BlockPos yard(ServerWorld world, Place place, int index) {
        int x = place.outside().getX() + (index % 4) * 2 - 3;
        int z = place.outside().getZ() + (index / 4) * 2;
        return index == 0 ? place.outside() : new BlockPos(x, Builder.soilHeight(world, x, z) + 1, z);
    }

    private static boolean open(ServerWorld world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        return state.getBlock() instanceof DoorBlock || state.getCollisionShape(world, pos).isEmpty()
                && state.getFluidState().isEmpty();
    }

    /** Pod dachem i ze ścianami co najmniej z trzech stron. */
    private static boolean indoors(ServerWorld world, BlockPos pos) {
        if (world.isSkyVisible(pos)) {
            return false;
        }
        int walls = 0;
        for (Direction dir : Direction.Type.HORIZONTAL) {
            for (int i = 1; i <= 10; i++) {
                if (!open(world, pos.up().offset(dir, i))) {
                    walls++;
                    break;
                }
            }
        }
        return walls >= 3;
    }

    /** Miejsca, do których da się dojść od drzwi, leżące we wnętrzu. */
    private static List<BlockPos> inside(ServerWorld world, BlockPos door) {
        Deque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> seen = new HashSet<>();
        List<BlockPos> spots = new ArrayList<>();
        queue.add(door);
        seen.add(door);
        while (!queue.isEmpty() && seen.size() < 300 && spots.size() < 8) {
            BlockPos pos = queue.poll();
            if (pos.getManhattanDistance(door) >= 3 && indoors(world, pos)
                    && !(world.getBlockState(pos).getBlock() instanceof DoorBlock)
                    && spots.stream().allMatch(s -> s.getManhattanDistance(pos) >= 2)) {
                spots.add(pos);
            }
            for (Direction dir : Direction.Type.HORIZONTAL) {
                for (int dy = 0; dy >= -1; dy--) {
                    BlockPos next = pos.offset(dir).up(dy);
                    if (open(world, next) && open(world, next.up()) && !open(world, next.down())
                            && next.getManhattanDistance(door) <= 14 && seen.add(next)) {
                        queue.add(next);
                    }
                }
            }
        }
        return spots;
    }
}
