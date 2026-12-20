package com.k8bus.outflow.worldgen.feature.icefloe;

import com.k8bus.outflow.worldgen.glacier.sia.SiaColumnSample;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierConfig;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.region.NanoRegion;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;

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
	public static void apply(WorldGenLevel level, ChunkGenerator chunkGenerator, int chunkX, int chunkZ, long seed) {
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

		SiaGlacierField sia = null;
		if (chunkGenerator != null && level.getLevel() instanceof ServerLevel serverLevel) {
			RandomState randomState = serverLevel.getChunkSource().randomState();
			RegistryAccess registryAccess = level.registryAccess();
			RegionPos.RegionContext regionCtx = RegionPos.RegionContext.of(
					registryAccess, level, chunkGenerator, randomState, seed
			);
			NanoRegion nano = OutflowRegions.getNanoForChunk(regionCtx, chunkX, chunkZ);
			sia = nano != null ? nano.siaGlacier() : null;
		}
		boolean hasSia = sia != null && !sia.isEmpty();
		SiaColumnSample siaSample = hasSia ? new SiaColumnSample() : null;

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
					int by = y >> 2;
					int bz = lz >> 2;
					Holder<Biome> colBiome = chunk.getBiome(lx, y, lz);
					if (colBiome.is(Biomes.FROZEN_RIVER)) {
						regime = REGIME_FROZEN_RIVER;
					} else if (colBiome.is(Biomes.COLD_OCEAN)) {
						regime = REGIME_GLACIER_LAGOON;
					} else if (isNearFrozenRiverBiome(level, chunk, chunkX, chunkZ, bx, by, bz)) {
						// Pas brzegowy rzeki zachodzący na sąsiedni quart biomu (np. snowy_plains)
						regime = REGIME_FROZEN_RIVER;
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
				double warpL = (WorldgenMath.fbm2D(wx * 0.009, wz * 0.009, seed ^ 0x33A19C75L, 2) - 0.5) * 28.0;
				double warpL2 = (WorldgenMath.fbm2D(wx * 0.009, wz * 0.009, seed ^ 0x77B42D19L, 2) - 0.5) * 28.0;
				double leadWave = WorldgenMath.fbm2D((wx + warpL) * 0.014, (wz + warpL2) * 0.014, seed ^ 0x51F8E243L, 3);

				if (regime == REGIME_FROZEN_RIVER) {
					applyFrozenRiverColumn(
							level, chunk, sections, minSectionY, maxY,
							minX, minZ, wx, lx, y, wz, lz,
							section, hadSnowCap, waterBelow,
							plate, leadWave, seed, pos
					);
				} else {
					double lagoonMix = (regime == REGIME_GLACIER_LAGOON) ? 1.0 : 0.0;
					if (siaSample != null && wx >= sia.minBlockX && wx <= sia.maxBlockX
							&& wz >= sia.minBlockZ && wz <= sia.maxBlockZ) {
						sia.evaluateColumn(wx, wz, siaSample);
						if (siaSample.isProglacialZone && siaSample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE
								&& y == siaSample.lakeWaterY && waterBelow
								&& !siaSample.seedFloeIce && !siaSample.isBrashApron
								&& !siaSample.isIceberg && !siaSample.isGrowler && !siaSample.isSubmergedShelf
								&& siaSample.proglacialDist <= SiaGlacierField.computeProglacialClearEdge(wx, wz, seed)) {
							if (hadSnowCap) {
								pos.set(wx, y + 1, wz);
								chunk.setBlockState(pos, IceFloeBlockPlacer.AIR_STATE, 2);
							}
							pos.set(wx, y, wz);
							chunk.setBlockState(pos, IceFloeBlockPlacer.WATER_STATE, 2);
							continue;
						}
						if (siaSample.isProglacialZone && siaSample.proglacialDist < 170.0f) {
							double distWarp = (WorldgenMath.fbm2D(wx * 0.012, wz * 0.012, seed ^ 0x41B9A2F1L, 2) - 0.5) * 24.0;
							double effDist = siaSample.proglacialDist + distWarp;
							lagoonMix = 1.0 - WorldgenMath.smoothstep(76.0, 142.0, effDist);
						} else if (regime == REGIME_GLACIER_LAGOON) {
							lagoonMix = 0.0;
						}
					}
					if (lagoonMix > 0.01) {
						applyGlacierLagoonColumn(
								level, chunk, sections, minY, minSectionY, maxY,
								minX, minZ, wx, lx, y, wz, lz,
								section, hadSnowCap, waterBelow,
								plate, ccx, ccz, cellRand, cellGapJitter, leadWave, lagoonMix, seed, pos
						);
					} else {
						applyFrozenLakeColumn(
								level, chunk, sections, minY, minSectionY, maxY,
								minX, minZ, wx, lx, y, wz, lz,
								section, hadSnowCap, waterBelow,
								plate, ccx, ccz, cellRand, cellGapJitter, leadWave, seed, pos
						);
					}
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
			WorldGenLevel level,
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
			double lagoonMix,
			long seed,
			BlockPos.MutableBlockPos pos
	) {
		double pWarpX = (WorldgenMath.fbm2D(ccx * 0.006, ccz * 0.006, seed ^ 0x8814A23BL, 2) - 0.5) * 34.0;
		double pWarpZ = (WorldgenMath.fbm2D(ccx * 0.006, ccz * 0.006, seed ^ 0x2291C7E5L, 2) - 0.5) * 34.0;
		double plumeRaw = WorldgenMath.fbm2D((ccx + pWarpX) * 0.0085, (ccz + pWarpZ) * 0.0085, seed ^ 0x6A4E119DL, 3);
		double plumeField = WorldgenMath.clamp(0.50 + (plumeRaw - 0.50) * 1.65, 0.0, 1.0);

		// Zbliżone współczynniki dla małych/średnich/dużych kier gwarantują kanały >= ~1.9 bloku bez szwów 1x1
		double sizeGapScale = plate.sizeClass == 0 ? 0.94 : (plate.sizeClass == 1 ? 0.98 : 1.04);
		double keepProb;
		double gapThresh;

		if (plumeField < 0.34) {
			// Ciemne kanały otwartej wody roztopowej z wyraźnie rozdzielonymi wyspami lodu (bez drobnicy 1x1)
			keepProb = plate.sizeClass == 0 ? 0.08 : (0.20 + plumeField * 0.72);
			gapThresh = Math.max(0.118, (0.150 + (0.34 - plumeField) * 0.14 + cellGapJitter * 0.65) * sizeGapScale);
		} else if (plumeField < 0.66) {
			// Przejściowe smugi dryfu: rozdzielone skupiska płyt i średnich kier z czystą wodą pomiędzy nimi
			double t = (plumeField - 0.34) / 0.32;
			keepProb = plate.sizeClass == 0 ? (0.22 + t * 0.24) : (0.42 + t * 0.26);
			double baseGap = (0.132 - t * 0.022) + (leadWave - 0.5) * 0.036 + cellGapJitter * 0.55;
			gapThresh = Math.max(0.106, baseGap * sizeGapScale);
		} else {
			// Gęstszy jęzor dryfu przy lodowcu: wyraźnie rozdzielone płyty z czystymi kanałami >= 2 bloki
			keepProb = plate.sizeClass == 0 ? 0.50 : 0.74;
			double baseGap = 0.106 + Math.max(0.0, leadWave - 0.48) * 0.038 + Math.max(0.0, cellGapJitter * 0.35);
			gapThresh = Math.max(0.100, baseGap * sizeGapScale);
		}
		if (lagoonMix < 0.999) {
			keepProb = keepProb + (1.0 - keepProb) * (1.0 - lagoonMix);
			gapThresh *= lagoonMix;
		}
		boolean plateDropped = cellRand > keepProb;

		boolean openWater = plateDropped || plate.edgeDist < gapThresh;
		if (openWater) {
			boolean nearLand = IceFloeBlockPlacer.isNearShore(level, section, minX, minZ, wx, y, wz);
			if (waterBelow && !nearLand) {
				if (hadSnowCap) {
					pos.set(wx, y + 1, wz);
					chunk.setBlockState(pos, IceFloeBlockPlacer.AIR_STATE, 2);
				}
				pos.set(wx, y, wz);
				chunk.setBlockState(pos, IceFloeBlockPlacer.WATER_STATE, 2);

				// Podwodna półka niebieskiego lodu bezpośrednio na obwodzie ocalałych większych kier lodowcowych
				if (!plateDropped && plate.sizeClass >= 1 && plate.edgeDist >= gapThresh - 0.055) {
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

		boolean isOuterRim = plate.edgeDist < gapThresh + 0.115;
		IceFloeBlockPlacer.placeGlacialLagoonFloe(
				chunk, sections, minY, minSectionY, maxY, wx, lx, y, wz, lz,
				plate, gapThresh, isOuterRim, waterBelow, seed, pos
		);
	}

	/**
	 * Zamarznięte jezioro bez lodowca ({@code FROZEN_OCEAN} i jeziora górskie/tajgowe):
	 * zwarta, spękana tafla lodu jeziornego pocięta wyraźnymi szczelinami termicznymi (bez dziur 1x1),
	 * białymi szwami spiętrzeń oraz szerokimi jęzorami nawianego śniegu.
	 */
	private static void applyFrozenLakeColumn(
			WorldGenLevel level,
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
		double tWarpX = (WorldgenMath.fbm2D(ccx * 0.005, ccz * 0.005, seed ^ 0x41B9D207L, 2) - 0.5) * 42.0;
		double tWarpZ = (WorldgenMath.fbm2D(ccx * 0.005, ccz * 0.005, seed ^ 0x9F03A6B1L, 2) - 0.5) * 42.0;
		double thawRaw = WorldgenMath.fbm2D((ccx + tWarpX) * 0.0075, (ccz + tWarpZ) * 0.0075, seed ^ 0x19C5F42AL, 3);
		double thawField = WorldgenMath.clamp(0.52 + (thawRaw - 0.50) * 1.65, 0.0, 1.0);

		// Nieokresowe, kręte pasmo spękań termicznych bez powtarzalnej kratki sinusów
		double lWarpX = (WorldgenMath.fbm2D(wx * 0.007, wz * 0.007, seed ^ 0x73D2B811L, 2) - 0.5) * 36.0;
		double lWarpZ = (WorldgenMath.fbm2D(wx * 0.007, wz * 0.007, seed ^ 0xE5184C29L, 2) - 0.5) * 36.0;
		double ridgeLead = 1.0 - WorldgenMath.sampleVoronoiRidge((wx + lWarpX) * 0.012, (wz + lWarpZ) * 0.012, seed ^ 0x2B94A71EL);
		double leadNoise = WorldgenMath.fbm2D((wx + lWarpX) * 0.013, (wz + lWarpZ) * 0.013, seed ^ 0x62E09385L, 3);
		double leadBand = ridgeLead * 0.52 + leadNoise * 0.48;

		boolean openWater;
		double activeGapThresh;
		boolean isPressureSeam;
		boolean isCrackEdge;

		if (thawField < 0.28) {
			// Otwarta płonia / zatoka odmarzania: wyraźnie rozdzielone wyspy lodu na otwartej wodzie
			double keepProb = plate.sizeClass == 0 ? 0.12 : (0.26 + thawField * 1.15);
			activeGapThresh = Math.max(0.118, (0.135 + cellGapJitter * 0.5) * (plate.sizeClass == 0 ? 0.94 : 1.0));
			openWater = cellRand > keepProb || plate.edgeDist < activeGapThresh;
			isPressureSeam = !openWater && plate.edgeDist < activeGapThresh + 0.055;
			isCrackEdge = isPressureSeam;
		} else if (thawField < 0.50) {
			// Strefa spękań w pasmach dryfu: otwieramy głównie pasma leadBand (bez zamkniętej siatki wielokątów)
			boolean inLeadCorridor = leadBand > 0.55;
			double macroLeadThresh = inLeadCorridor ? (0.108 + (leadBand - 0.55) * 0.085) : 0.0;
			activeGapThresh = macroLeadThresh;
			boolean openMacro = macroLeadThresh > 0.0 && plate.macroEdgeDist < macroLeadThresh;
			boolean bayDrop = leadBand > 0.66 && cellRand > 0.48;
			openWater = openMacro || bayDrop;
			isPressureSeam = !openWater && plate.edgeDist < 0.072;
			isCrackEdge = (activeGapThresh > 0.0 && plate.macroEdgeDist < activeGapThresh + 0.055)
					|| (leadBand > 0.62 && plate.edgeDist < 0.09);
		} else {
			// Zwarta zamarznięta tafla jeziora: pojedyncze szerokie kanały tam gdzie pasmo bardzo silne, reszta lita z szwami
			double macroLeadThresh = leadBand > 0.78 ? (0.112 + (leadBand - 0.78) * 0.095) : 0.0;
			activeGapThresh = macroLeadThresh;
			boolean openMacro = macroLeadThresh > 0.0 && plate.macroEdgeDist < macroLeadThresh;
			boolean pocketDrop = leadBand > 0.86 && cellRand > 0.58;
			openWater = openMacro || pocketDrop;
			isPressureSeam = !openWater && plate.edgeDist < 0.068;
			isCrackEdge = (activeGapThresh > 0.0 && plate.macroEdgeDist < activeGapThresh + 0.055)
					|| (leadBand > 0.82 && plate.edgeDist < 0.09);
		}

		if (openWater) {
			boolean nearLand = IceFloeBlockPlacer.isNearShore(level, section, minX, minZ, wx, y, wz);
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

		IceFloeBlockPlacer.placeFrozenLakePan(
				chunk, sections, minY, minSectionY, maxY, wx, lx, y, wz, lz,
				plate, isCrackEdge, isPressureSeam, waterBelow, seed, pos
		);
	}

	/**
	 * Zamarznięta rzeka ({@code FROZEN_RIVER}): płaskie kry rzeczne z czystym, otwartym nurtem pośrodku.
	 */
	private static void applyFrozenRiverColumn(
			WorldGenLevel level,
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
			double leadWave,
			long seed,
			BlockPos.MutableBlockPos pos
	) {
		// Makro-komórki Woronoja („skorupa żółwia”) z czystymi kanałami otwartej wody między płaskimi krami
		double macroCrack = 0.118 + Math.max(0.0, leadWave - 0.40) * 0.10;
		boolean openWater = plate.macroEdgeDist < macroCrack || leadWave > 0.68;
		boolean isOuterRim = plate.macroEdgeDist < macroCrack + 0.12 || leadWave > 0.60;

		if (openWater) {
			boolean nearLand = IceFloeBlockPlacer.isNearShore(level, section, minX, minZ, wx, y, wz);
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

		IceFloeBlockPlacer.placeRiverIcePan(
				chunk, sections, minSectionY, maxY, wx, lx, y, wz, lz, isOuterRim, seed, pos
		);
	}

	/**
	 * Sprawdza, czy w sąsiedztwie 3×3 quartów biomu (z bezpiecznym odczytem sąsiednich chunków)
	 * znajduje się {@code Biomes.FROZEN_RIVER}, aby brzeg rzeki wpadający w biom sąsiedni nie zmieniał
	 * reżimu na jeziorny i nie stawiał grubych warstw śniegu tuż przy otwartej wodzie.
	 */
	private static boolean isNearFrozenRiverBiome(
			WorldGenLevel level,
			ChunkAccess chunk,
			int chunkX,
			int chunkZ,
			int bx,
			int by,
			int bz
	) {
		int baseQuartX = chunkX << 2;
		int baseQuartZ = chunkZ << 2;
		for (int dx = -1; dx <= 1; dx++) {
			int qwx = baseQuartX + bx + dx;
			int ncX = qwx >> 2;
			for (int dz = -1; dz <= 1; dz++) {
				if (dx == 0 && dz == 0) continue;
				int qwz = baseQuartZ + bz + dz;
				int ncZ = qwz >> 2;
				ChunkAccess target;
				if (ncX == chunkX && ncZ == chunkZ) {
					target = chunk;
				} else if (level.hasChunk(ncX, ncZ)) {
					target = level.getChunk(ncX, ncZ);
				} else {
					continue;
				}
				if (target.getBiome((qwx & 3) << 2, by << 2, (qwz & 3) << 2).is(Biomes.FROZEN_RIVER)) {
					return true;
				}
			}
		}
		return false;
	}
}
