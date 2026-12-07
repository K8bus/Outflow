package com.k8bus.outflow.mixin;

import com.k8bus.outflow.worldgen.feature.OutflowRandomStateAccess;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Zapewnia {@link com.k8bus.outflow.worldgen.feature.FastHeightSampler} dostęp do nieskompilowanych,
 * związanych z ziarnem drzew {@link DensityFunction} ({@code preliminarySurfaceLevel} oraz {@code finalDensity})
 * nawet wtedy, gdy mody optymalizujące (np. C2ME DFC) skompilowały {@link NoiseRouter} w {@link RandomState}.
 */
@Mixin(value = RandomState.class, priority = 500)
public abstract class RandomStateMixin implements OutflowRandomStateAccess {
	@Shadow
	@Final
	private PositionalRandomFactory random;

	@Shadow
	@Final
	private NoiseRouter router;

	@Shadow
	public abstract NormalNoise getOrCreateNoise(net.minecraft.resources.ResourceKey<NormalNoise.NoiseParameters> key);

	@Unique
	private DensityFunction outflow$uncompiledPrelimSurface;

	@Unique
	private DensityFunction outflow$uncompiledFinalDensity;

	@Inject(method = "<init>", at = @At("RETURN"))
	private void outflow$captureOrWireUncompiledFunctions(
			NoiseGeneratorSettings settings,
			HolderGetter<NormalNoise.NoiseParameters> noises,
			long seed,
			CallbackInfo ci
	) {
		if (this.router == null) {
			return;
		}
		DensityFunction routerPrelim = this.router.preliminarySurfaceLevel();
		DensityFunction routerFinal = this.router.finalDensity();
		boolean prelimVanilla = routerPrelim != null && routerPrelim.getClass().getName().startsWith("net.minecraft.");
		boolean finalVanilla = routerFinal != null && routerFinal.getClass().getName().startsWith("net.minecraft.");

		if (prelimVanilla && finalVanilla) {
			this.outflow$uncompiledPrelimSurface = routerPrelim;
			this.outflow$uncompiledFinalDensity = routerFinal;
			return;
		}

		// C2ME DFC skompilował NoiseRouter przed zakończeniem konstruktora: zwiąż czyste AST z NoiseGeneratorSettings
		DensityFunction.Visitor wiringVisitor = new OutflowNoiseWiringVisitor(seed, settings.useLegacyRandomSource());
		NoiseRouter rawRouter = settings.noiseRouter();
		this.outflow$uncompiledPrelimSurface = prelimVanilla
				? routerPrelim
				: rawRouter.preliminarySurfaceLevel().mapAll(wiringVisitor);
		this.outflow$uncompiledFinalDensity = finalVanilla
				? routerFinal
				: rawRouter.finalDensity().mapAll(wiringVisitor);
	}

	@Override
	public DensityFunction outflow$getUncompiledPrelimSurface() {
		return outflow$uncompiledPrelimSurface;
	}

	@Override
	public DensityFunction outflow$getUncompiledFinalDensity() {
		return outflow$uncompiledFinalDensity;
	}

	@Unique
	private final class OutflowNoiseWiringVisitor implements DensityFunction.Visitor {
		private final long seed;
		private final boolean useLegacyInit;
		private final Map<DensityFunction, DensityFunction> wrapped = new HashMap<>();

		OutflowNoiseWiringVisitor(long seed, boolean useLegacyInit) {
			this.seed = seed;
			this.useLegacyInit = useLegacyInit;
		}

		@Override
		public DensityFunction.NoiseHolder visitNoise(DensityFunction.NoiseHolder holder) {
			Holder<NormalNoise.NoiseParameters> noiseData = holder.noiseData();
			if (noiseData.is(Noises.TEMPERATURE_NETHER)) {
				NormalNoise noise = NormalNoise.createLegacyNetherBiome(new LegacyRandomSource(seed), noiseData.value());
				return new DensityFunction.NoiseHolder(noiseData, noise);
			}
			if (noiseData.is(Noises.VEGETATION_NETHER)) {
				NormalNoise noise = NormalNoise.createLegacyNetherBiome(new LegacyRandomSource(seed + 1L), noiseData.value());
				return new DensityFunction.NoiseHolder(noiseData, noise);
			}
			NormalNoise noise = getOrCreateNoise(noiseData.unwrapKey().orElseThrow());
			return new DensityFunction.NoiseHolder(noiseData, noise);
		}

		@Override
		public DensityFunction apply(DensityFunction df) {
			return wrapped.computeIfAbsent(df, this::wrapNew);
		}

		private DensityFunction wrapNew(DensityFunction df) {
			if (df instanceof BlendedNoise blended) {
				return blended.withNewRandom(useLegacyInit
						? new LegacyRandomSource(seed)
						: random.fromHashOf(Identifier.withDefaultNamespace("terrain")));
			}
			if (df instanceof DensityFunctions.EndIslandDensityFunction) {
				return new DensityFunctions.EndIslandDensityFunction(seed);
			}
			return df;
		}
	}
}
