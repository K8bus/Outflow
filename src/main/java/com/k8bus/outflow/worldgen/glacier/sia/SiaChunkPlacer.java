package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.config.MegaPresetDetector;
import com.k8bus.outflow.worldgen.glacier.hydrology.GlacialHydrologySystem;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.BlockTags;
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
 * Umieszcza rozwiązane pole lodowca SIA, jeziora zaporowe, moreny czołowe, strefę proglacjalną
 * oraz trójwymiarową hydrologię glacjalną w pojedynczym chunku 16×16.
 */
final class SiaChunkPlacer {
	private SiaChunkPlacer() {
	}

	static boolean placeInChunk(
			SiaGlacierField field,
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkX,
			int chunkZ,
			BlockPos.MutableBlockPos mutablePos
	) {
		if (field.empty) return false;
		int chunkMinX = chunkX << 4;
		int chunkMinZ = chunkZ << 4;
		if (chunkMinX + 15 < field.minBlockX || chunkMinX > field.maxBlockX
				|| chunkMinZ + 15 < field.minBlockZ || chunkMinZ > field.maxBlockZ) {
			return false;
		}

		// Szybkie sprawdzenie, czy którykolwiek wierzchołek SIA pokrywający ten chunk ma lód lub strefę proglacjalną
		int gx0 = Math.max(0, (chunkMinX - field.minBlockX) >> SiaGlacierConfig.CELL_SHIFT);
		int gx1 = Math.min(field.storeSide - 1, ((chunkMinX + 15 - field.minBlockX) >> SiaGlacierConfig.CELL_SHIFT) + 1);
		int gz0 = Math.max(0, (chunkMinZ - field.minBlockZ) >> SiaGlacierConfig.CELL_SHIFT);
		int gz1 = Math.min(field.storeSide - 1, ((chunkMinZ + 15 - field.minBlockZ) >> SiaGlacierConfig.CELL_SHIFT) + 1);
		boolean chunkHasAny = false;
		scan:
		for (int sz = gz0; sz <= gz1; sz++) {
			int row = sz * field.storeSide;
			for (int sx = gx0; sx <= gx1; sx++) {
				int oIdx = row + sx;
				if (field.iceH[oIdx] > 0.0f || field.proglacialDist[oIdx] < SiaGlacierConfig.UNSET_PROGLACIAL
						|| field.snoutMoraine[oIdx] > 0
						|| (field.impoundedWaterY != null && field.impoundedWaterY[oIdx] != SiaGlacierConfig.UNSET_LAKE)) {
					chunkHasAny = true;
					break scan;
				}
			}
		}
		if (!chunkHasAny) {
			boolean chunkHasHydro = false;
			if (!field.hydrology.isEmpty()) {
				for (int hi = 0; hi < field.hydrology.conduits.length; hi++) {
					if (field.hydrology.conduits[hi].intersectsChunk(chunkMinX, chunkMinZ)) {
						chunkHasHydro = true;
						break;
					}
				}
			}
			if (!chunkHasHydro) {
				return false;
			}
		}

		// Zbierz obwiednie chronionych elementów struktur powierzchniowych w promieniu +/- 16 bloków od chunka
		List<BoundingBox> structureBoxes = SiaStructureProtection.collectNearbyStructureBoxes(
				level, chunkX, chunkZ, chunkMinX, chunkMinZ
		);

		Registry<Biome> biomeRegistry = level.registryAccess().lookupOrThrow(Registries.BIOME);
		Holder.Reference<Biome> glacierBiome = biomeRegistry.getOrThrow(Biomes.FROZEN_PEAKS);
		Holder.Reference<Biome> lagoonBiome = biomeRegistry.getOrThrow(Biomes.COLD_OCEAN);
		long[] writtenBiomeQuarts = new long[sections.length];

		long worldSeed = field.worldSeed;
		boolean isVanilla = !MegaPresetDetector.resolve(level.registryAccess(), worldSeed).mega();

		boolean[] colPlacedWater = isVanilla ? new boolean[256] : null;
		short[] colWaterFloorY = isVanilla ? new short[256] : null;
		short[] colWaterTopY = isVanilla ? new short[256] : null;
		int[] colGroundYs = isVanilla ? new int[256] : null;
		BlockState[] colSealRocks = isVanilla ? new BlockState[256] : null;
		BlockState[] colShoreTops = isVanilla ? new BlockState[256] : null;
		if (isVanilla) {
			Arrays.fill(colGroundYs, Integer.MIN_VALUE);
		}

		SiaColumnSample sample = new SiaColumnSample();
		boolean placedAny = false;

		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			int bx = lx >> 2;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				SiaColumnEvaluator.evaluateColumn(field, wx, wz, sample);
				if (!sample.hasIce && !sample.isImpoundedLake && !sample.isProglacialZone
						&& !sample.isTerminalMoraine && !sample.isOutwashGravel) {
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

				// Zastosuj płynne wygaszanie grubości lodu wokół wiosek i struktur powierzchniowych (2..16 bloków)
				float structMask = 1.0f;
				if (structureBoxes != null && !structureBoxes.isEmpty()) {
					float localThick = sample.hasIce ? sample.renderThickness : 4.0f;
					structMask = SiaStructureProtection.computeStructureMask(
							structureBoxes, wx, wz, Math.min(groundY, (int) sample.bedInterp), localThick
					);
					if (structMask < 0.05f) {
						continue;
					}
				}

				if (sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf) {
					float hRender = sample.renderThickness * structMask;
					if (hRender < 0.14f) {
						continue;
					}

					// Tylko na zewnętrznej, wygaszanej krawędzi lądowego czoła (< 1,8 bloku) płynnie dopasuj się do groundY;
					// wewnątrz trzonu lodowca trzymaj się gładkiej powierzchni SIA S, aby nierówności gruntu nie przebijały.
					float topYFloat;
					if (sample.isSnoutEdge && !sample.isSheerCliff && !sample.isOverLake
							&& sample.lakeWaterY == SiaGlacierConfig.UNSET_LAKE && hRender < 1.8f) {
						float blend = (float) WorldgenMath.smoothstep(0.0, 1.8, hRender);
						float baseY = groundY + (sample.bedInterp - groundY) * blend;
						topYFloat = baseY + hRender;
					} else if (structMask < 0.999f) {
						// Łagodne obniżanie krawędzi lodowca ku groundY w sąsiedztwie struktur i wiosek
						float baseY = sample.isOverLake
								? SiaGridHelpers.hydBedAt(sample.bedInterp, (short) sample.lakeWaterY)
								: (groundY + (sample.bedInterp - groundY) * structMask);
						topYFloat = baseY + hRender;
					} else {
						topYFloat = sample.topYFloat;
					}

					boolean suppressSnow = (sample.isThrustCliff && !sample.hasSnowSurface) || sample.isCrevasse || sample.isMoraineStreak
							|| sample.isMeltChannel || sample.isIcefall;
					boolean hasSnowLayer = !suppressSnow && sample.hasSnowLayer;
					int topY;
					int snowLayers;
					if (hasSnowLayer) {
						int totalEighths = Math.round(topYFloat * 8.0f);
						topY = Math.min(maxY - 3, Math.floorDiv(totalEighths, 8));
						snowLayers = totalEighths - Math.floorDiv(totalEighths, 8) * 8;
					} else {
						topY = Math.min(maxY - 3, (int) Math.floor(topYFloat));
						snowLayers = 0;
					}

					// Naturalne iglice skalne (nunataki) wystające ponad powierzchnię lodowca wynurzają się z dokładnością do 1 bloku
					if (topY < groundY || (topY == groundY && snowLayers <= 0)) {
						if (!sample.isOverLake && hRender >= 0.35f && groundY - topY <= 4) {
							// Usuń odsłoniętą ziemię na brzegach nunataków i cienkich krawędziach, by z lodu nie wyrastały pojedyncze drzewa
							for (int dy = Math.max(minY + 1, groundY - 1); dy <= groundY; dy++) {
								BlockState gs = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, dy, lz);
								if (SiaBlockPalette.isSoilOrGrass(gs)) {
									mutablePos.set(wx, dy, wz);
									BlockState seal = topY == groundY
											? (hasSnowLayer ? SiaBlockPalette.SNOW_BLOCK_STATE : SiaBlockPalette.PACKED_ICE_STATE)
											: SiaBlockPalette.STONE_STATE;
									chunk.setBlockState(mutablePos, seal, 2);
									placedAny = true;
								}
							}
							// Przemaluj również cienkie pagórki śniegu (np. w biomie GROVE) na FROZEN_PEAKS, by pojedyncze świerki nie wyrastały z lodowca
							ChunkColumnUtil.setBiomeColumnUpwardsFast(
									sections, minSectionY, writtenBiomeQuarts, bx, Math.max(minY + 1, topY - 8), bz, glacierBiome
							);
							placedAny = true;
						}
						continue;
					}

					int waterLevel = sample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE ? sample.lakeWaterY : Integer.MIN_VALUE;
					boolean overWaterBasin = sample.isOverLake && waterLevel != Integer.MIN_VALUE && groundY < waterLevel;
					boolean nearLakeShore = waterLevel != Integer.MIN_VALUE
							&& (sample.isSheerCliff || sample.isOverLake || Math.abs(groundY - waterLevel) <= 2);
					int safeBedFloorY = groundY + 1;
					int bottomY;
					if (isVanilla) {
						safeBedFloorY = waterLevel != Integer.MIN_VALUE
								? computeSafeCaveFloorY(minY, waterLevel, groundY, sample.bedInterp)
								: groundY + 1;
						bottomY = computeGlacierIceBottomY(
								minY, waterLevel, groundY, sample, overWaterBasin, nearLakeShore, safeBedFloorY
						);
					} else if (overWaterBasin) {
						// Głęboki, łagodnie nachylony podwodny kil lodowca schodzący płynnie w stronę dna jeziora
						int seabedY = Math.max(minY + 3, Math.min(groundY + 1, waterLevel - 2));
						bottomY = sample.iceBottomY > seabedY
								? Math.min(waterLevel - 2, sample.iceBottomY)
								: seabedY;
					} else if (nearLakeShore && groundY <= waterLevel + 3) {
						// Całkowicie zakryj brzegową trawę i ziemię pod nadjeziornymi klifami lodowca (bez zielonego paska)
						bottomY = Math.max(minY + 3, Math.min(groundY - 1, waterLevel - 2));
					} else {
						// Suchy ląd: osadź solidnie na groundY, ograniczając wnikanie w głębokie wloty jaskiń
						int caveFloorLimit = (int) Math.floor(sample.bedInterp) - 12;
						bottomY = Math.max(minY + 3, Math.max(groundY + 1, caveFloorLimit));
						if (sample.isSheerCliff) {
							bottomY = Math.max(minY + 3, bottomY - 1);
						}
					}

					// Cienkie wygaszanie krawędzi czoła wyłącznie warstwami śniegu (topY == groundY z 1..7 warstwami)
					if (topY == groundY) {
						if (!overWaterBasin && snowLayers > 0 && topY + 1 < maxY) {
							if (topWS > topY) {
								ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, topY, mutablePos);
							}
							// Zastąp ziemię/trawę pod cienką krawędzią lodowca, by drzewa z grove/tajgi nie rosły na szyi lodowca
							BlockState baseGround = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, topY, lz);
							mutablePos.set(wx, topY, wz);
							if (baseGround.is(BlockTags.DIRT) || baseGround.is(Blocks.PACKED_ICE)
									|| baseGround.is(Blocks.ICE) || baseGround.is(Blocks.POWDER_SNOW)
									|| (baseGround.isSolidRender() && !ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, baseGround))) {
								chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_BLOCK_STATE, 2);
								baseGround = SiaBlockPalette.SNOW_BLOCK_STATE;
							}
							if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, baseGround)) {
								mutablePos.set(wx, topY + 1, wz);
								chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_LAYERS[snowLayers], 2);
							}
							ChunkColumnUtil.setBiomeColumnUpwardsFast(
									sections, minSectionY, writtenBiomeQuarts, bx, Math.max(minY + 1, topY - 8), bz, glacierBiome
							);
							placedAny = true;
						}
						continue;
					}

					if (topY < bottomY) {
						continue;
					}

					if (topWS > topY) {
						ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, topY, mutablePos);
					}

					int refBase = overWaterBasin ? waterLevel : bottomY;
					int iceCoreTop;
					if (!hasSnowLayer) {
						iceCoreTop = topY;
					} else if (structMask < 0.999f || (sample.isSnoutEdge && !sample.isSheerCliff
							&& !sample.isOverLake && sample.lakeWaterY == SiaGlacierConfig.UNSET_LAKE && hRender < 1.8f)) {
						float snowDepth = Math.max(1.0f, sample.topYFloat - sample.iceCoreTopYFloat);
						float scaledDepth = Math.max(1.0f, snowDepth * Math.min(1.0f, structMask));
						iceCoreTop = Math.min(topY - 1, (int) Math.floor(topYFloat - scaledDepth));
					} else {
						iceCoreTop = Math.min(topY - 1, sample.iceCoreTopY);
					}
					int iceWallSpan = Math.max(1, iceCoreTop - refBase);

					// Górna przewieszka lodowa wysunięta przed próg 2D klifu nad otwartą wodą jeziora
					if (sample.isCliffOverhang) {
						if (overWaterBasin && structMask >= 0.999f) {
							int overhangBotY = Math.max(waterLevel + 3, sample.iceBottomY);
							if (iceCoreTop - overhangBotY >= 2 && topY >= overhangBotY) {
								if (topWS > topY) {
									ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, topY, mutablePos);
								}
								int clearAirTop = Math.min(overhangBotY - 1, topWS);
								for (int y = waterLevel + 1; y <= clearAirTop; y++) {
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, SiaBlockPalette.AIR_STATE, 2);
								}
								BlockState waterSurf = sample.isBrashApron
										? ((((wx * 17 + wz * 31) & 3) == 0)
											? SiaBlockPalette.BLUE_ICE_STATE
											: SiaBlockPalette.PACKED_ICE_STATE)
										: SiaBlockPalette.WATER_STATE;
								mutablePos.set(wx, waterLevel, wz);
								chunk.setBlockState(mutablePos, waterSurf, 2);
								if (isVanilla && waterSurf.is(Blocks.WATER)) {
									colPlacedWater[colIdx] = true;
									colWaterFloorY[colIdx] = (short) waterLevel;
									colWaterTopY[colIdx] = (short) waterLevel;
									colSealRocks[colIdx] = waterLevel < 0 ? ChunkColumnUtil.DEEPSLATE_STATE : SiaBlockPalette.STONE_STATE;
								}
								int overhangSpan = Math.max(1, iceCoreTop - overhangBotY);
								for (int y = overhangBotY; y <= iceCoreTop; y++) {
									BlockState iceBlock = SiaBlockPalette.selectGlacierBlock(
											wx, y, wz, overhangBotY, waterLevel, overhangBotY, groundY, iceCoreTop, overhangSpan, sample, worldSeed
									);
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, iceBlock, 2);
								}
								if (hasSnowLayer) {
									int snowStartY = Math.max(overhangBotY, iceCoreTop + 1);
									for (int y = snowStartY; y <= topY; y++) {
										mutablePos.set(wx, y, wz);
										chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_BLOCK_STATE, 2);
									}
									if (snowLayers > 0 && snowLayers < SiaBlockPalette.SNOW_LAYERS.length && topY + 1 < maxY) {
										mutablePos.set(wx, topY, wz);
										BlockState support = chunk.getBlockState(mutablePos);
										if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, support)) {
											mutablePos.set(wx, topY + 1, wz);
											chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_LAYERS[snowLayers], 2);
										}
									}
								}
								ChunkColumnUtil.setBiomeColumnUpwardsFast(
										sections, minSectionY, writtenBiomeQuarts, bx, Math.max(minY + 1, overhangBotY - 4), bz, glacierBiome
								);
								placedAny = true;
							}
						}
						continue;
					}

					boolean carve3DCliff = structMask >= 0.999f
							&& overWaterBasin
							&& sample.cliffWallFade > 0.001f
							&& sample.cliffFrontSigned >= 0.0f;
					int carvedWaterFloorY = Integer.MAX_VALUE;

					// WARSTWA 1: Rdzeń lodowy (wyłącznie czysty lód: BLUE_ICE / PACKED_ICE / ICE)
					for (int y = bottomY; y <= iceCoreTop; y++) {
						if (!overWaterBasin && y <= groundY) {
							BlockState existing = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
							boolean buryShoreSoil = nearLakeShore && y >= groundY - 2
									&& (existing.is(BlockTags.DIRT) || existing.is(Blocks.GRAVEL)
									|| existing.is(Blocks.SAND) || existing.is(Blocks.CLAY));
							if (ChunkColumnUtil.isSolidGlacierSubstrate(existing) && !buryShoreSoil && !(sample.isSheerCliff && y == groundY)) {
								continue;
							}
						}

						// Rzeźbienie 3D ściany klifu: głębokie łukowe podcięcie termiczne przy wodzie i wklęsłe blizny cielenia
						if (carve3DCliff && (isVanilla ? y >= safeBedFloorY : y > groundY) && y <= iceCoreTop - 2) {
							float shift = SiaCliffProfile3D.evalWallShift(wx, y, wz, waterLevel, iceCoreTop, sample, worldSeed);
							if (sample.cliffFrontSigned + shift < 0.0f) {
								mutablePos.set(wx, y, wz);
								chunk.setBlockState(mutablePos, y <= waterLevel ? SiaBlockPalette.WATER_STATE : SiaBlockPalette.AIR_STATE, 2);
								if (isVanilla && y <= waterLevel && y < carvedWaterFloorY) {
									carvedWaterFloorY = y;
								}
								continue;
							}
						}

						BlockState iceBlock = SiaBlockPalette.selectGlacierBlock(
								wx, y, wz, refBase, waterLevel, bottomY, groundY, iceCoreTop, iceWallSpan, sample, worldSeed
						);
						mutablePos.set(wx, y, wz);
						chunk.setBlockState(mutablePos, iceBlock, 2);
					}
					if (isVanilla && overWaterBasin && groundY < bottomY - 2) {
						BlockState baseRock = bottomY < 0 ? ChunkColumnUtil.DEEPSLATE_STATE : SiaBlockPalette.STONE_STATE;
						sealSubBed(chunk, sections, minSectionY, minY, wx, lx, wz, lz, bottomY - 1, true, baseRock, mutablePos);
					}
					if (isVanilla && carvedWaterFloorY <= waterLevel) {
						colPlacedWater[colIdx] = true;
						colWaterFloorY[colIdx] = (short) carvedWaterFloorY;
						colWaterTopY[colIdx] = (short) waterLevel;
						colSealRocks[colIdx] = carvedWaterFloorY < 0 ? ChunkColumnUtil.DEEPSLATE_STATE : SiaBlockPalette.STONE_STATE;
					}

					// WARSTWA 2: Niezależna pokrywa śnieżna nad rdzeniem lodowym (SNOW_BLOCK + warstwy 1..7)
					if (hasSnowLayer) {
						int snowStartY = Math.max(bottomY, iceCoreTop + 1);
						for (int y = snowStartY; y <= topY; y++) {
							if (!overWaterBasin && y <= groundY) {
								BlockState existing = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
								boolean buryShoreSoil = nearLakeShore && y >= groundY - 2
										&& (existing.is(BlockTags.DIRT) || existing.is(Blocks.GRAVEL)
										|| existing.is(Blocks.SAND) || existing.is(Blocks.CLAY));
								if (ChunkColumnUtil.isSolidGlacierSubstrate(existing) && !buryShoreSoil && !(sample.isSheerCliff && y == groundY)) {
									continue;
								}
							}
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_BLOCK_STATE, 2);
						}
					}

					ChunkColumnUtil.setBiomeColumnUpwardsFast(
							sections, minSectionY, writtenBiomeQuarts, bx, Math.max(minY + 1, bottomY - 8), bz, glacierBiome
					);

					// Podblokowe wygładzanie warstwami śniegu (1..7 warstw) nadające gładką krzywiznę powierzchni lodowca
					if (hasSnowLayer && snowLayers > 0 && snowLayers < SiaBlockPalette.SNOW_LAYERS.length && topY + 1 < maxY) {
						mutablePos.set(wx, topY, wz);
						BlockState support = chunk.getBlockState(mutablePos);
						if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, support)) {
							mutablePos.set(wx, topY + 1, wz);
							chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_LAYERS[snowLayers], 2);
						}
					}
					placedAny = true;
				} else if ((sample.isTerminalMoraine || sample.isOutwashGravel) && !sample.isOverLake) {
					// Lądowa morena czołowa i proglacjalne przedpole sandrowe wokół czoła lodowca
					if (groundY <= minY + 4 || groundY >= maxY - 5) {
						continue;
					}
					BlockState groundState = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY, lz);
					if (groundState.is(Blocks.WATER) || groundState.is(Blocks.ICE)
							|| groundState.is(Blocks.PACKED_ICE) || groundState.is(Blocks.BLUE_ICE)) {
						continue;
					}
					long mh = WorldgenMath.mix64(worldSeed ^ (wx * 73856093L) ^ (wz * 19349663L));
					if (sample.isTerminalMoraine) {
						int ridgeH = Math.max(1, Math.round(sample.terminalMoraineHeight * structMask));
						int mTop = Math.min(maxY - 3, groundY + ridgeH);
						if (topWS > mTop) {
							ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, mTop, mutablePos);
						}
						for (int y = groundY; y <= mTop; y++) {
							long bh = WorldgenMath.mix64(mh ^ (y * 83492791L));
							BlockState morBlock = SiaBlockPalette.selectMoraineRock(bh, y == mTop);
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, morBlock, 2);
						}
						placedAny = true;
					} else if (structMask > 0.55f) {
						// Wilgotne przedpole sandrowe (żwir/gruba ziemia/glina) tuż przy krawędzi czoła
						if (topWS > groundY) {
							ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, groundY, mutablePos);
						}
						int r4 = (int) (mh & 3L);
						BlockState outwash = r4 == 0 ? SiaBlockPalette.COARSE_DIRT_STATE
								: (r4 == 1 ? SiaBlockPalette.CLAY_STATE : SiaBlockPalette.GRAVEL_STATE);
						mutablePos.set(wx, groundY, wz);
						chunk.setBlockState(mutablePos, outwash, 2);
						placedAny = true;
					}
				} else {
					// Wypełnienie wody spiętrzonej / podniesionej przez zaporę lodowcową (na Vanilli z mostkowaniem wyrw jaskiniowych)
					if (sample.isImpoundedLake && sample.impoundedWaterY != SiaGlacierConfig.UNSET_LAKE && structMask >= 0.50f) {
						int impWaterY = sample.impoundedWaterY;
						if (isVanilla) {
							if (groundY < impWaterY && (groundY > minY + 3 || sample.bedInterp > minY + 8)) {
								int clearTop = Math.min(maxY - 2, Math.max(topWS, impWaterY + 16));
								ChunkColumnUtil.clearImpoundedWaterCover(chunk, sections, minSectionY, wx, lx, wz, lz, clearTop, impWaterY, mutablePos);
								int floorY = computeSafeCaveFloorY(minY, impWaterY, groundY, sample.bedInterp);
								for (int y = floorY; y <= impWaterY; y++) {
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, SiaBlockPalette.WATER_STATE, 2);
								}
								boolean bridgedVoid = groundY < floorY - 2;
								BlockState bedState = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, floorY - 1, lz);
								if (bridgedVoid || !isSubBedSolid(bedState)
										|| bedState.is(BlockTags.DIRT) || bedState.is(Blocks.GRASS_BLOCK)
										|| bedState.is(Blocks.PODZOL) || bedState.is(Blocks.MYCELIUM)
										|| bedState.is(Blocks.SNOW_BLOCK)) {
									long bh = WorldgenMath.mix64(worldSeed ^ (wx * 73856093L) ^ (wz * 19349663L));
									int r4 = (int) (bh & 3L);
									BlockState bedMat = r4 == 0 ? SiaBlockPalette.CLAY_STATE
											: (r4 == 1 ? SiaBlockPalette.ANDESITE_STATE : SiaBlockPalette.GRAVEL_STATE);
									mutablePos.set(wx, floorY - 1, wz);
									chunk.setBlockState(mutablePos, bedMat, 2);
								}
								BlockState sealRock = floorY < 0 ? ChunkColumnUtil.DEEPSLATE_STATE : SiaBlockPalette.STONE_STATE;
								sealSubBed(chunk, sections, minSectionY, minY, wx, lx, wz, lz, floorY - 2, bridgedVoid, sealRock, mutablePos);
								ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lagoonBiome);
								colPlacedWater[colIdx] = true;
								colWaterFloorY[colIdx] = (short) floorY;
								colWaterTopY[colIdx] = (short) impWaterY;
								colSealRocks[colIdx] = sealRock;
								placedAny = true;
							}
						} else if (groundY > minY + 3 && groundY < impWaterY) {
							int clearTop = Math.min(maxY - 2, Math.max(topWS, impWaterY + 16));
							ChunkColumnUtil.clearImpoundedWaterCover(chunk, sections, minSectionY, wx, lx, wz, lz, clearTop, impWaterY, mutablePos);
							int floorY = Math.max(minY + 4, groundY + 1);
							for (int y = floorY; y <= impWaterY; y++) {
								mutablePos.set(wx, y, wz);
								chunk.setBlockState(mutablePos, SiaBlockPalette.WATER_STATE, 2);
							}
							BlockState bedState = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY, lz);
							if (bedState.is(BlockTags.DIRT) || bedState.is(Blocks.GRASS_BLOCK)
									|| bedState.is(Blocks.PODZOL) || bedState.is(Blocks.MYCELIUM)
									|| bedState.is(Blocks.SNOW_BLOCK)) {
								long bh = WorldgenMath.mix64(worldSeed ^ (wx * 73856093L) ^ (wz * 19349663L));
								int r4 = (int) (bh & 3L);
								BlockState bedMat = r4 == 0 ? SiaBlockPalette.CLAY_STATE
										: (r4 == 1 ? SiaBlockPalette.ANDESITE_STATE : SiaBlockPalette.GRAVEL_STATE);
								mutablePos.set(wx, groundY, wz);
								chunk.setBlockState(mutablePos, bedMat, 2);
							}
							int solidBelow = 0;
							for (int d = 1; d <= 3; d++) {
								int subY = groundY - d;
								if (subY <= minY + 1) break;
								BlockState sub = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, subY, lz);
								if (!sub.isSolidRender() || !sub.getFluidState().isEmpty()
										|| sub.is(Blocks.POWDER_SNOW) || sub.is(BlockTags.LOGS) || sub.is(BlockTags.LEAVES)) {
									mutablePos.set(wx, subY, wz);
									chunk.setBlockState(mutablePos, SiaBlockPalette.STONE_STATE, 2);
									solidBelow = 0;
								} else if (++solidBelow >= 2) {
									break;
								}
							}
							ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lagoonBiome);
							placedAny = true;
						}
					}
					if (sample.isProglacialZone && sample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE) {
						int waterLevel = sample.lakeWaterY;
						if (groundY >= waterLevel) {
							continue;
						}
						// Rzeźb detale proglacjalne tylko tam, gdzie AlpineTarnFeature faktycznie umieścił wodę lub lód
						BlockState atWater = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, waterLevel, lz);
						if (!atWater.is(Blocks.WATER) && !atWater.is(Blocks.ICE) && !atWater.is(Blocks.PACKED_ICE)) {
							continue;
						}

						int floorY = Math.max(minY + 4, Math.min(waterLevel, groundY + 1));
						if (sample.isIceberg || sample.isGrowler) {
							int bTop = Math.min(maxY - 3, sample.iceTopY);
							int bBot = Math.max(floorY, sample.iceBottomY);
							if (bTop < waterLevel || bTop < bBot) {
								continue;
							}
							int clearFloor = Math.max(waterLevel, bTop);
							if (topWS > clearFloor) {
								ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, clearFloor, mutablePos);
							}
							double snowDrift = 0.50
									+ 0.30 * WorldgenMath.fastSin(wx * 0.085 + wz * 0.062 + ((worldSeed >>> 5) & 255))
									+ 0.20 * WorldgenMath.fastCos(wx * 0.064 - wz * 0.095 + ((worldSeed >>> 13) & 255));
							for (int y = bBot; y <= bTop; y++) {
								long bh = WorldgenMath.mix64(worldSeed ^ (wx * 73856093L) ^ (wz * 19349663L) ^ (y * 83492791L));
								int r4 = (int) (bh & 3L);
								BlockState state;
								if (sample.isGrowler) {
									if (y < waterLevel) {
										state = (bh & 1L) == 0L ? SiaBlockPalette.BLUE_ICE_STATE : SiaBlockPalette.PACKED_ICE_STATE;
									} else if (y == waterLevel) {
										state = r4 == 0 ? SiaBlockPalette.BLUE_ICE_STATE
												: (r4 == 1 ? SiaBlockPalette.ICE_STATE : SiaBlockPalette.PACKED_ICE_STATE);
									} else {
										state = r4 == 0 ? SiaBlockPalette.BLUE_ICE_STATE : SiaBlockPalette.PACKED_ICE_STATE;
									}
								} else {
									if (y < waterLevel) {
										state = SiaBlockPalette.BLUE_ICE_STATE;
									} else if (y == waterLevel) {
										state = r4 == 0 ? SiaBlockPalette.BLUE_ICE_STATE : SiaBlockPalette.PACKED_ICE_STATE;
									} else if (y == bTop && bTop >= waterLevel + 3 && snowDrift > 0.60) {
										state = SiaBlockPalette.SNOW_BLOCK_STATE;
									} else {
										state = (y <= waterLevel + 1 && r4 == 0) ? SiaBlockPalette.BLUE_ICE_STATE : SiaBlockPalette.PACKED_ICE_STATE;
									}
								}
								mutablePos.set(wx, y, wz);
								chunk.setBlockState(mutablePos, state, 2);
							}
							if (bTop >= waterLevel + 2 && snowDrift > 0.62 && bTop + 1 < maxY && !sample.isGrowler) {
								mutablePos.set(wx, bTop, wz);
								BlockState support = chunk.getBlockState(mutablePos);
								if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, support)) {
									int layers = snowDrift > 0.84 ? 3 : (snowDrift > 0.72 ? 2 : 1);
									mutablePos.set(wx, bTop + 1, wz);
									chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_LAYERS[layers], 2);
								}
							}
							ChunkColumnUtil.setBiomeColumnUpwardsFast(
									sections, minSectionY, writtenBiomeQuarts, bx, Math.min(floorY, bBot), bz, lagoonBiome
							);
							placedAny = true;
						} else if (sample.proglacialDist <= 6.2f) {
							// Wyraźna ciemna fosa wody roztopowej i biała kasza lodowa bezpośrednio u stóp klifu cielenia
							if (topWS > waterLevel) {
								ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, waterLevel, mutablePos);
							}
							BlockState surf = sample.isBrashApron
									? (((wx * 17 + wz * 31) & 3) == 0 ? SiaBlockPalette.BLUE_ICE_STATE : SiaBlockPalette.PACKED_ICE_STATE)
									: SiaBlockPalette.WATER_STATE;
							mutablePos.set(wx, waterLevel, wz);
							chunk.setBlockState(mutablePos, surf, 2);
							ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lagoonBiome);
							placedAny = true;
						} else if (sample.seedFloeIce && groundY <= waterLevel - 2 && atWater.is(Blocks.WATER)) {
							// Zasiej ICE_STATE na otwartej wodzie jeziora, aby faza IceFloePhase (TOP_LAYER_MODIFICATION)
							// wyrzeźbiła pełne, zaśnieżone wielokątne kry z lodowymi brzegami i podwodnymi kilami.
							if (topWS > waterLevel) {
								ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, waterLevel, mutablePos);
							}
							mutablePos.set(wx, waterLevel, wz);
							chunk.setBlockState(mutablePos, SiaBlockPalette.ICE_STATE, 2);
							ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lagoonBiome);
							placedAny = true;
						}
					}
				}
			}
		}

		// Przebieg 2 (tylko VANILLA): boczne uszczelnienie ścianek przy jeziorach zaporowych oraz podciętych zatokach klifu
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
					int waterTopY = colWaterTopY[colIdx];
					BlockState sealRock = colSealRocks[colIdx];
					int sealBotY = Math.max(minY + 1, floorY - 1);

					if (sealLateralNeighbor(
							field, level, chunk, sections, wsHeightmap, minY, maxY, minSectionY,
							structureBoxes, sample,
							colPlacedWater, colWaterFloorY, colGroundYs, colShoreTops,
							lx + 1, lz, wx + 1, wz, sealBotY, waterTopY, sealRock, mutablePos
					)) {
						placedAny = true;
					}
					if (sealLateralNeighbor(
							field, level, chunk, sections, wsHeightmap, minY, maxY, minSectionY,
							structureBoxes, sample,
							colPlacedWater, colWaterFloorY, colGroundYs, colShoreTops,
							lx - 1, lz, wx - 1, wz, sealBotY, waterTopY, sealRock, mutablePos
					)) {
						placedAny = true;
					}
					if (sealLateralNeighbor(
							field, level, chunk, sections, wsHeightmap, minY, maxY, minSectionY,
							structureBoxes, sample,
							colPlacedWater, colWaterFloorY, colGroundYs, colShoreTops,
							lx, lz + 1, wx, wz + 1, sealBotY, waterTopY, sealRock, mutablePos
					)) {
						placedAny = true;
					}
					if (sealLateralNeighbor(
							field, level, chunk, sections, wsHeightmap, minY, maxY, minSectionY,
							structureBoxes, sample,
							colPlacedWater, colWaterFloorY, colGroundYs, colShoreTops,
							lx, lz - 1, wx, wz - 1, sealBotY, waterTopY, sealRock, mutablePos
					)) {
						placedAny = true;
					}
				}
			}
		}

		// Wolumetryczne rzeźbienie 3D rzek glacjalnych (supraglacjalnych, englacjalnych z moulinami,
		// podglacjalnych kanałów Shreve'a z bramami lodowcowymi i strumieni proglacjalnych)
		if (RegionProfile.ENABLE_RIVERS && !field.hydrology.isEmpty()) {
			if (GlacialHydrologySystem.placeInChunk(
					field.hydrology, chunk, sections, wsHeightmap,
					minY, maxY, minSectionY,
					chunkMinX, chunkMinZ, structureBoxes, mutablePos
			)) {
				placedAny = true;
			}
		}

		return placedAny;
	}

	private static int computeSafeCaveFloorY(int minY, int waterLevel, int groundY, float bedInterp) {
		int interpSurfaceY = (int) Math.floor(bedInterp);
		boolean caveBreach = groundY + 1 < interpSurfaceY - 6;
		int minSafeFloor;
		if (caveBreach) {
			minSafeFloor = Math.max(minY + 4, Math.min(waterLevel - 1, interpSurfaceY - 4));
		} else {
			minSafeFloor = Math.max(minY + 4, interpSurfaceY - 12);
		}
		int floorY = Math.max(groundY + 1, minSafeFloor);
		int cappedCaveFloor = Math.max(minY + 4, waterLevel - 8);
		if (floorY < cappedCaveFloor && (groundY < floorY - 2 || caveBreach || bedInterp < waterLevel - 10)) {
			floorY = cappedCaveFloor;
		}
		return Math.min(floorY, waterLevel);
	}

	private static int computeGlacierIceBottomY(
			int minY,
			int waterLevel,
			int groundY,
			SiaColumnSample sample,
			boolean overWaterBasin,
			boolean nearLakeShore,
			int safeBedFloorY
	) {
		if (overWaterBasin) {
			// Głęboki, łagodnie nachylony podwodny kil lodowca schodzący płynnie w stronę dna jeziora (z mostkowaniem jaskiń)
			int seabedY = Math.max(minY + 3, Math.min(safeBedFloorY, waterLevel - 2));
			return sample.iceBottomY > seabedY
					? Math.min(waterLevel - 2, sample.iceBottomY)
					: seabedY;
		}
		int caveFloorLimit = (int) Math.floor(sample.bedInterp) - 12;
		if (nearLakeShore && groundY <= waterLevel + 3) {
			// Całkowicie zakryj brzegową trawę i ziemię pod nadjeziornymi klifami lodowca (bez zielonego paska)
			return Math.max(minY + 3, Math.max(Math.min(groundY - 1, waterLevel - 2), caveFloorLimit));
		}
		// Suchy ląd: osadź solidnie na groundY, ograniczając wnikanie w głębokie wloty jaskiń
		int bottomY = Math.max(minY + 3, Math.max(groundY + 1, caveFloorLimit));
		if (sample.isSheerCliff) {
			bottomY = Math.max(minY + 3, bottomY - 1);
		}
		return bottomY;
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

	private static void sealSubBed(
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
		int solidBelow = 0;
		for (int d = 0; d <= maxOffset; d++) {
			int subY = startY - d;
			if (subY <= minY + 1) break;
			BlockState sub = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, subY, lz);
			if (!isSubBedSolid(sub)) {
				mutablePos.set(wx, subY, wz);
				chunk.setBlockState(mutablePos, rock, 2);
				solidBelow = 0;
			} else if (++solidBelow >= requiredSolid) {
				break;
			}
		}
	}

	private static boolean sealLateralNeighbor(
			SiaGlacierField field,
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			List<BoundingBox> structureBoxes,
			SiaColumnSample sampleScratch,
			boolean[] colPlacedWater,
			short[] colWaterFloorY,
			int[] colGroundYs,
			BlockState[] colShoreTops,
			int nlx,
			int nlz,
			int nx,
			int nz,
			int sealBotY,
			int waterTopY,
			BlockState sealRock,
			BlockPos.MutableBlockPos mutablePos
	) {
		boolean placed = false;

		if (nlx >= 0 && nlx < 16 && nlz >= 0 && nlz < 16) {
			int nIdx = (nlx << 4) | nlz;
			boolean nHasWater = colPlacedWater[nIdx];
			int sealTopY = nHasWater ? Math.min(waterTopY, colWaterFloorY[nIdx] - 1) : waterTopY;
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
					if (!nHasWater && y == waterTopY) {
						fillState = (nGroundY >= waterTopY - 2 && shoreTop != null && ChunkColumnUtil.isSolidGlacierSubstrate(shoreTop))
								? shoreTop
								: SiaBlockPalette.SNOW_BLOCK_STATE;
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
		int sealTopY = waterTopY;
		if (nx >= field.minBlockX && nx <= field.maxBlockX && nz >= field.minBlockZ && nz <= field.maxBlockZ) {
			SiaColumnEvaluator.evaluateColumn(field, nx, nz, sampleScratch);
			float nStructMask = 1.0f;
			if (structureBoxes != null && !structureBoxes.isEmpty()) {
				float localThick = sampleScratch.hasIce ? sampleScratch.renderThickness : 4.0f;
				nStructMask = SiaStructureProtection.computeStructureMask(
						structureBoxes, nx, nz, Math.min(nGroundY, (int) sampleScratch.bedInterp), localThick
				);
			}
			if (sampleScratch.hasIce && !sampleScratch.isIceberg && !sampleScratch.isGrowler
					&& !sampleScratch.isSubmergedShelf && nStructMask >= 0.05f && sampleScratch.renderThickness * nStructMask >= 0.14f) {
				int nWaterLevel = sampleScratch.lakeWaterY != SiaGlacierConfig.UNSET_LAKE ? sampleScratch.lakeWaterY : Integer.MIN_VALUE;
				boolean nOverWaterBasin = sampleScratch.isOverLake && nWaterLevel != Integer.MIN_VALUE && nGroundY < nWaterLevel;
				boolean nNearShore = nWaterLevel != Integer.MIN_VALUE
						&& (sampleScratch.isSheerCliff || sampleScratch.isOverLake || Math.abs(nGroundY - nWaterLevel) <= 2);
				int nSafeBedY = nWaterLevel != Integer.MIN_VALUE
						? computeSafeCaveFloorY(minY, nWaterLevel, nGroundY, sampleScratch.bedInterp)
						: nGroundY + 1;
				int nBottomY = computeGlacierIceBottomY(
						minY, nWaterLevel, nGroundY, sampleScratch, nOverWaterBasin, nNearShore, nSafeBedY
				);
				if (sampleScratch.isCliffOverhang && nOverWaterBasin && nStructMask >= 0.999f) {
					nHasWater = true;
					sealTopY = Math.min(waterTopY, nWaterLevel - 1);
				} else {
					nHasWater = true;
					sealTopY = Math.min(waterTopY, nBottomY - 1);
				}
			} else if (sampleScratch.isImpoundedLake && sampleScratch.impoundedWaterY != SiaGlacierConfig.UNSET_LAKE
					&& nStructMask >= 0.50f
					&& nGroundY < sampleScratch.impoundedWaterY
					&& (nGroundY > minY + 3 || sampleScratch.bedInterp > minY + 8)) {
				nHasWater = true;
				int nFloorY = computeSafeCaveFloorY(minY, sampleScratch.impoundedWaterY, nGroundY, sampleScratch.bedInterp);
				sealTopY = Math.min(waterTopY, nFloorY - 1);
			}
		}

		if (sealBotY > sealTopY) {
			return false;
		}
		for (int y = sealBotY; y <= sealTopY; y++) {
			BlockState st = ChunkColumnUtil.getBlockFast(nSections, nMinSectionY, clx, y, clz);
			if (!isWallWatertight(st) && !st.is(Blocks.WATER) && !st.is(Blocks.ICE)) {
				BlockState fillState = sealRock;
				if (!nHasWater && y == waterTopY) {
					fillState = (nGroundY >= waterTopY - 2 && nOrigTop != null && ChunkColumnUtil.isSolidGlacierSubstrate(nOrigTop))
							? nOrigTop
							: SiaBlockPalette.SNOW_BLOCK_STATE;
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
