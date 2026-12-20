package com.k8bus.outflow.mixin;

import com.k8bus.outflow.config.OutflowConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * W trybie {@code glaciers.glacierWorldEnabled} (Glacier World / epoka lodowcowa) zdejmuje
 * ograniczenia temperaturowe i opadowe biomów: cały świat zachowuje się jak mroźny klimat
 * śnieżny (śnieg i lód w {@code SnowAndFreezeFeature}, opady śniegu zamiast deszczu,
 * w tym na pustyniach, w dżunglach, badlandsach i na oceanach).
 */
@Mixin(Biome.class)
public class BiomeMixin {
	@Inject(method = "warmEnoughToRain", at = @At("HEAD"), cancellable = true)
	private void outflow$glacierWorldAlwaysCold(BlockPos pos, int seaLevel, CallbackInfoReturnable<Boolean> cir) {
		if (OutflowConfig.glaciers().glacierWorldEnabled) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "getPrecipitationAt", at = @At("HEAD"), cancellable = true)
	private void outflow$glacierWorldAlwaysSnow(BlockPos pos, int seaLevel, CallbackInfoReturnable<Biome.Precipitation> cir) {
		if (OutflowConfig.glaciers().glacierWorldEnabled) {
			cir.setReturnValue(Biome.Precipitation.SNOW);
		}
	}
}
