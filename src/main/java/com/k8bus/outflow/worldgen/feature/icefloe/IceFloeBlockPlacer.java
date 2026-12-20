package com.k8bus.outflow.worldgen.feature.icefloe;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Stawianie bloków realistycznych kier lodowych dla trzech odmiennych reżimów:
 * <ul>
 *   <li><b>Jeziora proglacjalne przy lodowcach:</b> kanciaste odłamy i przechylone płyty lodu lodowcowego
 *       z mokrą krawędzią {@code ICE}, nieregularnym nawianym śniegiem i podwodnymi półkami błękitnego lodu.</li>
 *   <li><b>Jeziora bez lodowców:</b> płaskie, spękane tafle półprzezroczystego lodu jeziornego
 *       ze szwami spiętrzeń i ciągłymi językami nawianego śniegu, bez podwodnych stalaktytów.</li>
 *   <li><b>Rzeki:</b> cienkie, płaskie kry rzeczne.</li>
 * </ul>
 */
final class IceFloeBlockPlacer {
	/** Promień (w blokach) sprawdzania sąsiedztwa lądu przy zakotwiczaniu lodu do brzegu. */
	private static final int SHORE_ANCHOR_RADIUS = 1;

	static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	static final BlockState ICE_STATE = Blocks.ICE.defaultBlockState();
	static final BlockState BRITTLE_ICE_STATE = Blocks.BRITTLE_ICE.defaultBlockState();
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
	 * Łagodnie wtapia wąskie przybrzeżne szczeliny lodowe w linię brzegową,
	 * dzięki czemu płytkie plaże nie wyglądają jak zapadnięta fosa w lodzie.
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
			boolean subtleLakeShore,
			BlockPos.MutableBlockPos pos
	) {
		int h = (int) (((wx * 31 + wz * 17) ^ (cellHash >>> 24)) & 7L);
		BlockState shoreIce = subtleLakeShore
				? (h < 5 ? ICE_STATE : PACKED_ICE_STATE)
				: (h < 3 ? ICE_STATE : PACKED_ICE_STATE);
		pos.set(wx, y, wz);
		chunk.setBlockState(pos, shoreIce, 2);

		int capY = y + 1;
		if (capY >= maxY) {
			return;
		}
		int capSecIdx = (capY >> 4) - minSectionY;
		if (capSecIdx < 0 || capSecIdx >= sections.length || sections[capSecIdx].hasOnlyAir()) {
			return;
		}
		BlockState above = sections[capSecIdx].getBlockState(lx, capY & 15, lz);
		if (above.is(Blocks.SNOW)) {
			pos.set(wx, capY, wz);
			chunk.setBlockState(pos, AIR_STATE, 2);
		}
	}

	/**
	 * Umieszcza płaską, cienką krę rzeczną na {@code Biomes.FROZEN_RIVER} z ciągłymi, łagodnymi
	 * łatami śniegu (bez drobnych komórkowych odłamków {@code 1×1} / {@code +} z siatki Woronoja).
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
			boolean isOuterRim,
			long seed,
			BlockPos.MutableBlockPos pos
	) {
		double rWarpX = (WorldgenMath.fbm2D(wx * 0.025, wz * 0.025, seed ^ 0x5A1C3E71L, 2) - 0.5) * 14.0;
		double rWarpZ = (WorldgenMath.fbm2D(wx * 0.025, wz * 0.025, seed ^ 0x9B4E2D13L, 2) - 0.5) * 14.0;
		double frostField = WorldgenMath.fbm2D((wx + rWarpX) * 0.042, (wz + rWarpZ) * 0.042, seed ^ 0x3C71A9E5L, 2);
		BlockState baseIce = (!isOuterRim && frostField > 0.56) ? PACKED_ICE_STATE : ICE_STATE;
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
		if (isOuterRim || frostField < 0.68) {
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
	 * Stawia podwodną półkę z błękitnego / półprzezroczystego lodu na głębokości {@code y - 1}
	 * tuż przy krawędzi większych kier cielenia w jeziorze proglacjalnym (realistyczne podwodne „kołnierze” lodu).
	 */
	static void placeSubmergedGlacialShelf(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			int wx,
			int lx,
			int surfaceY,
			int wz,
			int lz,
			long cellHash,
			BlockPos.MutableBlockPos pos
	) {
		int wy = surfaceY - 1;
		if (wy <= minY + 1) {
			return;
		}
		int secIdx = (wy >> 4) - minSectionY;
		if (secIdx < 0 || secIdx >= sections.length) {
			return;
		}
		LevelChunkSection sec = sections[secIdx];
		if (sec.hasOnlyAir()) {
			return;
		}
		BlockState existing = sec.getBlockState(lx, wy & 15, lz);
		if (existing.getFluidState().isEmpty()) {
			return;
		}
		long h = (wx * 73856093L) ^ (wz * 19349663L) ^ (cellHash >>> 12);
		BlockState shelfState = (h & 3L) == 0L ? ICE_STATE : BLUE_ICE_STATE;
		pos.set(wx, wy, wz);
		chunk.setBlockState(pos, shelfState, 2);
	}

	/**
	 * Jezioro proglacjalne przy lodowcu ({@code COLD_OCEAN}):
	 * naturalne, rozdzielone płyty i wyspy lodu lodowcowego bez schodkowych „piramidek”:
	 * <ul>
	 *   <li>Mokra, półprzezroczysta krawędź {@code ICE}/{@code PACKED_ICE} na linii wody.</li>
	 *   <li>Większość kier płaska na poziomie wody ({@code PACKED_ICE}/{@code BLUE_ICE}), bez koncentrycznych schodków.</li>
	 *   <li>Jedynie wybrane grube płyty stołowe i przechylone mają pojedynczy, spójny próg {@code +1}.</li>
	 *   <li>Oszczędne, nawiane łachy śniegu zamiast jednolitej białej skorupy na całym jeziorze.</li>
	 * </ul>
	 */
	static void placeGlacialLagoonFloe(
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
		int style = (int) ((cellHash >>> 48) & 15L);
		long colHash = mixColHash(seed, wx, wz);
		int r4 = (int) (colHash & 3L);
		double inset = Math.max(0.0, plate.edgeDist - gapThresh);

		double veinWarpX = (WorldgenMath.fbm2D(wx * 0.025, wz * 0.025, seed ^ 0x3C8A195EL, 2) - 0.5) * 14.0;
		double veinWarpZ = (WorldgenMath.fbm2D(wx * 0.025, wz * 0.025, seed ^ 0x71D4E209L, 2) - 0.5) * 14.0;
		double blueRaw = WorldgenMath.fbm2D((wx + veinWarpX) * 0.055, (wz + veinWarpZ) * 0.055, seed ^ 0x9F3B27C1L, 3);
		double blueVein = 0.50 + (blueRaw - 0.50) * 1.55;

		// Obrys i drobniejsze kry mieszają BLUE_ICE i PACKED_ICE z klifu z cienką mokrą krawędzią ICE
		if (isOuterRim || plate.sizeClass == 0) {
			BlockState rimIce;
			if (inset < 0.038) {
				rimIce = r4 <= 1 ? ICE_STATE : PACKED_ICE_STATE;
			} else if (blueVein > 0.54 || (style <= 4 && r4 == 0)) {
				rimIce = BLUE_ICE_STATE;
			} else {
				rimIce = (r4 == 0 && inset < 0.075) ? ICE_STATE : PACKED_ICE_STATE;
			}
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, rimIce, 2);

			if (waterBelow) {
				int subDepth = (plate.sizeClass == 0 && inset > 0.055 && ((colHash >>> 8) & 3L) == 0L) ? 1 : 0;
				if (subDepth > 0) {
					placeCompactSubmergedHull(chunk, sections, minY, minSectionY, wx, lx, y, wz, lz, 1, colHash, pos);
				}
			}
			clearSnowAboveIfPresent(chunk, sections, minSectionY, maxY, wx, lx, y + 1, wz, lz, pos);
			return;
		}

		// Kierunkowe przechylenie pojedynczego stopnia bez koncentrycznych pierścieni równoległych do obrysu
		double tiltAng = ((cellHash >>> 24) & 255L) * (Math.PI * 2.0 / 256.0);
		double tiltProj = (wx - plate.cellCenterX) * Math.cos(tiltAng) + (wz - plate.cellCenterZ) * Math.sin(tiltAng);
		double tiltNorm = Math.max(-1.0, Math.min(1.0, tiltProj / (plate.sizeClass == 2 ? 7.5 : 4.5)));

		int extraHeight = 0;
		if (plate.sizeClass == 1) {
			// Jedynie część średnich kier lekko przechylona na jednej połowie (+1)
			if (style >= 13 && tiltNorm > 0.12) {
				extraHeight = 1;
			}
		} else {
			// Część dużych płyt stołowych z czystym pojedynczym stopniem +1 (bez piramidek +2)
			if (style >= 11 && tiltNorm > -0.15) {
				extraHeight = 1;
			}
		}

		int topY = Math.min(maxY - 3, y + extraHeight);
		// Linia wody i powierzchnia: czysty niebieski/zbity lód lodowcowy z płynnymi żyłami BLUE_ICE
		BlockState baseIce = (blueVein > 0.56 || (style <= 4 && r4 == 0)) ? BLUE_ICE_STATE : PACKED_ICE_STATE;
		pos.set(wx, y, wz);
		chunk.setBlockState(pos, baseIce, 2);

		if (topY > y) {
			BlockState slabIce = blueVein > 0.62 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			pos.set(wx, topY, wz);
			chunk.setBlockState(pos, slabIce, 2);
		}

		// Zwarty podwodny kadłub (1..2 bloki) pod grubszymi krami
		if (waterBelow) {
			int maxHull = plate.sizeClass == 2 ? 2 : 1;
			int hullDepth = Math.min(maxHull, 1 + (int) Math.floor(Math.min(1.0, inset / 0.25) * 0.8 + extraHeight * 0.4));
			placeCompactSubmergedHull(chunk, sections, minY, minSectionY, wx, lx, y, wz, lz, hullDepth, colHash, pos);
		}

		// Oszczędne, spójne łachy nawianego śniegu wyłącznie na części płyt (większość kier pozostaje błękitnym/zbitym lodem)
		int capY = topY + 1;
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

		// ~62% płyt pozostaje nagim, rzeźbionym lodem lodowcowym; obrys (inset < 0.14) zawsze mokry bez śniegu
		if (style < 10 || inset < 0.14) {
			if (above.is(Blocks.SNOW)) {
				pos.set(wx, capY, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
			return;
		}

		double wWarp = (WorldgenMath.fbm2D(wx * 0.015, wz * 0.015, seed ^ 0x52B917E3L, 2) - 0.5) * 18.0;
		double windRaw = WorldgenMath.fbm2D((wx + wWarp) * 0.024, (wz - wWarp) * 0.024, seed ^ 0x8A4F106DL, 3);
		double windDrift = 0.50 + (windRaw - 0.50) * 1.50;
		double snowIntensity = windDrift + tiltNorm * 0.10 + (plate.sizeClass == 2 ? 0.06 : -0.05);

		if (snowIntensity < 0.62) {
			if (above.is(Blocks.SNOW)) {
				pos.set(wx, capY, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
			return;
		}

		BlockState layerState = snowIntensity > 0.84
				? SNOW_LAYER_3
				: (snowIntensity > 0.72 ? SNOW_LAYER_2 : SNOW_LAYER_1);
		pos.set(wx, topY, wz);
		chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
		pos.set(wx, capY, wz);
		chunk.setBlockState(pos, layerState, 2);
	}

	/**
	 * Zamarznięte jezioro bez lodowca ({@code FROZEN_OCEAN} i jeziora górskie/tajgowe):
	 * płaska tafla półprzezroczystego lodu jeziornego ({@code ICE}) z mlecznymi szwami spiętrzeń ({@code PACKED_ICE}),
	 * mokrymi krawędziami wzdłuż otwartych szczelin oraz ciągłymi, nawianymi językami śniegu przecinającymi granice płyt.
	 * Bez wystających sześcianów {@code SNOW_BLOCK} i bez zwisających sopli podwodnych.
	 */
	static void placeFrozenLakePan(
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
			boolean isCrackEdge,
			boolean isPressureSeam,
			boolean waterBelow,
			long seed,
			BlockPos.MutableBlockPos pos
	) {
		long colHash = mixColHash(seed, wx, wz);
		int r8 = (int) (colHash & 7L);

		// Mokry, cienki brzeg przy otwartej szczelinie wodnej: pękający lód BRITTLE_ICE wymieszany z ICE (MC 26.4)
		if (isCrackEdge) {
			BlockState crackIce = r8 <= 3 ? BRITTLE_ICE_STATE : (r8 == 4 ? PACKED_ICE_STATE : ICE_STATE);
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, crackIce, 2);
			clearSnowAboveIfPresent(chunk, sections, minSectionY, maxY, wx, lx, y + 1, wz, lz, pos);
			return;
		}

		// Ciągłe, nieokresowe zaspy śnieżne nawiewane wzdłuż jeziora niezależnie od komórek Woronoja
		double wxWind = wx * 0.80 + wz * 0.60;
		double wzWind = -wx * 0.60 + wz * 0.80;
		double dWarpX = (WorldgenMath.fbm2D(wx * 0.012, wz * 0.012, seed ^ 0x4E11A9B3L, 2) - 0.5) * 24.0;
		double dWarpZ = (WorldgenMath.fbm2D(wx * 0.012, wz * 0.012, seed ^ 0xA8C3174FL, 2) - 0.5) * 24.0;
		double snowRaw = WorldgenMath.fbm2D((wxWind + dWarpX) * 0.014, (wzWind + dWarpZ) * 0.032, seed ^ 0x67E209C5L, 3);
		double snowDrift = 0.48 + (snowRaw - 0.50) * 1.55;
		if (isPressureSeam) {
			snowDrift += 0.10;
		}

		// Nieokresowe smugi zmętnienia lodu
		double frostRaw = WorldgenMath.fbm2D((wxWind + dWarpX) * 0.028, (wzWind + dWarpZ) * 0.058, seed ^ 0x19F4C28BL, 2);
		double frostStreak = 0.50 + (frostRaw - 0.50) * 1.45;

		// Subtelne podbicie szwów spiętrzeń maksymalnie o 1 blok pod wodą (zero wiszących sopli)
		if (waterBelow && isPressureSeam && (colHash & 3L) == 0L) {
			placeCompactSubmergedHull(chunk, sections, minY, minSectionY, wx, lx, y, wz, lz, 1, colHash, pos);
		}

		int capY = y + 1;
		boolean canInspectAbove = capY < maxY;
		int capSecIdx = canInspectAbove ? (capY >> 4) - minSectionY : -1;
		BlockState above = AIR_STATE;
		boolean aboveReplaceable = false;
		if (canInspectAbove && capSecIdx >= 0 && capSecIdx < sections.length) {
			above = sections[capSecIdx].hasOnlyAir()
					? AIR_STATE
					: sections[capSecIdx].getBlockState(lx, capY & 15, lz);
			aboveReplaceable = above.isAir() || above.is(Blocks.SNOW);
		}

		if (snowDrift < 0.48 || !aboveReplaceable) {
			// Goła, gładka tafla lodu jeziornego z mlecznymi szwami spiętrzeń, smugami szronu i cienkim BRITTLE_ICE
			BlockState iceState;
			if (isPressureSeam) {
				iceState = r8 == 0 ? BLUE_ICE_STATE : (r8 <= 5 ? PACKED_ICE_STATE : ICE_STATE);
			} else if (frostStreak < 0.34 && (colHash & 3L) == 0L && aboveReplaceable) {
				iceState = BRITTLE_ICE_STATE;
			} else {
				iceState = (frostStreak > 0.72 && r8 < 5) ? PACKED_ICE_STATE : ICE_STATE;
			}
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, iceState, 2);
			if (aboveReplaceable && above.is(Blocks.SNOW)) {
				pos.set(wx, capY, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
			return;
		}

		// Nawiane języki cienkiego śniegu (1..4 warstwy na BLUE_ICE, bez klockowatych czap SNOW_BLOCK)
		BlockState snowLayer;
		if (snowDrift < 0.59) {
			snowLayer = SNOW_LAYER_1;
		} else if (snowDrift < 0.71) {
			snowLayer = SNOW_LAYER_2;
		} else if (snowDrift < 0.83) {
			snowLayer = SNOW_LAYER_3;
		} else {
			snowLayer = SNOW_LAYER_4;
		}
		pos.set(wx, y, wz);
		chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
		pos.set(wx, capY, wz);
		chunk.setBlockState(pos, snowLayer, 2);
	}

	/**
	 * Wstawia zwarty, łagodnie schodzący podwodny kadłub kry (1–3 bloki wyłącznie w wodzie).
	 */
	private static void placeCompactSubmergedHull(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			int wx,
			int lx,
			int surfaceY,
			int wz,
			int lz,
			int depth,
			long colHash,
			BlockPos.MutableBlockPos pos
	) {
		for (int d = 1; d <= depth; d++) {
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
			if (existing.getFluidState().isEmpty()) {
				break;
			}
			BlockState iceState = (d == depth && ((colHash >>> 16) & 1L) == 0L)
					? ICE_STATE
					: (d >= 2 || ((colHash >>> 18) & 1L) == 0L ? BLUE_ICE_STATE : PACKED_ICE_STATE);
			pos.set(wx, wy, wz);
			chunk.setBlockState(pos, iceState, 2);
		}
	}

	private static void clearSnowAboveIfPresent(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int maxY,
			int wx,
			int lx,
			int capY,
			int wz,
			int lz,
			BlockPos.MutableBlockPos pos
	) {
		if (capY >= maxY) {
			return;
		}
		int capSecIdx = (capY >> 4) - minSectionY;
		if (capSecIdx < 0 || capSecIdx >= sections.length || sections[capSecIdx].hasOnlyAir()) {
			return;
		}
		if (sections[capSecIdx].getBlockState(lx, capY & 15, lz).is(Blocks.SNOW)) {
			pos.set(wx, capY, wz);
			chunk.setBlockState(pos, AIR_STATE, 2);
		}
	}

	private static long mixColHash(long seed, int wx, int wz) {
		long h = seed ^ (wx * 0x9E3779B97F4A7C15L) ^ (wz * 0xBF58476D1CE4E5B9L);
		h ^= h >>> 30;
		h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 27;
		return h;
	}

	/**
	 * Sprawdza, czy w kwadratowym sąsiedztwie o promieniu {@link #SHORE_ANCHOR_RADIUS} znajduje się stały ląd.
	 *
	 * <p>Dla współrzędnych wewnątrz bieżącego chunku odczytuje bezpośrednio {@code sameSection}, a przy granicy
	 * chunku bezpiecznie sięga do załadowanego sąsiada ({@link WorldGenLevel#hasChunk}), eliminując proste
	 * cięcia lód/woda na krawędziach 16×16. Warunek sprawdza wyłącznie stały ląd, więc wynik nie zależy od
	 * kolejności wykonywania {@code IceFloePhase} w sąsiednich chunkach.
	 */
	static boolean isNearShore(
			WorldGenLevel level,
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
		int centerChunkX = minX >> 4;
		int centerChunkZ = minZ >> 4;
		for (int dx = -SHORE_ANCHOR_RADIUS; dx <= SHORE_ANCHOR_RADIUS; dx++) {
			int nx = x + dx;
			boolean inX = nx >= minX && nx <= maxX;
			for (int dz = -SHORE_ANCHOR_RADIUS; dz <= SHORE_ANCHOR_RADIUS; dz++) {
				if (dx == 0 && dz == 0) continue;
				int nz = z + dz;
				BlockState state;
				if (inX && nz >= minZ && nz <= maxZ) {
					state = sameSection.getBlockState(nx - minX, localY, nz - minZ);
				} else {
					int ncX = nx >> 4;
					int ncZ = nz >> 4;
					if ((ncX == centerChunkX && ncZ == centerChunkZ) || !level.hasChunk(ncX, ncZ)) {
						continue;
					}
					ChunkAccess nc = level.getChunk(ncX, ncZ);
					LevelChunkSection[] nSections = nc.getSections();
					int nSecIdx = (y >> 4) - nc.getMinSectionY();
					if (nSecIdx < 0 || nSecIdx >= nSections.length || nSections[nSecIdx].hasOnlyAir()) {
						continue;
					}
					state = nSections[nSecIdx].getBlockState(nx & 15, localY, nz & 15);
				}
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
