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
		Registry<Biome> biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);
		Holder.Reference<Biome> frozenOcean = biomeRegistry.getHolderOrThrow(Biomes.FROZEN_OCEAN);
		Holder.Reference<Biome> ocean = biomeRegistry.getHolderOrThrow(Biomes.OCEAN);
		Holder.Reference<Biome> lukewarmOcean = biomeRegistry.getHolderOrThrow(Biomes.LUKEWARM_OCEAN);
		BlockState tarnMarkerState = Outflow.TARN_MARKER.defaultBlockState();

		int cellShift = profile.cellShift;
		int cellMask = profile.cellMask;
		double invCellSize = profile.invCellSize;
		int maxEdgeDrop = profile.cellSize + 2;
		int floorGuardOffset = profile.cellSize + 4;

		Holder<Biome>[] quartBiomes = new Holder[16];
		LakeBedTheme[] quartBedThemes = new LakeBedTheme[16];
		long[] writtenBiomeQuarts = new long[sections.length];

		boolean placedAny = false;

		for (int lakeIdx = 0; lakeIdx < touchingCount; lakeIdx++) {
			LakeBasinData lake = touchingCount == 1 ? singleLake : touchingLakes[lakeIdx];
			BasinGlacierPlan glacierPlan = touchingCount == 1 ? singleGlacier : touchingGlaciers[lakeIdx];

			// Bardzo zimne niecki w reżimie GLACIAL_WALL zastępują jezioro potężnym masywem lodowca, urwiskiem i laguną proglacjalną
			if (glacierPlan != null && glacierPlan.mode == CryoRegime.GLACIAL_WALL) {
				if (BasinGlacierSystem.placeGlacialWallInChunk(
						level, chunk, sections, wsHeightmap,
						minY, level.getMaxBuildHeight(), minSectionY,
						chunkMinX, chunkMinZ, glacierPlan, mutablePos, random
				)) {
					placedAny = true;
				}
				continue;
			}

			int waterLevel = lake.waterLevel;
			int waterLevelQuartY = waterLevel >> 2;
			int lakeCellMinX = lake.cellMinX;
			int lakeCellMinZ = lake.cellMinZ;
			int lakeGridW = lake.gridW;
			int lakeGridH = lake.gridH;
			byte[] inBasin = lake.inBasin;
			short[] cornerHeights = lake.cornerHeights;

			Arrays.fill(quartBiomes, null);
			Arrays.fill(quartBedThemes, null);
			Arrays.fill(writtenBiomeQuarts, 0L);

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
						origBiome = chunk.getNoiseBiome(bx, waterLevelQuartY, bz);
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

					if (inWaterContour) {
						// Nigdy nie wycinamy wzgórz, klifów ani naturalnych wysp wystających ponad lustro wody
						if (groundY >= waterLevel) {
							continue;
						}
						// Ochrona przed jaskiniami i wąwozami z etapu carverów wcinającymi się w linię brzegową (zapobiega wiszącym kurtynom wody)
						if (basinCorners < 4 && groundY < waterLevel - maxEdgeDrop) {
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
								if (clearState.is(Blocks.SNOW) || clearState.is(Blocks.POWDER_SNOW) || !ChunkColumnUtil.isSolidRender(clearState)) {
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, LakeBedPalette.AIR_STATE, false);
								}
							}
						}

						// Podążamy za naturalnym dnem terenu i zabezpieczamy się przed jaskiniami/wąwozami przebijającymi dno
						int minSafeFloor = Math.max(minY + 4, (int) Math.floor(interpH) - floorGuardOffset);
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
						if (floorY > waterLevel) {
							floorY = waterLevel;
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
							chunk.setBlockState(mutablePos, fluidState, false);
						}

						// Nadpisanie biomu jeziornego od dna aż po górną granicę świata
						ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lakeBiome);

						// Naturalna powierzchnia dna dopasowana do biomu
						BlockState bedState = origTop;
						boolean convertedBed = LakeBedPalette.isConvertibleLakeBedSurface(bedState);
						if (convertedBed) {
							bedState = LakeBedPalette.selectLakeBedState(bedTheme, origBiome, wx, wz, floorY, waterDepth);
						}

						if (convertedBed || !isBadlands || !ChunkColumnUtil.isSolidRender(ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, floorY - 1, lz))) {
							mutablePos.set(wx, floorY - 1, wz);
							chunk.setBlockState(mutablePos, bedState, false);
						}

						// Roślinność wodna (lilie i trawa morska) dopasowana do motywu i temperatury biomu
						LakeBedPalette.placeAquaticFlora(chunk, mutablePos, bedTheme, temp, wx, wz, floorY, waterLevel, waterDepth, random);

						// Cienka wodoszczelna podbudowa dna (maks. 3 bloki pod dnem), aby woda nie uciekała do jaskiń bezpośrednio pod spodem
						BlockState floorRock = LakeBedPalette.selectFloorSealRock(bedTheme, floorY);
						int solidCount = 0;
						for (int d = 2; d <= 4; d++) {
							int subY = floorY - d;
							if (subY <= minY) {
								break;
							}
							BlockState subState = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, subY, lz);
							boolean needsFill = !ChunkColumnUtil.isSolidRender(subState)
									|| !subState.getFluidState().isEmpty()
									|| subState.is(Blocks.POWDER_SNOW)
									|| subState.is(BlockTags.LOGS)
									|| subState.is(BlockTags.LEAVES);
							if (needsFill) {
								mutablePos.set(wx, subY, wz);
								chunk.setBlockState(mutablePos, floorRock, false);
								solidCount = 0;
							} else {
								solidCount++;
								if (solidCount >= 2) {
									break;
								}
							}
						}

						// Używamy level.setBlock dla TARN_MARKER, aby ServerLevel poprawnie zarejestrował punkt POI jeziora
						if (wx == lake.startX && wz == lake.startZ) {
							level.setBlock(new BlockPos(wx, floorY - 2, wz), tarnMarkerState, 2);
						}

						placedAny = true;
					} else {
						// Bezpośrednia krawędź obrzeża tuż poza konturem wody: zazwyczaj naturalny suchy ląd >= waterLevel.
						// Łatamy WYŁĄCZNIE drobne 1–2 blokowe obniżenia interpolacji linii brzegowej — nigdy nie budujemy mostu nad jaskinią/klifem!
						if (topWithPowderSnow >= waterLevel || groundY >= waterLevel || groundY < waterLevel - 2) {
							continue;
						}
						mutablePos.set(wx, waterLevel, wz);
						chunk.setBlockState(mutablePos, origTop, false);
						if (waterLevel - 1 > minY && !ChunkColumnUtil.isSolidRender(ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, waterLevel - 1, lz))) {
							mutablePos.set(wx, waterLevel - 1, wz);
							chunk.setBlockState(mutablePos, origSub1, false);
						}
						if (waterLevel - 2 > minY && !ChunkColumnUtil.isSolidRender(ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, waterLevel - 2, lz))) {
							mutablePos.set(wx, waterLevel - 2, wz);
							chunk.setBlockState(mutablePos, origSub2, false);
						}
						if (hadSnow && waterLevel + 1 < level.getMaxBuildHeight()) {
							mutablePos.set(wx, waterLevel + 1, wz);
							chunk.setBlockState(mutablePos, Blocks.SNOW.defaultBlockState(), false);
						}
						placedAny = true;
					}
				}
			}

			// Niecki równin mroźnych ICE_SHOVE_PLAINS zachowują zamarznięte jezioro i spiętrzają wzdłuż brzegów pionowe wały lodowe
			if (glacierPlan != null && glacierPlan.mode == CryoRegime.ICE_SHOVE_PLAINS) {
				if (BasinGlacierSystem.placeIceShoveWallInChunk(
						level, chunk, sections, wsHeightmap,
						minY, level.getMaxBuildHeight(), minSectionY,
						chunkX, chunkZ, chunkMinX, chunkMinZ, glacierPlan, mutablePos
				)) {
					placedAny = true;
				}
			}
		}

		return placedAny;
	}
}
