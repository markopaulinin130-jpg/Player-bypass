package com.playermod.mixin;

import com.playermod.PlayerMod;
import com.playermod.scanner.BaseFinder;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Intercepts ClientLevel.addEntity() to capture ALL entity spawns.
 * This is the core entry point for Specter-style entity ID detection.
 *
 * When any entity is added to the client level (mob, animal, item frame,
 * boat, etc.), we track its entity ID to detect chunks that have been
 * loaded for a long time (= player activity).
 */
@Mixin(ClientLevel.class)
public class ClientLevelMixin {

    @Inject(method = "addEntity", at = @At("TAIL"), require = 0)
    private void playermod$onAddEntity(Entity entity, CallbackInfo ci) {
        if (!PlayerMod.enabled) return;
        try {
            BaseFinder.getInstance().onEntityAdded(entity);
        } catch (Exception ignored) {}
    }
}
