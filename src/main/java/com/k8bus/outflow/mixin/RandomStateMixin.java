package com.k8bus.outflow.mixin;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.feature.OutflowRandomStateAccess;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Climate;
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
 * Zapewnia {@link FastHeightSampler} i {@link com.k8bus.outflow.worldgen.feature.CachingBiomeResolver}
 * dostęp do nieskompilowanych, związanych z ziarnem drzew {@link DensityFunction} jeszcze przed lub obok
 * kompilatora {@code NoiseRouter} w C2ME 0.4.0 ({@code c2me-opts-dfc}, priorytet 900).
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
	@Final
	private Climate.Sampler sampler;

	@Shadow
	public abstract NormalNoise getOrCreateNoise(net.minecraft.resources.ResourceKey<NormalNoise.NoiseParameters> key);

	@Unique
	private NoiseRouter outflow$uncompiledRouter;

	@Unique
	private Climate.Sampler outflow$uncompiledSampler;

	@Unique
	private DensityFunction outflow$uncompiledInitialDensity;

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
		NoiseRouter originalFromC2me = FastHeightSampler.tryExtractOriginalRouter(this.router);
		if (originalFromC2me != null) {
			this.outflow$uncompiledRouter = originalFromC2me;
			this.outflow$uncompiledInitialDensity = originalFromC2me.initialDensityWithoutJaggedness();
			this.outflow$uncompiledFinalDensity = originalFromC2me.finalDensity();
			this.outflow$uncompiledSampler = new Climate.Sampler(
					originalFromC2me.temperature(),
					originalFromC2me.vegetation(),
					originalFromC2me.continents(),
					originalFromC2me.erosion(),
					originalFromC2me.depth(),
					originalFromC2me.ridges(),
					this.sampler != null ? this.sampler.spawnTarget() : settings.spawnTarget()
			);
			return;
		}

		DensityFunction routerInitial = this.router.initialDensityWithoutJaggedness();
		DensityFunction routerFinal = this.router.finalDensity();
		boolean initialUncompiled = !FastHeightSampler.isCompiledDensityFunction(routerInitial);
		boolean finalUncompiled = !FastHeightSampler.isCompiledDensityFunction(routerFinal);
		boolean samplerUncompiled = this.sampler != null
				&& !FastHeightSampler.isCompiledDensityFunction(this.sampler.depth())
				&& !FastHeightSampler.isCompiledDensityFunction(this.sampler.temperature());

		if (initialUncompiled && finalUncompiled && samplerUncompiled) {
			this.outflow$uncompiledRouter = this.router;
			this.outflow$uncompiledSampler = this.sampler;
			this.outflow$uncompiledInitialDensity = routerInitial;
			this.outflow$uncompiledFinalDensity = routerFinal;
			return;
		}

		// Awaryjne wiązanie AST z NoiseGeneratorSettings, gdy inny mod skompilował NoiseRouter przed priorytetem 500
		DensityFunction.Visitor wiringVisitor = new OutflowNoiseWiringVisitor(seed, settings.useLegacyRandomSource());
		NoiseRouter wiredRouter = settings.noiseRouter().mapAll(wiringVisitor);
		this.outflow$uncompiledRouter = wiredRouter;
		this.outflow$uncompiledInitialDensity = initialUncompiled
				? routerInitial
				: wiredRouter.initialDensityWithoutJaggedness();
		this.outflow$uncompiledFinalDensity = finalUncompiled
				? routerFinal
				: wiredRouter.finalDensity();
		this.outflow$uncompiledSampler = samplerUncompiled
				? this.sampler
				: new Climate.Sampler(
						wiredRouter.temperature(),
						wiredRouter.vegetation(),
						wiredRouter.continents(),
						wiredRouter.erosion(),
						wiredRouter.depth(),
						wiredRouter.ridges(),
						this.sampler != null ? this.sampler.spawnTarget() : settings.spawnTarget()
				);
	}

	@Override
	public NoiseRouter outflow$getUncompiledRouter() {
		return outflow$uncompiledRouter;
	}

	@Override
	public Climate.Sampler outflow$getUncompiledSampler() {
		return outflow$uncompiledSampler;
	}

	@Override
	public DensityFunction outflow$getUncompiledInitialDensity() {
		return outflow$uncompiledInitialDensity;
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
			if (useLegacyInit) {
				if (noiseData.is(Noises.TEMPERATURE)) {
					NormalNoise noise = NormalNoise.createLegacyNetherBiome(
							new LegacyRandomSource(seed),
							new NormalNoise.NoiseParameters(-7, 1.0)
					);
					return new DensityFunction.NoiseHolder(noiseData, noise);
				}
				if (noiseData.is(Noises.VEGETATION)) {
					NormalNoise noise = NormalNoise.createLegacyNetherBiome(
							new LegacyRandomSource(seed + 1L),
							new NormalNoise.NoiseParameters(-7, 1.0)
					);
					return new DensityFunction.NoiseHolder(noiseData, noise);
				}
				if (noiseData.is(Noises.SHIFT)) {
					NormalNoise noise = NormalNoise.create(
							random.fromHashOf(Noises.SHIFT.location()),
							new NormalNoise.NoiseParameters(0, 0.0)
					);
					return new DensityFunction.NoiseHolder(noiseData, noise);
				}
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
						: random.fromHashOf(ResourceLocation.withDefaultNamespace("terrain")));
			}
			if (df.getClass().getName().endsWith("$EndIslandDensityFunction")) {
				return DensityFunctions.endIslands(seed);
			}
			return df;
		}
	}
}
