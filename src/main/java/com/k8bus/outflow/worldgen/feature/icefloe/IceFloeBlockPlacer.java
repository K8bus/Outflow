package com.k8bus.outflow.worldgen.feature.icefloe;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Stawianie bloków kier lodowych: przybrzeżnych przejść, cienkich kier rzecznych,
 * wielokątnych kier z czapą śnieżną oraz zwężających się podwodnych kilów lodowych z soplami.
 */
final class IceFloeBlockPlacer {
	/** Promień (w blokach) sprawdzania sąsiedztwa lądu przy zakotwiczaniu lodu do brzegu. */
	private static final int SHORE_ANCHOR_RADIUS = 1;

	static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	static final BlockState ICE_STATE = Blocks.ICE.defaultBlockState();
	static final BlockState PACKED_ICE_STATE = Blocks.PACKED_ICE.defaultBlockState();
	static final BlockState BLUE_ICE_STATE = Blocks.BLUE_ICE.defaultBlockState();
	static final BlockState SNOW_BLOCK_STATE = Blocks.SNOW_BLOCK.defaultBlockState();
	static final BlockState SNOW_LAYER_1 = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 1);
	static final BlockState SNOW_LAYER_2 = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2);
	static final BlockState SNOW_LAYER_3 = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 3);
	static final BlockState SNOW_LAYER_4 = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 4);
	static final BlockState SNOW_LAYER_5 = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 5);

	private IceFloeBlockPlacer() {
	}

	/**
	 * Łagodnie wtapia wąskie przybrzeżne szczeliny lodowe w zaśnieżoną linię brzegową,
	 * dzięki czemu płytkie jednoblokowe plaże nie wyglądają jak ostra, zapadnięta fosa z lodu ({@code ref/img_14.png}).
	 */
	static void placeShallowShoreBlend(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int maxY,
			int wx,
			int lx,
			int y,
			int wz,
			int lz,
			long cellHash,
			BlockPos.MutableBlockPos pos
	) {
		int h = (int) (((wx * 31 + wz * 17) ^ (cellHash >>> 24)) & 7L);
		int capY = y + 1;
		if (capY >= maxY) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, h < 3 ? ICE_STATE : PACKED_ICE_STATE, 2);
			return;
		}
		int capSecIdx = (capY >> 4) - minSectionY;
		if (capSecIdx < 0 || capSecIdx >= sections.length) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, h < 3 ? ICE_STATE : PACKED_ICE_STATE, 2);
			return;
		}
		BlockState above = sections[capSecIdx].hasOnlyAir()
				? AIR_STATE
				: sections[capSecIdx].getBlockState(lx, capY & 15, lz);
		if (!above.isAir() && !above.is(Blocks.SNOW)) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, h < 3 ? ICE_STATE : PACKED_ICE_STATE, 2);
			return;
		}
		if (h >= 2) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
			pos.set(wx, capY, wz);
			chunk.setBlockState(pos, h >= 5 ? SNOW_LAYER_2 : SNOW_LAYER_1, 2);
		} else {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, ICE_STATE, 2);
			if (above.is(Blocks.SNOW)) {
				pos.set(wx, capY, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
		}
	}

	/**
	 * Umieszcza płaską, cienką krę rzeczną na {@code Biomes.FROZEN_RIVER}:
	 * naturalne gładkie płyty {@code ICE}/{@code PACKED_ICE} bez wystających bloków {@code SNOW_BLOCK}
	 * i bez głębokich kilów podwodnych, dzięki czemu nurt rzeki pozostaje czytelny i płynny.
	 */
	static void placeRiverIcePan(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int maxY,
			int wx,
			int lx,
			int y,
			int wz,
			int lz,
			long cellHash,
			boolean isOuterRim,
			BlockPos.MutableBlockPos pos
	) {
		int style = (int) ((cellHash >>> 48) & 7L);
		BlockState baseIce = (isOuterRim || style < 4) ? ICE_STATE : PACKED_ICE_STATE;
		pos.set(wx, y, wz);
		chunk.setBlockState(pos, baseIce, 2);

		int capY = y + 1;
		if (capY >= maxY) {
			return;
		}
		int capSecIdx = (capY >> 4) - minSectionY;
		if (capSecIdx < 0 || capSecIdx >= sections.length) {
			return;
		}
		BlockState above = sections[capSecIdx].hasOnlyAir()
				? AIR_STATE
				: sections[capSecIdx].getBlockState(lx, capY & 15, lz);
		if (!above.isAir() && !above.is(Blocks.SNOW)) {
			return;
		}
		if (isOuterRim || style < 5) {
			if (above.is(Blocks.SNOW)) {
				pos.set(wx, capY, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
		} else {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
			pos.set(wx, capY, wz);
			chunk.setBlockState(pos, SNOW_LAYER_1, 2);
		}
	}

	/**
	 * Umieszcza wyrazisty, płaski od góry segment wielokątnej kry lodowej ({@code ref/img_12.png}) o wyważonej
	 * proporcji lodu do śniegu: odsłonięte lodowe obrzeża ({@code PACKED_ICE}/{@code ICE}), nagie wywiane przez wiatr
	 * płyty lodowe (~25%), nisko przyprószone płyty (~37.5%), grubsze czapy śnieżne (~37.5%)
	 * oraz zwężające się podwodne kile lodowe z poszarpanymi zwisającymi soplami pod spodem.
	 */
	static void placeSnowCappedFloe(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			int maxY,
			int wx,
			int lx,
			int y,
			int wz,
			int lz,
			FloePlateSample plate,
			double gapThresh,
			boolean isOuterRim,
			boolean waterBelow,
			long seed,
			BlockPos.MutableBlockPos pos
	) {
		long cellHash = plate.cellHash;
		int style = (int) ((cellHash >>> 48) & 7L);
		// Odsłonięte lodowe obrzeże na linii wody wokół każdego wielokąta wyraźnie obramowuje śnieżne wnętrze płyty
		BlockState baseIce;
		if (isOuterRim) {
			baseIce = style < 3 ? ICE_STATE : PACKED_ICE_STATE;
		} else if (style == 0) {
			baseIce = ((wx * 13 + wz * 17) & 3) == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
		} else {
			baseIce = PACKED_ICE_STATE;
		}
		pos.set(wx, y, wz);
		chunk.setBlockState(pos, baseIce, 2);

		// Rzeźbiony podwodny kil lodowy oraz poszarpane sople zwisające w głąb otwartej wody
		if (waterBelow) {
			placeUnderwaterKeelSpikes(chunk, sections, minY, minSectionY, wx, lx, y, wz, lz, plate.edgeDist, gapThresh, style, seed, pos);
		}

		int capY = y + 1;
		if (capY >= maxY) {
			return;
		}
		int capSecIdx = (capY >> 4) - minSectionY;
		if (capSecIdx < 0 || capSecIdx >= sections.length) {
			return;
		}
		BlockState above = sections[capSecIdx].hasOnlyAir()
				? AIR_STATE
				: sections[capSecIdx].getBlockState(lx, capY & 15, lz);
		if (!above.isAir() && !above.is(Blocks.SNOW)) {
			return;
		}

		// Zewnętrzna krawędź pozostaje nagim lodem (bez czapy śnieżnej), tworząc wyraźną lodową fazę wokół płyty.
		// Dodatkowo ~25% kier (style 0..1) stanowią całkowicie nagie, wywiane przez wiatr tafle lodu.
		if (isOuterRim || style <= 1) {
			if (above.is(Blocks.SNOW)) {
				pos.set(wx, capY, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
			return;
		}

		// Jednolita, płaska grubość śniegu na całej powierzchni pojedynczego wielokąta Woronoja:
		//   style 2..4 (~37.5%): niska warstwa śniegu (2–4 warstwy)
		//   style 5..7 (~37.5%): wyraźna, gruba czapa śnieżna (5 warstw lub pełny SNOW_BLOCK)
		BlockState capState;
		if (style == 2) {
			capState = SNOW_LAYER_2;
		} else if (style == 3) {
			capState = SNOW_LAYER_3;
		} else if (style == 4) {
			capState = SNOW_LAYER_4;
		} else if (style == 5) {
			capState = SNOW_LAYER_5;
		} else {
			capState = SNOW_BLOCK_STATE;
		}
		if (style >= 2 && style <= 5) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
		}
		pos.set(wx, capY, wz);
		chunk.setBlockState(pos, capState, 2);
	}

	/**
	 * Rzeźbi zwężający się podwodny kil lodowy wraz z poszarpanymi soplami zwisającymi pod każdą pływającą krą.
	 * Zastępuje wyłącznie bloki cieczy, dzięki czemu dno jeziora i podwodny teren pozostają nienaruszone.
	 */
	private static void placeUnderwaterKeelSpikes(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			int wx,
			int lx,
			int surfaceY,
			int wz,
			int lz,
			double edgeDist,
			double gapThresh,
			int style,
			long seed,
			BlockPos.MutableBlockPos pos
	) {
		double inset = Math.max(0.0, edgeDist - gapThresh);
		// Stożkowy kil głębszy pod środkiem wielokąta i spłycający się w stronę jego krawędzi
		double centerNorm = Math.min(1.0, inset / 0.32);
		double maxBaseKeel = style >= 5 ? 3.2 : (style >= 2 ? 2.4 : 1.8);
		double baseKeel = centerNorm * maxBaseKeel;

		// Poszarpane zwisające sople / podwodne stalaktyty lodowe
		long colHash = seed ^ (wx * 0x9E3779B97F4A7C15L) ^ (wz * 0xBF58476D1CE4E5B9L);
		colHash ^= colHash >>> 30;
		colHash *= 0xBF58476D1CE4E5B9L;
		colHash ^= colHash >>> 27;
		double spikeRoll = (colHash & 0xFFFFL) / 65536.0;
		double ridgeWave = 0.5 + 0.5 * Math.sin(wx * 0.72 + wz * 0.51) * Math.cos(wx * 0.43 - wz * 0.67);

		int extraSpike = 0;
		if (inset > 0.04) {
			if (spikeRoll > 0.86) {
				// Długi, wyrazisty sopel lodowy (+2..3 bloki)
				extraSpike = ((colHash >>> 16) & 1L) != 0L ? 3 : 2;
			} else if (spikeRoll > 0.64 || ridgeWave > 0.82) {
				// Średni poszarpany sopel pod spodem (+1..2 bloki)
				extraSpike = ((colHash >>> 17) & 1L) == 0L ? 1 : 2;
			}
		} else if (spikeRoll > 0.80) {
			// Sporadyczny delikatny jednoblokowy ząb lodu w pobliżu krawędzi kry
			extraSpike = 1;
		}

		int keelDepth = Math.min(6, (int) Math.floor(baseKeel + 0.35 * ridgeWave) + extraSpike);
		if (keelDepth <= 0) {
			return;
		}

		// Budowanie kilu w dół wyłącznie w blokach zawierających płyn (wodę)
		for (int d = 1; d <= keelDepth; d++) {
			int wy = surfaceY - d;
			if (wy <= minY + 1) {
				break;
			}
			int secIdx = (wy >> 4) - minSectionY;
			if (secIdx < 0 || secIdx >= sections.length) {
				break;
			}
			LevelChunkSection sec = sections[secIdx];
			if (sec.hasOnlyAir()) {
				break;
			}
			BlockState existing = sec.getBlockState(lx, wy & 15, lz);
			// Rozwijaj sople wyłącznie w dół w wodzie (nigdy nie wcinaj się w dno ani lity teren)
			if (existing.getFluidState().isEmpty()) {
				break;
			}
			BlockState iceState;
			if (d == keelDepth && keelDepth >= 2) {
				// Krystaliczna końcówka sopla z półprzezroczystego lodu lub niebieskiego lodu
				iceState = ((colHash >>> 20) & 1L) == 0L ? ICE_STATE : BLUE_ICE_STATE;
			} else if (d >= 2) {
				iceState = BLUE_ICE_STATE;
			} else {
				iceState = ((colHash >>> 22) & 3L) == 0L ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			}
			pos.set(wx, wy, wz);
			chunk.setBlockState(pos, iceState, 2);
		}
	}

	/**
	 * Sprawdza, czy w kwadratowym sąsiedztwie o promieniu {@link #SHORE_ANCHOR_RADIUS} wewnątrz bieżącego chunku
	 * znajduje się stały ląd.
	 *
	 * <p>WAŻNE: Nie odczytujemy sąsiednich chunków, ponieważ podczas fazy {@code FEATURES} sąsiad mógł jeszcze nie
	 * wykonać {@code LOCAL_MODIFICATIONS} (wyrzeźbienia rzeki w litym terenie) — odczyt nie-wyrzeźbionego sąsiada
	 * widziałby tam lity grunt i tworzył siatkę 16×16 białych przegród lodowo-śnieżnych na granicach chunków!
	 */
	static boolean isNearShoreInChunk(
			LevelChunkSection sameSection,
			int minX,
			int minZ,
			int x,
			int y,
			int z
	) {
		int localY = y & 15;
		int maxX = minX + 15;
		int maxZ = minZ + 15;
		for (int dx = -SHORE_ANCHOR_RADIUS; dx <= SHORE_ANCHOR_RADIUS; dx++) {
			int nx = x + dx;
			if (nx < minX || nx > maxX) continue;
			for (int dz = -SHORE_ANCHOR_RADIUS; dz <= SHORE_ANCHOR_RADIUS; dz++) {
				if (dx == 0 && dz == 0) continue;
				int nz = z + dz;
				if (nz < minZ || nz > maxZ) continue;
				BlockState state = sameSection.getBlockState(nx - minX, localY, nz - minZ);
				boolean isSolidLand = !state.isAir()
						&& !state.is(Blocks.ICE)
						&& !state.is(Blocks.PACKED_ICE)
						&& !state.is(Blocks.BLUE_ICE)
						&& state.getFluidState().isEmpty()
						&& state.isSolidRender();
				if (isSolidLand) {
					return true;
				}
			}
		}
		return false;
	}
}
