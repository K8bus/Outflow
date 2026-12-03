package com.k8bus.outflow.mixin;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Przykładowy (szablonowy) mixin serwerowy Fabric podpięty pod {@link MinecraftServer}.
 */
@Mixin(MinecraftServer.class)
public class ExampleMixin {
	/**
	 * Punkt wstrzyknięcia na początku ładowania świata serwera (obecnie nie zawiera logiki).
	 *
	 * @param info kontekst wywołania wstrzyknięcia
	 */
	@Inject(at = @At("HEAD"), method = "loadLevel")
	private void init(CallbackInfo info) {
	}
}
