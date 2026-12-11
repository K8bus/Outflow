package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Zapisuje do chunka bloki i biomy lodowców dolinnych ({@link CryoRegime#GLACIAL_WALL})
 * wraz z jeziorami proglacjalnymi oraz spiętrzeń brzegowych lodu ({@link CryoRegime#ICE_SHOVE_PLAINS}),
 * z pełną ochroną pobliskich struktur, mostkowaniem wyrw jaskiniowych i bocznym uszczelnianiem ścian.
 */
final class BasinGlacierPlacer {
	private BasinGlacierPlacer() {
	}

	/**
	 * Wstawia bloki i biomy dla trybu A ({@link CryoRegime#GLACIAL_WALL} – pełnodolinowy lodowiec alpejski
	 * + jezioro proglacjalne z górami lodowymi i dnem polodowcowym) w obrębie pojedynczego chunka.
	 */
	static boolean placeGlacialWallInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkMinX,
			int chunkMinZ,
			BasinGlacierPlan plan,
			BlockPos.MutableBlockPos mutablePos,
			RandomSource random
	) {
		int waterLevel = plan.baseLevel;
		Registry<Biome> biomeRegistry = level.registryAccess().lookupOrThrow(Registries.BIOME);
		// COLD_OCEAN nadaje wodzie w jeziorze proglacjalnym ciemny, arktyczny odcień
		Holder.Reference<Biome> lagoonBiome = biomeRegistry.getOrThrow(Biomes.COLD_OCEAN);
		// FROZEN_PEAKS zapewnia opady śniegu i alpejski klimat na wierzchu lodowca dolinnego
		Holder.Reference<Biome> glacierBiome = biomeRegistry.getOrThrow(Biomes.FROZEN_PEAKS);
		long[] writtenBiomeQuarts = new long[sections.length];

		List<BoundingBox> structureBoxes = SiaGlacierField.collectNearbyStructureBoxes(
				level, chunkMinX >> 4, chunkMinZ >> 4, chunkMinX, chunkMinZ
		);
		BasinGlacierColumnSample sample = new BasinGlacierColumnSample();

		int cellSize = 1 << plan.cellShift;
		boolean isMega = plan.cellShift >= 3;
		boolean isVanilla = !isMega;
		int floorGuardOffset = cellSize + 4;
		int maxNormalDrop = 4;
		int caveBridgeDrop = 3;
		int maxCaveBridgeDepth = 7;

		boolean[] colPlacedWater = isVanilla ? new boolean[256] : null;
		short[] colWaterFloorY = isVanilla ? new short[256] : null;
		int[] colGroundYs = isVanilla ? new int[256] : null;
		BlockState[] colSealRocks = isVanilla ? new BlockState[256] : null;
		BlockState[] colShoreTops = isVanilla ? new BlockState[256] : null;
		if (isVanilla) {
			Arrays.fill(colGroundYs, Integer.MIN_VALUE);
		}

		boolean placedAny = false;

		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			if (wx < plan.minBlockX || wx > plan.maxBlockX) continue;
			int bx = lx >> 2;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				if (wz < plan.minBlockZ || wz > plan.maxBlockZ) continue;

				BasinGlacierColumnEvaluator.evaluateColumn(plan, wx, wz, sample);
				if (!sample.hasIce && !sample.isLagoon) {
					continue;
				}

				int topWS = wsHeightmap.getFirstAvailable(lx, lz);
				int groundY = ChunkColumnUtil.findSolidGlacierSubstrateY(sections, minSectionY, minY, lx, lz, topWS);
				int colIdx = (lx << 4) | lz;
				if (isVanilla) {
					colGroundYs[colIdx] = groundY;
					if (groundY > minY) {
						colShoreTops[colIdx] = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY, lz);
					}
				}
				int bz = lz >> 2;

				if (sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf) {
					int topY = Math.min(maxY - 3, sample.iceTopY);
					if (structureBoxes != null && !structureBoxes.isEmpty()) {
						float localThick = Math.max(1.0f, topY - groundY);
						float structMask = SiaGlacierField.computeStructureMask(structureBoxes, wx, wz, groundY, localThick);
						if (structMask < 0.05f) {
							continue;
						}
						if (structMask < 0.999f) {
							topY = groundY + Math.round((topY - groundY) * structMask);
						}
					}
					// Naturalna skała/śnieg zbocza wystająca wyżej niż dach lodowca przebija się z dokładnością co do 1 bloku!
					if (topY <= groundY) {
						continue;
					}

					// Na suchych zboczach kotwiczymy na groundY; nad niecką jeziora ciągniemy lód w głąb wody (na Vanilli z mostkowaniem jaskiń)
					boolean overWaterBasin = plan.lake != null && groundY < waterLevel;
					int bottomY;
					if (isVanilla) {
						bottomY = computeGlacierIceBottomY(
								minY, waterLevel, groundY, sample, overWaterBasin,
								maxNormalDrop, caveBridgeDrop, floorGuardOffset, maxCaveBridgeDepth
						);
					} else if (overWaterBasin) {
						bottomY = Math.max(minY + 3, Math.min(groundY + 1, Math.min(waterLevel - 2, sample.iceBottomY)));
					} else {
						// Wpuszczamy stopę klifu 1 blok w glebę na suchych bokach, żeby spod ściany nie wystawała trawa
						bottomY = Math.max(minY + 3, sample.isSheerFace ? groundY : groundY + 1);
					}
					if (topY < bottomY) {
						continue;
					}

					int wallSpan = Math.max(1, topY - Math.max(waterLevel, bottomY));
					if (topWS > topY) {
						ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, topY, mutablePos);
					}

					boolean placedFluteWater = false;
					for (int y = bottomY; y <= topY; y++) {
						if (y > waterLevel && y <= groundY && !(sample.isSheerFace && y == groundY)) {
							BlockState existing = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
							if (ChunkColumnUtil.isSolidGlacierSubstrate(existing)) {
								continue;
							}
						}

						// Subtelne podmycie na linii wody WYŁĄCZNIE we wklęsłych zatokach klifu stojącego nad wodą
						if (overWaterBasin && sample.isSheerFace && sample.isFluteRecess && sample.faceDist < 1.15f
								&& y >= waterLevel && y <= waterLevel + 1) {
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(
									mutablePos,
									y == waterLevel ? BasinGlacierBlockPalette.WATER_STATE : BasinGlacierBlockPalette.AIR_STATE,
									2
							);
							if (isVanilla && y == waterLevel) {
								placedFluteWater = true;
							}
							continue;
						}

						BlockState iceBlock = BasinGlacierBlockPalette.selectPeritoGlacierBlock(
								wx, y, wz, bottomY, waterLevel, topY, wallSpan, sample, plan.lakeSeed
						);
						mutablePos.set(wx, y, wz);
						chunk.setBlockState(mutablePos, iceBlock, 2);
					}
					if (isVanilla && groundY < bottomY - 2) {
						BlockState baseRock = bottomY < 0 ? ChunkColumnUtil.DEEPSLATE_STATE : ChunkColumnUtil.STONE_STATE;
						sealSubFloor(chunk, sections, minSectionY, minY, wx, lx, wz, lz, bottomY - 1, true, baseRock, mutablePos);
					}
					if (isVanilla && placedFluteWater) {
						colPlacedWater[colIdx] = true;
						colWaterFloorY[colIdx] = (short) waterLevel;
						colSealRocks[colIdx] = waterLevel < 0 ? ChunkColumnUtil.DEEPSLATE_STATE : ChunkColumnUtil.STONE_STATE;
					}
					// Malujemy biom FROZEN_PEAKS od spodu lodowca aż po górę świata (spójny śnieg, mgła i sprawdzenia biomu)
					ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, bottomY, bz, glacierBiome);

					// Wygładzanie dachu lodowca warstwami śniegu (1..7 warstw) dla płynnej krzywizny powierzchni!
					if (!sample.isSheerFace && !sample.isCrevasse && !sample.isMoraineStreak
							&& sample.snowCapLayers > 0 && sample.snowCapLayers < BasinGlacierBlockPalette.SNOW_LAYERS.length
							&& topY + 1 < maxY) {
						mutablePos.set(wx, topY, wz);
						BlockState support = chunk.getBlockState(mutablePos);
						if (support.is(Blocks.PACKED_ICE) || support.is(Blocks.ICE)
								|| support.is(Blocks.POWDER_SNOW) || support.is(BlockTags.DIRT)) {
							chunk.setBlockState(mutablePos, BasinGlacierBlockPalette.SNOW_BLOCK_STATE, 2);
							support = BasinGlacierBlockPalette.SNOW_BLOCK_STATE;
						}
						if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, support)) {
							mutablePos.set(wx, topY + 1, wz);
							chunk.setBlockState(mutablePos, BasinGlacierBlockPalette.SNOW_LAYERS[sample.snowCapLayers], 2);
						}
					}
					placedAny = true;
				} else if (sample.isLagoon) {
					if (groundY >= waterLevel && !sample.isIceberg && !sample.isGrowler && !sample.isShoreBoulder) {
						continue;
					}
					if (topWS > waterLevel && !sample.isIceberg && !sample.isGrowler) {
						ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, waterLevel, mutablePos);
					}

					int floorY = isVanilla
							? computeLagoonFloorY(
									minY, waterLevel, groundY, sample.terrainInterpH,
									sample.terrainMaxCornerH, sample.terrainMinCornerH,
									maxNormalDrop, caveBridgeDrop, floorGuardOffset, maxCaveBridgeDepth
							)
							: Math.max(minY + 4, Math.min(waterLevel, groundY + 1));
					float distInFront = -sample.faceDist;
					for (int y = floorY; y <= waterLevel; y++) {
						BlockState state;
						if (y == waterLevel && sample.isBrashApron && !sample.isIceberg) {
							// Biały śryż / gruz lodowy (brash ice) u podnóża klifu
							state = ((wx * 17 + wz * 31) & 3) == 0
									? BasinGlacierBlockPalette.PACKED_ICE_STATE
									: BasinGlacierBlockPalette.ICE_STATE;
						} else if (y == waterLevel && distInFront >= 5.5f && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf) {
							// Kładziemy bazową taflę ICE_STATE na jeziorze, z której IceFloePhase wytnie wielokątne kry i ciemne pęknięcia!
							state = BasinGlacierBlockPalette.ICE_STATE;
						} else {
							// Otwarta zimna woda przy samym czole klifu oraz pod pływającymi krami
							state = BasinGlacierBlockPalette.WATER_STATE;
						}
						mutablePos.set(wx, y, wz);
						chunk.setBlockState(mutablePos, state, 2);
					}
					// Malujemy biom jeziora proglacjalnego od dna aż po górę świata
					ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lagoonBiome);

					// Organiczne dno z mułu/żwiru/gliny/andezytu + uszczelnienie jaskiń pod dnem
					int waterDepth = waterLevel - floorY + 1;
					mutablePos.set(wx, floorY - 1, wz);
					chunk.setBlockState(
							mutablePos,
							BasinGlacierBlockPalette.selectProglacialLagoonBed(wx, wz, floorY, waterDepth, plan.lakeSeed),
							2
					);
					BlockState sealRock = floorY < 0 ? ChunkColumnUtil.DEEPSLATE_STATE : ChunkColumnUtil.STONE_STATE;
					if (isVanilla) {
						boolean bridgedVoid = groundY < floorY - 2;
						sealSubFloor(chunk, sections, minSectionY, minY, wx, lx, wz, lz, floorY - 2, bridgedVoid, sealRock, mutablePos);
					} else {
						sealSubFloorLegacy(chunk, sections, minSectionY, minY, wx, lx, wz, lz, floorY, sealRock, mutablePos);
					}

					// Rzeźbiona góra lodowa, growler/odłam lodu albo podwodna półka niebieskiego lodu
					if (sample.isIceberg || sample.isGrowler || sample.isSubmergedShelf) {
						int bTop = Math.min(maxY - 3, sample.iceTopY);
						int bBot = Math.max(floorY, sample.iceBottomY);
						for (int y = bBot; y <= bTop; y++) {
							BlockState state = BasinGlacierBlockPalette.selectIcebergBlock(
									wx, y, wz, waterLevel, bTop, sample, plan.lakeSeed
							);
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, state, 2);
						}
						if (sample.snowCapLayers > 0
								&& sample.snowCapLayers < BasinGlacierBlockPalette.SNOW_LAYERS.length
								&& bTop + 1 < maxY) {
							mutablePos.set(wx, bTop, wz);
							BlockState support = chunk.getBlockState(mutablePos);
							if (support.is(Blocks.PACKED_ICE) || support.is(Blocks.ICE)
									|| support.is(Blocks.POWDER_SNOW)) {
								chunk.setBlockState(mutablePos, BasinGlacierBlockPalette.SNOW_BLOCK_STATE, 2);
								support = BasinGlacierBlockPalette.SNOW_BLOCK_STATE;
							}
							if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, support)) {
								mutablePos.set(wx, bTop + 1, wz);
								chunk.setBlockState(mutablePos, BasinGlacierBlockPalette.SNOW_LAYERS[sample.snowCapLayers], 2);
							}
						}
					} else if (sample.isShoreBoulder && groundY <= waterLevel) {
						BlockState stone = BasinGlacierBlockPalette.selectShoreBoulderBlock(wx, wz, plan.lakeSeed);
						mutablePos.set(wx, waterLevel, wz);
						chunk.setBlockState(mutablePos, stone, 2);
					}

					if (isVanilla) {
						colPlacedWater[colIdx] = true;
						colWaterFloorY[colIdx] = (short) floorY;
						colSealRocks[colIdx] = sealRock;
					}
					placedAny = true;
				}
			}
		}

		// Przebieg 2 (tylko VANILLA): boczne uszczelnienie ścianek laguny proglacjalnej przy wlotach jaskiń i na granicy chunka
		if (isVanilla) {
			for (int lx = 0; lx < 16; lx++) {
				int wx = chunkMinX + lx;
				for (int lz = 0; lz < 16; lz++) {
					int colIdx = (lx << 4) | lz;
					if (!colPlacedWater[colIdx]) {
						continue;
					}
					int wz = chunkMinZ + lz;
					int floorY = colWaterFloorY[colIdx];
					BlockState sealRock = colSealRocks[colIdx];
					int sealBotY = Math.max(minY + 1, floorY - 1);

					if (sealLateralNeighbor(
							level, chunk, sections, wsHeightmap, minY, maxY, minSectionY,
							plan, structureBoxes, sample, waterLevel,
							floorGuardOffset, maxNormalDrop, caveBridgeDrop, maxCaveBridgeDepth,
							colPlacedWater, colWaterFloorY, colGroundYs, colShoreTops,
							lx + 1, lz, wx + 1, wz, sealBotY, sealRock, mutablePos
					)) {
						placedAny = true;
					}
					if (sealLateralNeighbor(
							level, chunk, sections, wsHeightmap, minY, maxY, minSectionY,
							plan, structureBoxes, sample, waterLevel,
							floorGuardOffset, maxNormalDrop, caveBridgeDrop, maxCaveBridgeDepth,
							colPlacedWater, colWaterFloorY, colGroundYs, colShoreTops,
							lx - 1, lz, wx - 1, wz, sealBotY, sealRock, mutablePos
					)) {
						placedAny = true;
					}
					if (sealLateralNeighbor(
							level, chunk, sections, wsHeightmap, minY, maxY, minSectionY,
							plan, structureBoxes, sample, waterLevel,
							floorGuardOffset, maxNormalDrop, caveBridgeDrop, maxCaveBridgeDepth,
							colPlacedWater, colWaterFloorY, colGroundYs, colShoreTops,
							lx, lz + 1, wx, wz + 1, sealBotY, sealRock, mutablePos
					)) {
						placedAny = true;
					}
					if (sealLateralNeighbor(
							level, chunk, sections, wsHeightmap, minY, maxY, minSectionY,
							plan, structureBoxes, sample, waterLevel,
							floorGuardOffset, maxNormalDrop, caveBridgeDrop, maxCaveBridgeDepth,
							colPlacedWater, colWaterFloorY, colGroundYs, colShoreTops,
							lx, lz - 1, wx, wz - 1, sealBotY, sealRock, mutablePos
					)) {
						placedAny = true;
					}
				}
			}
		}

		return placedAny;
	}

	/**
	 * Wstawia bloki dla trybu B ({@link CryoRegime#ICE_SHOVE_PLAINS}) w chunku PO wygenerowaniu zwykłego
	 * zamarzniętego jeziora równinnego – buduje realistyczne spiętrzenia kier lodu (torosy) wzdłuż brzegu.
	 */
	static boolean placeIceShoveWallInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkX,
			int chunkZ,
			int chunkMinX,
			int chunkMinZ,
			BasinGlacierPlan plan,
			BlockPos.MutableBlockPos mutablePos
	) {
		LakeBasinData lake = plan.lake;
		int waterLevel = lake.waterLevel;
		List<BoundingBox> structureBoxes = SiaGlacierField.collectNearbyStructureBoxes(
				level, chunkX, chunkZ, chunkMinX, chunkMinZ
		);
		BasinGlacierColumnSample sample = new BasinGlacierColumnSample();
		boolean placedAny = false;

		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			if (wx < lake.minBlockX || wx > lake.maxBlockX) continue;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				if (wz < lake.minBlockZ || wz > lake.maxBlockZ) continue;

				BasinGlacierColumnEvaluator.evaluateColumn(plan, wx, wz, sample);
				if (!sample.hasIce) {
					continue;
				}

				int topY = Math.min(maxY - 3, sample.iceTopY);
				if (topY < waterLevel || (topY == waterLevel && sample.snowCapLayers <= 0)) {
					continue;
				}

				int topWS = wsHeightmap.getFirstAvailable(lx, lz);
				int groundY = ChunkColumnUtil.findSolidGlacierSubstrateY(sections, minSectionY, minY, lx, lz, topWS);

				// Nie wieszaj krawędzi torosu w powietrzu nad nagłą jaskinią lub wąwozem na brzegu
				if (sample.isShoreLip && groundY < waterLevel - 4) {
					continue;
				}

				boolean hasWaterAboveGround = !sample.isShoreLip
						&& groundY + 1 <= waterLevel
						&& !ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, Math.min(waterLevel, groundY + 1), lz)
								.getFluidState().isEmpty();
				boolean grounded = sample.isShoreLip || !hasWaterAboveGround;

				int baseAnchor = grounded
						? Math.max(minY + 3, groundY + 1)
						: Math.max(minY + 3, Math.max(groundY + 1, sample.iceBottomY));
				if (structureBoxes != null && !structureBoxes.isEmpty()) {
					float localThick = Math.max(1.0f, topY - baseAnchor + 1);
					float structMask = SiaGlacierField.computeStructureMask(structureBoxes, wx, wz, groundY, localThick);
					if (structMask < 0.05f) {
						continue;
					}
					if (structMask < 0.999f) {
						topY = baseAnchor + Math.round((topY - baseAnchor) * structMask);
					}
				}
				if (topY < baseAnchor) {
					continue;
				}

				for (int y = baseAnchor; y <= topY; y++) {
					BlockState iceBlock = BasinGlacierBlockPalette.selectIceShoveBlock(
							wx, y, wz, baseAnchor, waterLevel, topY, grounded, sample, plan.lakeSeed
					);
					mutablePos.set(wx, y, wz);
					chunk.setBlockState(mutablePos, iceBlock, 2);
				}

				if (sample.snowCapLayers > 0
						&& sample.snowCapLayers < BasinGlacierBlockPalette.SNOW_LAYERS.length
						&& topY + 1 < maxY) {
					mutablePos.set(wx, topY, wz);
					BlockState support = chunk.getBlockState(mutablePos);
					if (support.is(Blocks.PACKED_ICE) || support.is(Blocks.ICE)) {
						chunk.setBlockState(mutablePos, BasinGlacierBlockPalette.SNOW_BLOCK_STATE, 2);
						support = BasinGlacierBlockPalette.SNOW_BLOCK_STATE;
					}
					if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, support)) {
						mutablePos.set(wx, topY + 1, wz);
						chunk.setBlockState(mutablePos, BasinGlacierBlockPalette.SNOW_LAYERS[sample.snowCapLayers], 2);
					}
				}

				placedAny = true;
			}
		}

		return placedAny;
	}

	private static int computeLagoonFloorY(
			int minY,
			int waterLevel,
			int groundY,
			float interpH,
			float maxCornerH,
			float minCornerH,
			int maxNormalDrop,
			int caveBridgeDrop,
			int floorGuardOffset,
			int maxCaveBridgeDepth
	) {
		int interpSurfaceY = (int) Math.floor(interpH);
		boolean caveBreach = groundY + 1 < interpSurfaceY - maxNormalDrop;
		int minSafeFloor;
		if (caveBreach) {
			// Wyrwa jaskiniowa lub wąwóz pod dnem: mostkujemy na naturalnej głębokości dna zamiast wpuszczać wodę w szyb
			minSafeFloor = Math.max(minY + 4, Math.min(waterLevel - 1, interpSurfaceY - caveBridgeDrop));
		} else {
			minSafeFloor = Math.max(minY + 4, interpSurfaceY - floorGuardOffset);
		}
		int floorY = Math.max(groundY + 1, minSafeFloor);
		int cappedCaveFloor = Math.max(minY + 4, waterLevel - maxCaveBridgeDepth);
		if (floorY < cappedCaveFloor) {
			boolean caveCornerDip = (maxCornerH - minCornerH) >= 8.0f && groundY < cappedCaveFloor - 2;
			boolean deepBridgedVoid = groundY < floorY - 2 && (maxCornerH >= cappedCaveFloor - 3 || waterLevel - groundY > 20);
			boolean caveEdgeBreach = caveBreach && (maxCornerH >= cappedCaveFloor - 3 || waterLevel - groundY > 20);
			if (caveCornerDip || deepBridgedVoid || caveEdgeBreach) {
				floorY = cappedCaveFloor;
			}
		}
		return Math.min(floorY, waterLevel);
	}

	private static int computeGlacierIceBottomY(
			int minY,
			int waterLevel,
			int groundY,
			BasinGlacierColumnSample sample,
			boolean overWaterBasin,
			int maxNormalDrop,
			int caveBridgeDrop,
			int floorGuardOffset,
			int maxCaveBridgeDepth
	) {
		int interpSurfaceY = (int) Math.floor(sample.terrainInterpH);
		boolean caveBreach = groundY + 1 < interpSurfaceY - maxNormalDrop;
		if (overWaterBasin) {
			int safeBedY = caveBreach
					? Math.max(minY + 4, Math.min(waterLevel - 1, interpSurfaceY - caveBridgeDrop))
					: Math.max(groundY + 1, Math.max(minY + 4, interpSurfaceY - floorGuardOffset));
			int cappedCaveFloor = Math.max(minY + 4, waterLevel - maxCaveBridgeDepth);
			if (safeBedY < cappedCaveFloor) {
				boolean caveCornerDip = (sample.terrainMaxCornerH - sample.terrainMinCornerH) >= 8.0f && groundY < cappedCaveFloor - 2;
				boolean deepBridgedVoid = groundY < safeBedY - 2 && (sample.terrainMaxCornerH >= cappedCaveFloor - 3 || waterLevel - groundY > 20);
				boolean caveEdgeBreach = caveBreach && (sample.terrainMaxCornerH >= cappedCaveFloor - 3 || waterLevel - groundY > 20);
				if (caveCornerDip || deepBridgedVoid || caveEdgeBreach) {
					safeBedY = cappedCaveFloor;
				}
			}
			return Math.max(minY + 3, Math.min(safeBedY, Math.min(waterLevel - 2, sample.iceBottomY)));
		}
		if (caveBreach && interpSurfaceY > minY + 8) {
			int bridgedBot = Math.max(minY + 3, interpSurfaceY - 12);
			return sample.isSheerFace ? Math.max(groundY, bridgedBot) : Math.max(groundY + 1, bridgedBot);
		}
		// Wpuszczamy stopę klifu 1 blok w glebę na suchych bokach, żeby spod ściany nie wystawała trawa
		return Math.max(minY + 3, sample.isSheerFace ? groundY : groundY + 1);
	}

	private static boolean isSubBedSolid(BlockState state) {
		return state.isSolidRender()
				&& state.getFluidState().isEmpty()
				&& !state.is(Blocks.POWDER_SNOW)
				&& !state.is(Blocks.ICE)
				&& !state.is(BlockTags.LOGS)
				&& !state.is(BlockTags.LEAVES);
	}

	private static boolean isWallWatertight(BlockState state) {
		return state.isSolidRender()
				&& state.getFluidState().isEmpty()
				&& !state.is(Blocks.POWDER_SNOW)
				&& !state.is(Blocks.ICE)
				&& !state.is(BlockTags.LEAVES);
	}

	/**
	 * Uszczelnia podłoże poniżej dna laguny lub mostkowanego lodu kamieniem/łupkiem (3 bloki litej skały nad pustką),
	 * zapobiegając wyciekaniu wody proglacjalnej do jaskiń pod spodem.
	 */
	private static void sealSubFloor(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int wx,
			int lx,
			int wz,
			int lz,
			int startY,
			boolean bridgedVoid,
			BlockState rock,
			BlockPos.MutableBlockPos mutablePos
	) {
		int maxOffset = bridgedVoid ? 3 : 2;
		int requiredSolid = bridgedVoid ? 3 : 2;
		int solid = 0;
		for (int d = 0; d <= maxOffset; d++) {
			int subY = startY - d;
			if (subY <= minY) break;
			BlockState state = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, subY, lz);
			if (!isSubBedSolid(state)) {
				mutablePos.set(wx, subY, wz);
				chunk.setBlockState(mutablePos, rock, 2);
				solid = 0;
			} else if (++solid >= requiredSolid) {
				break;
			}
		}
	}

	private static void sealSubFloorLegacy(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int wx,
			int lx,
			int wz,
			int lz,
			int floorY,
			BlockState rock,
			BlockPos.MutableBlockPos mutablePos
	) {
		int solid = 0;
		for (int d = 2; d <= 4; d++) {
			int subY = floorY - d;
			if (subY <= minY) break;
			BlockState state = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, subY, lz);
			if (!state.isSolidRender() || !state.getFluidState().isEmpty() || state.is(Blocks.POWDER_SNOW)) {
				mutablePos.set(wx, subY, wz);
				chunk.setBlockState(mutablePos, rock, 2);
				solid = 0;
			} else if (++solid >= 2) {
				break;
			}
		}
	}

	private static boolean sealLateralNeighbor(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			BasinGlacierPlan plan,
			List<BoundingBox> structureBoxes,
			BasinGlacierColumnSample sampleScratch,
			int waterLevel,
			int floorGuardOffset,
			int maxNormalDrop,
			int caveBridgeDrop,
			int maxCaveBridgeDepth,
			boolean[] colPlacedWater,
			short[] colWaterFloorY,
			int[] colGroundYs,
			BlockState[] colShoreTops,
			int nlx,
			int nlz,
			int nx,
			int nz,
			int sealBotY,
			BlockState sealRock,
			BlockPos.MutableBlockPos mutablePos
	) {
		boolean placed = false;

		if (nlx >= 0 && nlx < 16 && nlz >= 0 && nlz < 16) {
			int nIdx = (nlx << 4) | nlz;
			boolean nHasWater = colPlacedWater[nIdx];
			int sealTopY = nHasWater ? Math.min(waterLevel, colWaterFloorY[nIdx] - 1) : waterLevel;
			if (sealBotY > sealTopY) {
				return false;
			}
			int nGroundY = colGroundYs[nIdx];
			BlockState shoreTop = colShoreTops[nIdx];
			if (!nHasWater && nGroundY == Integer.MIN_VALUE) {
				int nTopWS = wsHeightmap.getFirstAvailable(nlx, nlz);
				nGroundY = ChunkColumnUtil.findSolidGlacierSubstrateY(sections, minSectionY, minY, nlx, nlz, nTopWS);
				colGroundYs[nIdx] = nGroundY;
				if (nGroundY > minY) {
					shoreTop = ChunkColumnUtil.getBlockFast(sections, minSectionY, nlx, nGroundY, nlz);
					colShoreTops[nIdx] = shoreTop;
				}
			}
			for (int y = sealBotY; y <= sealTopY; y++) {
				BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, nlx, y, nlz);
				if (!isWallWatertight(st) && !st.is(Blocks.WATER) && !st.is(Blocks.ICE)) {
					BlockState fillState = sealRock;
					if (!nHasWater && y == waterLevel) {
						fillState = (nGroundY >= waterLevel - 2 && shoreTop != null && ChunkColumnUtil.isSolidGlacierSubstrate(shoreTop))
								? shoreTop
								: BasinGlacierBlockPalette.SNOW_BLOCK_STATE;
					}
					mutablePos.set(nx, y, nz);
					chunk.setBlockState(mutablePos, fillState, 2);
					placed = true;
				}
			}
			return placed;
		}

		// Sąsiad po drugiej stronie granicy chunka (1 blok dalej — gwarantowane w Regionie WorldGen przez writeRadius=1)
		int nChunkX = nx >> 4;
		int nChunkZ = nz >> 4;
		if (!level.hasChunk(nChunkX, nChunkZ)) {
			return false;
		}
		ChunkAccess nChunk = level.getChunk(nChunkX, nChunkZ);
		LevelChunkSection[] nSections = nChunk.getSections();
		int nMinSectionY = nChunk.getMinSectionY();
		int clx = nx & 15;
		int clz = nz & 15;

		int nTopWS = nChunk.getHeight(Heightmap.Types.WORLD_SURFACE, clx, clz);
		int nGroundY = ChunkColumnUtil.findSolidGlacierSubstrateY(nSections, nMinSectionY, minY, clx, clz, nTopWS);
		BlockState nOrigTop = nGroundY > minY ? ChunkColumnUtil.getBlockFast(nSections, nMinSectionY, clx, nGroundY, clz) : null;

		boolean nHasWater = false;
		int sealTopY = waterLevel;
		if (nx >= plan.minBlockX && nx <= plan.maxBlockX && nz >= plan.minBlockZ && nz <= plan.maxBlockZ) {
			BasinGlacierColumnEvaluator.evaluateColumn(plan, nx, nz, sampleScratch);
			if (sampleScratch.hasIce && !sampleScratch.isIceberg && !sampleScratch.isGrowler && !sampleScratch.isSubmergedShelf) {
				int nTopY = Math.min(maxY - 3, sampleScratch.iceTopY);
				boolean structOk = true;
				if (structureBoxes != null && !structureBoxes.isEmpty()) {
					float localThick = Math.max(1.0f, nTopY - nGroundY);
					float structMask = SiaGlacierField.computeStructureMask(structureBoxes, nx, nz, nGroundY, localThick);
					if (structMask < 0.05f) {
						structOk = false;
					} else if (structMask < 0.999f) {
						nTopY = nGroundY + Math.round((nTopY - nGroundY) * structMask);
					}
				}
				if (structOk && nTopY > nGroundY) {
					boolean nOverWater = plan.lake != null && nGroundY < waterLevel;
					int nBottomY = computeGlacierIceBottomY(
							minY, waterLevel, nGroundY, sampleScratch, nOverWater,
							maxNormalDrop, caveBridgeDrop, floorGuardOffset, maxCaveBridgeDepth
					);
					if (nTopY >= nBottomY) {
						// Sąsiad postawi tu lód lub zatokę wodną do nBottomY — uszczelniamy wyłącznie poniżej, by nie nadpisać nGroundY sąsiada
						nHasWater = true;
						sealTopY = Math.min(waterLevel, nBottomY - 1);
					}
				}
			} else if (sampleScratch.isLagoon && nGroundY < waterLevel) {
				nHasWater = true;
				int nFloorY = computeLagoonFloorY(
						minY, waterLevel, nGroundY, sampleScratch.terrainInterpH,
						sampleScratch.terrainMaxCornerH, sampleScratch.terrainMinCornerH,
						maxNormalDrop, caveBridgeDrop, floorGuardOffset, maxCaveBridgeDepth
				);
				sealTopY = Math.min(waterLevel, nFloorY - 1);
			}
		}

		if (sealBotY > sealTopY) {
			return false;
		}
		for (int y = sealBotY; y <= sealTopY; y++) {
			BlockState st = ChunkColumnUtil.getBlockFast(nSections, nMinSectionY, clx, y, clz);
			if (!isWallWatertight(st) && !st.is(Blocks.WATER) && !st.is(Blocks.ICE)) {
				BlockState fillState = sealRock;
				if (!nHasWater && y == waterLevel) {
					fillState = (nGroundY >= waterLevel - 2 && nOrigTop != null && ChunkColumnUtil.isSolidGlacierSubstrate(nOrigTop))
							? nOrigTop
							: BasinGlacierBlockPalette.SNOW_BLOCK_STATE;
				}
				mutablePos.set(nx, y, nz);
				if (level.ensureCanWrite(mutablePos)) {
					level.setBlock(mutablePos, fillState, 2);
					placed = true;
				}
			}
		}
		return placed;
	}
}
