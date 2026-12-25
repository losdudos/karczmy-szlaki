package pl.filip.szlaki;

import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricEntityTypeBuilder;
import net.minecraft.entity.EntityDimensions;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.SpawnGroup;
import net.minecraft.entity.ai.goal.LookAtEntityGoal;
import net.minecraft.entity.ai.goal.SwimGoal;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;
import net.minecraft.world.World;

/** Kupiec z karawany: wygląda i handluje jak villager, ale nie ma własnego "mózgu" - prowadzi go karawana. */
public class CaravanVillager extends VillagerEntity {
    public static EntityType<CaravanVillager> TYPE;

    public CaravanVillager(EntityType<? extends CaravanVillager> type, World world) {
        super(type, world);
    }

    static void register() {
        TYPE = Registry.register(Registries.ENTITY_TYPE, new Identifier("karczmy", "kupiec"),
                FabricEntityTypeBuilder.<CaravanVillager>create(SpawnGroup.MISC, CaravanVillager::new)
                        .dimensions(EntityDimensions.fixed(0.6f, 1.95f))
                        .build());
        FabricDefaultAttributeRegistry.register(TYPE, VillagerEntity.createVillagerAttributes());
    }

    @Override
    protected void initGoals() {
        this.goalSelector.add(0, new SwimGoal(this));
        this.goalSelector.add(5, new LookAtEntityGoal(this, PlayerEntity.class, 6.0f));
    }

    @Override
    protected void mobTick() {
        // Celowo bez zadań villagera (praca, spanie, uciekanie do domu).
    }
}
