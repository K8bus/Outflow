package com.k8bus.outflow.worldgen.feature;

import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.feature.icefloe.IceFloePhase;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.Feature;

/**
 * Cecha generowania świata (feature) uruchamiająca etap tworzenia wielokątnych kier lodowych
 * oraz post-processing wygładzania lodu i śniegu na zamarzniętych wodach i stokach.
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
	 * Wyznacza współrzędne chunku z pozycji {@code origin}, deleguje generowanie kier do {@link IceFloePhase#apply}
	 * (jeśli {@code features.iceFloesEnabled}) oraz uruchamia wygładzanie lodu i śniegu.
	 */
	@Override
	public boolean place(WorldGenLevel level, ChunkGenerator chunkGenerator, RandomSource random, BlockPos origin) {
		if (!Level.OVERWORLD.equals(level.getLevel().dimension())) {
			return false;
		}
		int chunkX = origin.getX() >> 4;
		int chunkZ = origin.getZ() >> 4;
		if (OutflowConfig.features().iceFloesEnabled) {
			IceFloePhase.apply(level, chunkGenerator, chunkX, chunkZ, level.getSeed());
		}
		SiaGlacierField.smoothGlacierSnowInChunk(level, chunkGenerator, chunkX, chunkZ);
		return true;
	}
}
