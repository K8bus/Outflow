package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.biome.Biomes;

/**
 * Klasyfikator reżimu kriologicznego basenów jeziornych oraz predykaty biomów górskich/dolinnych
 * zasilających i przyjmujących lodowce.
 */
public final class CryoRegimeClassifier {
	private CryoRegimeClassifier() {
	}

	/**
	 * Prosta klasyfikacja reżimu lodowego basenu wyłącznie na podstawie biomu w środku jeziora,
	 * poziomu wody i szacowanej głębokości niecki (bez skanowania otaczających szczytów).
	 */
	public static CryoRegime classifyBasinRegime(
			Holder<Biome> centerBiome,
			LakeBasinData lake,
			int seaLevel
	) {
		if (centerBiome == null) {
			return CryoRegime.LIQUID;
		}
		int relief = Math.max(0, lake.waterLevel - lake.minBasinY);
		int effectiveRelief = Math.max(relief * 2, lake.waterLevel >= seaLevel + 48 ? 24 : relief);
		return CryoRegime.classify(centerBiome, lake.waterLevel, effectiveRelief, seaLevel);
	}

	/**
	 * Pełna klasyfikacja reżimu uwzględniająca otaczającą dolinę: oprócz jezior leżących wprost na
	 * lodowcowych szczytach, awansuje chłodne zamknięte doliny górskie otoczone wysokimi szczytami
	 * ({@code FROZEN_PEAKS}, {@code SNOWY_SLOPES}, {@code JAGGED_PEAKS} lub zimne szczyty) do trybu
	 * pełnodolinowego {@link CryoRegime#GLACIAL_WALL} – nawet jeśli samo dno doliny jest zalesione
	 * ({@code grove} / {@code snowy_taiga} / zimna {@code taiga}).
	 */
	public static CryoRegime classifyBasinRegime(
			RegionPos.RegionContext ctx,
			MegaRegion mega,
			NoiseBiomeResolver NoiseBiomeResolver,
			FastHeightSampler heightSampler,
			Holder<Biome> centerBiome,
			LakeBasinData lake,
			int seaLevel
	) {
		CryoRegime base = classifyBasinRegime(centerBiome, lake, seaLevel);
		if (base == CryoRegime.GLACIAL_WALL || base == CryoRegime.OCEAN_SINK || centerBiome == null) {
			return base;
		}

		// Awansuj tylko wyraźne, wysoko położone doliny górskie (nigdy płaskich równin ani małych oczek wodnych)
		RegionProfile profile = ctx.profile();
		int minValleyCells = 12;
		if (lake.basinCellCount < minValleyCells || lake.waterLevel < seaLevel + 16) {
			return base;
		}
		boolean glacierWorld = OutflowConfig.glaciers().glacierWorldEnabled;
		// Nigdy nie awansuj płaskich jezior polarnych równin (snowy_plains i ice_spikes należą do ICE_SHOVE_PLAINS!)
		if (!glacierWorld && (centerBiome.is(Biomes.SNOWY_PLAINS) || centerBiome.is(Biomes.ICE_SPIKES))) {
			return base;
		}

		float centerTemp = glacierWorld ? -0.5f : centerBiome.value().getBaseTemperature();
		float elevLapse = lake.waterLevel > 80 ? (lake.waterLevel - 80) * 0.00125f : 0.0f;
		float effTemp = glacierWorld ? -0.5f : Math.min(centerTemp - elevLapse, lake.ambientTempCap);
		// Dopuszczaj alpejskie łąki / gaje / chłodne doliny jeśli otaczają je lodowe szczyty,
		// ale od razu odrzucaj ciepłe niziny (pustynie, sawanny, dżungle).
		if (effTemp > 0.55f) {
			return base;
		}

		// Skanujemy 8 kierunków świata w 3 pierścieniach promieni wokół jeziora, szukając wysokich ścian i lodowych szczytów
		int cx = (lake.minBlockX + lake.maxBlockX) >> 1;
		int cz = (lake.minBlockZ + lake.maxBlockZ) >> 1;
		int cellSize = 1 << lake.cellShift;
		float equivRadius = (float) Math.sqrt((double) lake.basinCellCount * cellSize * cellSize / Math.PI);
		int r1 = Math.round(Math.max(equivRadius * 1.25f, profile.lerp(36.0f, 56.0f)));
		int r2 = Math.round(Math.max(equivRadius * 1.95f, profile.lerp(76.0f, 124.0f)));
		int r3 = Math.round(Math.max(equivRadius * 2.65f, profile.lerp(120.0f, 200.0f)));
		int wallRiseThreshold = profile.lerpRound(15.0f, 22.0f);
		int minPeakRise = profile.lerpRound(20.0f, 30.0f);

		int glacialPeakSectors = 0;
		int highWallSectors = 0;
		int maxWallRise = 0;

		for (int k = 0; k < 8; k++) {
			double ang = k * (Math.PI * 0.25);
			double ca = Math.cos(ang);
			double sa = Math.sin(ang);

			int bestRise = Integer.MIN_VALUE;
			int bestX = cx;
			int bestZ = cz;
			int bestH = lake.waterLevel;

			for (int ring = 0; ring < 3; ring++) {
				int rad = ring == 0 ? r1 : (ring == 1 ? r2 : r3);
				int sx = cx + (int) Math.round(ca * rad);
				int sz = cz + (int) Math.round(sa * rad);
				// KRYTYCZNE: używamy pełnego 3D sampleHeight (samplePrelimHeight zaniża ostre szczyty/Lithosphere o 40-140 bloków!)
				int ph = heightSampler.sampleHeight(sx, sz);
				int rise = ph - lake.waterLevel;
				if (rise > bestRise) {
					bestRise = rise;
					bestX = sx;
					bestZ = sz;
					bestH = ph;
				}
			}

			if (bestRise > maxWallRise) {
				maxWallRise = bestRise;
			}
			if (bestRise >= wallRiseThreshold) {
				highWallSectors++;
				Holder<Biome> peakBiome = NoiseBiomeResolver.getNoiseBiome(
						bestX >> 2, Math.max(seaLevel + 16, bestH) >> 2, bestZ >> 2
				);
				if (isGlacialPeakBiome(peakBiome, bestH, seaLevel)) {
					glacialPeakSectors++;
				}
			}
		}

		if ((glacialPeakSectors >= 1 && highWallSectors >= 2 && maxWallRise >= minPeakRise)
				|| (glacialPeakSectors >= 2 && highWallSectors >= 2 && maxWallRise >= wallRiseThreshold)) {
			return CryoRegime.GLACIAL_WALL;
		}
		return base;
	}

	/** Sprawdza, czy dany biom na wysokości {@code surfaceY} liczy się jako szczyt zasilający lodowiec. */
	public static boolean isGlacialPeakBiome(Holder<Biome> biome, int surfaceY, int seaLevel) {
		if (biome == null) {
			return false;
		}
		if (biome.is(Biomes.FROZEN_PEAKS)) {
			return true;
		}
		if (OutflowConfig.glaciers().glacierWorldEnabled && !biome.is(BiomeTags.IS_OCEAN) && !biome.is(BiomeTags.IS_DEEP_OCEAN)) {
			return surfaceY >= seaLevel + 16;
		}
		if (biome.is(Biomes.SNOWY_SLOPES) && surfaceY >= seaLevel + 18) {
			return true;
		}
		if (biome.is(Biomes.JAGGED_PEAKS) && surfaceY >= seaLevel + 20) {
			return true;
		}
		return biome.is(BiomeTags.IS_MOUNTAIN)
				&& biome.value().getBaseTemperature() <= 0.25f
				&& surfaceY >= seaLevel + 32;
	}

	/**
	 * Sprawdza, czy dany biom i wysokość nadają się na dno chłodnej doliny alpejskiej
	 * (wyklucza oceany, płaskie równiny śnieżne, kolce lodowe i zbyt ciepłe/niskie tereny).
	 */
	public static boolean isAlpineValleyFloorBiome(Holder<Biome> biome, int surfaceY, int seaLevel) {
		if (biome == null) {
			return false;
		}
		if (biome.is(BiomeTags.IS_OCEAN)
				|| biome.is(BiomeTags.IS_DEEP_OCEAN)) {
			return false;
		}
		if (OutflowConfig.glaciers().glacierWorldEnabled) {
			return surfaceY >= seaLevel + 8;
		}
		if (biome.is(Biomes.SNOWY_PLAINS)
				|| biome.is(Biomes.ICE_SPIKES)) {
			return false;
		}
		float baseTemp = biome.value().getBaseTemperature();
		float elevLapse = surfaceY > 80 ? (surfaceY - 80) * 0.00125f : 0.0f;
		float effTemp = baseTemp - elevLapse;
		return effTemp <= 0.55f && surfaceY >= seaLevel + 14;
	}

	/** Sprawdza, czy biom jest zimnym biomem górskim odpowiednim do zasiania samodzielnego lodowca. */
	public static boolean isColdMountainSeedBiome(Holder<Biome> b) {
		if (b == null) {
			return false;
		}
		if (OutflowConfig.glaciers().glacierWorldEnabled) {
			return !b.is(BiomeTags.IS_OCEAN) && !b.is(BiomeTags.IS_DEEP_OCEAN);
		}
		return b.is(Biomes.FROZEN_PEAKS)
				|| b.is(Biomes.JAGGED_PEAKS)
				|| b.is(Biomes.SNOWY_SLOPES)
				|| b.is(Biomes.GROVE)
				|| (b.is(BiomeTags.IS_MOUNTAIN) && b.value().getBaseTemperature() <= 0.25f);
	}
}
