package com.k8bus.outflow.mixin.compat.dh;

import com.seibel.distanthorizons.core.level.DhClientLevel;
import com.seibel.distanthorizons.core.multiplayer.client.AbstractFullDataNetworkRequestQueue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Akcesor udostępniający {@link DhClientLevel} z kolejki sieciowej/klienckiej DH. */
@Mixin(value = AbstractFullDataNetworkRequestQueue.class, remap = false)
public interface AbstractFullDataNetworkRequestQueueAccessor {
	@Accessor("level")
	DhClientLevel outflow$getLevel();
}
