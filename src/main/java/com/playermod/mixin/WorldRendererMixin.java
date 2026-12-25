package com.playermod.mixin;

import net.minecraft.client.render.WorldRenderer;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Placeholder mixin on WorldRenderer.
 * The actual rendering hooks use Fabric's WorldRenderEvents API,
 * but we keep this mixin registered so we can inject here later
 * if needed (e.g., to disable entity culling for tracked players).
 */
@Mixin(WorldRenderer.class)
public class WorldRendererMixin {
    // future: inject into setupTerrain or entity render to force
    // loading/rendering of tracked player entities even when
    // the client would normally cull them
}
