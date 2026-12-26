package pl.filip.szlaki;

import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.LeavesBlock;
import net.minecraft.entity.ai.brain.MemoryModuleType;
import net.minecraft.entity.ai.brain.WalkTarget;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.StructureTags;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.PersistentState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Zlecenia dla drwala i sztygara: kucnij i kliknij ich prawym, trzymając szmaragdy. */
final class Jobs extends PersistentState {
    private static final int PRICE = 8;
    private static final int TREES = 6;
    private static final int LAYERS = 10;
    private static final int LOWEST = -48;
    private static final int GALLERY = 40;

    private static final class Job {
        boolean active;          // praca trwa
        BlockPos home;           // stanowisko mieszkańca
        BlockPos shaft;          // narożnik szybu (sztygar ze starej kopalni)
        BlockPos face;           // znacznik przodka w komorze (sztygar z kopalni ze zjazdem)
        int depth;               // ile warstw szybu już wykopano
        int left;                // ile drzew / warstw zostało
        int wait;                // ticki do następnej czynności
        int walking;             // jak długo idzie do celu
        int ores;                // prawdziwe rudy z tego zlecenia
        BlockPos target;         // drzewo
        final List<ItemStack> loot = new ArrayList<>();
    }

    private final Map<UUID, Job> jobs = new HashMap<>();

    static Jobs get(ServerWorld world) {
        return world.getPersistentStateManager().getOrCreate(Jobs::read, Jobs::new, "karczmy_zlecenia");
    }

    static void register() {
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (hand != Hand.MAIN_HAND || !player.isSneaking() || !(entity instanceof VillagerEntity villager)
                    || villager.getCustomName() == null) {
                return ActionResult.PASS;
            }
            String name = villager.getCustomName().getString();
            if (!name.equals("Drwal") && !name.equals("Sztygar")) {
                return ActionResult.PASS;
            }
            if (world instanceof ServerWorld server) {
                get(server).talk(server, player, villager, name.equals("Sztygar"));
            }
            return ActionResult.SUCCESS;
        });
    }

    private static void say(PlayerEntity player, VillagerEntity villager, String text) {
        player.sendMessage(Text.literal(villager.getName().getString() + ": " + text), false);
    }

    private void talk(ServerWorld world, PlayerEntity player, VillagerEntity villager, boolean miner) {
        Job job = jobs.computeIfAbsent(villager.getUuid(), id -> new Job());
        if (job.active) {
            say(player, villager, "Jeszcze pracuję. Zostało: " + job.left + (miner ? " porcji." : " drzew.")
                    + " Pracuję tylko za dnia.");
            return;
        }
        if (!job.loot.isEmpty()) {
            job.loot.forEach(stack -> player.getInventory().offerOrDrop(stack));
            job.loot.clear();
            markDirty();
            say(player, villager, "Oto urobek.");
            return;
        }
        ItemStack held = player.getMainHandStack();
        if (!held.isOf(Items.EMERALD) || held.getCount() < PRICE) {
            say(player, villager, "Za " + PRICE + " szmaragdów " + (miner
                    ? "będę kopał w kopalni (" + LAYERS + " porcji)." : "zetnę do " + TREES + " drzew i posadzę nowe.")
                    + " Kucnij i kliknij mnie ze szmaragdami w ręce.");
            return;
        }
        // Gdy sztygar stoi jeszcze na dole, jego stanowisko zostaje takie jak przedtem.
        if (job.home == null || job.face == null || villager.getBlockPos().getY() > job.face.getY() + 5) {
            job.home = villager.getBlockPos();
        }
        if (miner) {
            BlockPos face = findFace(world, job.home);
            if (face != null) {
                if (!face.equals(job.face)) {
                    job.depth = 0;
                }
                job.face = face;
                job.shaft = null;
                if (blocked(world, job)) {
                    say(player, villager, "Dalej nie da się bezpiecznie kopać.");
                    return;
                }
            } else {
                job.face = null;
                if (job.shaft == null || finished(world, job)) {
                    job.shaft = findShaft(world, job.home);
                    job.depth = 0;
                }
                if (job.shaft == null) {
                    say(player, villager, "Nie mam tu gdzie kopać.");
                    return;
                }
            }
        }
        held.decrement(PRICE);
        job.active = true;
        job.left = miner ? LAYERS : TREES;
        job.ores = 0;
        job.target = null;
        job.wait = 0;
        markDirty();
        say(player, villager, "Biorę się do roboty.");
    }

    static void tick(ServerWorld world) {
        Jobs state = get(world);
        if (world.getTimeOfDay() % 24000L > 12000L) {
            // Na noc sztygar wraca z komory na górę.
            state.jobs.forEach((id, job) -> {
                if (job.active && job.face != null && world.getEntity(id) instanceof VillagerEntity villager
                        && villager.getBlockY() < job.home.getY() - 3) {
                    move(villager, job.home);
                }
            });
            return;
        }
        state.jobs.forEach((id, job) -> {
            if (job.active && world.getEntity(id) instanceof VillagerEntity villager && villager.isAlive()
                    && !villager.isSleeping()) {
                if (villager.getMainHandStack().isEmpty()) {
                    villager.setStackInHand(Hand.MAIN_HAND,
                            new ItemStack(job.shaft == null && job.face == null ? Items.IRON_AXE : Items.IRON_PICKAXE));
                }
                if (job.face != null) {
                    state.digFace(world, villager, job);
                } else if (job.shaft == null) {
                    state.chop(world, villager, job);
                } else {
                    state.dig(world, villager, job);
                }
                state.markDirty();
            }
        });
    }

    /** Idzie do celu; po zbyt długim marszu przenosi się na miejsce. */
    private static boolean walk(VillagerEntity villager, Job job, BlockPos goal) {
        if (villager.getBlockPos().getSquaredDistance(goal) <= 9) {
            job.walking = 0;
            return true;
        }
        villager.getBrain().remember(MemoryModuleType.WALK_TARGET, new WalkTarget(goal, 0.6f, 1));
        job.walking += 10;
        if (job.walking > 400) {
            villager.refreshPositionAndAngles(goal.getX() + 0.5, goal.getY(), goal.getZ() + 0.5, 0, 0);
            job.walking = 0;
        }
        return false;
    }

    private void finish(VillagerEntity villager, Job job) {
        job.active = false;
        villager.setStackInHand(Hand.MAIN_HAND, ItemStack.EMPTY);
        if (job.face != null) {
            move(villager, job.home);
        }
        villager.getBrain().remember(MemoryModuleType.WALK_TARGET, new WalkTarget(job.home, 0.6f, 1));
    }

    private static void add(Job job, ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        for (ItemStack have : job.loot) {
            if (ItemStack.canCombine(have, stack) && have.getCount() + stack.getCount() <= have.getMaxCount()) {
                have.increment(stack.getCount());
                return;
            }
        }
        job.loot.add(stack.copy());
    }

    // --- drwal ---

    private void chop(ServerWorld world, VillagerEntity villager, Job job) {
        if (job.target == null) {
            job.target = findTree(world, job.home);
            if (job.target == null) {
                if (job.left == TREES) {
                    add(job, new ItemStack(Items.EMERALD, PRICE));   // nic nie ściął - zwrot
                }
                finish(villager, job);
                return;
            }
            job.wait = 80;
        }
        BlockPos stand = job.target.offset(Direction.NORTH);
        if (!walk(villager, job, stand)) {
            return;
        }
        if (job.wait > 0) {
            job.wait -= 10;
            villager.swingHand(Hand.MAIN_HAND);
            world.playSound(null, job.target, SoundEvents.BLOCK_WOOD_HIT, SoundCategory.BLOCKS, 1.0f, 0.8f);
            return;
        }
        List<BlockPos> tree = tree(world, job.target);
        if (tree != null) {
            Block sapling = saplingFor(world.getBlockState(job.target));
            List<BlockPos> bases = new ArrayList<>();
            for (BlockPos pos : tree) {
                if (world.getBlockState(pos.down()).isIn(BlockTags.DIRT)) {
                    bases.add(pos);
                }
            }
            for (BlockPos pos : tree) {
                add(job, new ItemStack(world.getBlockState(pos).getBlock()));
                world.breakBlock(pos, false);
            }
            for (BlockPos pos : bases) {
                world.setBlockState(pos, sapling.getDefaultState(), 3);
            }
            job.left--;
        }
        job.target = null;
        if (job.left <= 0) {
            finish(villager, job);
        }
    }

    private static Block saplingFor(BlockState log) {
        if (log.isOf(Blocks.OAK_LOG)) return Blocks.OAK_SAPLING;
        if (log.isOf(Blocks.SPRUCE_LOG)) return Blocks.SPRUCE_SAPLING;
        if (log.isOf(Blocks.BIRCH_LOG)) return Blocks.BIRCH_SAPLING;
        if (log.isOf(Blocks.JUNGLE_LOG)) return Blocks.JUNGLE_SAPLING;
        if (log.isOf(Blocks.ACACIA_LOG)) return Blocks.ACACIA_SAPLING;
        if (log.isOf(Blocks.DARK_OAK_LOG)) return Blocks.DARK_OAK_SAPLING;
        if (log.isOf(Blocks.CHERRY_LOG)) return Blocks.CHERRY_SAPLING;
        return null;
    }

    private static BlockPos findTree(ServerWorld world, BlockPos home) {
        BlockPos best = null;
        for (BlockPos pos : BlockPos.iterate(home.add(-32, -6, -32), home.add(32, 10, 32))) {
            if ((best == null || pos.getSquaredDistance(home) < best.getSquaredDistance(home))
                    && world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4)
                    && saplingFor(world.getBlockState(pos)) != null
                    && world.getBlockState(pos.down()).isIn(BlockTags.DIRT) && tree(world, pos) != null) {
                best = pos.toImmutable();
            }
        }
        return best;
    }

    /** Pnie jednego naturalnego drzewa albo null, gdy to nie drzewo (np. belki domu). */
    private static List<BlockPos> tree(ServerWorld world, BlockPos base) {
        Block kind = world.getBlockState(base).getBlock();
        if (saplingFor(world.getBlockState(base)) == null) {
            return null;
        }
        List<BlockPos> logs = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        queue.add(base);
        seen.add(base);
        int leaves = 0;
        while (!queue.isEmpty()) {
            BlockPos pos = queue.poll();
            logs.add(pos);
            if (logs.size() > 100) {
                return null;
            }
            for (BlockPos next : BlockPos.iterate(pos.add(-1, -1, -1), pos.add(1, 1, 1))) {
                BlockState s = world.getBlockState(next);
                if (s.isIn(BlockTags.PLANKS) || s.isIn(BlockTags.STAIRS) || s.isIn(BlockTags.SLABS)
                        || s.isIn(BlockTags.DOORS) || s.isIn(BlockTags.FENCES)) {
                    return null;
                }
                if (s.contains(LeavesBlock.PERSISTENT) && !s.get(LeavesBlock.PERSISTENT)) {
                    leaves++;
                }
                if (s.isOf(kind) && !seen.contains(next)) {
                    BlockPos copy = next.toImmutable();
                    seen.add(copy);
                    queue.add(copy);
                }
            }
        }
        return logs.size() >= 4 && leaves >= 5 ? logs : null;
    }

    // --- sztygar ---

    private static boolean natural(BlockState s) {
        return s.isIn(BlockTags.DIRT) || s.isIn(BlockTags.BASE_STONE_OVERWORLD) || s.isIn(BlockTags.SAND)
                || s.isOf(Blocks.GRAVEL) || s.isOf(Blocks.SANDSTONE) || s.isIn(BlockTags.TERRACOTTA)
                || s.isOf(Blocks.CLAY) || s.isOf(Blocks.CALCITE) || s.isOf(Blocks.COBBLED_DEEPSLATE)
                || s.isIn(BlockTags.IRON_ORES) || s.isIn(BlockTags.COAL_ORES) || s.isIn(BlockTags.COPPER_ORES)
                || s.isIn(BlockTags.GOLD_ORES) || s.isIn(BlockTags.REDSTONE_ORES) || s.isIn(BlockTags.LAPIS_ORES)
                || s.isIn(BlockTags.DIAMOND_ORES) || s.isIn(BlockTags.EMERALD_ORES);
    }

    private static boolean ore(BlockState s) {
        return s.isIn(BlockTags.IRON_ORES) || s.isIn(BlockTags.COAL_ORES) || s.isIn(BlockTags.COPPER_ORES)
                || s.isIn(BlockTags.GOLD_ORES) || s.isIn(BlockTags.REDSTONE_ORES) || s.isIn(BlockTags.LAPIS_ORES)
                || s.isIn(BlockTags.DIAMOND_ORES) || s.isIn(BlockTags.EMERALD_ORES);
    }

    /** Równe, naturalne miejsce 4x4 obok kopalni (szyb 2x2 i płotek). */
    private static BlockPos findShaft(ServerWorld world, BlockPos home) {
        for (int r = 5; r <= 18; r++) {
            for (BlockPos c : BlockPos.iterate(home.add(-r, -2, -r), home.add(r, 2, r))) {
                if (Math.max(Math.abs(c.getX() - home.getX()), Math.abs(c.getZ() - home.getZ())) != r) {
                    continue;
                }
                boolean ok = !world.getStructureAccessor().getStructureContaining(c, StructureTags.VILLAGE).hasChildren();
                for (int x = -1; x <= 2 && ok; x++) {
                    for (int z = -1; z <= 2 && ok; z++) {
                        BlockPos p = c.add(x, 0, z);
                        BlockState above = world.getBlockState(p.up());
                        ok = natural(world.getBlockState(p)) && natural(world.getBlockState(p.down()))
                                && (above.isAir() || above.isReplaceable())
                                && world.getBlockState(p.up(2)).isAir();
                    }
                }
                if (ok) {
                    return c.toImmutable();
                }
            }
        }
        return null;
    }

    /** Czy następnej warstwy nie da się bezpiecznie wykopać (woda, lawa, jaskinia, dno). */
    private static boolean finished(ServerWorld world, Job job) {
        int y = job.shaft.getY() - job.depth;
        if (y <= LOWEST) {
            return true;
        }
        for (int x = 0; x < 2; x++) {
            for (int z = 0; z < 2; z++) {
                BlockPos p = new BlockPos(job.shaft.getX() + x, y, job.shaft.getZ() + z);
                if (!natural(world.getBlockState(p)) || !natural(world.getBlockState(p.down()))) {
                    return true;
                }
                for (Direction d : Direction.Type.HORIZONTAL) {
                    if (!world.getBlockState(p.offset(d)).getFluidState().isEmpty()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private void dig(ServerWorld world, VillagerEntity villager, Job job) {
        BlockPos edge = job.shaft.add(0, 1, -2);
        if (!walk(villager, job, edge)) {
            return;
        }
        villager.swingHand(Hand.MAIN_HAND);
        world.playSound(null, job.shaft, SoundEvents.BLOCK_STONE_HIT, SoundCategory.BLOCKS, 1.0f, 0.8f);
        if (job.wait > 0) {
            job.wait -= 10;
            return;
        }
        job.wait = 200;
        if (job.depth == 0) {
            for (int x = -1; x <= 2; x++) {
                for (int z = -1; z <= 2; z++) {
                    boolean rim = x == -1 || x == 2 || z == -1 || z == 2;
                    BlockPos p = job.shaft.add(x, 1, z);
                    if (rim && !(z == -1 && x == 0)) {
                        world.setBlockState(p, Block.postProcessState(Blocks.OAK_FENCE.getDefaultState(), world, p), 3);
                    }
                }
            }
        }
        boolean stopped = finished(world, job);
        if (!stopped) {
            int y = job.shaft.getY() - job.depth;
            for (int x = 0; x < 2; x++) {
                for (int z = 0; z < 2; z++) {
                    BlockPos p = new BlockPos(job.shaft.getX() + x, y, job.shaft.getZ() + z);
                    BlockState s = world.getBlockState(p);
                    if (ore(s)) {
                        job.ores++;
                    }
                    if (ore(s) || world.getRandom().nextFloat() < 0.4f) {
                        Block.getDroppedStacks(s, world, p, null).forEach(stack -> add(job, stack));
                    }
                    world.breakBlock(p, false);
                }
            }
            if (job.depth % 4 == 2) {
                BlockPos lamp = new BlockPos(job.shaft.getX(), y, job.shaft.getZ());
                world.setBlockState(lamp, Blocks.LANTERN.getDefaultState(), 2);
            }
            job.depth++;
            job.left--;
        }
        if (stopped || job.left <= 0) {
            reward(job);
            finish(villager, job);
        }
    }

    // --- sztygar w komorze pod kopalnią ---

    private static void move(VillagerEntity villager, BlockPos pos) {
        villager.getNavigation().stop();
        villager.getBrain().forget(MemoryModuleType.WALK_TARGET);
        villager.refreshPositionAndAngles(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, villager.getYaw(), 0);
    }

    private static BlockPos findFace(ServerWorld world, BlockPos home) {
        BlockPos best = null;
        for (BlockPos pos : BlockPos.iterate(home.add(-24, -16, -24), home.add(24, 4, 24))) {
            if (world.getBlockState(pos).isOf(Blocks.LODESTONE) && forward(world, pos) != null
                    && (best == null || pos.getSquaredDistance(home) < best.getSquaredDistance(home))) {
                best = pos.toImmutable();
            }
        }
        return best;
    }

    /** Kierunek kopania: przedłużenie torów dochodzących do znacznika. */
    private static Direction forward(ServerWorld world, BlockPos marker) {
        for (Direction d : Direction.Type.HORIZONTAL) {
            if (world.getBlockState(marker.up().offset(d)).isIn(BlockTags.RAILS)) {
                return d.getOpposite();
            }
        }
        return null;
    }

    private static boolean blocked(ServerWorld world, Job job) {
        Direction ahead = forward(world, job.face);
        if (ahead == null || job.depth >= GALLERY) {
            return true;
        }
        BlockPos front = job.face.up().offset(ahead, 2 + job.depth);
        Direction side = ahead.rotateYClockwise();
        for (int a = -1; a <= 1; a++) {
            for (int up = -1; up <= 3; up++) {
                BlockPos p = front.offset(side, a).up(up);
                BlockState s = world.getBlockState(p);
                if (!s.getFluidState().isEmpty() || !world.getBlockState(p.offset(ahead)).getFluidState().isEmpty()) {
                    return true;
                }
                // Ściana i podłoga muszą być pełną, naturalną skałą; nad stropem nic sypkiego.
                if (up < 3 && !natural(s)) {
                    return true;
                }
                if (up == 3 && s.getBlock() instanceof FallingBlock) {
                    return true;
                }
            }
        }
        for (int up = 0; up <= 2; up++) {
            if (!world.getBlockState(front.offset(side, 2).up(up)).getFluidState().isEmpty()
                    || !world.getBlockState(front.offset(side, -2).up(up)).getFluidState().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private void digFace(ServerWorld world, VillagerEntity villager, Job job) {
        boolean stopped = blocked(world, job);
        if (!stopped) {
            Direction ahead = forward(world, job.face);
            Direction side = ahead.rotateYClockwise();
            BlockPos stand = job.face.up().offset(ahead, 1 + job.depth);
            if (villager.getBlockPos().getSquaredDistance(stand) > 2) {
                move(villager, stand);
            }
            BlockPos front = stand.offset(ahead);
            villager.getLookControl().lookAt(front.getX() + 0.5, front.getY() + 1, front.getZ() + 0.5);
            villager.swingHand(Hand.MAIN_HAND);
            world.playSound(null, front, SoundEvents.BLOCK_STONE_HIT, SoundCategory.BLOCKS, 1.0f, 0.8f);
            if (job.wait > 0) {
                job.wait -= 10;
                return;
            }
            job.wait = 200;
            for (int a = -1; a <= 1; a++) {
                for (int up = 0; up <= 2; up++) {
                    BlockPos p = front.offset(side, a).up(up);
                    BlockState s = world.getBlockState(p);
                    if (ore(s)) {
                        job.ores++;
                    }
                    if (ore(s) || world.getRandom().nextFloat() < 0.2f) {
                        Block.getDroppedStacks(s, world, p, null).forEach(stack -> add(job, stack));
                    }
                    world.breakBlock(p, false);
                }
            }
            if (job.depth % 4 == 2) {
                world.setBlockState(front.offset(side, -1), Blocks.LANTERN.getDefaultState(), 3);
            }
            job.depth++;
            job.left--;
        }
        if (stopped || job.left <= 0) {
            reward(job);
            finish(villager, job);
        }
    }

    private static void reward(Job job) {
        // Gwarantowane minimum, a przy braku rud zwrot połowy zapłaty.
        add(job, new ItemStack(Items.COAL, 4));
        add(job, new ItemStack(Items.RAW_IRON, 2));
        if (job.ores == 0) {
            add(job, new ItemStack(Items.EMERALD, PRICE / 2));
        }
    }

    // --- zapis ---

    private static Jobs read(NbtCompound nbt) {
        Jobs state = new Jobs();
        NbtList list = nbt.getList("jobs", NbtElement.COMPOUND_TYPE);
        for (int i = 0; i < list.size(); i++) {
            NbtCompound c = list.getCompound(i);
            Job job = new Job();
            job.active = c.getBoolean("active");
            job.home = BlockPos.fromLong(c.getLong("home"));
            job.shaft = c.contains("shaft") ? BlockPos.fromLong(c.getLong("shaft")) : null;
            job.face = c.contains("face") ? BlockPos.fromLong(c.getLong("face")) : null;
            job.depth = c.getInt("depth");
            job.left = c.getInt("left");
            job.ores = c.getInt("ores");
            NbtList loot = c.getList("loot", NbtElement.COMPOUND_TYPE);
            for (int k = 0; k < loot.size(); k++) {
                job.loot.add(ItemStack.fromNbt(loot.getCompound(k)));
            }
            state.jobs.put(c.getUuid("id"), job);
        }
        return state;
    }

    @Override
    public NbtCompound writeNbt(NbtCompound nbt) {
        NbtList list = new NbtList();
        jobs.forEach((id, job) -> {
            if (job.home == null) {
                return;
            }
            NbtCompound c = new NbtCompound();
            c.putUuid("id", id);
            c.putBoolean("active", job.active);
            c.putLong("home", job.home.asLong());
            if (job.shaft != null) {
                c.putLong("shaft", job.shaft.asLong());
            }
            if (job.face != null) {
                c.putLong("face", job.face.asLong());
            }
            c.putInt("depth", job.depth);
            c.putInt("left", job.left);
            c.putInt("ores", job.ores);
            NbtList loot = new NbtList();
            job.loot.forEach(stack -> loot.add(stack.writeNbt(new NbtCompound())));
            c.put("loot", loot);
            list.add(c);
        });
        nbt.put("jobs", list);
        return nbt;
    }
}
