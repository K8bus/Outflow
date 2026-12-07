package com.k8bus.outflow.worldgen.feature;

import com.k8bus.outflow.config.OutflowConfig;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.Feature;

/**
 * Cecha generowania świata (feature) uruchamiająca etap odsłaniania skalnych ścian klifów w chunku.
 */
public final class CliffFaceFeature implements Feature {
	/** Pojedyncza współdzielona instancja cechy (singleton). */
	public static final CliffFaceFeature INSTANCE = new CliffFaceFeature();
	/** Kodek serializacji zwracający zawsze instancję {@link #INSTANCE} (brak dodatkowej konfiguracji). */
	public static final MapCodec<CliffFaceFeature> CODEC = MapCodec.unit(INSTANCE);

	/**
	 * Zwraca kodek używany do serializacji i deserializacji tej cechy.
	 */
	@Override
	public MapCodec<CliffFaceFeature> codec() {
		return CODEC;
	}

	/**
	 * Uruchamia fazę odsłaniania klifów dla chunku zawierającego pozycję {@code origin},
	 * o ile opcja {@code features.cliffFaceEnabled} jest włączona w konfiguracji.
	 */
	@Override
	public boolean place(WorldGenLevel level, ChunkGenerator chunkGenerator, RandomSource random, BlockPos origin) {
		if (!Level.OVERWORLD.equals(level.getLevel().dimension()) || !OutflowConfig.features().cliffFaceEnabled) {
			return false;
		}
		ChunkAccess chunk = level.getChunk(origin);
		CliffFacePhase.apply(chunk);
		return true;
	}
}
