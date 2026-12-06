package com.k8bus.outflow.worldgen.feature.icefloe;

import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Orkiestrator chunkowy fazy kier lodowych.
 *
 * <p>Przekształca płaskie tafle lodu w chunku w realistyczne, kanciaste formacje dopasowane do rodzaju akwenu:
 * <ul>
 *   <li><b>Jeziora proglacjalne przy lodowcach ({@code Biomes.COLD_OCEAN}):</b> jęzory spękanego gruzu lodowego
 *       ({@code brash ice}), przechylone kanciaste płyty cielenia oraz podwodne półki z niebieskiego lodu.</li>
 *   <li><b>Jeziora bez lodowców ({@code FROZEN_OCEAN} i jeziora górskie/tajgowe):</b> spójna, spękana tafla lodu
 *       jeziornego z ostrymi szczelinami termicznymi, szwami spiętrzeń oraz nawianymi zaspami śnieżnymi.</li>
 *   <li><b>Zamarznięte rzeki ({@code Biomes.FROZEN_RIVER}):</b> płaskie, cienkie kry przybrzeżne z drożnym nurtem.</li>
 * </ul>
 */
public final class IceFloePhase {
	/** Predykat sprawdzający, czy dany stan bloku jest zwykłym lodem. */
	private static final Predicate<BlockState> IS_ICE = state -> state.is(Blocks.ICE);

	private static final byte REGIME_UNKNOWN = 0;
	private static final byte REGIME_FROZEN_LAKE = 1;
	private static final byte REGIME_FROZEN_RIVER = 2;
	private static final byte REGIME_GLACIER_LAGOON = 3;

	private IceFloePhase() {
	}

	/**
	 * Przetwarza chunk {@code (chunkX, chunkZ)}, różnicując styl kier lodowych pomiędzy jeziorami proglacjalnymi
	 * przy lodowcach, zwykłymi zamarzniętymi jeziorami bez lodowca oraz zamarzniętymi rzekami.
	 */
	public static void apply(WorldGenLevel level, int chunkX, int chunkZ, long seed) {
		ChunkAccess chunk = level.getChunk(chunkX, chunkZ);
		int highestSection = chunk.getHighestFilledSectionIndex();
		if (highestSection < 0) {
			return;
		}

		// Szybkie wyjście, jeśli chunk nie zawiera bloków zwykłego lodu w żadnej wypełnionej sekcji
		LevelChunkSection[] sections = chunk.getSections();
		boolean hasIce = false;
		for (int i = 0; i <= highestSection; i++) {
			LevelChunkSection section = sections[i];
			if (!section.hasOnlyAir() && section.maybeHas(IS_ICE)) {
				hasIce = true;
				break;
			}
		}
		if (!hasIce) {
			return;
		}

		int minX = chunkX << 4;
		int minZ = chunkZ << 4;
		int minY = chunk.getMinY();
		int maxY = chunk.getMaxY();
		int minSectionY = chunk.getMinSectionY();

		chunk.getHeight(Heightmap.Types.WORLD_SURFACE, 0, 0);
		Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE);

		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		FloePlateSample plate = new FloePlateSample();
		// Cache reżimu wodnego w rozdzielczości 4x4 (1 = zwykłe jezioro, 2 = FROZEN_RIVER, 3 = COLD_OCEAN przy lodowcu)
		byte[] quartRegime = new byte[16];

		for (int lx = 0; lx < 16; lx++) {
			int wx = minX + lx;
			int bx = lx >> 2;
			for (int lz = 0; lz < 16; lz++) {
				int wz = minZ + lz;
				int y = worldSurface.getFirstAvailable(lx, lz) - 1;
				if (y <= minY) {
					continue;
				}
				int secIdx = (y >> 4) - minSectionY;
				if (secIdx < 0 || secIdx >= sections.length) {
					continue;
				}
				LevelChunkSection section = sections[secIdx];
				if (section.hasOnlyAir()) {
					continue;
				}
				BlockState state = section.getBlockState(lx, y & 15, lz);
				boolean hadSnowCap = false;
				if (state.is(Blocks.SNOW)) {
					hadSnowCap = true;
					y--;
					if (y <= minY) {
						continue;
					}
					secIdx = (y >> 4) - minSectionY;
					if (secIdx < 0 || secIdx >= sections.length) {
						continue;
					}
					section = sections[secIdx];
					if (section.hasOnlyAir()) {
						continue;
					}
					state = section.getBlockState(lx, y & 15, lz);
				}
				if (!state.is(Blocks.ICE)) {
					continue;
				}

				int belowY = y - 1;
				int belowSecIdx = (belowY >> 4) - minSectionY;
				if (belowSecIdx < 0 || belowSecIdx >= sections.length) {
					continue;
				}
				LevelChunkSection belowSection = sections[belowSecIdx];
				if (belowSection.hasOnlyAir()) {
					continue;
				}
				BlockState belowState = belowSection.getBlockState(lx, belowY & 15, lz);
				if (belowState.is(Blocks.ICE) || belowState.is(Blocks.PACKED_ICE) || belowState.is(Blocks.BLUE_ICE)) {
					continue;
				}
				boolean waterBelow = !belowState.getFluidState().isEmpty();

				int quartSlot = (bx << 2) | (lz >> 2);
				byte regime = quartRegime[quartSlot];
				if (regime == REGIME_UNKNOWN) {
					Holder<Biome> colBiome = chunk.getNoiseBiome(bx, y >> 2, lz >> 2);
					if (colBiome.is(Biomes.FROZEN_RIVER)) {
						regime = REGIME_FROZEN_RIVER;
					} else if (colBiome.is(Biomes.COLD_OCEAN)) {
						regime = REGIME_GLACIER_LAGOON;
					} else {
						regime = REGIME_FROZEN_LAKE;
					}
					quartRegime[quartSlot] = regime;
				}

				IceFloeVoronoiSampler.sampleFloePlate(wx, wz, seed, plate);

				double ccx = plate.cellCenterX;
				double ccz = plate.cellCenterZ;
				double cellRand = ((plate.cellHash >>> 32) & 0xFFFFL) / 65536.0;
				double cellGapJitter = ((((plate.cellHash >>> 16) & 255L) / 255.0) - 0.5) * 0.045;
				double leadWave = 0.5
						+ 0.30 * Math.sin(wx * 0.038 - wz * 0.025 + ((seed >>> 12) & 255))
						+ 0.20 * Math.cos(wx * 0.064 + wz * 0.049);

				if (regime == REGIME_GLACIER_LAGOON) {
					applyGlacierLagoonColumn(
							chunk, sections, minY, minSectionY, maxY,
							minX, minZ, wx, lx, y, wz, lz,
							section, hadSnowCap, waterBelow,
							plate, ccx, ccz, cellRand, cellGapJitter, leadWave, seed, pos
					);
				} else if (regime == REGIME_FROZEN_RIVER) {
					applyFrozenRiverColumn(
							chunk, sections, minSectionY, maxY,
							minX, minZ, wx, lx, y, wz, lz,
							section, hadSnowCap, waterBelow,
							plate, cellRand, cellGapJitter, leadWave, pos
					);
				} else {
					applyFrozenLakeColumn(
							chunk, sections, minY, minSectionY, maxY,
							minX, minZ, wx, lx, y, wz, lz,
							section, hadSnowCap, waterBelow,
							plate, ccx, ccz, cellRand, cellGapJitter, leadWave, seed, pos
					);
				}
			}
		}
	}

	/**
	 * Jezioro proglacjalne przy lodowcu ({@code COLD_OCEAN}):
	 * spójne jęzory dryfującego gruzu lodowego (brash ice) i kanciastych kier cielenia
	 * rozdzielone ciemnymi kanałami wody roztopowej oraz otoczone podwodnymi półkami błękitnego lodu.
	 */
	private static void applyGlacierLagoonColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			int maxY,
			int minX,
			int minZ,
			int wx,
			int lx,
			int y,
			int wz,
			int lz,
			LevelChunkSection section,
			boolean hadSnowCap,
			boolean waterBelow,
			FloePlateSample plate,
			double ccx,
			double ccz,
			double cellRand,
			double cellGapJitter,
			double leadWave,
			long seed,
			BlockPos.MutableBlockPos pos
	) {
		double plumeField = 0.50
				+ 0.30 * Math.sin(ccx * 0.022 + ccz * 0.014 + (seed & 255))
				+ 0.22 * Math.cos(ccx * 0.011 - ccz * 0.027 + ((seed >>> 8) & 255))
				+ 0.08 * Math.sin(ccx * 0.041 + ccz * 0.036);

		double sizeGapScale = plate.sizeClass == 0 ? 0.56 : (plate.sizeClass == 1 ? 0.84 : 1.02);
		boolean plateDropped;
		double gapThresh;

		if (plumeField < 0.27) {
			// Ciemne kanały otwartej wody roztopowej z rzadkimi samotnymi krami (preferowane większe odłamy)
			double keepProb = plate.sizeClass == 0 ? 0.16 : (0.28 + plumeField * 1.10);
			gapThresh = Math.max(0.065, (0.145 + (0.27 - plumeField) * 0.18 + cellGapJitter) * sizeGapScale);
			plateDropped = cellRand > keepProb;
		} else if (plumeField < 0.58) {
			// Przejściowe smugi dryfu: wyraźne zgrupowania kanciastych płyt i drobnego brash ice
			double t = (plumeField - 0.27) / 0.31;
			double keepProb = plate.sizeClass == 0 ? (0.42 + t * 0.36) : (0.64 + t * 0.26);
			double baseGap = (0.105 - t * 0.045) + (leadWave - 0.5) * 0.055 + cellGapJitter;
			gapThresh = Math.max(0.038, baseGap * sizeGapScale);
			plateDropped = cellRand > keepProb;
		} else {
			// Gęsty jęzor cielenia: ciasno zbite płyty i gruz lodowy przedzielone wąskimi pęknięciami ciemnej wody
			double keepProb = plate.sizeClass == 0 ? 0.86 : 0.94;
			double baseGap = 0.045 + Math.max(0.0, leadWave - 0.48) * 0.050 + Math.max(0.0, cellGapJitter * 0.4);
			gapThresh = Math.max(0.032, baseGap * sizeGapScale);
			plateDropped = cellRand > keepProb;
		}

		boolean openWater = plateDropped || plate.edgeDist < gapThresh;
		if (openWater) {
			boolean nearLand = IceFloeBlockPlacer.isNearShoreInChunk(section, minX, minZ, wx, y, wz);
			if (waterBelow && !nearLand) {
				if (hadSnowCap) {
					pos.set(wx, y + 1, wz);
					chunk.setBlockState(pos, IceFloeBlockPlacer.AIR_STATE, 2);
				}
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, IceFloeBlockPlacer.WATER_STATE, 2);

				// Podwodna półka niebieskiego lodu bezpośrednio na obwodzie ocalałych większych kier lodowcowych
				if (!plateDropped && plate.sizeClass >= 1 && plate.edgeDist >= gapThresh - 0.068) {
					IceFloeBlockPlacer.placeSubmergedGlacialShelf(
							chunk, sections, minY, minSectionY, wx, lx, y, wz, lz, plate.cellHash, pos
					);
				}
			} else {
				IceFloeBlockPlacer.placeShallowShoreBlend(
						chunk, sections, minSectionY, maxY, wx, lx, y, wz, lz, plate.cellHash, false, pos
				);
			}
			return;
		}

		boolean isOuterRim = plate.edgeDist < gapThresh + 0.095;
		IceFloeBlockPlacer.placeGlacialLagoonFloe(
				chunk, sections, minY, minSectionY, maxY, wx, lx, y, wz, lz,
				plate, gapThresh, isOuterRim, waterBelow, seed, pos
		);
	}

	/**
	 * Zamarznięte jezioro bez lodowca ({@code FROZEN_OCEAN} i jeziora górskie/tajgowe):
	 * zwarta, spękana tafla lodu jeziornego pocięta ostrymi szczelinami termicznymi,
	 * białymi szwami spiętrzeń oraz szerokimi jęzorami nawianego śniegu.
	 */
	private static void applyFrozenLakeColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			int maxY,
			int minX,
			int minZ,
			int wx,
			int lx,
			int y,
			int wz,
			int lz,
			LevelChunkSection section,
			boolean hadSnowCap,
			boolean waterBelow,
			FloePlateSample plate,
			double ccx,
			double ccz,
			double cellRand,
			double cellGapJitter,
			double leadWave,
			long seed,
			BlockPos.MutableBlockPos pos
	) {
		double thawField = 0.52
				+ 0.28 * Math.sin(ccx * 0.015 - ccz * 0.012 + ((seed >>> 4) & 255))
				+ 0.22 * Math.cos(ccx * 0.010 + ccz * 0.019 + ((seed >>> 12) & 255));

		boolean openWater;
		double activeGapThresh;
		boolean isPressureSeam;

		if (thawField < 0.22) {
			// Lokalna płonia / oczko odmarzania na jeziorze: luźne, płaskie kry o ostrych brzegach
			double keepProb = 0.44 + thawField * 1.40;
			activeGapThresh = Math.max(0.048, (0.082 + cellGapJitter) * (plate.sizeClass == 0 ? 0.72 : 1.0));
			openWater = cellRand > keepProb || plate.edgeDist < activeGapThresh;
			isPressureSeam = !openWater && plate.edgeDist < activeGapThresh + 0.055;
		} else if (thawField < 0.46) {
			// Strefa popękana: wyraźne główne pęknięcia + część spękań wewnętrznych otwierających się w wodę
			double macroLeadThresh = 0.068 + Math.max(0.0, leadWave - 0.35) * 0.065;
			double internalCrackThresh = (leadWave > 0.46 ? 0.046 : 0.0) * (plate.sizeClass == 0 ? 0.75 : 1.0);
			activeGapThresh = Math.max(macroLeadThresh, internalCrackThresh);
			boolean openMacro = plate.macroEdgeDist < macroLeadThresh;
			boolean openInternal = internalCrackThresh > 0.0 && plate.edgeDist < internalCrackThresh;
			boolean pocketDrop = leadWave > 0.84 && cellRand > 0.74;
			openWater = openMacro || openInternal || pocketDrop;
			isPressureSeam = !openWater && plate.edgeDist < 0.065;
		} else {
			// Zwarta zamarznięta tafla jeziora: głównie długie, ostre szczeliny makroskopowe i zamarznięte szwy między płytami
			double macroLeadThresh = 0.028 + Math.max(0.0, leadWave - 0.38) * 0.072;
			activeGapThresh = macroLeadThresh;
			openWater = plate.macroEdgeDist < macroLeadThresh;
			isPressureSeam = !openWater && plate.edgeDist < 0.062;
		}

		if (openWater) {
			boolean nearLand = IceFloeBlockPlacer.isNearShoreInChunk(section, minX, minZ, wx, y, wz);
			if (waterBelow && !nearLand) {
				if (hadSnowCap) {
					pos.set(wx, y + 1, wz);
					chunk.setBlockState(pos, IceFloeBlockPlacer.AIR_STATE, 2);
				}
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, IceFloeBlockPlacer.WATER_STATE, 2);
			} else {
				IceFloeBlockPlacer.placeShallowShoreBlend(
						chunk, sections, minSectionY, maxY, wx, lx, y, wz, lz, plate.cellHash, true, pos
				);
			}
			return;
		}

		boolean isCrackEdge = plate.macroEdgeDist < activeGapThresh + 0.055
				|| (thawField < 0.46 && plate.edgeDist < activeGapThresh + 0.048);
		IceFloeBlockPlacer.placeFrozenLakePan(
				chunk, sections, minY, minSectionY, maxY, wx, lx, y, wz, lz,
				plate, isCrackEdge, isPressureSeam, waterBelow, seed, pos
		);
	}

	/**
	 * Zamarznięta rzeka ({@code FROZEN_RIVER}): płaskie, kanciaste kry rzeczne z otwartym nurtem pośrodku.
	 */
	private static void applyFrozenRiverColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int maxY,
			int minX,
			int minZ,
			int wx,
			int lx,
			int y,
			int wz,
			int lz,
			LevelChunkSection section,
			boolean hadSnowCap,
			boolean waterBelow,
			FloePlateSample plate,
			double cellRand,
			double cellGapJitter,
			double leadWave,
			BlockPos.MutableBlockPos pos
	) {
		double gapThresh = 0.095 + Math.max(0.0, leadWave - 0.40) * 0.09 + Math.max(0.0, cellGapJitter * 0.6);
		if (plate.sizeClass == 0) {
			gapThresh *= 0.72;
		}
		boolean openWater = (waterBelow && cellRand > 0.78) || plate.edgeDist < gapThresh;
		if (waterBelow && !openWater && plate.edgeDist < gapThresh + 0.065) {
			openWater = true;
		}

		if (openWater) {
			boolean nearLand = IceFloeBlockPlacer.isNearShoreInChunk(section, minX, minZ, wx, y, wz);
			if (waterBelow && !nearLand) {
				if (hadSnowCap) {
					pos.set(wx, y + 1, wz);
					chunk.setBlockState(pos, IceFloeBlockPlacer.AIR_STATE, 2);
				}
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, IceFloeBlockPlacer.WATER_STATE, 2);
			} else {
				IceFloeBlockPlacer.placeShallowShoreBlend(
						chunk, sections, minSectionY, maxY, wx, lx, y, wz, lz, plate.cellHash, true, pos
				);
			}
			return;
		}

		boolean isOuterRim = plate.edgeDist < gapThresh + 0.11;
		IceFloeBlockPlacer.placeRiverIcePan(
				chunk, sections, minSectionY, maxY, wx, lx, y, wz, lz, plate.cellHash, isOuterRim, pos
		);
	}
}
