package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.glacier.hydrology.GlacialHydrologySystem;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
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

		Registry<Biome> biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);
		Holder.Reference<Biome> glacierBiome = biomeRegistry.getHolderOrThrow(Biomes.FROZEN_PEAKS);
		Holder.Reference<Biome> lagoonBiome = biomeRegistry.getHolderOrThrow(Biomes.COLD_OCEAN);
		long[] writtenBiomeQuarts = new long[sections.length];

		SiaColumnSample sample = new SiaColumnSample();
		boolean placedAny = false;
		long worldSeed = field.worldSeed;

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
						float dither = SiaBlockPalette.computeSnowDitherEighths(wx, wz, worldSeed, sample.isSheerCliff ? 0.15f : 0.85f);
						int totalEighths = Math.round(topYFloat * 8.0f + dither);
						topY = Math.min(maxY - 3, Math.floorDiv(totalEighths, 8));
						snowLayers = totalEighths - Math.floorDiv(totalEighths, 8) * 8;
					} else {
						topY = Math.min(maxY - 3, (int) Math.floor(topYFloat));
						snowLayers = 0;
					}

					int waterLevel = sample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE ? sample.lakeWaterY : Integer.MIN_VALUE;
					boolean overWaterBasin = sample.isOverLake && waterLevel != Integer.MIN_VALUE && groundY < waterLevel;
					int rockGroundY = overWaterBasin
							? groundY
							: ChunkColumnUtil.findSubGlacierRockTopY(sections, minSectionY, minY, lx, lz, groundY);
					int caveFloorLimit = (int) Math.floor(sample.bedInterp) - 12;
					boolean aboveCaveFloor = groundY + 1 >= caveFloorLimit;
					boolean crevasseDeepCut = false;
					if (!overWaterBasin && waterLevel == Integer.MIN_VALUE && sample.isCrevasse
							&& sample.crevasseCutRatio > 0.0f && structMask >= 0.999f) {
						float crevSafeFloor = (aboveCaveFloor ? rockGroundY : (caveFloorLimit - 1)) + 1.5f;
						if (crevSafeFloor < sample.crevassePreTopYFloat) {
							topYFloat = sample.crevassePreTopYFloat
									- sample.crevasseCutRatio * (sample.crevassePreTopYFloat - crevSafeFloor);
							topY = Math.min(maxY - 3, (int) Math.floor(topYFloat));
							snowLayers = 0;
						}
						crevasseDeepCut = topY <= groundY && topY > rockGroundY;
					}

					// Naturalne iglice skalne (nunataki) wystające ponad powierzchnię lodowca wynurzają się z dokładnością do 1 bloku
					if (!crevasseDeepCut && (topY < groundY || (topY == groundY && snowLayers <= 0))) {
						if (!sample.isOverLake && hRender >= 0.35f && groundY - topY <= 4) {
							if (topY == groundY) {
								int subBaseY = Math.max(minY + 3, rockGroundY + 1);
								for (int dy = subBaseY; dy < groundY; dy++) {
									mutablePos.set(wx, dy, wz);
									chunk.setBlockState(mutablePos, SiaBlockPalette.PACKED_ICE_STATE, false);
									placedAny = true;
								}
								BlockState gs = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY, lz);
								if (ChunkColumnUtil.isSubGlacierOverburden(gs)) {
									mutablePos.set(wx, groundY, wz);
									chunk.setBlockState(
											mutablePos,
											hasSnowLayer ? SiaBlockPalette.SNOW_BLOCK_STATE : SiaBlockPalette.PACKED_ICE_STATE, false);
									placedAny = true;
								}
								ChunkColumnUtil.setBiomeColumnUpwardsFast(
										sections, minSectionY, writtenBiomeQuarts, bx, Math.min(Math.max(minY + 1, topY - 8), subBaseY), bz, glacierBiome
								);
							} else {
								// Usuń odsłoniętą ziemię na brzegach nunataków, by z lodu nie wyrastały pojedyncze drzewa
								for (int dy = Math.max(minY + 1, groundY - 1); dy <= groundY; dy++) {
									BlockState gs = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, dy, lz);
									if (SiaBlockPalette.isSoilOrGrass(gs)) {
										mutablePos.set(wx, dy, wz);
										chunk.setBlockState(mutablePos, SiaBlockPalette.STONE_STATE, false);
										placedAny = true;
									}
								}
								// Przemaluj również cienkie pagórki śniegu (np. w biomie GROVE) na FROZEN_PEAKS, by pojedyncze świerki nie wyrastały z lodowca
								ChunkColumnUtil.setBiomeColumnUpwardsFast(
										sections, minSectionY, writtenBiomeQuarts, bx, Math.max(minY + 1, topY - 8), bz, glacierBiome
								);
							}
							placedAny = true;
						}
						continue;
					}

					boolean nearLakeShore = waterLevel != Integer.MIN_VALUE
							&& (sample.isSheerCliff || sample.isOverLake || Math.abs(groundY - waterLevel) <= 2);
					int bottomY;
					if (overWaterBasin) {
						// Głęboki, łagodnie nachylony podwodny kil lodowca schodzący płynnie w stronę dna jeziora
						int seabedY = Math.max(minY + 3, Math.min(groundY + 1, waterLevel - 2));
						bottomY = sample.iceBottomY > seabedY
								? Math.min(waterLevel - 2, sample.iceBottomY)
								: seabedY;
					} else if (nearLakeShore && groundY <= waterLevel + 3) {
						// Całkowicie zakryj brzegową trawę, ziemię i śnieg pod nadjeziornymi klifami lodowca (bez zielonego paska)
						int subGlacierBottom = Math.max(minY + 3, rockGroundY + 1);
						bottomY = Math.max(minY + 3, Math.min(subGlacierBottom, Math.min(groundY - 1, waterLevel - 2)));
					} else {
						// Suchy ląd: zastąp wierzchnią ziemię/śnieg pod lodowcem aż do litej skały lub żwiru, ograniczając wnikanie w głębokie wloty jaskiń
						bottomY = Math.max(minY + 3, aboveCaveFloor ? rockGroundY + 1 : caveFloorLimit);
						if (sample.isSheerCliff && (!aboveCaveFloor || rockGroundY == groundY)) {
							bottomY = Math.max(minY + 3, bottomY - 1);
						}
					}

					// Cienkie wygaszanie krawędzi czoła wyłącznie warstwami śniegu (topY == groundY z 1..7 warstwami)
					if (!crevasseDeepCut && topY == groundY) {
						if (!overWaterBasin && snowLayers > 0 && topY + 1 < maxY) {
							if (topWS > topY) {
								ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, topY, mutablePos);
							}
							int subBaseY = Math.max(minY + 3, rockGroundY + 1);
							int subSpan = Math.max(1, topY - subBaseY);
							for (int y = subBaseY; y < topY; y++) {
								BlockState subIce = SiaBlockPalette.selectGlacierBlock(
										wx, y, wz, subBaseY, waterLevel, subBaseY, groundY, topY, subSpan, sample, worldSeed
								);
								mutablePos.set(wx, y, wz);
								chunk.setBlockState(mutablePos, subIce, false);
							}
							// Zastąp ziemię/trawę/śnieg pod cienką krawędzią lodowca, by drzewa z grove/tajgi nie rosły na szyi lodowca
							BlockState baseGround = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, topY, lz);
							mutablePos.set(wx, topY, wz);
							if (ChunkColumnUtil.isSubGlacierOverburden(baseGround)
									|| baseGround.is(Blocks.PACKED_ICE) || baseGround.is(Blocks.ICE)
									|| (ChunkColumnUtil.isSolidRender(baseGround) && !ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, baseGround))) {
								chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_BLOCK_STATE, false);
								baseGround = SiaBlockPalette.SNOW_BLOCK_STATE;
							}
							if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, baseGround)) {
								mutablePos.set(wx, topY + 1, wz);
								chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_LAYERS[snowLayers], false);
							}
							ChunkColumnUtil.setBiomeColumnUpwardsFast(
									sections, minSectionY, writtenBiomeQuarts, bx, Math.min(Math.max(minY + 1, topY - 8), subBaseY), bz, glacierBiome
							);
							placedAny = true;
						}
						continue;
					}

					if (topY < bottomY) {
						continue;
					}

					if (crevasseDeepCut) {
						clearCrevasseOverburdenToAir(chunk, sections, minSectionY, wx, lx, wz, lz, topY + 1, groundY, mutablePos);
					}
					int clearFromY = crevasseDeepCut ? Math.max(topY, groundY) : topY;
					if (topWS > clearFromY) {
						ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, clearFromY, mutablePos);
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
					if (hasSnowLayer && !overWaterBasin && rockGroundY < groundY && bottomY <= groundY) {
						iceCoreTop = Math.max(iceCoreTop, Math.min(topY - 1, groundY));
					}
					int iceWallSpan = Math.max(1, iceCoreTop - refBase);

					// Górna przewieszka lodowa wysunięta przed próg 2D klifu (nad otwartą wodą jeziora lub nad powierzchnią lodowca A)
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
									chunk.setBlockState(mutablePos, SiaBlockPalette.AIR_STATE, false);
								}
								BlockState waterSurf = sample.isBrashApron
										? ((((wx * 17 + wz * 31) & 3) == 0)
											? SiaBlockPalette.BLUE_ICE_STATE
											: SiaBlockPalette.PACKED_ICE_STATE)
										: SiaBlockPalette.WATER_STATE;
								mutablePos.set(wx, waterLevel, wz);
								chunk.setBlockState(mutablePos, waterSurf, false);
								int overhangSpan = Math.max(1, iceCoreTop - overhangBotY);
								for (int y = overhangBotY; y <= iceCoreTop; y++) {
									BlockState iceBlock = SiaBlockPalette.selectGlacierBlock(
											wx, y, wz, overhangBotY, waterLevel, overhangBotY, groundY, iceCoreTop, overhangSpan, sample, worldSeed
									);
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, iceBlock, false);
								}
								if (hasSnowLayer) {
									int snowStartY = Math.max(overhangBotY, iceCoreTop + 1);
									for (int y = snowStartY; y <= topY; y++) {
										mutablePos.set(wx, y, wz);
										chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_BLOCK_STATE, false);
									}
									if (snowLayers > 0 && snowLayers < SiaBlockPalette.SNOW_LAYERS.length && topY + 1 < maxY) {
										mutablePos.set(wx, topY, wz);
										BlockState support = chunk.getBlockState(mutablePos);
										if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, support)) {
											mutablePos.set(wx, topY + 1, wz);
											chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_LAYERS[snowLayers], false);
										}
									}
								}
								ChunkColumnUtil.setBiomeColumnUpwardsFast(
										sections, minSectionY, writtenBiomeQuarts, bx, Math.max(minY + 1, overhangBotY - 4), bz, glacierBiome
								);
								placedAny = true;
							}
						} else if (!overWaterBasin && sample.isThrustCliff && sample.cliffRefBaseY != Integer.MIN_VALUE && structMask >= 0.999f) {
							int lowerTopY = sample.cliffRefBaseY;
							int overhangBotY = Math.max(Math.max(lowerTopY, groundY) + 3, sample.iceBottomY);
							if (iceCoreTop - overhangBotY >= 2 && topY >= overhangBotY) {
								if (topWS > topY) {
									ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, topY, mutablePos);
								}
								for (int y = bottomY; y <= lowerTopY; y++) {
									if (y <= rockGroundY) {
										BlockState existing = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
										if (ChunkColumnUtil.isSolidGlacierSubstrate(existing)) {
											continue;
										}
									}
									double lowerStrata = WorldgenMath.fastSin(y * 0.22 + sample.flowPhase * 0.10 + WorldgenMath.fastSin(wx * 0.055 - wz * 0.05) * 1.25);
									BlockState lowerIce = (y == lowerTopY || lowerStrata <= 0.45)
											? SiaBlockPalette.PACKED_ICE_STATE
											: SiaBlockPalette.BLUE_ICE_STATE;
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, lowerIce, false);
								}
								int airStart = Math.max(groundY + 1, lowerTopY + 1);
								for (int y = airStart; y < overhangBotY; y++) {
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, SiaBlockPalette.AIR_STATE, false);
								}
								int overhangSpan = Math.max(1, iceCoreTop - overhangBotY);
								for (int y = overhangBotY; y <= iceCoreTop; y++) {
									BlockState iceBlock = SiaBlockPalette.selectGlacierBlock(
											wx, y, wz, overhangBotY, waterLevel, overhangBotY, groundY, iceCoreTop, overhangSpan, sample, worldSeed
									);
									mutablePos.set(wx, y, wz);
									chunk.setBlockState(mutablePos, iceBlock, false);
								}
								ChunkColumnUtil.setBiomeColumnUpwardsFast(
										sections, minSectionY, writtenBiomeQuarts, bx, Math.max(minY + 1, bottomY - 8), bz, glacierBiome
								);
								placedAny = true;
							}
						}
						continue;
					}

					int carveContactY = overWaterBasin ? waterLevel : sample.cliffRefBaseY;
					boolean carve3DCliff = structMask >= 0.999f
							&& (overWaterBasin || (sample.isThrustCliff && sample.cliffRefBaseY != Integer.MIN_VALUE))
							&& sample.cliffWallFade > 0.001f
							&& sample.cliffFrontSigned >= 0.0f;

					// WARSTWA 1: Rdzeń lodowy (wyłącznie czysty lód: BLUE_ICE / PACKED_ICE / ICE)
					for (int y = bottomY; y <= iceCoreTop; y++) {
						if (!overWaterBasin && y <= rockGroundY) {
							BlockState existing = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
							boolean buryShoreSoil = nearLakeShore && y >= groundY - 2 && existing.is(Blocks.GRAVEL);
							if (ChunkColumnUtil.isSolidGlacierSubstrate(existing) && !buryShoreSoil && !(sample.isSheerCliff && y == groundY)) {
								continue;
							}
						}

						// Rzeźbienie 3D ściany klifu: podcięcie, szczeliny kolumnowe i blizny (nad wodą lub nad powierzchnią lodowca A)
						if (carve3DCliff && y > groundY && (overWaterBasin || (y > carveContactY && sample.cliffFrontSigned < 2.2f)) && y <= iceCoreTop - 2) {
							float shift = SiaCliffProfile3D.evalWallShift(wx, y, wz, carveContactY, iceCoreTop, sample, worldSeed);
							if (!overWaterBasin) {
								shift = Math.max(-1.65f, shift);
							}
							if (sample.cliffFrontSigned + shift < 0.0f) {
								mutablePos.set(wx, y, wz);
								chunk.setBlockState(mutablePos, (overWaterBasin && y <= waterLevel) ? SiaBlockPalette.WATER_STATE : SiaBlockPalette.AIR_STATE, false);
								continue;
							}
						}

						BlockState iceBlock = SiaBlockPalette.selectGlacierBlock(
								wx, y, wz, refBase, waterLevel, bottomY, groundY, iceCoreTop, iceWallSpan, sample, worldSeed
						);
						mutablePos.set(wx, y, wz);
						chunk.setBlockState(mutablePos, iceBlock, false);
					}

					// WARSTWA 2: Niezależna pokrywa śnieżna nad rdzeniem lodowym (SNOW_BLOCK / POWDER_SNOW + warstwy 1..7)
					if (hasSnowLayer) {
						int snowStartY = Math.max(bottomY, iceCoreTop + 1);
						int powderDepth = evalGlacierPowderSnowDepth(wx, wz, worldSeed, sample, snowStartY, topY, iceCoreTop);
						for (int y = snowStartY; y <= topY; y++) {
							if (!overWaterBasin && y <= rockGroundY) {
								BlockState existing = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
								boolean buryShoreSoil = nearLakeShore && y >= groundY - 2 && existing.is(Blocks.GRAVEL);
								if (ChunkColumnUtil.isSolidGlacierSubstrate(existing) && !buryShoreSoil && !(sample.isSheerCliff && y == groundY)) {
									continue;
								}
							}
							boolean placePowder = powderDepth > 0 && y > topY - powderDepth;
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, placePowder ? SiaBlockPalette.POWDER_SNOW_STATE : SiaBlockPalette.SNOW_BLOCK_STATE, false);
						}
					}

					ChunkColumnUtil.setBiomeColumnUpwardsFast(
							sections, minSectionY, writtenBiomeQuarts, bx, Math.max(minY + 1, bottomY - 8), bz, glacierBiome
					);

					// Podblokowe wygładzanie warstwami śniegu (1..7 warstw) nadające gładką krzywiznę powierzchni lodowca
					if (hasSnowLayer && snowLayers > 0 && snowLayers < SiaBlockPalette.SNOW_LAYERS.length && topY + 1 < maxY) {
						mutablePos.set(wx, topY, wz);
						BlockState support = chunk.getBlockState(mutablePos);
						if (!support.is(Blocks.POWDER_SNOW) && ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, support)) {
							mutablePos.set(wx, topY + 1, wz);
							chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_LAYERS[snowLayers], false);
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
							chunk.setBlockState(mutablePos, morBlock, false);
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
						chunk.setBlockState(mutablePos, outwash, false);
						placedAny = true;
					}
				} else {
					// Wypełnienie wody spiętrzonej / podniesionej przez zaporę lodowcową
					if (sample.isImpoundedLake && sample.impoundedWaterY != SiaGlacierConfig.UNSET_LAKE && structMask >= 0.50f) {
						int impWaterY = sample.impoundedWaterY;
						if (groundY > minY + 3 && groundY < impWaterY) {
							int clearTop = Math.min(maxY - 2, Math.max(topWS, impWaterY + 16));
							ChunkColumnUtil.clearImpoundedWaterCover(chunk, sections, minSectionY, wx, lx, wz, lz, clearTop, impWaterY, mutablePos);
							int floorY = Math.max(minY + 4, groundY + 1);
							for (int y = floorY; y <= impWaterY; y++) {
								mutablePos.set(wx, y, wz);
								chunk.setBlockState(mutablePos, SiaBlockPalette.WATER_STATE, false);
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
								chunk.setBlockState(mutablePos, bedMat, false);
							}
							int solidBelow = 0;
							for (int d = 1; d <= 3; d++) {
								int subY = groundY - d;
								if (subY <= minY + 1) break;
								BlockState sub = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, subY, lz);
								if (!ChunkColumnUtil.isSolidRender(sub) || !sub.getFluidState().isEmpty()
										|| sub.is(Blocks.POWDER_SNOW) || sub.is(BlockTags.LOGS) || sub.is(BlockTags.LEAVES)) {
									mutablePos.set(wx, subY, wz);
									chunk.setBlockState(mutablePos, SiaBlockPalette.STONE_STATE, false);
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
								chunk.setBlockState(mutablePos, state, false);
							}
							if (bTop >= waterLevel + 2 && snowDrift > 0.62 && bTop + 1 < maxY && !sample.isGrowler) {
								mutablePos.set(wx, bTop, wz);
								BlockState support = chunk.getBlockState(mutablePos);
								if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, support)) {
									int layers = snowDrift > 0.84 ? 3 : (snowDrift > 0.72 ? 2 : 1);
									mutablePos.set(wx, bTop + 1, wz);
									chunk.setBlockState(mutablePos, SiaBlockPalette.SNOW_LAYERS[layers], false);
								}
							}
							ChunkColumnUtil.setBiomeColumnUpwardsFast(
									sections, minSectionY, writtenBiomeQuarts, bx, Math.min(floorY, bBot), bz, lagoonBiome
							);
							placedAny = true;
						} else if (sample.proglacialDist <= 7.5f && !sample.seedFloeIce) {
							// Gruz lodowy bezpośrednio u stóp klifu cielenia mieszający BLUE_ICE i PACKED_ICE ze ścianą klifu
							if (topWS > waterLevel) {
								ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, waterLevel, mutablePos);
							}
							BlockState surf;
							if (sample.isBrashApron) {
								double brashMix = WorldgenMath.fbm2D(wx * 0.14, wz * 0.14, worldSeed ^ 0x51AB2A5CL, 2);
								surf = brashMix > 0.56 ? SiaBlockPalette.BLUE_ICE_STATE
										: (brashMix < 0.24 ? SiaBlockPalette.ICE_STATE : SiaBlockPalette.PACKED_ICE_STATE);
							} else {
								surf = SiaBlockPalette.WATER_STATE;
							}
							mutablePos.set(wx, waterLevel, wz);
							chunk.setBlockState(mutablePos, surf, false);
							ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lagoonBiome);
							placedAny = true;
						} else if (sample.proglacialDist <= 154.0f && groundY <= waterLevel) {
							// Jednolity biom COLD_OCEAN w całej strefie proglacjalnej eliminuje kwadratową mozaikę 4x4 na tafli i brzegu
							ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lagoonBiome);
							double clearEdge = SiaGlacierField.computeProglacialClearEdge(wx, wz, worldSeed);
							if (sample.seedFloeIce && atWater.is(Blocks.WATER)) {
								if (topWS > waterLevel) {
									ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, waterLevel, mutablePos);
								}
								mutablePos.set(wx, waterLevel, wz);
								chunk.setBlockState(mutablePos, SiaBlockPalette.ICE_STATE, false);
							} else if (!sample.seedFloeIce && sample.proglacialDist <= clearEdge && atWater.is(Blocks.ICE)) {
								if (topWS > waterLevel) {
									ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, waterLevel, mutablePos);
								}
								mutablePos.set(wx, waterLevel, wz);
								chunk.setBlockState(mutablePos, SiaBlockPalette.WATER_STATE, false);
							}
							placedAny = true;
						}
					}
				}
			}
		}

		// Pionowe studnie lodowcowe (mouliny) wbijające się przez lód i skałę prosto w głąb podziemnych jaskiń
		if (SiaMoulinCarver.carveChunkMoulins(
				field, chunk, sections, wsHeightmap,
				minY, maxY, minSectionY,
				chunkX, chunkZ, chunkMinX, chunkMinZ, structureBoxes, mutablePos
		)) {
			placedAny = true;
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

	/** Usuwa miękki nadkład i lód w zakresie {@code [fromY..toY]} wyciętym przez głęboką szczelinę lodowcową. */
	private static void clearCrevasseOverburdenToAir(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int wx,
			int lx,
			int wz,
			int lz,
			int fromY,
			int toY,
			BlockPos.MutableBlockPos mutablePos
	) {
		for (int y = fromY; y <= toY; y++) {
			BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
			if (ChunkColumnUtil.isSubGlacierOverburden(st) || SiaBlockPalette.isGlacierSnowOrIce(st) || !ChunkColumnUtil.isSolidRender(st)) {
				mutablePos.set(wx, y, wz);
				chunk.setBlockState(mutablePos, SiaBlockPalette.AIR_STATE, false);
			}
		}
	}

	/** Wyznacza głębokość (0, 1 lub 2 bloki) naturalnej łachy sypkiego śniegu ({@code POWDER_SNOW}) na śnieżnej powierzchni lodowca. */
	private static int evalGlacierPowderSnowDepth(
			int wx,
			int wz,
			long worldSeed,
			SiaColumnSample sample,
			int snowStartY,
			int topY,
			int iceCoreTop
	) {
		if (snowStartY > topY
				|| topY - iceCoreTop < 2
				|| sample.isSheerCliff
				|| sample.isThrustCliff
				|| sample.isCrevasse
				|| sample.isSnoutEdge
				|| sample.isCliffOverhang
				|| sample.isIceberg
				|| sample.isGrowler
				|| sample.isSubmergedShelf
				|| sample.snowCover < 0.62f) {
			return 0;
		}
		double warpX = (WorldgenMath.fbm2D(wx * 0.018 + 11.3, wz * 0.018 - 7.1, worldSeed ^ 0x517cc1b727220a95L, 2) - 0.5) * 28.0;
		double warpZ = (WorldgenMath.fbm2D(wx * 0.018 - 5.9, wz * 0.018 + 19.7, worldSeed ^ 0x9e3779b97f4a7c15L, 2) - 0.5) * 28.0;
		double density = WorldgenMath.fbm2D((wx + warpX) * 0.036, (wz + warpZ) * 0.036, worldSeed ^ 0xbf58476d1ce4e5b9L, 3);
		if (density <= 0.61) {
			return 0;
		}
		return (density > 0.68 && topY - snowStartY >= 1) ? 2 : 1;
	}
}
