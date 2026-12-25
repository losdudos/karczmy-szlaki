package pl.filip.szlaki;

import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
import net.minecraft.entity.EntityDimensions;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.ai.goal.ActiveTargetGoal;
import net.minecraft.entity.ai.goal.Goal;
import net.minecraft.entity.ai.goal.LookAroundGoal;
import net.minecraft.entity.ai.goal.LookAtEntityGoal;
import net.minecraft.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.entity.ai.goal.RevengeGoal;
import net.minecraft.entity.ai.goal.SwimGoal;
import net.minecraft.entity.attribute.DefaultAttributeContainer;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.CreeperEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.world.World;

import java.util.EnumSet;
import java.util.UUID;

/** Rycerz najemnik: za szmaragdy chodzi za graczem i go broni przez 3 dni. */
public class KnightEntity extends PathAwareEntity {
    private static final int PRICE = 8;
    private static final int CONTRACT_TICKS = 72000;

    public static EntityType<KnightEntity> TYPE;

    private UUID owner;
    private int ticksLeft;
    /** Strażnik karawany: nie do wynajęcia, walczy z potworami. */
    private boolean caravan;

    void joinCaravan() {
        caravan = true;
    }

    public KnightEntity(EntityType<? extends KnightEntity> type, World world) {
        super(type, world);
        this.setPersistent();
        this.equipStack(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
        this.equipStack(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
        this.setEquipmentDropChance(EquipmentSlot.MAINHAND, 0.0f);
        this.setEquipmentDropChance(EquipmentSlot.OFFHAND, 0.0f);
    }

    static void register() {
        TYPE = Registry.register(Registries.ENTITY_TYPE, new Identifier("karczmy", "rycerz"),
                FabricEntityTypeBuilder.<KnightEntity>create(SpawnGroup.MISC, KnightEntity::new)
                        .dimensions(EntityDimensions.fixed(0.6f, 1.95f))
                        .build());
        FabricDefaultAttributeRegistry.register(TYPE, createKnightAttributes());
    }

    private static DefaultAttributeContainer.Builder createKnightAttributes() {
        return MobEntity.createMobAttributes()
                .add(EntityAttributes.GENERIC_MAX_HEALTH, 40.0)
                .add(EntityAttributes.GENERIC_MOVEMENT_SPEED, 0.32)
                .add(EntityAttributes.GENERIC_ATTACK_DAMAGE, 4.0)
                .add(EntityAttributes.GENERIC_ARMOR, 14.0)
                .add(EntityAttributes.GENERIC_FOLLOW_RANGE, 24.0);
    }

    @Override
    protected void initGoals() {
        this.goalSelector.add(0, new SwimGoal(this));
        this.goalSelector.add(2, new MeleeAttackGoal(this, 1.1, true));
        this.goalSelector.add(3, new FollowOwnerGoal());
        this.goalSelector.add(6, new LookAtEntityGoal(this, PlayerEntity.class, 8.0f));
        this.goalSelector.add(7, new LookAroundGoal(this));
        this.targetSelector.add(1, new DefendOwnerGoal());
        this.targetSelector.add(2, new RevengeGoal(this));
        this.targetSelector.add(3, new ActiveTargetGoal<>(this, MobEntity.class, 10, true, false,
                e -> (owner != null || caravan) && e instanceof Monster && !(e instanceof CreeperEntity)));
    }

    private PlayerEntity ownerPlayer() {
        return owner == null ? null : this.getWorld().getPlayerByUuid(owner);
    }

    @Override
    protected ActionResult interactMob(PlayerEntity player, Hand hand) {
        if (hand != Hand.MAIN_HAND) {
            return ActionResult.PASS;
        }
        if (this.getWorld().isClient) {
            return ActionResult.SUCCESS;
        }
        if (caravan) {
            say(player, "Pilnuję karawany, nie jestem do wynajęcia.");
            return ActionResult.SUCCESS;
        }
        if (owner != null) {
            if (!owner.equals(player.getUuid())) {
                say(player, "Mam już zlecenie.");
            } else if (player.isSneaking()) {
                owner = null;
                ticksLeft = 0;
                say(player, "Bywaj. Umowa rozwiązana.");
            } else {
                say(player, "Jeszcze " + (ticksLeft / 1200 + 1) + " min w Twojej służbie. (kucnij i kliknij, by zwolnić)");
            }
            return ActionResult.SUCCESS;
        }
        ItemStack held = player.getStackInHand(hand);
        if (held.isOf(Items.EMERALD) && held.getCount() >= PRICE) {
            if (!player.getAbilities().creativeMode) {
                held.decrement(PRICE);
            }
            owner = player.getUuid();
            ticksLeft = CONTRACT_TICKS;
            say(player, "Mój miecz jest Twój na 3 dni.");
        } else {
            say(player, "Najem: " + PRICE + " szmaragdów za 3 dni. Trzymaj je w ręce i kliknij.");
        }
        return ActionResult.SUCCESS;
    }

    private void say(PlayerEntity player, String line) {
        player.sendMessage(Text.literal("Rycerz: " + line), false);
    }

    @Override
    public void tickMovement() {
        this.tickHandSwing();
        super.tickMovement();
        if (!this.getWorld().isClient) {
            if (owner != null && --ticksLeft <= 0) {
                owner = null;
            }
            if (this.age % 40 == 0) {
                this.heal(1.0f);
            }
        }
    }

    @Override
    public boolean canImmediatelyDespawn(double distanceSquared) {
        return false;
    }

    @Override
    public void writeCustomDataToNbt(NbtCompound nbt) {
        super.writeCustomDataToNbt(nbt);
        if (owner != null) {
            nbt.putUuid("Owner", owner);
            nbt.putInt("TicksLeft", ticksLeft);
        }
    }

    @Override
    public void readCustomDataFromNbt(NbtCompound nbt) {
        super.readCustomDataFromNbt(nbt);
        if (nbt.containsUuid("Owner")) {
            owner = nbt.getUuid("Owner");
            ticksLeft = nbt.getInt("TicksLeft");
        }
    }

    /** Idzie za właścicielem; gdy zostanie daleko w tyle, teleportuje się do niego. */
    private class FollowOwnerGoal extends Goal {
        private int repath = 0;

        @Override
        public boolean shouldRunEveryTick() {
            return true;
        }

        FollowOwnerGoal() {
            this.setControls(EnumSet.of(Control.MOVE, Control.LOOK));
        }

        @Override
        public boolean canStart() {
            PlayerEntity p = ownerPlayer();
            return p != null && !p.isSpectator() && squaredDistanceTo(p) > 36.0;
        }

        @Override
        public boolean shouldContinue() {
            PlayerEntity p = ownerPlayer();
            return p != null && squaredDistanceTo(p) > 9.0;
        }

        @Override
        public void tick() {
            PlayerEntity p = ownerPlayer();
            if (p == null) {
                return;
            }
            getLookControl().lookAt(p, 10.0f, getMaxLookPitchChange());
            if (squaredDistanceTo(p) > 256.0 && (p.isOnGround() || p.getAbilities().flying == false)) {
                refreshPositionAndAngles(p.getX(), p.getY(), p.getZ(), getYaw(), getPitch());
                getNavigation().stop();
            } else if (--repath <= 0) {
                repath = 10;
                getNavigation().startMovingTo(p, 1.15);
            }
        }

        @Override
        public void start() {
            repath = 0;
        }

        @Override
        public void stop() {
            getNavigation().stop();
        }
    }

    /** Atakuje to, co bije właściciela lub co właściciel zaatakował. */
    private class DefendOwnerGoal extends Goal {
        private LivingEntity target;

        @Override
        public boolean canStart() {
            PlayerEntity p = ownerPlayer();
            if (p == null) {
                return false;
            }
            target = p.getAttacker() != null ? p.getAttacker() : p.getAttacking();
            return target != null && target != KnightEntity.this && !(target instanceof PlayerEntity)
                    && !(target instanceof KnightEntity) && target.isAlive();
        }

        @Override
        public void start() {
            setTarget(target);
        }

        @Override
        public boolean shouldContinue() {
            return false;
        }
    }
}
