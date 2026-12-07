package com.k8bus.outflow.worldgen.feature;

import com.k8bus.outflow.config.OutflowConfig;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * Cecha generowania świata (feature) uruchamiająca etap odsłaniania skalnych ścian klifów w chunku.
 */
public final class CliffFaceFeature extends Feature<NoneFeatureConfiguration> {
	/** Pojedyncza współdzielona instancja cechy (singleton). */
	public static final CliffFaceFeature INSTANCE = new CliffFaceFeature();

	private CliffFaceFeature() {
		super(NoneFeatureConfiguration.CODEC);
	}

	/**
	 * Uruchamia fazę odsłaniania klifów dla chunku zawierającego pozycję {@code origin},
	 * o ile opcja {@code features.cliffFaceEnabled} jest włączona w konfiguracji.
	 */
	@Override
	public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
		if (!OutflowConfig.features().cliffFaceEnabled) {
			return false;
		}
		ChunkAccess chunk = context.level().getChunk(context.origin());
		CliffFacePhase.apply(chunk);
		return true;
	}
}
