package com.k8bus.outflow.mixin;

import com.k8bus.outflow.worldgen.feature.OutflowRandomStateAccess;
import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Przechwytuje przypisaną w {@link RandomState} funkcję {@code preliminarySurfaceLevel}
 * przed ewentualną kompilacją {@link NoiseRouter} przez mody optymalizujące (np. C2ME DFC).
 */
@Mixin(value = RandomState.class, priority = 500)
public class RandomStateMixin implements OutflowRandomStateAccess {
	@Shadow
	@Final
	private NoiseRouter router;

	@Unique
	private DensityFunction outflow$uncompiledPrelimSurface;

	@Inject(
			method = "<init>",
			at = @At(
					value = "FIELD",
					target = "Lnet/minecraft/world/level/levelgen/RandomState;router:Lnet/minecraft/world/level/levelgen/NoiseRouter;",
					opcode = Opcodes.PUTFIELD,
					shift = At.Shift.AFTER
			)
	)
	private void outflow$capturePrelimSurface(
			NoiseGeneratorSettings settings,
			HolderGetter<NormalNoise.NoiseParameters> noises,
			long seed,
			CallbackInfo ci
	) {
		if (this.router != null) {
			this.outflow$uncompiledPrelimSurface = this.router.preliminarySurfaceLevel();
		}
	}

	@Override
	public DensityFunction outflow$getUncompiledPrelimSurface() {
		return outflow$uncompiledPrelimSurface;
	}
}
