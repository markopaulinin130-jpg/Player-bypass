package com.playermod.mixin;

import com.playermod.PlayerMod;
import com.playermod.scanner.PacketPlayerFinder;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.core.registries.BuiltInRegistries;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercepts ClientLevel.addEntity() to capture ALL entity spawns.
 * Forwards to PacketPlayerFinder for entity leak detection.
 */
@Mixin(ClientLevel.class)
public class ClientLevelMixin {

    @Inject(method = "addEntity", at = @At("TAIL"), require = 0)
    private void playermod$onAddEntity(Entity entity, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            String entityType = "unknown";
            try {
                var key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
                if (key != null) entityType = key.getPath();
            } catch (Exception ignored) {}

            PacketPlayerFinder.getInstance().onEntityPacket(
                entity.getX(), entity.getY(), entity.getZ(),
                entityType, entity.getId()
            );
        } catch (Exception ignored) {}
    }
}
