package com.k8bus.outflow.worldgen.feature;

import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.feature.icefloe.IceFloePhase;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * Cecha generowania świata (feature) uruchamiająca etap tworzenia wielokątnych kier lodowych
 * oraz post-processing wygładzania lodu i śniegu na zamarzniętych wodach i stokach.
 */
public final class IceFloeFeature extends Feature<NoneFeatureConfiguration> {
	/** Pojedyncza współdzielona instancja cechy (singleton). */
	public static final IceFloeFeature INSTANCE = new IceFloeFeature();

	private IceFloeFeature() {
		super(NoneFeatureConfiguration.CODEC);
	}

	/**
	 * Wyznacza współrzędne chunku z pozycji {@code origin}, deleguje generowanie kier do {@link IceFloePhase#apply}
	 * (jeśli {@code features.iceFloesEnabled}) oraz uruchamia wygładzanie lodu i śniegu.
	 */
	@Override
	public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
		WorldGenLevel level = context.level();
		if (!Level.OVERWORLD.equals(level.getLevel().dimension())) {
			return false;
		}
		BlockPos origin = context.origin();
		int chunkX = origin.getX() >> 4;
		int chunkZ = origin.getZ() >> 4;
		if (OutflowConfig.features().iceFloesEnabled) {
			IceFloePhase.apply(level, context.chunkGenerator(), chunkX, chunkZ, level.getSeed());
		}
		SiaGlacierField.smoothGlacierSnowInChunk(level, context.chunkGenerator(), chunkX, chunkZ);
		return true;
	}
}
