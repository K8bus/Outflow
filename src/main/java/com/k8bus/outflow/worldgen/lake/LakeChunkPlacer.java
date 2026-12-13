package com.k8bus.outflow.worldgen.lake;

import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.region.NanoRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Umieszcza w chunku naturalne niecki jezior w ścisłej kolejności:
 * <ol>
 *   <li><b>Skorupa</b> ({@link LakeCaveShellSealer}): uszczelnienie jaskiń pod dnem i wokół maski {@code FLAG_LAKE} do {@code lakeWaterY},</li>
 *   <li><b>Woda</b>: wypełnienie słupa wody/lodu, czyszczenie pokrywy śnieżnej i nadpisanie biomu wodnego,</li>
 *   <li><b>Dno</b>: powierzchnia osadów dobrana według {@link LakeBedTheme} oraz znacznik POI {@code tarn_marker},</li>
 *   <li><b>Roślinność</b>: trawa morska i lilie wodne dopasowane do biomu i głębokości.</li>
 * </ol>
 * Obsługuje również powiązane z nieckami ściany lodowcowe {@link CryoRegime#GLACIAL_WALL}
 * oraz wały lodowe {@link CryoRegime#ICE_SHOVE_PLAINS}.
 */
final class LakeChunkPlacer {
	private static final ThreadLocal<PlacerWorkspace> WORKSPACE = ThreadLocal.withInitial(PlacerWorkspace::new);

	@SuppressWarnings("unchecked")
	private static final class PlacerWorkspace {
		final boolean[] colPlacedWater = new boolean[256];
		final short[] colWaterLevel = new short[256];
		final short[] colWaterFloorY = new short[256];
		final int[] colGroundYs = new int[256];
		final int[] colTopWS = new int[256];
		final BlockState[] colOrigTops = new BlockState[256];
		final LakeBedTheme[] colBedThemes = new LakeBedTheme[256];
		final BlockState[] colSurfaceCaps = new BlockState[256];
		final Holder<Biome>[] colOrigBiomes = new Holder[256];
		final Holder<Biome>[] colLakeBiomes = new Holder[256];
		final float[] colTemps = new float[256];
		final boolean[] colBedConverted = new boolean[256];
		final double[] colEdgeDepth = new double[256];
		final byte[] colBasinCorners = new byte[256];
		final boolean[] colTarnMarker = new boolean[256];

		final boolean[] colShorePatch = new boolean[256];
		final short[] colShoreWaterY = new short[256];
		final BlockState[] colShoreSub1 = new BlockState[256];
		final BlockState[] colShoreSub2 = new BlockState[256];
		final boolean[] colShoreHadSnow = new boolean[256];

		final Holder<Biome>[] quartBiomes = new Holder[16];
		final LakeBedTheme[] quartBedThemes = new LakeBedTheme[16];

		void reset() {
			Arrays.fill(colPlacedWater, false);
			Arrays.fill(colGroundYs, Integer.MIN_VALUE);
			Arrays.fill(colOrigTops, null);
			Arrays.fill(colBedThemes, null);
			Arrays.fill(colSurfaceCaps, null);
			Arrays.fill(colOrigBiomes, null);
			Arrays.fill(colLakeBiomes, null);
			Arrays.fill(colTarnMarker, false);
			Arrays.fill(colShorePatch, false);
			Arrays.fill(colShoreSub1, null);
			Arrays.fill(colShoreSub2, null);
			Arrays.fill(colShoreHadSnow, false);
			Arrays.fill(quartBiomes, null);
			Arrays.fill(quartBedThemes, null);
		}
	}

	private LakeChunkPlacer() {
	}

	/**
	 * Zapisuje wszystkie niecki jezior (i stowarzyszone plany lodowcowe) dotykające podanego chunka
	 * oraz uszczelnia skorupą jaskinie w zasięgu {@link LakeCaveShellSealer#MAX_SHELL_RADIUS} bloków od {@code FLAG_LAKE}.
	 */
	static boolean placeLakesInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			RegionPos.RegionContext regionCtx,
			NanoRegion nano,
			int minY,
			int minSectionY,
			int chunkMinX,
			int chunkMinZ,
			BasinProfile profile,
			int touchingCount,
			LakeBasinData singleLake,
			LakeBasinData[] touchingLakes,
			BasinGlacierPlan singleGlacier,
			BasinGlacierPlan[] touchingGlaciers,
			BlockPos.MutableBlockPos mutablePos,
			RandomSource random
	) {
		int chunkX = chunkMinX >> 4;
		int chunkZ = chunkMinZ >> 4;
		int maxY = level.getMaxY();

		boolean isVanilla = profile == BasinProfile.VANILLA;
		int cellShift = profile.cellShift;
		int cellMask = profile.cellMask;
		double invCellSize = profile.invCellSize;
		int maxEdgeDrop = profile.cellSize + 2;
		int floorGuardOffset = profile.cellSize + 4;
		int maxNormalDrop = 4;
		int caveBridgeDrop = 3;
		int maxCaveBridgeDepth = 7;

		PlacerWorkspace ws = WORKSPACE.get();
		ws.reset();

		boolean placedAny = false;
		boolean hasWaterColumns = false;
		boolean hasShorePatches = false;

		Holder<Biome> frozenOcean = null;
		Holder<Biome> ocean = null;
		Holder<Biome> lukewarmOcean = null;
		if (touchingCount > 0) {
			Registry<Biome> biomeRegistry = level.registryAccess().lookupOrThrow(Registries.BIOME);
			frozenOcean = biomeRegistry.getOrThrow(Biomes.FROZEN_OCEAN);
			ocean = biomeRegistry.getOrThrow(Biomes.OCEAN);
			lukewarmOcean = biomeRegistry.getOrThrow(Biomes.LUKEWARM_OCEAN);
		}

		// Etap wstępny: obsługa masywów GLACIAL_WALL oraz analiza kolumn niecek (przed modyfikacją bloków przez skorupę)
		for (int lakeIdx = 0; lakeIdx < touchingCount; lakeIdx++) {
			LakeBasinData lake = touchingCount == 1 ? singleLake : touchingLakes[lakeIdx];
			BasinGlacierPlan glacierPlan = touchingCount == 1 ? singleGlacier : touchingGlaciers[lakeIdx];

			if (glacierPlan != null && glacierPlan.mode == CryoRegime.GLACIAL_WALL) {
				if (BasinGlacierSystem.placeGlacialWallInChunk(
						level, chunk, sections, wsHeightmap,
						minY, maxY, minSectionY,
						chunkMinX, chunkMinZ, glacierPlan, mutablePos, random
				)) {
					placedAny = true;
				}
				continue;
			}

			int waterLevel = lake.waterLevel;
			int lakeCellMinX = lake.cellMinX;
			int lakeCellMinZ = lake.cellMinZ;
			int lakeGridW = lake.gridW;
			int lakeGridH = lake.gridH;
			byte[] inBasin = lake.inBasin;
			short[] cornerHeights = lake.cornerHeights;

			Arrays.fill(ws.quartBiomes, null);
			Arrays.fill(ws.quartBedThemes, null);

			for (int lx = 0; lx < 16; lx++) {
				int wx = chunkMinX + lx;
				int gx = (wx >> cellShift) - lakeCellMinX;
				if (gx < 0 || gx + 1 >= lakeGridW) {
					continue;
				}
				double fx = (wx & cellMask) * invCellSize;
				int bx = lx >> 2;

				for (int lz = 0; lz < 16; lz++) {
					int wz = chunkMinZ + lz;
					int gz = (wz >> cellShift) - lakeCellMinZ;
					if (gz < 0 || gz + 1 >= lakeGridH) {
						continue;
					}

					int idx00 = gz * lakeGridW + gx;
					int idx01 = idx00 + lakeGridW;
					byte b00 = inBasin[idx00];
					byte b10 = inBasin[idx00 + 1];
					byte b01 = inBasin[idx01];
					byte b11 = inBasin[idx01 + 1];
					int basinCorners = b00 + b10 + b01 + b11;
					if (basinCorners == 0) {
						continue;
					}

					double fz = (wz & cellMask) * invCellSize;
					double h00 = cornerHeights[idx00];
					double h10 = cornerHeights[idx00 + 1];
					double h01 = cornerHeights[idx01];
					double h11 = cornerHeights[idx01 + 1];
					double h0 = h00 + (h10 - h00) * fx;
					double h1 = h01 + (h11 - h01) * fx;
					double interpH = h0 + (h1 - h0) * fz;
					double maxCornerH = Math.max(Math.max(h00, h10), Math.max(h01, h11));
					double minCornerH = Math.min(Math.min(h00, h10), Math.min(h01, h11));

					// Dwuliniowa waga przynależności do niecki zapobiega przelewaniu się przez wąskie granie górskie
					double w0 = b00 + (b10 - b00) * fx;
					double w1 = b01 + (b11 - b01) * fx;
					double basinWeight = w0 + (w1 - w0) * fz;

					boolean inWaterContour = basinCorners == 4 || (basinWeight >= 0.35 && interpH <= waterLevel + 0.5);
					if (!inWaterContour && (basinWeight < 0.20 || interpH > waterLevel + 1.8)) {
						continue;
					}

					int topWS = wsHeightmap.getFirstAvailable(lx, lz);
					int groundY = topWS;
					int topWithPowderSnow = Integer.MIN_VALUE;
					BlockState origTop = LakeBedPalette.GRASS_BLOCK_STATE;
					BlockState origSub1 = LakeBedPalette.DIRT_STATE;
					BlockState origSub2 = LakeBedPalette.STONE_STATE;
					boolean hadSnow = false;

					int bz = lz >> 2;
					int quartSlot = (bx << 2) | bz;
					Holder<Biome> origBiome = ws.quartBiomes[quartSlot];
					LakeBedTheme bedTheme = ws.quartBedThemes[quartSlot];
					if (origBiome == null) {
						origBiome = chunk.getNoiseBiome(bx, waterLevel >> 2, bz);
						bedTheme = LakeBedTheme.classify(origBiome, waterLevel);
						ws.quartBiomes[quartSlot] = origBiome;
						ws.quartBedThemes[quartSlot] = bedTheme;
					}
					boolean isBadlands = bedTheme == LakeBedTheme.BADLANDS;
					float baseTemp = origBiome.value().getBaseTemperature();
					float elevTemp = waterLevel > 80 ? baseTemp - (waterLevel - 80) * 0.00125f : baseTemp;
					float temp = Math.min(elevTemp, lake.ambientTempCap);

					// Odczyt faktycznej powierzchni gruntu i trzech wierzchnich warstw bloków w kolumnie
					while (groundY > minY) {
						int secIdx = (groundY >> 4) - minSectionY;
						if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
							groundY = (groundY & ~15) - 1;
							continue;
						}
						BlockState state = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY, lz);
						if (state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW)) {
							hadSnow = true;
							if (state.is(Blocks.POWDER_SNOW) && topWithPowderSnow == Integer.MIN_VALUE) {
								topWithPowderSnow = groundY;
							}
						}
						if (LakeBedPalette.isSolidTerrainBlock(state)) {
							if (topWithPowderSnow == Integer.MIN_VALUE) {
								topWithPowderSnow = groundY;
							}
							origTop = state;
							BlockState rawSub1 = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY - 1, lz);
							BlockState rawSub2 = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY - 2, lz);
							BlockState fallbackRock;
							if (groundY < 0) {
								fallbackRock = LakeBedPalette.DEEPSLATE_STATE;
							} else if (isBadlands && groundY >= 48) {
								fallbackRock = LakeBedPalette.TERRACOTTA_STATE;
							} else if ((origTop.is(Blocks.SAND) || origTop.is(Blocks.SANDSTONE)) && groundY >= 48) {
								fallbackRock = LakeBedPalette.SANDSTONE_STATE;
							} else {
								fallbackRock = LakeBedPalette.STONE_STATE;
							}
							origSub1 = LakeBedPalette.isSolidTerrainBlock(rawSub1)
									? rawSub1
									: (origTop.is(Blocks.GRASS_BLOCK) || origTop.is(Blocks.SNOW_BLOCK) ? LakeBedPalette.DIRT_STATE : fallbackRock);
							origSub2 = LakeBedPalette.isSolidTerrainBlock(rawSub2) ? rawSub2 : fallbackRock;
							break;
						}
						groundY--;
					}

					int colIdx = (lx << 4) | lz;
					ws.colGroundYs[colIdx] = groundY;
					ws.colTopWS[colIdx] = topWS;
					ws.colOrigTops[colIdx] = origTop;
					ws.colBedThemes[colIdx] = bedTheme;
					ws.colSurfaceCaps[colIdx] = selectShoreSurfaceCap(bedTheme, temp);

					if (inWaterContour) {
						if (groundY >= waterLevel) {
							continue;
						}
						if (!isVanilla && basinCorners < 4 && groundY < waterLevel - maxEdgeDrop) {
							continue;
						}

						int floorY;
						if (isVanilla) {
							floorY = computeColumnFloorY(
									minY, waterLevel, groundY, interpH, maxCornerH, minCornerH, basinCorners, isBadlands,
									maxNormalDrop, caveBridgeDrop, floorGuardOffset, maxCaveBridgeDepth
							);
						} else {
							int minSafeFloor = Math.max(minY + 4, (int) Math.floor(interpH) - floorGuardOffset);
							floorY = Math.max(groundY + 1, minSafeFloor);
							int naturalDepth = waterLevel - groundY;
							if (basinCorners == 4 && naturalDepth < 5 && groundY + 1 >= minSafeFloor && !isBadlands) {
								double interiorFactor = Math.min(1.0, Math.max(0.0, (waterLevel - interpH) / 3.0));
								int extraDepth = (int) Math.round((5 - naturalDepth) * interiorFactor * 0.6);
								if (extraDepth > 0) {
									floorY = Math.max(minY + 4, floorY - extraDepth);
								}
							}
							if (floorY > waterLevel) {
								floorY = waterLevel;
							}
						}

						Holder<Biome> lakeBiome;
						if (bedTheme == LakeBedTheme.SWAMP) {
							lakeBiome = origBiome;
						} else if (temp < 0.2f) {
							lakeBiome = frozenOcean;
						} else if (temp >= 0.85f) {
							lakeBiome = lukewarmOcean;
						} else {
							lakeBiome = ocean;
						}

						ws.colPlacedWater[colIdx] = true;
						ws.colWaterLevel[colIdx] = (short) waterLevel;
						ws.colWaterFloorY[colIdx] = (short) floorY;
						ws.colOrigBiomes[colIdx] = origBiome;
						ws.colLakeBiomes[colIdx] = lakeBiome;
						ws.colTemps[colIdx] = temp;
						ws.colBedConverted[colIdx] = LakeBedPalette.isConvertibleLakeBedSurface(origTop);
						ws.colEdgeDepth[colIdx] = Math.max(0.0, waterLevel - interpH);
						ws.colBasinCorners[colIdx] = (byte) basinCorners;
						if (wx == lake.startX && wz == lake.startZ) {
							ws.colTarnMarker[colIdx] = true;
						}
						hasWaterColumns = true;
					} else {
						if (topWithPowderSnow < waterLevel && groundY < waterLevel && groundY >= waterLevel - 2) {
							ws.colShorePatch[colIdx] = true;
							ws.colShoreWaterY[colIdx] = (short) waterLevel;
							ws.colShoreSub1[colIdx] = origSub1;
							ws.colShoreSub2[colIdx] = origSub2;
							ws.colShoreHadSnow[colIdx] = hadSnow;
							hasShorePatches = true;
						}
					}
				}
			}
		}

		// Krok 1: SKORUPA — uszczelnienie jaskiń pod dnem i wokół maski FLAG_LAKE do wysokości lakeWaterY
		Arrays.fill(ws.quartBiomes, null);
		Arrays.fill(ws.quartBedThemes, null);
		if (LakeCaveShellSealer.applyShell(
				regionCtx, nano, chunk, sections, wsHeightmap,
				minY, maxY, minSectionY, chunkMinX, chunkMinZ,
				profile, level.getSeed(),
				ws.colPlacedWater, ws.colWaterLevel, ws.colWaterFloorY,
				ws.colGroundYs, ws.colOrigTops, ws.colBedThemes, ws.colSurfaceCaps,
				ws.quartBiomes, ws.quartBedThemes, mutablePos
		)) {
			placedAny = true;
		}

		// Drobne łatanie 1–2 blokowych obniżeń interpolacji na bezpośredniej linii brzegowej (po skorupie)
		if (hasShorePatches) {
			for (int colIdx = 0; colIdx < 256; colIdx++) {
				if (!ws.colShorePatch[colIdx] || ws.colPlacedWater[colIdx]) {
					continue;
				}
				int lx = colIdx >> 4;
				int lz = colIdx & 15;
				int wx = chunkMinX + lx;
				int wz = chunkMinZ + lz;
				int waterLevel = ws.colShoreWaterY[colIdx];
				mutablePos.set(wx, waterLevel, wz);
				chunk.setBlockState(mutablePos, ws.colOrigTops[colIdx], 2);
				if (waterLevel - 1 > minY && !ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, waterLevel - 1, lz).isSolidRender()) {
					mutablePos.set(wx, waterLevel - 1, wz);
					chunk.setBlockState(mutablePos, ws.colShoreSub1[colIdx], 2);
				}
				if (waterLevel - 2 > minY && !ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, waterLevel - 2, lz).isSolidRender()) {
					mutablePos.set(wx, waterLevel - 2, wz);
					chunk.setBlockState(mutablePos, ws.colShoreSub2[colIdx], 2);
				}
				if (ws.colShoreHadSnow[colIdx] && waterLevel + 1 < maxY) {
					mutablePos.set(wx, waterLevel + 1, wz);
					chunk.setBlockState(mutablePos, Blocks.SNOW.defaultBlockState(), 2);
				}
				placedAny = true;
			}
		}

		if (hasWaterColumns) {
			long[] writtenBiomeQuarts = new long[sections.length];

			// Krok 2: WODA — usunięcie lekkiej pokrywy ponad lustrem, wypełnienie wodą/lodem i przemalowanie biomu
			for (int colIdx = 0; colIdx < 256; colIdx++) {
				if (!ws.colPlacedWater[colIdx]) {
					continue;
				}
				int lx = colIdx >> 4;
				int lz = colIdx & 15;
				int wx = chunkMinX + lx;
				int wz = chunkMinZ + lz;
				int waterLevel = ws.colWaterLevel[colIdx];
				int floorY = ws.colWaterFloorY[colIdx];
				int topWS = ws.colTopWS[colIdx];
				float temp = ws.colTemps[colIdx];
				double edgeDepth = ws.colEdgeDepth[colIdx];
				int basinCorners = ws.colBasinCorners[colIdx];

				if (topWS > waterLevel) {
					ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, waterLevel, mutablePos);
				}

				for (int y = floorY; y <= waterLevel; y++) {
					BlockState fluidState;
					if (y == waterLevel && temp < 0.15f) {
						if (temp <= 0.0f) {
							fluidState = LakeBedPalette.ICE_STATE;
						} else {
							double coldExtent = 7.0 + (0.15 - temp) * 65.0;
							if (basinCorners < 4 || edgeDepth < 2.0) {
								fluidState = LakeBedPalette.ICE_STATE;
							} else if (edgeDepth < coldExtent) {
								double warpX = wx + Math.sin(wz * 0.065) * 3.0;
								double warpZ = wz + Math.cos(wx * 0.065) * 3.0;
								double packNoise = 0.55 * Math.sin(warpX * 0.095 + warpZ * 0.045)
										+ 0.45 * Math.cos(warpZ * 0.115 - warpX * 0.055)
										+ 0.35 * Math.sin(warpX * 0.21 + warpZ * 0.18);
								double tNorm = (edgeDepth - 2.0) / Math.max(1.0, coldExtent - 2.0);
								double threshold = -1.05 + tNorm * 2.35;
								fluidState = packNoise > threshold ? LakeBedPalette.ICE_STATE : LakeBedPalette.WATER_STATE;
							} else {
								fluidState = LakeBedPalette.WATER_STATE;
							}
						}
					} else {
						fluidState = LakeBedPalette.WATER_STATE;
					}
					mutablePos.set(wx, y, wz);
					chunk.setBlockState(mutablePos, fluidState, 2);
				}

				ChunkColumnUtil.setBiomeColumnUpwardsFast(
						sections, minSectionY, writtenBiomeQuarts, lx >> 2, floorY, lz >> 2, ws.colLakeBiomes[colIdx]
				);
				placedAny = true;
			}

			// Krok 3: DNO wg LakeBedTheme oraz znacznik POI TARN_MARKER
			BlockState tarnMarkerState = Outflow.TARN_MARKER.defaultBlockState();
			for (int colIdx = 0; colIdx < 256; colIdx++) {
				if (!ws.colPlacedWater[colIdx]) {
					continue;
				}
				int lx = colIdx >> 4;
				int lz = colIdx & 15;
				int wx = chunkMinX + lx;
				int wz = chunkMinZ + lz;
				int waterLevel = ws.colWaterLevel[colIdx];
				int floorY = ws.colWaterFloorY[colIdx];
				int waterDepth = waterLevel - floorY + 1;
				LakeBedTheme bedTheme = ws.colBedThemes[colIdx];
				boolean convertedBed = ws.colBedConverted[colIdx];

				BlockState bedState = convertedBed
						? LakeBedPalette.selectLakeBedState(bedTheme, ws.colOrigBiomes[colIdx], wx, wz, floorY, waterDepth)
						: ws.colOrigTops[colIdx];
				if (convertedBed || bedTheme != LakeBedTheme.BADLANDS
						|| !ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, floorY - 1, lz).isSolidRender()) {
					mutablePos.set(wx, floorY - 1, wz);
					chunk.setBlockState(mutablePos, bedState, 2);
				}

				// Używamy level.setBlock dla TARN_MARKER, aby ServerLevel poprawnie zarejestrował punkt POI jeziora
				if (ws.colTarnMarker[colIdx]) {
					level.setBlock(new BlockPos(wx, floorY - 2, wz), tarnMarkerState, 2);
				}
			}

			// Krok 4: ROŚLINNOŚĆ wodna dopasowana do motywu i temperatury biomu
			for (int colIdx = 0; colIdx < 256; colIdx++) {
				if (!ws.colPlacedWater[colIdx]) {
					continue;
				}
				int lx = colIdx >> 4;
				int lz = colIdx & 15;
				int wx = chunkMinX + lx;
				int wz = chunkMinZ + lz;
				int waterLevel = ws.colWaterLevel[colIdx];
				int floorY = ws.colWaterFloorY[colIdx];
				int waterDepth = waterLevel - floorY + 1;
				LakeBedPalette.placeAquaticFlora(
						chunk, mutablePos, ws.colBedThemes[colIdx], ws.colTemps[colIdx],
						wx, wz, floorY, waterLevel, waterDepth, random
				);
			}
		}

		// Etap dodatkowy: wały torosów brzegowych dla jezior równin mroźnych ICE_SHOVE_PLAINS
		for (int lakeIdx = 0; lakeIdx < touchingCount; lakeIdx++) {
			BasinGlacierPlan glacierPlan = touchingCount == 1 ? singleGlacier : touchingGlaciers[lakeIdx];
			if (glacierPlan != null && glacierPlan.mode == CryoRegime.ICE_SHOVE_PLAINS) {
				if (BasinGlacierSystem.placeIceShoveWallInChunk(
						level, chunk, sections, wsHeightmap,
						minY, maxY, minSectionY,
						chunkX, chunkZ, chunkMinX, chunkMinZ, glacierPlan, mutablePos
				)) {
					placedAny = true;
				}
			}
		}

		return placedAny;
	}

	static BlockState selectShoreSurfaceCap(LakeBedTheme bedTheme, float temp) {
		if (temp < 0.15f) {
			return Blocks.SNOW_BLOCK.defaultBlockState();
		}
		if (bedTheme == LakeBedTheme.BADLANDS) {
			return LakeBedPalette.TERRACOTTA_STATE;
		}
		if (bedTheme == LakeBedTheme.DESERT) {
			return LakeBedPalette.SANDSTONE_STATE;
		}
		return LakeBedPalette.GRASS_BLOCK_STATE;
	}

	private static int computeColumnFloorY(
			int minY,
			int waterLevel,
			int groundY,
			double interpH,
			double maxCornerH,
			double minCornerH,
			int basinCorners,
			boolean isBadlands,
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

		// Delikatnie pogłębiamy wnętrze płytkich niecek łąkowych i śnieżnych (bez naruszania linii brzegowej)
		int naturalDepth = waterLevel - groundY;
		if (basinCorners == 4 && naturalDepth < 5 && groundY + 1 >= minSafeFloor && !isBadlands) {
			double interiorFactor = Math.min(1.0, Math.max(0.0, (waterLevel - interpH) / 3.0));
			int extraDepth = (int) Math.round((5 - naturalDepth) * interiorFactor * 0.6);
			if (extraDepth > 0) {
				floorY = Math.max(minY + 4, floorY - extraDepth);
			}
		}

		// Ochrona przed zapadliskami jaskiniowymi wciągającymi narożniki siatki w głąb (unikamy 20+ blokowych ścian bunkrowych)
		int cappedCaveFloor = Math.max(minY + 4, waterLevel - maxCaveBridgeDepth);
		if (floorY < cappedCaveFloor) {
			boolean caveCornerDip = (maxCornerH - minCornerH) >= 8.0 && groundY < cappedCaveFloor - 2;
			boolean deepBridgedVoid = groundY < floorY - 2 && (maxCornerH >= cappedCaveFloor - 3 || waterLevel - groundY > 20);
			boolean caveEdgeBreach = caveBreach && (maxCornerH >= cappedCaveFloor - 3 || waterLevel - groundY > 20);
			if (caveCornerDip || deepBridgedVoid || caveEdgeBreach) {
				floorY = cappedCaveFloor;
			}
		}

		if (floorY > waterLevel) {
			floorY = waterLevel;
		}
		return floorY;
	}
}
