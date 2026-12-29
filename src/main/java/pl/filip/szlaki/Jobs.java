package pl.filip.szlaki;

import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.block.Block;
import net.minecraft.block.CropBlock;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.entity.passive.CowEntity;
import net.minecraft.entity.passive.PigEntity;
import net.minecraft.entity.passive.RabbitEntity;
import net.minecraft.entity.passive.SheepEntity;
import net.minecraft.particle.BlockStateParticleEffect;
import net.minecraft.particle.ParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import java.util.Comparator;
import java.util.function.Predicate;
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

/** Zlecenia dla mieszkańców budynków: kucnij i kliknij ich prawym, trzymając szmaragdy. */
final class Jobs extends PersistentState {
    private static final int PRICE = 8;
    private static final int TREES = 6;
    private static final int LAYERS = 10;
    private static final int LOWEST = -48;
    private static final int GALLERY = 40;

    /** Praca poza drwalem i sztygarem: narzędzie w ręce, liczba czynności, opis. */
    private record Craft(Item tool, int rounds, String offer) {
    }

    private static final Map<String, Craft> CRAFTS = Map.of(
            "Młynarz", new Craft(Items.IRON_HOE, 24, "zbiorę dojrzałą pszenicę z okolicy i obsieję pole"),
            "Rybak", new Craft(Items.FISHING_ROD, 10, "pójdę na ryby"),
            "Łowca", new Craft(Items.BOW, 4, "zapoluję na dziką zwierzynę"),
            "Szklarz", new Craft(Items.IRON_SHOVEL, 10, "nakopię piasku i wytopię szkło"),
            "Tkaczka", new Craft(Items.SHEARS, 8, "ostrzygę owce i utkam wełnę"),
            "Wędzarz", new Craft(Items.PORKCHOP, 8, "uwędzę zapas mięsa"));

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
        BlockPos target;         // drzewo albo miejsce pracy
        boolean back;            // wraca z surowcem na stanowisko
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
            if (!name.equals("Drwal") && !name.equals("Sztygar") && !CRAFTS.containsKey(name)) {
                return ActionResult.PASS;
            }
            if (world instanceof ServerWorld server) {
                get(server).talk(server, player, villager, name);
            }
            return ActionResult.SUCCESS;
        });
    }

    private static void say(PlayerEntity player, VillagerEntity villager, String text) {
        player.sendMessage(Text.literal(villager.getName().getString() + ": " + text), false);
    }

    private void talk(ServerWorld world, PlayerEntity player, VillagerEntity villager, String name) {
        boolean miner = name.equals("Sztygar");
        Craft craft = CRAFTS.get(name);
        Job job = jobs.computeIfAbsent(villager.getUuid(), id -> new Job());
        if (job.active) {
            say(player, villager, "Jeszcze pracuję. Zostało: " + job.left + (craft != null ? " czynności." : miner ? " porcji." : " drzew.")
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
            say(player, villager, "Za " + PRICE + " szmaragdów " + (craft != null ? craft.offer() + "." : miner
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
        job.left = craft != null ? craft.rounds() : miner ? LAYERS : TREES;
        job.back = false;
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
                String name = villager.getCustomName() == null ? "" : villager.getCustomName().getString();
                Craft craft = CRAFTS.get(name);
                if (villager.getMainHandStack().isEmpty()) {
                    villager.setStackInHand(Hand.MAIN_HAND, new ItemStack(craft != null ? craft.tool()
                            : name.equals("Drwal") ? Items.IRON_AXE : Items.IRON_PICKAXE));
                }
                if (craft != null) {
                    state.work(world, villager, job, name);
                } else if (job.face != null) {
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

    // --- pozostałe zawody ---

    private void work(ServerWorld world, VillagerEntity villager, Job job, String name) {
        switch (name) {
            case "Młynarz" -> farm(world, villager, job);
            case "Rybak" -> fish(world, villager, job);
            case "Łowca" -> hunt(world, villager, job);
            case "Tkaczka" -> shear(world, villager, job);
            case "Szklarz" -> glass(world, villager, job);
            default -> smoke(world, villager, job);
        }
    }

    /** Koniec jednej czynności; po ostatniej wraca do domu. */
    private void done(VillagerEntity villager, Job job) {
        job.left--;
        job.target = null;
        job.back = false;
        if (job.left <= 0) {
            finish(villager, job);
        }
    }

    /** Nie ma co robić: kończy, a gdy nic nie zdobył, oddaje zapłatę. */
    private void giveUp(VillagerEntity villager, Job job) {
        if (job.loot.isEmpty()) {
            add(job, new ItemStack(Items.EMERALD, PRICE));
        }
        finish(villager, job);
    }

    /** Czeka przy pracy; true, gdy czynność jest skończona. */
    private static boolean busy(VillagerEntity villager, Job job, BlockPos at) {
        villager.getLookControl().lookAt(at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5);
        if (job.wait > 0) {
            job.wait -= 10;
            villager.swingHand(Hand.MAIN_HAND);
            return false;
        }
        return true;
    }

    private static void puff(ServerWorld world, ParticleEffect particle, BlockPos at, int count) {
        world.spawnParticles(particle, at.getX() + 0.5, at.getY() + 1.0, at.getZ() + 0.5, count, 0.25, 0.2, 0.25, 0.01);
    }

    private static void sound(ServerWorld world, BlockPos at, SoundEvent sound) {
        world.playSound(null, at, sound, SoundCategory.NEUTRAL, 1.0f, 1.0f);
    }

    private static BlockPos nearest(ServerWorld world, BlockPos home, int r, int down, int up, Predicate<BlockPos> ok) {
        BlockPos best = null;
        for (BlockPos pos : BlockPos.iterate(home.add(-r, -down, -r), home.add(r, up, r))) {
            if ((best == null || pos.getSquaredDistance(home) < best.getSquaredDistance(home))
                    && world.isChunkLoaded(pos.getX() >> 4, pos.getZ() >> 4) && ok.test(pos)) {
                best = pos.toImmutable();
            }
        }
        return best;
    }

    private static boolean free(ServerWorld world, BlockPos pos) {
        return world.getBlockState(pos).getCollisionShape(world, pos).isEmpty()
                && world.getFluidState(pos).isEmpty();
    }

    /** Wolne miejsce obok stanowiska albo dom, gdy stanowiska brak. */
    private static BlockPos beside(ServerWorld world, BlockPos home, Block... stations) {
        BlockPos station = nearest(world, home, 12, 3, 4,
                p -> List.of(stations).contains(world.getBlockState(p).getBlock()));
        if (station != null) {
            for (Direction d : Direction.Type.HORIZONTAL) {
                BlockPos side = station.offset(d);
                if (free(world, side) && free(world, side.up()) && !free(world, side.down())) {
                    return side;
                }
            }
        }
        return home;
    }

    private static boolean ripe(ServerWorld world, BlockPos pos) {
        BlockState s = world.getBlockState(pos);
        return s.isOf(Blocks.WHEAT) && ((CropBlock) s.getBlock()).isMature(s);
    }

    private void farm(ServerWorld world, VillagerEntity villager, Job job) {
        if (job.target == null || !ripe(world, job.target)) {
            job.target = nearest(world, job.home, 48, 8, 8, p -> ripe(world, p));
            job.wait = 20;
            if (job.target == null) {
                giveUp(villager, job);
                return;
            }
        }
        if (!walk(villager, job, job.target) || !busy(villager, job, job.target)) {
            return;
        }
        world.breakBlock(job.target, false);
        world.setBlockState(job.target, Blocks.WHEAT.getDefaultState(), 3);
        add(job, new ItemStack(Items.WHEAT));
        if (job.left % 4 == 0) {
            add(job, new ItemStack(Items.BREAD));
        }
        done(villager, job);
    }

    /** Woda, nad którą da się stanąć na brzegu; zwraca miejsce do stania. */
    private static BlockPos bank(ServerWorld world, BlockPos home) {
        BlockPos water = nearest(world, home, 24, 8, 2, p -> world.getFluidState(p).isIn(FluidTags.WATER)
                && free(world, p.up()) && standBy(world, p) != null);
        return water == null ? null : standBy(world, water);
    }

    private static BlockPos standBy(ServerWorld world, BlockPos water) {
        for (Direction d : Direction.Type.HORIZONTAL) {
            BlockPos stand = water.offset(d).up();
            if (free(world, stand) && free(world, stand.up()) && !free(world, stand.down())) {
                return stand;
            }
        }
        return null;
    }

    private void fish(ServerWorld world, VillagerEntity villager, Job job) {
        if (job.target == null) {
            job.target = bank(world, job.home);
            job.wait = 120;
            if (job.target == null) {
                giveUp(villager, job);
                return;
            }
        }
        if (!walk(villager, job, job.target)) {
            return;
        }
        BlockPos water = job.target.down();
        for (Direction d : Direction.Type.HORIZONTAL) {
            if (world.getFluidState(job.target.offset(d).down()).isIn(FluidTags.WATER)) {
                water = job.target.offset(d).down();
                break;
            }
        }
        puff(world, ParticleTypes.FISHING, water, 3);
        if (!busy(villager, job, water)) {
            return;
        }
        puff(world, ParticleTypes.SPLASH, water, 25);
        sound(world, water, SoundEvents.ENTITY_FISHING_BOBBER_SPLASH);
        add(job, new ItemStack(world.getRandom().nextInt(3) == 0 ? Items.SALMON : Items.COD));
        job.wait = 120;
        job.left--;
        if (job.left <= 0) {
            finish(villager, job);
        }
    }

    /** Dzikie, dorosłe zwierzę; co najmniej dwa tego gatunku zostają w okolicy. */
    private static AnimalEntity prey(ServerWorld world, BlockPos home) {
        List<AnimalEntity> animals = world.getEntitiesByClass(AnimalEntity.class, new Box(home).expand(48, 16, 48),
                a -> (a instanceof PigEntity || a instanceof CowEntity || a instanceof RabbitEntity) && !a.isBaby()
                        && !a.isLeashed() && !a.hasCustomName()
                        && !world.getStructureAccessor().getStructureContaining(a.getBlockPos(), StructureTags.VILLAGE)
                        .hasChildren());
        return animals.stream()
                .filter(a -> animals.stream().filter(b -> b.getType() == a.getType()).count() > 2)
                .min(Comparator.comparingDouble(a -> a.squaredDistanceTo(Vec3d.ofCenter(home))))
                .orElse(null);
    }

    private void hunt(ServerWorld world, VillagerEntity villager, Job job) {
        AnimalEntity animal = prey(world, job.home);
        if (animal == null) {
            giveUp(villager, job);
            return;
        }
        BlockPos at = animal.getBlockPos();
        if (villager.squaredDistanceTo(animal) > 49) {
            walk(villager, job, at);
            job.wait = 40;
            return;
        }
        if (!busy(villager, job, at)) {
            return;
        }
        sound(world, villager.getBlockPos(), SoundEvents.ENTITY_ARROW_SHOOT);
        puff(world, ParticleTypes.POOF, at, 12);
        if (animal instanceof PigEntity) {
            add(job, new ItemStack(Items.PORKCHOP, 2));
        } else if (animal instanceof CowEntity) {
            add(job, new ItemStack(Items.BEEF, 2));
            add(job, new ItemStack(Items.LEATHER));
        } else {
            add(job, new ItemStack(Items.RABBIT));
            add(job, new ItemStack(Items.RABBIT_HIDE));
        }
        animal.discard();
        job.walking = 0;
        done(villager, job);
    }

    private void shear(ServerWorld world, VillagerEntity villager, Job job) {
        SheepEntity sheep = world.getEntitiesByClass(SheepEntity.class, new Box(job.home).expand(32, 8, 32),
                        SheepEntity::isShearable).stream()
                .min(Comparator.comparingDouble(a -> a.squaredDistanceTo(Vec3d.ofCenter(job.home))))
                .orElse(null);
        if (sheep == null) {
            giveUp(villager, job);
            return;
        }
        BlockPos at = sheep.getBlockPos();
        if (villager.squaredDistanceTo(sheep) > 9) {
            walk(villager, job, at);
            job.wait = 40;
            return;
        }
        if (!busy(villager, job, at)) {
            return;
        }
        sheep.setSheared(true);
        sound(world, at, SoundEvents.ENTITY_SHEEP_SHEAR);
        add(job, new ItemStack(Registries.BLOCK.get(new Identifier(sheep.getColor().getName() + "_wool")), 2));
        job.walking = 0;
        done(villager, job);
    }

    /** Najpierw po piasek, potem do pieca. */
    private void glass(ServerWorld world, VillagerEntity villager, Job job) {
        if (job.target == null) {
            job.target = job.back ? beside(world, job.home, Blocks.FURNACE, Blocks.BLAST_FURNACE, Blocks.CAMPFIRE)
                    : nearest(world, job.home, 24, 8, 4,
                    p -> world.getBlockState(p).isIn(BlockTags.SAND) && free(world, p.up()) && free(world, p.up(2)));
            if (job.target == null) {
                giveUp(villager, job);
                return;
            }
            if (!job.back) {
                job.target = job.target.up();
            }
            job.wait = 60;
        }
        if (!walk(villager, job, job.target)) {
            return;
        }
        if (job.back) {
            puff(world, ParticleTypes.FLAME, job.target, 3);
        } else {
            puff(world, new BlockStateParticleEffect(ParticleTypes.BLOCK, Blocks.SAND.getDefaultState()),
                    job.target.down(), 8);
            sound(world, job.target, SoundEvents.BLOCK_SAND_BREAK);
        }
        if (!busy(villager, job, job.back ? job.target : job.target.down())) {
            return;
        }
        if (job.back) {
            add(job, new ItemStack(Items.GLASS, 3));
            done(villager, job);
        } else {
            job.back = true;
            job.target = null;
        }
    }

    private void smoke(ServerWorld world, VillagerEntity villager, Job job) {
        if (job.target == null) {
            job.target = beside(world, job.home, Blocks.SMOKER, Blocks.CAMPFIRE);
            job.wait = 120;
        }
        if (!walk(villager, job, job.target)) {
            return;
        }
        puff(world, ParticleTypes.CAMPFIRE_COSY_SMOKE, job.target.up(), 2);
        if (!busy(villager, job, job.target)) {
            return;
        }
        sound(world, job.target, SoundEvents.BLOCK_SMOKER_SMOKE);
        add(job, new ItemStack(world.getRandom().nextBoolean() ? Items.COOKED_PORKCHOP : Items.COOKED_MUTTON, 2));
        job.wait = 120;
        job.left--;
        if (job.left <= 0) {
            finish(villager, job);
        }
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
            job.back = c.getBoolean("back");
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
            c.putBoolean("back", job.back);
            NbtList loot = new NbtList();
            job.loot.forEach(stack -> loot.add(stack.writeNbt(new NbtCompound())));
            c.put("loot", loot);
            list.add(c);
        });
        nbt.put("jobs", list);
        return nbt;
    }
}
