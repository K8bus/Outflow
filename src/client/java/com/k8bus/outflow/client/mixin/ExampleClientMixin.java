package com.k8bus.outflow.client.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Przykładowy (szablonowy) mixin kliencki Fabric podpięty pod klasę {@link Minecraft}.
 */
@Mixin(Minecraft.class)
public class ExampleClientMixin {
	/**
	 * Punkt wstrzyknięcia na początku uruchomienia pętli klienta gry (obecnie nie zawiera logiki).
	 *
	 * @param info kontekst wywołania wstrzyknięcia
	 */
	@Inject(at = @At("HEAD"), method = "run")
	private void init(CallbackInfo info) {
	}
}
