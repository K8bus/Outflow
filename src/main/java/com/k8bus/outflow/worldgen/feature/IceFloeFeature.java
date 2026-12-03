package com.k8bus.outflow.worldgen.feature;

import com.k8bus.outflow.worldgen.region.SiaGlacierField;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.Feature;

/**
 * Cecha generowania świata (feature) uruchamiająca etap tworzenia wielokątnych kier lodowych na zamarzniętych wodach.
 */
public final class IceFloeFeature implements Feature {
	/** Pojedyncza współdzielona instancja cechy (singleton). */
	public static final IceFloeFeature INSTANCE = new IceFloeFeature();
	/** Kodek serializacji zwracający zawsze instancję {@link #INSTANCE} (brak dodatkowej konfiguracji). */
	public static final MapCodec<IceFloeFeature> CODEC = MapCodec.unit(INSTANCE);

	/**
	 * Zwraca kodek używany do serializacji i deserializacji tej cechy.
	 */
	@Override
	public MapCodec<IceFloeFeature> codec() {
		return CODEC;
	}

	/**
	 * Wyznacza współrzędne chunku z pozycji {@code origin} i deleguje generowanie kier do {@link IceFloePhase#apply}.
	 */
	@Override
	public boolean place(WorldGenLevel level, ChunkGenerator chunkGenerator, RandomSource random, BlockPos origin) {
		int chunkX = origin.getX() >> 4;
		int chunkZ = origin.getZ() >> 4;
		IceFloePhase.apply(level, chunkX, chunkZ, level.getSeed());
		SiaGlacierField.smoothGlacierSnowInChunk(level, chunkGenerator, chunkX, chunkZ);
		return true;
	}
}
