package com.k8bus.outflow.worldgen.lake;

import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;

/**
 * Motyw materiałowy dna jeziora oraz roślinności wodnej przypisywany na podstawie biomu kolumny.
 */
public enum LakeBedTheme {
	/** Badlandsy: czerwony piasek, terakota i czerwony piaskowiec. */
	BADLANDS,
	/** Pustynie: piasek, piaskowiec i domieszki gliny. */
	DESERT,
	/** Sawanny: piasek, twarda ziemia, glina i terakota. */
	SAVANNA,
	/** Bagna i namorzyny: błoto, ziemia z korzeniami, glina i tuf. */
	SWAMP,
	/** Dżungle: piasek, błoto, glina i zamszony bruk. */
	JUNGLE,
	/** Blady ogród: żwir, błoto, glina, tuf i andezyt. */
	PALE_GARDEN,
	/** Ciemny las: błoto, twarda ziemia, żwir, glina i tuf. */
	DARK_FOREST,
	/** Tajga i zagajniki: żwir, twarda ziemia, glina i andezyt. */
	TAIGA,
	/** Biomy lodowe i mroźne: żwir, andezyt, glina oraz zbity lód. */
	FROZEN,
	/** Wysokogórskie szczyty i wietrzne wzgórza: żwir, andezyt, bruk i kalcyt. */
	ALPINE,
	/** Łąki i wiśniowe gaje: piasek, żwir, glina i kalcyt. */
	MEADOW_CHERRY,
	/** Wyspy grzybowe: błoto, glina i żwir. */
	MUSHROOM,
	/** Pozostałe biomy umiarkowane: piasek, żwir, glina i skała. */
	TEMPERATE;

	/**
	 * Dobiera motyw dna jeziora {@link LakeBedTheme} na podstawie biomu oraz wysokości lustra wody.
	 */
	public static LakeBedTheme classify(Holder<Biome> biome, int waterLevel) {
		if (biome.is(BiomeTags.IS_BADLANDS)) {
			return BADLANDS;
		}
		if (biome.is(Biomes.SWAMP) || biome.is(Biomes.MANGROVE_SWAMP) || biome.is(BiomeTags.HAS_SWAMP_HUT)) {
			return SWAMP;
		}
		if (biome.is(BiomeTags.IS_JUNGLE)) {
			return JUNGLE;
		}
		if (biome.is(Biomes.DESERT) || biome.is(BiomeTags.HAS_DESERT_PYRAMID)) {
			return DESERT;
		}
		if (biome.is(BiomeTags.IS_SAVANNA)) {
			return SAVANNA;
		}
		if (biome.is(Biomes.PALE_GARDEN)) {
			return PALE_GARDEN;
		}
		if (biome.is(Biomes.DARK_FOREST)) {
			return DARK_FOREST;
		}
		if (biome.is(Biomes.MUSHROOM_FIELDS)) {
			return MUSHROOM;
		}
		if (biome.is(Biomes.ICE_SPIKES) || biome.is(Biomes.FROZEN_PEAKS) || biome.is(Biomes.SNOWY_PLAINS)
				|| biome.is(Biomes.SNOWY_SLOPES) || biome.is(Biomes.SNOWY_TAIGA)
				|| biome.value().getBaseTemperature() <= 0.05f) {
			return FROZEN;
		}
		if (biome.is(BiomeTags.IS_TAIGA) || biome.is(Biomes.GROVE)) {
			return TAIGA;
		}
		if (biome.is(Biomes.CHERRY_GROVE) || biome.is(Biomes.MEADOW)) {
			return MEADOW_CHERRY;
		}
		if (biome.is(Biomes.STONY_PEAKS) || biome.is(Biomes.JAGGED_PEAKS)
				|| biome.is(Biomes.WINDSWEPT_GRAVELLY_HILLS) || biome.is(Biomes.WINDSWEPT_HILLS)
				|| biome.is(Biomes.WINDSWEPT_FOREST) || biome.is(BiomeTags.IS_MOUNTAIN)
				|| (biome.is(BiomeTags.IS_RIVER) && waterLevel >= 110)) {
			return ALPINE;
		}
		if (!biome.value().hasPrecipitation()) {
			return biome.value().getBaseTemperature() >= 1.5f ? DESERT : SAVANNA;
		}
		return TEMPERATE;
	}
}
