package com.k8bus.outflow.worldgen.lake;

import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import java.util.Arrays;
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

/**
 * Umieszcza w chunku naturalne niecki jezior (lustro wody/lodu, biomy wodne, dno dopasowane do biomu,
 * florę wodną, uszczelnienie dna, delikatne łatanie krawędzi brzegu, znacznik POI) oraz powiązane
 * z nieckami ściany lodowcowe {@link CryoRegime#GLACIAL_WALL} i wały lodowe {@link CryoRegime#ICE_SHOVE_PLAINS}.
 */
final class LakeChunkPlacer {
	private LakeChunkPlacer() {
	}

	/**
	 * Zapisuje wszystkie niecki jezior (i stowarzyszone plany lodowcowe) dotykające podanego chunka.
	 */
	@SuppressWarnings("unchecked")
	static boolean placeLakesInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int minSectionY,
			int chunkX,
			int chunkZ,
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
		Registry<Biome> biomeRegistry = level.registryAccess().lookupOrThrow(Registries.BIOME);
		Holder.Reference<Biome> frozenOcean = biomeRegistry.getOrThrow(Biomes.FROZEN_OCEAN);
		Holder.Reference<Biome> ocean = biomeRegistry.getOrThrow(Biomes.OCEAN);
		Holder.Reference<Biome> lukewarmOcean = biomeRegistry.getOrThrow(Biomes.LUKEWARM_OCEAN);
		BlockState tarnMarkerState = Outflow.TARN_MARKER.defaultBlockState();

		boolean isVanilla = profile == BasinProfile.VANILLA;
		int cellShift = profile.cellShift;
		int cellMask = profile.cellMask;
		double invCellSize = profile.invCellSize;
		int maxEdgeDrop = profile.cellSize + 2;
		int floorGuardOffset = profile.cellSize + 4;
		int maxNormalDrop = 4;
		int caveBridgeDrop = 3;
		int maxCaveBridgeDepth = 7;

		Holder<Biome>[] quartBiomes = new Holder[16];
		LakeBedTheme[] quartBedThemes = new LakeBedTheme[16];
		long[] writtenBiomeQuarts = new long[sections.length];

		boolean[] colPlacedWater = isVanilla ? new boolean[256] : null;
		short[] colWaterFloorY = isVanilla ? new short[256] : null;
		int[] colGroundYs = isVanilla ? new int[256] : null;
		BlockState[] colSealRocks = isVanilla ? new BlockState[256] : null;
		BlockState[] colShorePatchTops = isVanilla ? new BlockState[256] : null;
		BlockState[] colSurfaceCaps = isVanilla ? new BlockState[256] : null;
		if (isVanilla) {
			Arrays.fill(colGroundYs, Integer.MIN_VALUE);
		}

		boolean placedAny = false;

		for (int lakeIdx = 0; lakeIdx < touchingCount; lakeIdx++) {
			LakeBasinData lake = touchingCount == 1 ? singleLake : touchingLakes[lakeIdx];
			BasinGlacierPlan glacierPlan = touchingCount == 1 ? singleGlacier : touchingGlaciers[lakeIdx];

			// Bardzo zimne niecki w reżimie GLACIAL_WALL zastępują jezioro potężnym masywem lodowca, urwiskiem i laguną proglacjalną
			if (glacierPlan != null && glacierPlan.mode == CryoRegime.GLACIAL_WALL) {
				if (BasinGlacierSystem.placeGlacialWallInChunk(
						level, chunk, sections, wsHeightmap,
						minY, level.getMaxY(), minSectionY,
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

			Arrays.fill(quartBiomes, null);
			Arrays.fill(quartBedThemes, null);
			Arrays.fill(writtenBiomeQuarts, 0L);
			if (isVanilla) {
				Arrays.fill(colPlacedWater, false);
				Arrays.fill(colGroundYs, Integer.MIN_VALUE);
				Arrays.fill(colSealRocks, null);
				Arrays.fill(colShorePatchTops, null);
				Arrays.fill(colSurfaceCaps, null);
			}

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

					// Dwuliniowa waga przynależności do niecki zapobiega przelewaniu się przez wąskie przekątne granie górskie
					double w0 = b00 + (b10 - b00) * fx;
					double w1 = b01 + (b11 - b01) * fx;
					double basinWeight = w0 + (w1 - w0) * fz;

					// Rozstrzygnięcie, czy kolumna leży wewnątrz konturu lustra wody, czy na jego bezpośrednim obrzeżu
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
					Holder<Biome> origBiome = quartBiomes[quartSlot];
					LakeBedTheme bedTheme = quartBedThemes[quartSlot];
					if (origBiome == null) {
						origBiome = chunk.getBiome(lx, waterLevel, lz);
						bedTheme = LakeBedTheme.classify(origBiome, waterLevel);
						quartBiomes[quartSlot] = origBiome;
						quartBedThemes[quartSlot] = bedTheme;
					}
					boolean isBadlands = bedTheme == LakeBedTheme.BADLANDS;
					float baseTemp = origBiome.value().getBaseTemperature();
					// Uwzględnienie wysokościowego spadku temperatury w Minecrafcie powyżej Y=80 ORAZ klimatu zimowego otoczenia niecki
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
					if (isVanilla) {
						colGroundYs[colIdx] = groundY;
						colShorePatchTops[colIdx] = origTop;
						colSurfaceCaps[colIdx] = selectShoreSurfaceCap(bedTheme, temp);
					}

					if (inWaterContour) {
						// Nigdy nie wycinamy wzgórz, klifów ani naturalnych wysp wystających ponad lustro wody
						if (groundY >= waterLevel) {
							continue;
						}
						// Na MEGA (Lithosphere/Tectonic) zachowujemy oryginalny skok krawędzi z 26.3
						if (!isVanilla && basinCorners < 4 && groundY < waterLevel - maxEdgeDrop) {
							continue;
						}

						// Usuwamy jedynie lekkie pokrycie nieterenowe (np. sypki śnieg / warstwy śniegu) ponad lustrem wody wewnątrz niecki
						if (topWS > waterLevel) {
							for (int y = topWS; y > waterLevel; y--) {
								int secIdx = (y >> 4) - minSectionY;
								if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
									y = (y & ~15);
									continue;
								}
								BlockState clearState = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
								if (clearState.isAir() || clearState.is(BlockTags.LOGS) || clearState.is(BlockTags.LEAVES)) {
									continue;
								}
								if (clearState.is(Blocks.SNOW) || clearState.is(Blocks.POWDER_SNOW) || !clearState.isSolidRender()) {
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, LakeBedPalette.AIR_STATE, 2);
								}
							}
						}

						// Na Vanilli przy wyrwach jaskiniowych w dnie mostkujemy otwór blisko gładkiego terenu; MEGA używa czystej formuły 26.3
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

						// Dobór biomu wodnego kolumny w zależności od motywu i lokalnej temperatury
						int waterDepth = waterLevel - floorY + 1;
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

						// Wypełnienie słupa wody wraz z pełnym zamarzaniem (<= 0.0) lub organicznym pasem lodu przy brzegu (0.0..0.15)
						double edgeDepth = Math.max(0.0, waterLevel - interpH);

						for (int y = floorY; y <= waterLevel; y++) {
							BlockState fluidState;
							if (y == waterLevel && temp < 0.15f) {
								if (temp <= 0.0f) {
									// Jezioro poniżej zera (zagajnik, śnieżna tajga, śnieżne równiny, linia śniegu): zamrażamy całą
									// taflę, aby IceFloePhase mogła deterministycznie wyrzeźbić kry i przereble bez losowych plam FROZEN_OCEAN
									fluidState = LakeBedPalette.ICE_STATE;
								} else {
									// Jezioro graniczne na linii śniegu (0.0 .. 0.15): organiczny szelf lodowy przechodzący od brzegu w otwartą wodę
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

						// Nadpisanie biomu jeziornego od dna aż po górną granicę świata
						ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lakeBiome);

						// Naturalna powierzchnia dna dopasowana do biomu
						BlockState bedState = origTop;
						boolean convertedBed = LakeBedPalette.isConvertibleLakeBedSurface(bedState);
						if (convertedBed) {
							bedState = LakeBedPalette.selectLakeBedState(bedTheme, origBiome, wx, wz, floorY, waterDepth);
						}

						if (convertedBed || !isBadlands || !ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, floorY - 1, lz).isSolidRender()) {
							mutablePos.set(wx, floorY - 1, wz);
							chunk.setBlockState(mutablePos, bedState, 2);
						}

						// Roślinność wodna (lilie i trawa morska) dopasowana do motywu i temperatury biomu
						LakeBedPalette.placeAquaticFlora(chunk, mutablePos, bedTheme, temp, wx, wz, floorY, waterLevel, waterDepth, random);

						// Wodoszczelna podbudowa dna (na Vanilli wzmocniona przy mostkowanych pustkach jaskiniowych)
						BlockState floorRock = LakeBedPalette.selectFloorSealRock(bedTheme, floorY);
						boolean bridgedVoid = isVanilla && groundY < floorY - 2;
						int maxSealDepth = bridgedVoid ? 5 : 4;
						int requiredSolid = bridgedVoid ? 3 : 2;
						int solidCount = 0;
						for (int d = 2; d <= maxSealDepth; d++) {
							int subY = floorY - d;
							if (subY <= minY) {
								break;
							}
							BlockState subState = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, subY, lz);
							boolean needsFill = isVanilla
									? !isSubBedSolid(subState)
									: (!subState.isSolidRender()
											|| !subState.getFluidState().isEmpty()
											|| subState.is(Blocks.POWDER_SNOW)
											|| subState.is(BlockTags.LOGS)
											|| subState.is(BlockTags.LEAVES));
							if (needsFill) {
								mutablePos.set(wx, subY, wz);
								chunk.setBlockState(mutablePos, floorRock, 2);
								solidCount = 0;
							} else {
								solidCount++;
								if (solidCount >= requiredSolid) {
									break;
								}
							}
						}

						// Używamy level.setBlock dla TARN_MARKER, aby ServerLevel poprawnie zarejestrował punkt POI jeziora
						if (wx == lake.startX && wz == lake.startZ) {
							level.setBlock(new BlockPos(wx, floorY - 2, wz), tarnMarkerState, 2);
						}

						if (isVanilla) {
							colPlacedWater[colIdx] = true;
							colWaterFloorY[colIdx] = (short) floorY;
							colSealRocks[colIdx] = floorRock;
						}
						placedAny = true;
					} else {
						// Bezpośrednia krawędź obrzeża tuż poza konturem wody: zazwyczaj naturalny suchy ląd >= waterLevel.
						// Łatamy WYŁĄCZNIE drobne 1–2 blokowe obniżenia interpolacji linii brzegowej — nigdy nie budujemy mostu nad jaskinią/klifem!
						if (topWithPowderSnow >= waterLevel || groundY >= waterLevel || groundY < waterLevel - 2) {
							continue;
						}
						mutablePos.set(wx, waterLevel, wz);
						chunk.setBlockState(mutablePos, origTop, 2);
						if (waterLevel - 1 > minY && !ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, waterLevel - 1, lz).isSolidRender()) {
							mutablePos.set(wx, waterLevel - 1, wz);
							chunk.setBlockState(mutablePos, origSub1, 2);
						}
						if (waterLevel - 2 > minY && !ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, waterLevel - 2, lz).isSolidRender()) {
							mutablePos.set(wx, waterLevel - 2, wz);
							chunk.setBlockState(mutablePos, origSub2, 2);
						}
						if (hadSnow && waterLevel + 1 < level.getMaxY()) {
							mutablePos.set(wx, waterLevel + 1, wz);
							chunk.setBlockState(mutablePos, Blocks.SNOW.defaultBlockState(), 2);
						}
						placedAny = true;
					}
				}
			}

			// Przebieg 2 (tylko VANILLA): boczne uszczelnienie ścianek przy wyłomach jaskiniowych na dnie oraz pod wyspami/nawisami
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
						BlockState surfaceCap = colSurfaceCaps[colIdx] != null ? colSurfaceCaps[colIdx] : sealRock;
						int sealBotY = Math.max(minY + 1, floorY - 1);

						if (sealLateralNeighbor(
								level, chunk, sections, minY, minSectionY,
								lake, profile, waterLevel,
								floorGuardOffset, maxNormalDrop, caveBridgeDrop, maxCaveBridgeDepth,
								colPlacedWater, colWaterFloorY, colGroundYs, colShorePatchTops,
								lx + 1, lz, wx + 1, wz, sealBotY, sealRock, surfaceCap, mutablePos
						)) {
							placedAny = true;
						}
						if (sealLateralNeighbor(
								level, chunk, sections, minY, minSectionY,
								lake, profile, waterLevel,
								floorGuardOffset, maxNormalDrop, caveBridgeDrop, maxCaveBridgeDepth,
								colPlacedWater, colWaterFloorY, colGroundYs, colShorePatchTops,
								lx - 1, lz, wx - 1, wz, sealBotY, sealRock, surfaceCap, mutablePos
						)) {
							placedAny = true;
						}
						if (sealLateralNeighbor(
								level, chunk, sections, minY, minSectionY,
								lake, profile, waterLevel,
								floorGuardOffset, maxNormalDrop, caveBridgeDrop, maxCaveBridgeDepth,
								colPlacedWater, colWaterFloorY, colGroundYs, colShorePatchTops,
								lx, lz + 1, wx, wz + 1, sealBotY, sealRock, surfaceCap, mutablePos
						)) {
							placedAny = true;
						}
						if (sealLateralNeighbor(
								level, chunk, sections, minY, minSectionY,
								lake, profile, waterLevel,
								floorGuardOffset, maxNormalDrop, caveBridgeDrop, maxCaveBridgeDepth,
								colPlacedWater, colWaterFloorY, colGroundYs, colShorePatchTops,
								lx, lz - 1, wx, wz - 1, sealBotY, sealRock, surfaceCap, mutablePos
						)) {
							placedAny = true;
						}
					}
				}
			}

			// Niecki równin mroźnych ICE_SHOVE_PLAINS zachowują zamarznięte jezioro i spiętrzają wzdłuż brzegów pionowe wały lodowe
			if (glacierPlan != null && glacierPlan.mode == CryoRegime.ICE_SHOVE_PLAINS) {
				if (BasinGlacierSystem.placeIceShoveWallInChunk(
						level, chunk, sections, wsHeightmap,
						minY, level.getMaxY(), minSectionY,
						chunkX, chunkZ, chunkMinX, chunkMinZ, glacierPlan, mutablePos
				)) {
					placedAny = true;
				}
			}
		}

		return placedAny;
	}

	private static BlockState selectShoreSurfaceCap(LakeBedTheme bedTheme, float temp) {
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

	private static boolean sealLateralNeighbor(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			LakeBasinData lake,
			BasinProfile profile,
			int waterLevel,
			int floorGuardOffset,
			int maxNormalDrop,
			int caveBridgeDrop,
			int maxCaveBridgeDepth,
			boolean[] colPlacedWater,
			short[] colWaterFloorY,
			int[] colGroundYs,
			BlockState[] colShorePatchTops,
			int nlx,
			int nlz,
			int nx,
			int nz,
			int sealBotY,
			BlockState sealRock,
			BlockState surfaceCap,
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
			BlockState shoreTop = colShorePatchTops[nIdx];
			for (int y = sealBotY; y <= sealTopY; y++) {
				BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, nlx, y, nlz);
				if (!isWallWatertight(st) && !st.is(Blocks.WATER) && !st.is(Blocks.ICE)) {
					BlockState fillState = sealRock;
					if (!nHasWater && y == waterLevel) {
						if (nGroundY >= waterLevel - 2 && shoreTop != null && LakeBedPalette.isSolidTerrainBlock(shoreTop)) {
							fillState = shoreTop;
						} else {
							fillState = surfaceCap;
						}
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
		int nGroundY = nTopWS;
		BlockState nOrigTop = null;
		while (nGroundY > minY) {
			int secIdx = (nGroundY >> 4) - nMinSectionY;
			if (secIdx >= 0 && secIdx < nSections.length && nSections[secIdx].hasOnlyAir()) {
				nGroundY = (nGroundY & ~15) - 1;
				continue;
			}
			BlockState st = ChunkColumnUtil.getBlockFast(nSections, nMinSectionY, clx, nGroundY, clz);
			if (LakeBedPalette.isSolidTerrainBlock(st)) {
				nOrigTop = st;
				break;
			}
			nGroundY--;
		}

		boolean nHasWater = false;
		int nFloorY = waterLevel;
		int gx = (nx >> profile.cellShift) - lake.cellMinX;
		int gz = (nz >> profile.cellShift) - lake.cellMinZ;
		if (gx >= 0 && gx + 1 < lake.gridW && gz >= 0 && gz + 1 < lake.gridH) {
			int idx00 = gz * lake.gridW + gx;
			int idx01 = idx00 + lake.gridW;
			byte b00 = lake.inBasin[idx00];
			byte b10 = lake.inBasin[idx00 + 1];
			byte b01 = lake.inBasin[idx01];
			byte b11 = lake.inBasin[idx01 + 1];
			int basinCorners = b00 + b10 + b01 + b11;
			if (basinCorners > 0) {
				double fx = (nx & profile.cellMask) * profile.invCellSize;
				double fz = (nz & profile.cellMask) * profile.invCellSize;
				double w0 = b00 + (b10 - b00) * fx;
				double w1 = b01 + (b11 - b01) * fx;
				double basinWeight = w0 + (w1 - w0) * fz;
				double h00 = lake.cornerHeights[idx00];
				double h10 = lake.cornerHeights[idx00 + 1];
				double h01 = lake.cornerHeights[idx01];
				double h11 = lake.cornerHeights[idx01 + 1];
				double interpH = (h00 + (h10 - h00) * fx) + ((h01 + (h11 - h01) * fx) - (h00 + (h10 - h00) * fx)) * fz;
				double maxCornerH = Math.max(Math.max(h00, h10), Math.max(h01, h11));
				double minCornerH = Math.min(Math.min(h00, h10), Math.min(h01, h11));
				boolean inWaterContour = basinCorners == 4 || (basinWeight >= 0.35 && interpH <= waterLevel + 0.5);
				if (inWaterContour && nGroundY < waterLevel) {
					nHasWater = true;
					boolean nBadlands = LakeBedTheme.classify(nChunk.getBiome(clx, waterLevel, clz), waterLevel) == LakeBedTheme.BADLANDS;
					nFloorY = computeColumnFloorY(
							minY, waterLevel, nGroundY, interpH, maxCornerH, minCornerH, basinCorners, nBadlands,
							maxNormalDrop, caveBridgeDrop, floorGuardOffset, maxCaveBridgeDepth
					);
				}
			}
		}

		int sealTopY = nHasWater ? Math.min(waterLevel, nFloorY - 1) : waterLevel;
		if (sealBotY > sealTopY) {
			return false;
		}
		for (int y = sealBotY; y <= sealTopY; y++) {
			BlockState st = ChunkColumnUtil.getBlockFast(nSections, nMinSectionY, clx, y, clz);
			if (!isWallWatertight(st) && !st.is(Blocks.WATER) && !st.is(Blocks.ICE)) {
				BlockState fillState = sealRock;
				if (!nHasWater && y == waterLevel) {
					fillState = (nGroundY >= waterLevel - 2 && nOrigTop != null && LakeBedPalette.isSolidTerrainBlock(nOrigTop))
							? nOrigTop
							: surfaceCap;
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
