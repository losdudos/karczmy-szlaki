package pl.filip.szlaki;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.render.entity.BipedEntityRenderer;
import net.minecraft.client.render.entity.EntityRendererFactory;
import net.minecraft.client.render.entity.VillagerEntityRenderer;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.client.render.entity.model.EntityModelLayers;
import net.minecraft.util.Identifier;

public final class SzlakiClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        EntityRendererRegistry.register(KnightEntity.TYPE, KnightRenderer::new);
        EntityRendererRegistry.register(CaravanVillager.TYPE, VillagerEntityRenderer::new);
    }

    private static final class KnightRenderer extends BipedEntityRenderer<KnightEntity, BipedEntityModel<KnightEntity>> {
        private static final Identifier TEXTURE = new Identifier("karczmy", "textures/entity/rycerz.png");

        KnightRenderer(EntityRendererFactory.Context context) {
            super(context, new BipedEntityModel<>(context.getPart(EntityModelLayers.PLAYER)), 0.5f);
        }

        @Override
        public Identifier getTexture(KnightEntity entity) {
            return TEXTURE;
        }
    }
}
