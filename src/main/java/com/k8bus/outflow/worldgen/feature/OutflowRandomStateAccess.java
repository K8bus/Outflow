package com.k8bus.outflow.worldgen.feature;

import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * Interfejs dostępowy do przechwycenia wstępnej funkcji powierzchni przed kompilacją {@code NoiseRouter}
 * (np. przez C2ME DFC), aby umożliwić wyszukiwanie binarne i buforowanie 2D w {@link FastHeightSampler}.
 */
public interface OutflowRandomStateAccess {
	DensityFunction outflow$getUncompiledPrelimSurface();
}
