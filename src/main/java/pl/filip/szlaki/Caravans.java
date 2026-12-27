package pl.filip.szlaki;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.passive.AbstractDonkeyEntity;
import net.minecraft.entity.passive.AbstractHorseEntity;
import net.minecraft.entity.passive.IronGolemEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BiomeTags;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.random.Random;
import net.minecraft.village.TradeOffer;
import net.minecraft.village.TradeOfferList;
import net.minecraft.village.VillagerData;
import net.minecraft.village.VillagerProfession;
import net.minecraft.village.VillagerType;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.BiomeKeys;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Karawany na gotowych drogach. Daleko od graczy karawana istnieje tylko "na papierze"
 * (pozycja wynika z czasu świata); w pobliżu gracza pojawiają się postacie i idą drogą.
 */
final class Caravans {
    private static final String TAG = "kk_caravan";
    private static final int MAX_SPAWNED = 3;
    private static final double SPEED = 0.07;           // bloki na tick
    private static final double SPAWN_RANGE = 80.0;
    private static final double DESPAWN_RANGE = 150.0;
    private static final double END_MARGIN = 40.0;
    private static final int INN_STAY = 2400;           // 2 minuty postoju przy karczmie
    private static final double SPACING = 2.2;

    /** Towary: {co sprzedają, ile sztuk, cena w szmaragdach}. */
    private record Goods(String name, VillagerProfession profession, Object[][] offers) {
    }

    private static final Goods FISH = new Goods("Kupiec rybny", VillagerProfession.FISHERMAN, new Object[][]{
            {Items.COOKED_COD, 6, 1}, {Items.COOKED_SALMON, 5, 1}, {Items.INK_SAC, 4, 2}, {Items.TURTLE_EGG, 1, 12},
            {Items.PURPLE_DYE, 6, 3}, {Items.NAUTILUS_SHELL, 1, 10}});
    private static final Goods ORE = new Goods("Kupiec górski", VillagerProfession.TOOLSMITH, new Object[][]{
            {Items.RAW_IRON, 4, 3}, {Items.COAL, 8, 1}, {Items.RAW_GOLD, 2, 5}, {Items.LAPIS_LAZULI, 6, 3},
            {Items.DIAMOND, 1, 24}, {Items.IRON_PICKAXE, 1, 7}});
    private static final Goods FUR = new Goods("Handlarz skórami", VillagerProfession.LEATHERWORKER, new Object[][]{
            {Items.LEATHER, 4, 3}, {Items.RABBIT_HIDE, 5, 2}, {Items.COOKED_MUTTON, 5, 2}, {Items.SPRUCE_LOG, 12, 1},
            {Items.BOW, 1, 3}, {Items.SWEET_BERRIES, 12, 1}});
    private static final Goods SPICE = new Goods("Kupiec pustynny", VillagerProfession.CARTOGRAPHER, new Object[][]{
            {Items.GLASS, 8, 1}, {Items.CYAN_DYE, 6, 2}, {Items.CACTUS, 8, 1}, {Items.GOLD_INGOT, 2, 7},
            {Items.RABBIT_STEW, 1, 3}, {Items.COMPASS, 1, 6}});
    private static final Goods CLOTH = new Goods("Tkacz", VillagerProfession.SHEPHERD, new Object[][]{
            {Items.WHITE_WOOL, 8, 1}, {Items.RED_CARPET, 8, 1}, {Items.LEAD, 2, 4}, {Items.PAINTING, 3, 3},
            {Items.SADDLE, 1, 14}, {Items.ORANGE_DYE, 6, 2}});
    private static final Goods FARM = new Goods("Kupiec zbożowy", VillagerProfession.FARMER, new Object[][]{
            {Items.BREAD, 6, 1}, {Items.APPLE, 6, 1}, {Items.PUMPKIN_PIE, 4, 2}, {Items.CAKE, 1, 3},
            {Items.HONEY_BOTTLE, 2, 3}, {Items.GOLDEN_CARROT, 3, 4}});
    private static final Goods[] ALL_GOODS = {FISH, ORE, FUR, SPICE, CLOTH, FARM};

    private static final class Caravan {
        Road road;
        final List<Member> members = new ArrayList<>();
        double d;           // pozycja czoła na drodze
        int dir = 1;
        int rest = 0;
        boolean restedAtInn = false;
        InnNight.Place place;   // gdzie nocować; null = jeszcze nie znaleziono
        boolean sleeping = false;
    }

    private static final class Member {
        MobEntity entity;
        double behind;      // ile bloków za czołem
        double side;        // odsunięcie od środka drogi
        Member leader;      // dla zwierząt: kto prowadzi na smyczy
        boolean inside = false;
        int walk = 0;       // jak długo idzie do karczmy
    }

    private static final Map<Road, Caravan> ACTIVE = new HashMap<>();
    private static final Set<UUID> ALIVE = new HashSet<>();
    private static final List<Entity> ORPHANS = new ArrayList<>();
    /** Pozycje karawan, które zniknęły z oczu (żeby wróciły w to samo miejsce). */
    private static final Map<Road, Double> OFFSET = new HashMap<>();

    private Caravans() {
    }

    static void register() {
        // Postacie zapisane w świecie po poprzedniej sesji usuwamy.
        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (entity.getCommandTags().contains(TAG) && !ALIVE.contains(entity.getUuid())) {
                ORPHANS.add(entity);
            }
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            ACTIVE.values().forEach(Caravans::remove);
            ACTIVE.clear();
            OFFSET.clear();
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            ACTIVE.clear();
            OFFSET.clear();
            ALIVE.clear();
            ORPHANS.clear();
        });
    }

    private static boolean usable(Road road) {
        return road.status == Road.OK && road.length() > END_MARGIN * 2 + 40;
    }

    /** Pozycja karawany "na papierze": chodzi tam i z powrotem. */
    private static double virtual(ServerWorld world, Road road) {
        double span = road.length() - END_MARGIN * 2;
        double phase = (world.getTime() * SPEED + Math.floorMod(road.a.asLong() ^ road.b.asLong(), 100000L)
                + OFFSET.getOrDefault(road, 0.0)) % (span * 2);
        if (phase < 0) {
            phase += span * 2;
        }
        return phase;
    }

    private static double toRoad(Road road, double phase) {
        double span = road.length() - END_MARGIN * 2;
        return END_MARGIN + (phase <= span ? phase : span * 2 - phase);
    }

    /** Gdzie teraz jest karawana tej drogi (x, z) albo null. */
    static double[] position(ServerWorld world, Road road) {
        if (!usable(road)) {
            return null;
        }
        Caravan c = ACTIVE.get(road);
        double d = c != null ? c.d : toRoad(road, virtual(world, road));
        return road.point(d / road.length());
    }

    static void tick(ServerWorld world, RoadState state, int ticks) {
        if (!ORPHANS.isEmpty()) {
            ORPHANS.forEach(Entity::discard);
            ORPHANS.clear();
        }
        if (ticks % 40 == 20) {
            spawnNear(world, state);
        }
        if (ticks % 10 != 0) {
            return;
        }
        for (var it = ACTIVE.values().iterator(); it.hasNext(); ) {
            Caravan c = it.next();
            c.members.removeIf(m -> m.entity.isRemoved() || !m.entity.isAlive());
            double[] p = c.road.point(c.d / c.road.length());
            if (c.members.isEmpty() || !playerWithin(world, p, DESPAWN_RANGE)) {
                double span = c.road.length() - END_MARGIN * 2;
                double want = c.dir > 0 ? c.d - END_MARGIN : span * 2 - (c.d - END_MARGIN);
                OFFSET.merge(c.road, want - virtual(world, c.road), Double::sum);
                remove(c);
                it.remove();
                continue;
            }
            move(world, c);
        }
    }

    private static boolean playerWithin(ServerWorld world, double[] p, double range) {
        for (ServerPlayerEntity player : world.getPlayers()) {
            if (Math.hypot(player.getX() - p[0], player.getZ() - p[1]) < range) {
                return true;
            }
        }
        return false;
    }

    private static void spawnNear(ServerWorld world, RoadState state) {
        for (Road road : state.roads) {
            if (ACTIVE.size() >= MAX_SPAWNED) {
                return;
            }
            if (!usable(road) || ACTIVE.containsKey(road)) {
                continue;
            }
            double phase = virtual(world, road);
            double d = toRoad(road, phase);
            double[] p = road.point(d / road.length());
            if (!playerWithin(world, p, SPAWN_RANGE) || !ready(world, p)) {
                continue;
            }
            Caravan c = new Caravan();
            c.road = road;
            c.d = d;
            c.dir = phase <= road.length() - END_MARGIN * 2 ? 1 : -1;
            populate(world, c);
            ACTIVE.put(road, c);
        }
    }

    private static boolean ready(ServerWorld world, double[] p) {
        int cx = ((int) Math.floor(p[0])) >> 4;
        int cz = ((int) Math.floor(p[1])) >> 4;
        for (int x = cx - 2; x <= cx + 2; x++) {
            for (int z = cz - 2; z <= cz + 2; z++) {
                if (!Builder.loaded(world, x, z)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Goods goodsFor(ServerWorld world, BlockPos village) {
        var biome = world.getBiome(new BlockPos(village.getX(), 70, village.getZ()));
        if (biome.matchesKey(BiomeKeys.DESERT) || biome.isIn(BiomeTags.IS_BADLANDS)) {
            return SPICE;
        }
        if (biome.matchesKey(BiomeKeys.SAVANNA) || biome.matchesKey(BiomeKeys.SAVANNA_PLATEAU)) {
            return CLOTH;
        }
        if (biome.isIn(BiomeTags.IS_TAIGA) || biome.matchesKey(BiomeKeys.SNOWY_PLAINS)) {
            return FUR;
        }
        if (biome.isIn(BiomeTags.IS_MOUNTAIN) || biome.isIn(BiomeTags.IS_HILL) || biome.matchesKey(BiomeKeys.MEADOW)) {
            return ORE;
        }
        if (biome.isIn(BiomeTags.IS_BEACH) || biome.isIn(BiomeTags.IS_RIVER) || biome.isIn(BiomeTags.IS_OCEAN)) {
            return FISH;
        }
        return FARM;
    }

    private static void populate(ServerWorld world, Caravan c) {
        Random random = world.getRandom();
        // Towary i strój wg wioski, z której karawana wyruszyła.
        BlockPos home = c.dir > 0 ? c.road.a : c.road.b;
        Goods goods = goodsFor(world, home);
        VillagerType look = VillagerType.forBiome(world.getBiome(new BlockPos(home.getX(), 70, home.getZ())));
        double behind = 0;

        // Straż przednia.
        int guards = 2 + random.nextInt(3);
        for (int i = 0; i < (guards + 1) / 2; i++) {
            guard(world, c, behind, i % 2 == 0 ? -0.6 : 0.8);
            behind += SPACING / 2;
        }
        behind += SPACING;
        if (random.nextFloat() < 0.45f) {
            IronGolemEntity golem = spawn(world, c, EntityType.IRON_GOLEM, behind, 0);
            if (golem != null) {
                golem.setPlayerCreated(true);
            }
            behind += SPACING * 1.5;
        }

        // Kupcy ze zwierzętami jucznymi.
        int merchants = 2 + random.nextInt(3);
        for (int i = 0; i < merchants; i++) {
            Goods own = i > 0 && random.nextFloat() < 0.25f ? ALL_GOODS[random.nextInt(ALL_GOODS.length)] : goods;
            Member merchant = merchant(world, c, own.name(), own.profession(), look, own.offers(), behind);
            behind += SPACING;
            if (merchant != null && (i == 0 || random.nextFloat() < 0.65f)) {
                animal(world, c, merchant, random, behind);
                behind += SPACING * 1.4;
            }
        }

        // Czasem ktoś wyjątkowy.
        if (random.nextFloat() < 0.6f) {
            special(world, c, random, look, behind);
            behind += SPACING;
        }

        // Straż tylna.
        for (int i = (guards + 1) / 2; i < guards; i++) {
            guard(world, c, behind, i % 2 == 0 ? -0.6 : 0.8);
            behind += SPACING / 2;
        }
    }

    /** Znacznik i rejestr encji karawany (sprzątanie po poprzedniej sesji). */
    static void mark(Entity entity) {
        entity.addCommandTag(TAG);
        ALIVE.add(entity.getUuid());
    }

    static void unmark(Entity entity) {
        ALIVE.remove(entity.getUuid());
    }

    /** Kupiec na statek: towary wg wioski, z której płynie. */
    static CaravanVillager seaMerchant(ServerWorld world, BlockPos home) {
        CaravanVillager v = CaravanVillager.TYPE.create(world);
        if (v != null) {
            Goods goods = goodsFor(world, home);
            VillagerType look = VillagerType.forBiome(world.getBiome(new BlockPos(home.getX(), 70, home.getZ())));
            outfit(world, v, goods.name(), goods.profession(), look, goods.offers());
        }
        return v;
    }

    private static void guard(ServerWorld world, Caravan c, double behind, double side) {
        KnightEntity knight = spawn(world, c, KnightEntity.TYPE, behind, side);
        if (knight != null) {
            knight.joinCaravan();
            knight.setCustomName(Text.literal("Strażnik karawany"));
        }
    }

    private static Member merchant(ServerWorld world, Caravan c, String name, VillagerProfession profession,
                                   VillagerType look, Object[][] goods, double behind) {
        CaravanVillager v = spawn(world, c, CaravanVillager.TYPE, behind, 0);
        if (v == null) {
            return null;
        }
        outfit(world, v, name, profession, look, goods);
        return c.members.get(c.members.size() - 1);
    }

    private static void outfit(ServerWorld world, CaravanVillager v, String name, VillagerProfession profession,
                               VillagerType look, Object[][] goods) {
        v.setVillagerData(new VillagerData(look, profession, 5));
        v.setCustomName(Text.literal(name));
        TradeOfferList offers = v.getOffers();
        offers.clear();
        Random random = world.getRandom();
        int skip = random.nextInt(goods.length);
        for (int i = 0; i < goods.length; i++) {
            if (i == skip) {
                continue;
            }
            offers.add(new TradeOffer(new ItemStack(Items.EMERALD, (int) goods[i][2]),
                    new ItemStack((Item) goods[i][0], (int) goods[i][1]), 8, 0, 0.0f));
        }
        // Towar w rękach.
        v.equipStack(EquipmentSlot.MAINHAND, new ItemStack((Item) goods[random.nextInt(goods.length)][0]));
        v.setEquipmentDropChance(EquipmentSlot.MAINHAND, 0.0f);
    }

    private static void special(ServerWorld world, Caravan c, Random random, VillagerType look, double behind) {
        switch (random.nextInt(4)) {
            case 0 -> merchant(world, c, "Bard", VillagerProfession.LIBRARIAN, look, new Object[][]{
                    {Items.MUSIC_DISC_CAT, 1, 16}, {Items.MUSIC_DISC_CHIRP, 1, 16}, {Items.NOTE_BLOCK, 1, 4},
                    {Items.GOAT_HORN, 1, 10}}, behind);
            case 1 -> merchant(world, c, "Wędrowny alchemik", VillagerProfession.CLERIC, look, new Object[][]{
                    {Items.BLAZE_POWDER, 2, 8}, {Items.GLOWSTONE_DUST, 6, 3}, {Items.ENDER_PEARL, 1, 7},
                    {Items.EXPERIENCE_BOTTLE, 3, 5}}, behind);
            case 2 -> merchant(world, c, "Tajemniczy nieznajomy", VillagerProfession.NITWIT, look, new Object[][]{
                    {Items.NAME_TAG, 1, 18}, {Items.SPYGLASS, 1, 9}, {Items.TOTEM_OF_UNDYING, 1, 48},
                    {Items.RECOVERY_COMPASS, 1, 32}}, behind);
            default -> merchant(world, c, "Pielgrzym", VillagerProfession.MASON, look, new Object[][]{
                    {Items.BELL, 1, 20}, {Items.CANDLE, 4, 2}, {Items.GOLDEN_APPLE, 1, 12}, {Items.MAP, 1, 2}}, behind);
        }
    }

    private static void animal(ServerWorld world, Caravan c, Member merchant, Random random, double behind) {
        float roll = random.nextFloat();
        EntityType<? extends MobEntity> type = roll < 0.3f ? EntityType.DONKEY : roll < 0.45f ? EntityType.MULE
                : roll < 0.65f ? EntityType.LLAMA : roll < 0.75f ? EntityType.HORSE
                : roll < 0.9f ? EntityType.SHEEP : EntityType.WOLF;
        MobEntity animal = spawn(world, c, type, behind, 0.3);
        if (animal == null) {
            return;
        }
        if (animal instanceof AbstractHorseEntity horse) {
            horse.setTame(true);
        }
        if (animal instanceof AbstractDonkeyEntity donkey) {
            donkey.setHasChest(true);
        }
        animal.attachLeash(merchant.entity, true);
        c.members.get(c.members.size() - 1).leader = merchant;
    }

    private static <T extends MobEntity> T spawn(ServerWorld world, Caravan c, EntityType<T> type,
                                                 double behind, double side) {
        T entity = type.create(world);
        if (entity == null) {
            return null;
        }
        Member m = new Member();
        m.entity = entity;
        m.behind = behind;
        m.side = side;
        Spot spot = spot(world, c, m);
        entity.refreshPositionAndAngles(spot.x, spot.y, spot.z, 0, 0);
        entity.addCommandTag(TAG);
        entity.setPersistent();
        ALIVE.add(entity.getUuid());
        world.spawnEntity(entity);
        c.members.add(m);
        return entity;
    }

    private record Spot(double x, double y, double z) {
    }

    /** Miejsce członka karawany na drodze (na moście - na pomoście). */
    private static Spot spot(ServerWorld world, Caravan c, Member m) {
        Road road = c.road;
        double len = road.length();
        double d = Math.max(0, Math.min(len, c.d - c.dir * m.behind));
        double[] p = road.point(d / len);
        double[] n = road.normal(d / len);
        double x = p[0] + 0.5 + n[0] * m.side;
        double z = p[1] + 0.5 + n[1] * m.side;
        if (road.bridges != null) {
            for (Bridges.Bridge b : road.bridges) {
                if (d >= b.from && d <= b.to) {
                    double f = (d - b.from) / Math.max(1, b.to - b.from);
                    x = b.x0 + (b.x1 - b.x0) * f;
                    z = b.z0 + (b.z1 - b.z0) * f;
                }
            }
        }
        int y = Builder.soilHeight(world, (int) Math.floor(x), (int) Math.floor(z)) + 1;
        return new Spot(x, y, z);
    }

    private static void move(ServerWorld world, Caravan c) {
        double len = c.road.length();
        boolean night = world.getTimeOfDay() % 24000L > 12500L;
        boolean waiting = false;
        // Postój przy karczmie.
        if (c.road.stop != null) {
            double[] p = c.road.point(c.d / len);
            double toInn = Math.hypot(c.road.stop.getX() - p[0], c.road.stop.getZ() - p[1]);
            if (toInn < 12 && !c.restedAtInn) {
                c.rest = INN_STAY;
                c.restedAtInn = true;
            } else if (toInn > 48) {
                c.restedAtInn = false;
            }
            if (toInn < 12 && night) {
                waiting = true;
            }
        }
        if (c.rest > 0) {
            c.rest -= 10;
            waiting = true;
        }

        // Nocleg: kupcy w środku, reszta przed drzwiami.
        boolean atInn = night && c.road.stop != null
                && Math.hypot(c.road.stop.getX() - c.road.point(c.d / len)[0],
                c.road.stop.getZ() - c.road.point(c.d / len)[1]) < 12;
        if (atInn && c.place == null) {
            c.place = InnNight.find(world, c.road);
        }
        if (atInn && c.place != null) {
            sleep(world, c);
            return;
        }
        if (c.sleeping) {
            wake(c);
        }

        // Czoło czeka, aż reszta dojdzie.
        double worst = 0;
        for (Member m : c.members) {
            Spot s = spot(world, c, m);
            double dist = Math.hypot(s.x - m.entity.getX(), s.z - m.entity.getZ());
            worst = Math.max(worst, dist);
            boolean fighting = m.entity.getTarget() != null && m.entity.getTarget().isAlive();
            if (fighting) {
                waiting = true;
                if (dist < 20) {
                    continue;
                }
            }
            if (dist > 12) {
                m.entity.refreshPositionAndAngles(s.x, s.y, s.z, m.entity.getYaw(), 0);
                m.entity.getNavigation().stop();
            } else if (dist > 1.2) {
                m.entity.getNavigation().startMovingTo(s.x, s.y, s.z, speedFor(m.entity, dist));
            }
        }
        if (!waiting && worst < 6) {
            c.d += c.dir * SPEED * 10;
            if (c.d >= len - END_MARGIN) {
                c.d = len - END_MARGIN;
                c.dir = -1;
                c.rest = INN_STAY / 2;
            } else if (c.d <= END_MARGIN) {
                c.d = END_MARGIN;
                c.dir = 1;
                c.rest = INN_STAY / 2;
            }
        }
    }

    private static void sleep(ServerWorld world, Caravan c) {
        c.sleeping = true;
        int bed = 0;
        int out = 0;
        for (Member m : c.members) {
            boolean guest = m.entity instanceof CaravanVillager && bed < c.place.beds().size();
            BlockPos bedPos = guest ? c.place.beds().get(bed++) : null;
            if (m.inside) {
                continue;
            }
            BlockPos yard = InnNight.yard(world, c.place, guest ? 0 : out++);
            double dist = Math.sqrt(m.entity.squaredDistanceTo(yard.getX() + 0.5, yard.getY(), yard.getZ() + 0.5));
            m.walk++;
            if (guest && (dist < 3.5 || m.walk > 60)) {
                // Wejście przez drzwi: smycz puszczamy, żeby się nie zerwała przez ścianę.
                for (Member animal : c.members) {
                    if (animal.leader == m) {
                        animal.entity.detachLeash(true, false);
                    }
                }
                m.entity.getNavigation().stop();
                m.entity.refreshPositionAndAngles(bedPos.getX() + 0.5, bedPos.getY(), bedPos.getZ() + 0.5,
                        m.entity.getYaw(), 0);
                m.inside = true;
            } else if (!guest && m.walk > 60 && dist > 6) {
                m.entity.refreshPositionAndAngles(yard.getX() + 0.5, yard.getY(), yard.getZ() + 0.5,
                        m.entity.getYaw(), 0);
            } else if (dist > 1.5 && m.entity.getTarget() == null) {
                m.entity.getNavigation().startMovingTo(yard.getX() + 0.5, yard.getY(), yard.getZ() + 0.5,
                        speedFor(m.entity, dist));
            }
        }
    }

    private static void wake(Caravan c) {
        BlockPos door = c.place.outside();
        for (Member m : c.members) {
            if (m.inside) {
                m.entity.refreshPositionAndAngles(door.getX() + 0.5, door.getY(), door.getZ() + 0.5,
                        m.entity.getYaw(), 0);
                m.inside = false;
            }
            m.walk = 0;
        }
        for (Member m : c.members) {
            if (m.leader != null && !m.leader.entity.isRemoved()) {
                m.entity.attachLeash(m.leader.entity, true);
            }
        }
        c.sleeping = false;
    }

    /** Mnożnik prędkości, żeby wszyscy szli spokojnym krokiem i nadganiali, gdy zostaną. */
    private static double speedFor(MobEntity entity, double dist) {
        double base = entity instanceof CaravanVillager ? 0.45
                : entity instanceof KnightEntity ? 0.65
                : entity instanceof IronGolemEntity ? 0.7
                : entity instanceof AbstractHorseEntity ? 1.0 : 0.9;
        return dist > 4 ? base * 1.6 : base;
    }

    private static void remove(Caravan c) {
        for (Member m : c.members) {
            m.entity.detachLeash(true, false);
        }
        for (Member m : c.members) {
            ALIVE.remove(m.entity.getUuid());
            m.entity.discard();
        }
        c.members.clear();
    }
}
