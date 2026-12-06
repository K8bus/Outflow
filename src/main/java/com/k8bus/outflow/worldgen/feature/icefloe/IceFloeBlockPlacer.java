package com.k8bus.outflow.worldgen.feature.icefloe;

import net.minecraft.core.BlockPos;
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
		int capY = y + 1;
		if (capY >= maxY) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, h < 4 ? ICE_STATE : PACKED_ICE_STATE, 2);
			return;
		}
		int capSecIdx = (capY >> 4) - minSectionY;
		if (capSecIdx < 0 || capSecIdx >= sections.length) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, h < 4 ? ICE_STATE : PACKED_ICE_STATE, 2);
			return;
		}
		BlockState above = sections[capSecIdx].hasOnlyAir()
				? AIR_STATE
				: sections[capSecIdx].getBlockState(lx, capY & 15, lz);
		if (!above.isAir() && !above.is(Blocks.SNOW)) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, h < 4 ? ICE_STATE : PACKED_ICE_STATE, 2);
			return;
		}
		int snowThresh = subtleLakeShore ? 5 : 4;
		if (h >= snowThresh) {
			// BLUE_ICE pod warstwą śniegu gwarantuje spełnienie SnowLayerBlock.canSurvive
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
			pos.set(wx, capY, wz);
			chunk.setBlockState(pos, h == 7 ? SNOW_LAYER_2 : SNOW_LAYER_1, 2);
		} else {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, h < 3 ? ICE_STATE : PACKED_ICE_STATE, 2);
			if (above.is(Blocks.SNOW)) {
				pos.set(wx, capY, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
		}
	}

	/**
	 * Umieszcza płaską, cienką krę rzeczną na {@code Biomes.FROZEN_RIVER}.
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
		BlockState baseIce = (isOuterRim || style < 5) ? ICE_STATE : PACKED_ICE_STATE;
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
		if (isOuterRim || style < 6) {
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
	 * kanciasty odłam lub pochylona płyta lodu cielenia o naturalnej, wielomateriałowej strukturze:
	 * <ul>
	 *   <li>Mokra, półprzezroczysta krawędź {@code ICE}/{@code PACKED_ICE} na linii wody i płaski gruz {@code brash ice}.</li>
	 *   <li>Pochylona lub stopniowana płyta lodu lodowcowego ({@code +0..+2} bloki z {@code PACKED_ICE}/{@code BLUE_ICE}).</li>
	 *   <li>Nieregularne, nawiane łachy śniegu jedynie na osłoniętej części większych płyt (zero białych placków).</li>
	 *   <li>Zwężający się, zwarty podwodny kadłub lodu (0–3 bloki) zamiast cienkich 6-blokowych sopli.</li>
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

		// Drobny gruz lodowy (brash ice) i mokra krawędź styku z wodą: nisko, płasko, półprzezroczyście, bez śniegu
		if (isOuterRim || plate.sizeClass == 0) {
			BlockState rimIce;
			if (plate.sizeClass == 0 && inset > 0.055) {
				rimIce = r4 == 0 ? BLUE_ICE_STATE : (r4 == 1 ? ICE_STATE : PACKED_ICE_STATE);
			} else {
				rimIce = r4 <= 1 ? ICE_STATE : PACKED_ICE_STATE;
			}
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, rimIce, 2);

			if (waterBelow) {
				int subDepth = (plate.sizeClass == 0 && inset > 0.045 && ((colHash >>> 8) & 3L) == 0L) ? 1 : 0;
				if (subDepth > 0) {
					placeCompactSubmergedHull(chunk, sections, minY, minSectionY, wx, lx, y, wz, lz, 1, colHash, pos);
				}
			}
			clearSnowAboveIfPresent(chunk, sections, minSectionY, maxY, wx, lx, y + 1, wz, lz, pos);
			return;
		}

		// Nachylenie (tilt) większych płyt lodowcowych, nadające im kanciastą, trójwymiarową sylwetkę po cieleniu
		double tiltAng = ((cellHash >>> 24) & 255L) * (Math.PI * 2.0 / 256.0);
		double tiltProj = (wx - plate.cellCenterX) * Math.cos(tiltAng) + (wz - plate.cellCenterZ) * Math.sin(tiltAng);
		double tiltNorm = Math.max(-1.0, Math.min(1.0, tiltProj / (plate.sizeClass == 2 ? 8.5 : 4.5)));

		int extraHeight = 0;
		if (plate.sizeClass == 1) {
			// Średnie płyty: połowa płaska (y), połowa przechylona lub podniesiona o +1 blok
			if (style >= 7 && inset > 0.095 && tiltNorm > -0.20) {
				extraHeight = 1;
			}
		} else {
			// Wielkie płyty stołowe: wyraźny blok +1, z okazjonalnym grzbietem +2 po wyższej stronie
			if (inset > 0.085 && (style >= 4 || tiltNorm > -0.35)) {
				extraHeight = 1;
			}
			if (extraHeight == 1 && style >= 11 && inset > 0.23 && tiltNorm > 0.30) {
				extraHeight = 2;
			}
		}

		int topY = Math.min(maxY - 3, y + extraHeight);
		// Linia wody: gęsty lód lodowcowy z żyłami błękitnego lodu
		BlockState baseIce = (r4 == 0 || (style <= 3 && (colHash & 4L) == 0L)) ? BLUE_ICE_STATE : PACKED_ICE_STATE;
		pos.set(wx, y, wz);
		chunk.setBlockState(pos, baseIce, 2);

		for (int cy = y + 1; cy <= topY; cy++) {
			long vh = mixColHash(seed ^ (cy * 83492791L), wx, wz);
			BlockState slabIce = (vh & 7L) == 0L ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			pos.set(wx, cy, wz);
			chunk.setBlockState(pos, slabIce, 2);
		}

		// Zwarty, zaokrąglony podwodny kadłub (1..3 bloki) zamiast cienkich 6-blokowych stalaktytów
		if (waterBelow) {
			int maxHull = plate.sizeClass == 2 ? 3 : 2;
			int hullDepth = Math.min(maxHull, 1 + (int) Math.floor(Math.min(1.0, inset / 0.26) * (maxHull - 0.5) + extraHeight * 0.35));
			placeCompactSubmergedHull(chunk, sections, minY, minSectionY, wx, lx, y, wz, lz, hullDepth, colHash, pos);
		}

		// Patchy nawiana skorupa śnieżna/firnowa sterowana ciągłym polem wiatru (nie wypełnia całego wielokąta!)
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

		// ~44% płyt pozostaje czystym, rzeźbionym niebieskim/zbitym lodem lodowcowym (style < 7)
		if (style < 7 || inset < 0.11) {
			if (above.is(Blocks.SNOW)) {
				pos.set(wx, capY, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
			return;
		}

		double windDrift = 0.50
				+ 0.30 * Math.sin(wx * 0.055 + wz * 0.035 + ((seed >>> 3) & 255))
				+ 0.20 * Math.cos(wx * 0.095 - wz * 0.082 + ((seed >>> 11) & 255));
		double snowIntensity = windDrift + tiltNorm * 0.14 + (plate.sizeClass == 2 ? 0.08 : -0.06);

		if (snowIntensity < 0.54) {
			if (above.is(Blocks.SNOW)) {
				pos.set(wx, capY, wz);
				chunk.setBlockState(pos, AIR_STATE, 2);
			}
			return;
		}

		if (style >= 12 && plate.sizeClass == 2 && extraHeight >= 1 && snowIntensity > 0.78) {
			// Zwarty nawis śniegu na szczycie grubej płyty stołowej
			pos.set(wx, topY, wz);
			chunk.setBlockState(pos, SNOW_BLOCK_STATE, 2);
			pos.set(wx, capY, wz);
			chunk.setBlockState(pos, snowIntensity > 0.90 ? SNOW_LAYER_3 : SNOW_LAYER_1, 2);
		} else {
			BlockState layerState = snowIntensity > 0.78
					? SNOW_LAYER_4
					: (snowIntensity > 0.66 ? SNOW_LAYER_2 : SNOW_LAYER_1);
			pos.set(wx, topY, wz);
			chunk.setBlockState(pos, BLUE_ICE_STATE, 2);
			pos.set(wx, capY, wz);
			chunk.setBlockState(pos, layerState, 2);
		}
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

		// Mokry brzeg przy otwartej szczelinie wodnej: czysty, półprzezroczysty lód bez śniegu
		if (isCrackEdge) {
			pos.set(wx, y, wz);
			chunk.setBlockState(pos, r8 == 0 ? PACKED_ICE_STATE : ICE_STATE, 2);
			clearSnowAboveIfPresent(chunk, sections, minSectionY, maxY, wx, lx, y + 1, wz, lz, pos);
			return;
		}

		// Ciągłe, kierunkowe zaspy śnieżne nawiewane wzdłuż jeziora niezależnie od komórek Woronoja
		double wxWind = wx * 0.80 + wz * 0.60;
		double wzWind = -wx * 0.60 + wz * 0.80;
		double snowDrift = 0.45
				+ 0.28 * Math.sin(wxWind * 0.028 + wzWind * 0.075 + ((seed >>> 5) & 255))
				+ 0.18 * Math.cos(wxWind * 0.062 - wzWind * 0.125 + ((seed >>> 13) & 255))
				+ 0.09 * Math.sin(wx * 0.16 + wz * 0.19);
		if (isPressureSeam) {
			snowDrift += 0.10;
		}

		// Delikatne zmętnienie lodu (smugi zamarzniętych pęcherzyków powietrza na tafli)
		double frostStreak = 0.50
				+ 0.34 * Math.sin(wxWind * 0.055 - wzWind * 0.14 + ((seed >>> 19) & 255))
				+ 0.16 * Math.cos(wx * 0.22 + wz * 0.17);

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
			// Goła, gładka tafla lodu jeziornego z mlecznymi szwami spiętrzeń i smugami szronu
			BlockState iceState;
			if (isPressureSeam) {
				iceState = r8 == 0 ? BLUE_ICE_STATE : (r8 <= 5 ? PACKED_ICE_STATE : ICE_STATE);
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
	 * Sprawdza, czy w kwadratowym sąsiedztwie o promieniu {@link #SHORE_ANCHOR_RADIUS} wewnątrz bieżącego chunku
	 * znajduje się stały ląd.
	 *
	 * <p>WAŻNE: Nie odczytujemy sąsiednich chunków, ponieważ podczas fazy {@code FEATURES} sąsiad mógł jeszcze nie
	 * wykonać {@code LOCAL_MODIFICATIONS} — odczyt sąsiada tworzyłby siatkę 16×16 na granicach chunków.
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
