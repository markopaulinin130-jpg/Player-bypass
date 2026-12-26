package com.playermod.mixin;

import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Mixin stub — chunk detection now handled by ClientChunkEvents in UltimateScanner.
 */
@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {
}
