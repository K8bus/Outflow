package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.config.OutflowConfig;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;

/**
 * Reżim hydrologiczno-kriologiczny określający, czy dany obszar generuje ciekłe jeziora i rzeki,
 * mieszane kotły alpejskie z wodami roztopowymi, wysokie klify lodowcowe zastępujące jeziora, czy też
 * jeziora na zimnych równinach ze spiętrzonymi na brzegach pionowymi ścianami lodu (torosami).
 */
public enum CryoRegime {
	/** Ocean lub nadmorskie obniżenie na poziomie morza (ujście rzek i czoło lodowców pływowych). */
	OCEAN_SINK(0),
	/** Obszary umiarkowane, tajga, mokradła, dżungla lub tereny suche -> ciekłe jeziora i rzeki. */
	LIQUID(1),
	/** Chłodne góry i stoki alpejskie -> wysoko położone pola śnieżne zasilające jeziora alpejskie i rzeki roztopowe. */
	ALPINE_MIXED(2),
	/**
	 * Bardzo zimne, strome doliny alpejskie -> lodowce wypełniające doliny i zakończone żłobionymi,
	 * pionowymi klifami cielenia z niebieskiego/zbitego lodu nad jeziorami proglacjalnymi z krami.
	 */
	GLACIAL_WALL(3),
	/**
	 * Bardzo zimne, płaskie równiny i niecki tundrowe -> zimne jeziora pozostają nienaruszone,
	 * a napierający lód wypycha się ku brzegom, tworząc poszarpane, pionowe spiętrzenia (torosy).
	 */
	ICE_SHOVE_PLAINS(4);

	/** Tablica pomocnicza do szybkiego odtwarzania wartości wyliczenia po identyfikatorze liczbowym. */
	private static final CryoRegime[] BY_ID = values();

	/** Kompaktowy identyfikator bajtowy reżimu zapisywany w tablicach siatki regionów. */
	public final byte id;

	/** Tworzy stałą reżimu o zadanym identyfikatorze liczbowym. */
	CryoRegime(int id) {
		this.id = (byte) id;
	}

	/**
	 * Zwraca reżim odpowiadający podanemu identyfikatorowi lub {@link #LIQUID}, gdy indeks jest poza zakresem.
	 */
	public static CryoRegime byId(int id) {
		if (id < 0 || id >= BY_ID.length) {
			return LIQUID;
		}
		return BY_ID[id];
	}

	/** Zwraca {@code true}, jeśli reżim obejmuje aktywne zjawiska glacjalne (lodowce lub torosy). */
	public boolean isGlacial() {
		return this == GLACIAL_WALL || this == ICE_SHOVE_PLAINS;
	}

	/** Zwraca {@code true}, jeśli reżim tworzy wysokie klify lodowcowe zastępujące klasyczne jeziora. */
	public boolean replacesLakesWithIceWalls() {
		return this == GLACIAL_WALL;
	}

	/** Zwraca {@code true}, jeśli reżim spiętrza lód wzdłuż brzegów zamarzniętych jezior równinnych. */
	public boolean pilesIceOnLakeEdges() {
		return this == ICE_SHOVE_PLAINS;
	}

	/**
	 * Klasyfikuje zgrubną komórkę poziomu Mega lub nieckę poziomu Macro na podstawie tagów biomów
	 * Minecraft 26.3, bazowej temperatury, wysokości powierzchni oraz lokalnego reliefu (nachylenia terenu).
	 */
	public static CryoRegime classify(Holder<Biome> biome, int surfaceY, int localRelief, int seaLevel) {
		if (biome == null) {
			return surfaceY <= seaLevel ? OCEAN_SINK : LIQUID;
		}
		// Biomy oceaniczne oraz obniżenia poniżej poziomu morza stanowią ujście (OCEAN_SINK)
		if (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_DEEP_OCEAN) || surfaceY <= seaLevel - 2) {
			return OCEAN_SINK;
		}

		if (OutflowConfig.glaciers().glacierWorldEnabled) {
			if ((surfaceY >= seaLevel + 28 || localRelief >= 14) && surfaceY >= seaLevel + 16) {
				return GLACIAL_WALL;
			}
			if (localRelief < 22 && surfaceY < seaLevel + 48) {
				return ICE_SHOVE_PLAINS;
			}
			return ALPINE_MIXED;
		}

		float temp = biome.value().getBaseTemperature();
		boolean isIceSpikes = biome.is(Biomes.ICE_SPIKES);
		boolean isFrozenPeaks = biome.is(Biomes.FROZEN_PEAKS);
		boolean isSnowySlopes = biome.is(Biomes.SNOWY_SLOPES);
		boolean isJaggedPeaks = biome.is(Biomes.JAGGED_PEAKS);
		boolean isSnowyPlains = biome.is(Biomes.SNOWY_PLAINS);
		boolean isSnowyTaiga = biome.is(Biomes.SNOWY_TAIGA);
		boolean isGrove = biome.is(Biomes.GROVE);
		boolean isMountain = biome.is(BiomeTags.IS_MOUNTAIN) || isFrozenPeaks || isSnowySlopes || isJaggedPeaks;

		// Wyłącznie wysokogórskie, strome szczyty i zbocza lodowcowe (nigdy snowy_plains, snowy_taiga ani płaskie grove!)
		if ((isFrozenPeaks && (surfaceY >= seaLevel + 28 || localRelief >= 14))
				|| (isSnowySlopes && surfaceY >= seaLevel + 32 && localRelief >= 16)
				|| (isJaggedPeaks && surfaceY >= seaLevel + 36 && localRelief >= 18)) {
			return GLACIAL_WALL;
		}

		// Bardzo zimne równiny i płaska tundra polarna -> jeziora z pionowymi spiętrzeniami lodu wzdłuż brzegów
		if (isIceSpikes
				|| isSnowyPlains
				|| (isSnowyTaiga && localRelief < 24 && surfaceY < seaLevel + 56)
				|| (temp <= 0.0f && !isMountain && localRelief < 22 && surfaceY < seaLevel + 48)) {
			return ICE_SHOVE_PLAINS;
		}

		// Chłodne góry, wysokie zbocza i gaje -> mieszane kotły alpejskie, stawy polodowcowe i odpływy roztopowe
		if (isMountain || isGrove || isSnowyTaiga || (temp <= 0.25f && surfaceY >= seaLevel + 44)) {
			return ALPINE_MIXED;
		}

		return LIQUID;
	}
}
