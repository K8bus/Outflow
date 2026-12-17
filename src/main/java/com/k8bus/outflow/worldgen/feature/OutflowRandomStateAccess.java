package com.k8bus.outflow.worldgen.feature;

import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseRouter;

/**
 * Interfejs dostępowy do przechwycenia/odzyskania nieskompilowanych funkcji {@link DensityFunction},
 * {@link NoiseRouter} oraz {@link Climate.Sampler} przed lub obok kompilatora C2ME DFC (0.4.0),
 * umożliwiając buforowanie kolumnowe {@code Cache2D}/{@code FlatCache}/{@code CacheOnce} poza {@code NoiseChunk}.
 */
public interface OutflowRandomStateAccess {
	NoiseRouter outflow$getUncompiledRouter();

	Climate.Sampler outflow$getUncompiledSampler();

	DensityFunction outflow$getUncompiledInitialDensity();

	DensityFunction outflow$getUncompiledFinalDensity();
}
