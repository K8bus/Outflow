package com.k8bus.outflow.worldgen.feature;

import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * Interfejs dostępowy do przechwycenia/związania nieskompilowanych funkcji {@code preliminarySurfaceLevel}
 * oraz {@code finalDensity} poza kompilatorem {@code NoiseRouter} (np. C2ME DFC), aby umożliwić
 * wyszukiwanie binarne i współdzielone buforowanie 2D/3D w {@link FastHeightSampler}.
 */
public interface OutflowRandomStateAccess {
	DensityFunction outflow$getUncompiledPrelimSurface();

	DensityFunction outflow$getUncompiledFinalDensity();
}
