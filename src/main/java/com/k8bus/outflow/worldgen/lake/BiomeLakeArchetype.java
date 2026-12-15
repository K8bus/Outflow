package com.k8bus.outflow.worldgen.lake;

import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.biome.Biomes;

/**
 * Reguły ekologii jezior zależne od biomu: sterują zakresem rozmiarów jeziora, minimalną
 * głębokością, minimalną separacją suchego lądu, szansą zachowania niecki oraz kosztem w budżecie
 * siatki, dzięki czemu każdy biom ma własny naturalny charakter (np. częstsze mniejsze jeziora
 * w tajdze, głębokie stawy polodowcowe w górach czy rzadkie zbiorniki kanionowe na badlandsach i pustyniach).
 */
public enum BiomeLakeArchetype {
	/** Tajga i zagajniki: częstsze, mniejsze i średnie jeziora borealne położone bliżej siebie (do ~6/siatkę). */
	TAIGA(
			10, 480, 3, 2, 6, 0.85f,
			12, 750, 3, 3, 6, 0.85f,
			16
	),
	/** Mokradła i dżungle: częste, kameralne i średnie laguny (do ~5/siatkę). */
	WETLAND_JUNGLE(
			12, 700, 3, 2, 7, 0.80f,
			16, 1200, 4, 3, 8, 0.80f,
			18
	),
	/** Szczyty, łąki i stoki alpejskie: piętrowe stawy polodowcowe pnące się do granicy lodowców (~4–5/siatkę). */
	ALPINE(
			12, 2600, 3, 2, 7, 0.86f,
			18, 4800, 4, 4, 9, 0.86f,
			20
	),
	/** Lasy, wzgórza i równiny strefy umiarkowanej: klasyczne, dobrze rozstawione jeziora (~2–3/siatkę). */
	TEMPERATE(
			18, 2600, 4, 3, 12, 0.58f,
			30, 4800, 5, 5, 15, 0.58f,
			34
	),
	/** Śnieżna tundra i lodowe kolce: rzadsze zamarznięte jeziora (~2/siatkę). */
	TUNDRA(
			20, 2600, 4, 3, 13, 0.45f,
			36, 4800, 5, 6, 17, 0.45f,
			40
	),
	/** Suche badlandsy, pustynie i sawanny: rzadkie, głębokie zbiorniki kanionowe i oazy (0–1/siatkę). */
	ARID(
			24, 2600, 4, 4, 16, 0.30f,
			48, 4800, 6, 7, 20, 0.32f,
			55
	);

	/** Minimalna liczba komórek niecki dla profilu Vanilla. */
	final int vanillaMinCells;
	/** Maksymalna liczba komórek niecki dla profilu Vanilla. */
	final int vanillaMaxCells;
	/** Minimalna rozpiętość niecki w osiach X i Z (w komórkach) dla profilu Vanilla. */
	final int vanillaMinSpanCells;
	/** Minimalna wysokość obrzeża ponad dnem dla profilu Vanilla. */
	final int vanillaMinRimHeight;
	/** Minimalny odstęp między jeziorami (w komórkach) dla profilu Vanilla. */
	final int vanillaSpacingPadCells;
	/** Bazowe prawdopodobieństwo zachowania wykrytej niecki dla profilu Vanilla. */
	final float vanillaKeepChance;

	/** Minimalna liczba komórek niecki dla profilu Lithosphere. */
	final int lithoMinCells;
	/** Maksymalna liczba komórek niecki dla profilu Lithosphere. */
	final int lithoMaxCells;
	/** Minimalna rozpiętość niecki w osiach X i Z (w komórkach) dla profilu Lithosphere. */
	final int lithoMinSpanCells;
	/** Minimalna wysokość obrzeża ponad dnem dla profilu Lithosphere. */
	final int lithoMinRimHeight;
	/** Minimalny odstęp między jeziorami (w komórkach) dla profilu Lithosphere. */
	final int lithoSpacingPadCells;
	/** Bazowe prawdopodobieństwo zachowania wykrytej niecki dla profilu Lithosphere. */
	final float lithoKeepChance;

	/** Koszt pojedynczego jeziora tego archetypu w regionalnym budżecie siatki. */
	public final int budgetCost;

	/** Inicjalizuje progi rozmiaru, głębokości, odstępów, rzadkości i kosztu budżetowego dla obu profili. */
	BiomeLakeArchetype(
			int vanillaMinCells,
			int vanillaMaxCells,
			int vanillaMinSpanCells,
			int vanillaMinRimHeight,
			int vanillaSpacingPadCells,
			float vanillaKeepChance,
			int lithoMinCells,
			int lithoMaxCells,
			int lithoMinSpanCells,
			int lithoMinRimHeight,
			int lithoSpacingPadCells,
			float lithoKeepChance,
			int budgetCost
	) {
		this.vanillaMinCells = vanillaMinCells;
		this.vanillaMaxCells = vanillaMaxCells;
		this.vanillaMinSpanCells = vanillaMinSpanCells;
		this.vanillaMinRimHeight = vanillaMinRimHeight;
		this.vanillaSpacingPadCells = vanillaSpacingPadCells;
		this.vanillaKeepChance = vanillaKeepChance;
		this.lithoMinCells = lithoMinCells;
		this.lithoMaxCells = lithoMaxCells;
		this.lithoMinSpanCells = lithoMinSpanCells;
		this.lithoMinRimHeight = lithoMinRimHeight;
		this.lithoSpacingPadCells = lithoSpacingPadCells;
		this.lithoKeepChance = lithoKeepChance;
		this.budgetCost = budgetCost;
	}

	/** Zwraca minimalną powierzchnię niecki (w komórkach) dla zadanego profilu. */
	public int minCells(BasinProfile profile) {
		if (!profile.isMegaGrid()) {
			return vanillaMinCells;
		}
		return profile == BasinProfile.LARGE
				? Math.max(profile.minBasinCells, Math.round(lithoMinCells * 0.85f))
				: lithoMinCells;
	}

	/** Zwraca maksymalną powierzchnię niecki (w komórkach) dla zadanego profilu. */
	public int maxCells(BasinProfile profile) {
		if (!profile.isMegaGrid()) {
			return profile == BasinProfile.MEDIUM
					? Math.min(profile.maxBasinCells, Math.round(vanillaMaxCells * 1.9f))
					: vanillaMaxCells;
		}
		return profile == BasinProfile.LARGE
				? Math.min(profile.maxBasinCells, Math.round(lithoMaxCells * 0.60f))
				: lithoMaxCells;
	}

	/** Zwraca minimalną rozpiętość w komórkach dla zadanego profilu. */
	public int minSpanCells(BasinProfile profile) {
		return profile.isMegaGrid() ? lithoMinSpanCells : vanillaMinSpanCells;
	}

	/** Zwraca minimalną wysokość obrzeża (głębokość misy) dla zadanego profilu. */
	public int minRimHeight(BasinProfile profile) {
		return profile.isMegaGrid() ? lithoMinRimHeight : vanillaMinRimHeight;
	}

	/** Zwraca wymagany odstęp suchego lądu (w komórkach) od sąsiednich jezior dla zadanego profilu. */
	public int spacingPadCells(BasinProfile profile) {
		return profile.lerpRound(vanillaSpacingPadCells, lithoSpacingPadCells);
	}

	/** Zwraca bazową szansę zachowania niecki dla zadanego profilu. */
	public float keepChance(BasinProfile profile) {
		return profile.lerp(vanillaKeepChance, lithoKeepChance);
	}

	/**
	 * Klasyfikuje biom centralny niecki (z uwzględnieniem wysokości lustra wody) do odpowiedniego
	 * archetypu ekologicznego {@link BiomeLakeArchetype}.
	 */
	public static BiomeLakeArchetype classify(Holder<Biome> biome, int waterLevel) {
		if (biome.is(BiomeTags.IS_TAIGA) || biome.is(Biomes.GROVE)) {
			return TAIGA;
		}
		if (biome.is(BiomeTags.IS_JUNGLE) || biome.is(BiomeTags.HAS_SWAMP_HUT)
				|| biome.is(Biomes.SWAMP) || biome.is(Biomes.MANGROVE_SWAMP)) {
			return WETLAND_JUNGLE;
		}
		if (biome.is(BiomeTags.IS_BADLANDS) || biome.is(BiomeTags.IS_SAVANNA)
				|| biome.is(BiomeTags.HAS_DESERT_PYRAMID) || biome.is(Biomes.DESERT)
				|| !biome.value().hasPrecipitation()) {
			return ARID;
		}
		if (biome.is(BiomeTags.IS_MOUNTAIN) || biome.is(Biomes.MEADOW) || biome.is(Biomes.CHERRY_GROVE)
				|| biome.is(Biomes.SNOWY_SLOPES) || biome.is(Biomes.JAGGED_PEAKS)
				|| biome.is(Biomes.FROZEN_PEAKS) || biome.is(Biomes.STONY_PEAKS)
				|| (biome.is(BiomeTags.IS_RIVER) && waterLevel >= 110)) {
			return ALPINE;
		}
		if (biome.is(Biomes.SNOWY_PLAINS) || biome.is(Biomes.ICE_SPIKES)
				|| biome.value().getBaseTemperature() <= 0.05f) {
			return TUNDRA;
		}
		return TEMPERATE;
	}

	/**
	 * Zwraca {@code true}, jeśli biom należy do niskopoziomowych biomów wodnych lub plażowych
	 * (rzeka, ocean, plaża), w których nie należy tworzyć nisko położonych niecek jeziornych.
	 */
	public static boolean isDisallowedWaterBiome(Holder<Biome> biome) {
		return biome.is(BiomeTags.IS_RIVER) || biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_BEACH);
	}

	/**
	 * Próbkuje biom w podanych współrzędnych kwartowych i sprawdza, czy jest to wykluczony biom wodny/plażowy.
	 */
	public static boolean isDisallowedWaterBiome(
			NoiseBiomeResolver NoiseBiomeResolver,
			int quartX,
			int quartY,
			int quartZ
	) {
		Holder<Biome> biome = NoiseBiomeResolver.getNoiseBiome(quartX, quartY, quartZ);
		return isDisallowedWaterBiome(biome);
	}
}
