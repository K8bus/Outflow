package com.k8bus.outflow.worldgen.river.outflow;

import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.glacier.sia.SiaColumnSample;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.river.geometry.RiverChannelNoise;
import com.k8bus.outflow.worldgen.river.geometry.RiverbedMaterialPalette;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.BiomeTags;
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
 * Organicznie rzeźbi w danym chunku koryta rzek odpływowych z difeomorficznym domain warpingiem,
 * naturalnymi zakrzywionymi progami bystrzy, szerokimi łagodnymi zboczami doliny, wodospadami oraz kotłami eworsyjnymi.
 */
final class OutflowRiverCarver {
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	private static final BlockState DIRT_STATE = Blocks.DIRT.defaultBlockState();

	private OutflowRiverCarver() {
	}

	static boolean placeRiversInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int minSectionY,
			int chunkMinX,
			int chunkMinZ,
			OutflowRiverData[] rivers,
			int riverCount,
			LakeBasinData[] chunkLakes,
			int chunkLakeCount,
			SiaGlacierField siaGlacier,
			BlockPos.MutableBlockPos mutablePos,
			RandomSource random
	) {
		boolean placedAny = false;
		int chunkMaxX = chunkMinX + 15;
		int chunkMaxZ = chunkMinZ + 15;
		int maxWorldY = minY + (sections.length << 4) - 1;
		int chunkX = chunkMinX >> 4;
		int chunkZ = chunkMinZ >> 4;

		List<BoundingBox> structureBoxes = SiaGlacierField.collectNearbyStructureBoxes(
				level, chunkX, chunkZ, chunkMinX, chunkMinZ
		);
		Registry<Biome> biomeRegistry = level.registryAccess().lookupOrThrow(Registries.BIOME);
		Holder.Reference<Biome> riverBiome = biomeRegistry.getOrThrow(Biomes.RIVER);
		Holder.Reference<Biome> frozenRiverBiome = biomeRegistry.getOrThrow(Biomes.FROZEN_RIVER);
		long[] writtenBiomeQuarts = new long[sections.length];
		SiaColumnSample glacierSample = (siaGlacier != null && !siaGlacier.empty)
				? new SiaColumnSample()
				: null;

		int[] activeSegIndices = new int[64];
		PlungePool[] activePools = new PlungePool[16];

		for (int rIdx = 0; rIdx < riverCount; rIdx++) {
			OutflowRiverData river = rivers[rIdx];
			if (!river.intersectsChunk(chunkMinX, chunkMinZ)) {
				continue;
			}

			int segCount = 0;
			int nodeCount = river.nodeX.length;
			for (int i = 0; i < nodeCount - 1; i++) {
				float x0 = river.nodeX[i];
				float z0 = river.nodeZ[i];
				float x1 = river.nodeX[i + 1];
				float z1 = river.nodeZ[i + 1];
				float maxHW = Math.max(river.halfWidth[i], river.halfWidth[i + 1]);
				int pad = (int) Math.ceil(maxHW + RiverChannelNoise.MAX_BANK_PAD + river.warpScale) + 3;
				float sMinX = Math.min(x0, x1) - pad;
				float sMaxX = Math.max(x0, x1) + pad;
				float sMinZ = Math.min(z0, z1) - pad;
				float sMaxZ = Math.max(z0, z1) + pad;
				if (sMaxX >= chunkMinX && sMinX <= chunkMaxX && sMaxZ >= chunkMinZ && sMinZ <= chunkMaxZ) {
					if (segCount == activeSegIndices.length) {
						activeSegIndices = Arrays.copyOf(activeSegIndices, activeSegIndices.length * 2);
					}
					activeSegIndices[segCount++] = i;
				}
			}

			int poolCount = 0;
			for (int p = 0; p < river.pools.length; p++) {
				PlungePool pool = river.pools[p];
				int pad = (int) Math.ceil(pool.radius + 7.0f) + 3;
				if (pool.centerX + pad >= chunkMinX && pool.centerX - pad <= chunkMaxX
						&& pool.centerZ + pad >= chunkMinZ && pool.centerZ - pad <= chunkMaxZ) {
					if (poolCount == activePools.length) {
						activePools = Arrays.copyOf(activePools, activePools.length * 2);
					}
					activePools[poolCount++] = pool;
				}
			}

			if (segCount == 0 && poolCount == 0) {
				continue;
			}

			@SuppressWarnings("unchecked")
			Holder<Biome>[] quartBiomes = new Holder[16];
			float warpScale = river.warpScale;

			for (int lx = 0; lx < 16; lx++) {
				int wx = chunkMinX + lx;
				int bx = lx >> 2;
				for (int lz = 0; lz < 16; lz++) {
					int wz = chunkMinZ + lz;

					if (ChunkColumnUtil.isInsideProtectedStructure2D(structureBoxes, wx, wz)) {
						continue;
					}

					// Wykrywanie lodu lodowca SIA
					boolean onGlacier = false;
					int glacierIceTopY = Integer.MIN_VALUE;
					int glacierBedY = Integer.MIN_VALUE;
					if (glacierSample != null) {
						siaGlacier.evaluateColumn(wx, wz, glacierSample);
						if (glacierSample.hasIce && glacierSample.renderThickness >= 1.5f) {
							onGlacier = true;
							glacierIceTopY = glacierSample.iceTopY;
							glacierBedY = glacierSample.iceBottomY;
						}
					}

					// Difeomorficzny domain warp kolumny
					double qwx = wx + RiverChannelNoise.warpOffsetX(wx, wz, warpScale);
					double qwz = wz + RiverChannelNoise.warpOffsetZ(wx, wz, warpScale);

					double bestNormDist = Double.POSITIVE_INFINITY;
					double bestDist = Double.POSITIVE_INFINITY;
					float bestHalfW = 0.0f;
					int bestSegIdx = -1;
					double bestT = 0.0;
					double bestSignedSide = 0.0;

					for (int s = 0; s < segCount; s++) {
						int seg = activeSegIndices[s];
						double ax = river.nodeX[seg];
						double az = river.nodeZ[seg];
						double dx = river.nodeX[seg + 1] - ax;
						double dz = river.nodeZ[seg + 1] - az;
						double lenSq = dx * dx + dz * dz;
						double t = lenSq > 1.0e-6 ? ((qwx - ax) * dx + (qwz - az) * dz) / lenSq : 0.0;
						if (t < 0.0) {
							t = 0.0;
						} else if (t > 1.0) {
							t = 1.0;
						}
						double px = ax + dx * t;
						double pz = az + dz * t;
						double rx = qwx - px;
						double rz = qwz - pz;
						double dist = Math.hypot(rx, rz);
						float hw = (float) (river.halfWidth[seg] + (river.halfWidth[seg + 1] - river.halfWidth[seg]) * t);
						double norm = dist / hw;
						if (norm < bestNormDist) {
							bestNormDist = norm;
							bestDist = dist;
							bestHalfW = hw;
							bestSegIdx = seg;
							bestT = t;
							double segLen = Math.sqrt(Math.max(1.0e-6, lenSq));
							bestSignedSide = (dx * rz - dz * rx) / segLen;
						}
					}

					PlungePool bestPool = null;
					double bestPoolDist = Double.POSITIVE_INFINITY;
					for (int p = 0; p < poolCount; p++) {
						PlungePool pool = activePools[p];
						double d = Math.hypot(qwx - pool.centerX, qwz - pool.centerZ);
						if (d <= pool.radius + 7.0 && d < bestPoolDist) {
							bestPoolDist = d;
							bestPool = pool;
						}
					}

					boolean nearRiverMax = bestSegIdx >= 0 && bestDist <= bestHalfW + RiverChannelNoise.MAX_BANK_PAD + 1.5;
					boolean inPoolZone = bestPool != null;
					if (!nearRiverMax && !inPoolZone) {
						continue;
					}

					boolean segIsFall = bestSegIdx >= 0 && river.segWaterfall[bestSegIdx];
					float widthJitter = segIsFall ? 0.0f : RiverChannelNoise.shorelineWidthJitter(wx, wz, bestHalfW);
					float effHalfW = Math.max(1.25f, bestHalfW + widthJitter);

					int topWS = wsHeightmap.getFirstAvailable(lx, lz);
					int groundY = topWS;
					BlockState origTop = STONE_STATE;
					BlockState origSub = DIRT_STATE;
					boolean hadSnow = false;
					boolean hitGlacierIce = false;

					while (groundY > minY) {
						int secIdx = (groundY >> 4) - minSectionY;
						if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
							groundY = (groundY & ~15) - 1;
							continue;
						}
						BlockState st = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY, lz);
						if (st.is(Blocks.PACKED_ICE) || st.is(Blocks.BLUE_ICE)) {
							hitGlacierIce = true;
							break;
						}
						if (st.is(Blocks.SNOW) || st.is(Blocks.POWDER_SNOW)) {
							hadSnow = true;
						}
						if (ChunkColumnUtil.isSolidOutflowTerrain(st)) {
							origTop = st;
							BlockState below = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, groundY - 1, lz);
							origSub = ChunkColumnUtil.isSolidOutflowTerrain(below) ? below : DIRT_STATE;
							break;
						}
						groundY--;
					}

					float interpWaterY = bestSegIdx >= 0
							? (float) (river.waterYFloat[bestSegIdx] + (river.waterYFloat[bestSegIdx + 1] - river.waterYFloat[bestSegIdx]) * bestT)
							: (float) bestPool.waterY;
					int estWaterY = Math.max(OutflowRiverPathfinder.OCEAN_WATER_Y, Math.round(interpWaterY));
					int overburden = Math.max(0, groundY - estWaterY);
					float bankWidth = bestSegIdx >= 0
							? Math.min((float) RiverChannelNoise.MAX_BANK_PAD, Math.max(4.0f, effHalfW * 0.6f + overburden * 1.15f + 3.0f))
							: 6.5f;

					boolean inRiverZone = bestSegIdx >= 0 && bestDist <= effHalfW + bankWidth;
					if (!inRiverZone && !inPoolZone) {
						continue;
					}

					boolean isWaterfallCol = false;
					int colWaterTopY;
					int colWaterBotY;
					int bedDepth;
					boolean inWaterChannel;
					double bankFraction;
					double radialDistNorm = 0.0;

					if (inRiverZone && segIsFall && bestDist <= effHalfW + 3.0) {
						isWaterfallCol = true;
						int y0 = river.waterY[bestSegIdx];
						int y1 = river.waterY[bestSegIdx + 1];
						double tTop = Math.max(0.0, bestT - 0.30);
						double tBot = Math.min(1.0, bestT + 0.40);
						colWaterTopY = (int) Math.ceil(y0 + (y1 - y0) * tTop);
						colWaterBotY = (int) Math.floor(y0 + (y1 - y0) * tBot);
						if (colWaterBotY > colWaterTopY) {
							colWaterBotY = colWaterTopY;
						}
						inWaterChannel = bestDist <= effHalfW;
						bankFraction = inWaterChannel ? 0.0 : Math.min(1.0, (bestDist - effHalfW) / 3.0);
						bedDepth = 2;
					} else if (inPoolZone && (!inRiverZone || bestPoolDist / bestPool.radius < bestDist / effHalfW)) {
						colWaterTopY = bestPool.waterY;
						colWaterBotY = bestPool.waterY;
						inWaterChannel = bestPoolDist <= bestPool.radius;
						bankFraction = inWaterChannel ? 0.0 : Math.min(1.0, (bestPoolDist - bestPool.radius) / 7.0);
						radialDistNorm = Math.min(1.0, bestPoolDist / Math.max(1.0, bestPool.radius));
						bedDepth = Math.max(1, (int) Math.round(bestPool.depth * (1.0 - radialDistNorm * radialDistNorm * 0.72)));
					} else {
						boolean hasSlope = (river.waterYFloat[bestSegIdx] - river.waterYFloat[bestSegIdx + 1]) > 0.12f;
						int organicY = RiverChannelNoise.organicWaterY(interpWaterY, hasSlope, OutflowRiverPathfinder.OCEAN_WATER_Y, wx, wz);
						colWaterTopY = organicY;
						colWaterBotY = organicY;
						inWaterChannel = bestDist <= effHalfW;
						bankFraction = inWaterChannel ? 0.0 : Math.min(1.0, (bestDist - effHalfW) / bankWidth);

						float curv = (float) (river.curvature[bestSegIdx] + (river.curvature[bestSegIdx + 1] - river.curvature[bestSegIdx]) * bestT);
						double thalwegShift = curv * effHalfW * 0.32;
						double shiftedSide = bestSignedSide - thalwegShift;
						radialDistNorm = Math.min(1.0, Math.abs(shiftedSide) / Math.max(1.0, effHalfW));
						float baseMaxDepth = effHalfW >= 3.4f ? 3.2f : (effHalfW >= 2.2f ? 2.4f : 1.8f);
						float bedUndulation = (WorldgenMath.valueNoise2D(wx * 0.15, wz * 0.15, 0x7F4A7C15L) - 0.5f) * 0.55f;
						double depthProfile = Math.max(0.0, 1.0 - radialDistNorm * radialDistNorm * 0.80);
						bedDepth = Math.max(1, (int) Math.round(baseMaxDepth * depthProfile + bedUndulation));
					}

					// Ustępujemy czysto innym jeziorom i chronimy wnętrze jeziora źródłowego poza strefą przelewu
					boolean blockedByLake = false;
					boolean insideSourceLake = false;
					int lakeSurfaceFloor = Integer.MIN_VALUE;
					for (int li = 0; li < chunkLakeCount; li++) {
						LakeBasinData lake = chunkLakes[li];
						if (!lake.containsBlock(wx, wz)) {
							continue;
						}
						boolean isSourceLake = lake.startX == river.sourceLakeStartX && lake.startZ == river.sourceLakeStartZ;
						if (isSourceLake) {
							if (bestSegIdx > 10) {
								blockedByLake = true;
								break;
							}
							insideSourceLake = true;
						} else {
							if (lake.waterLevel > colWaterTopY + 1) {
								blockedByLake = true;
								break;
							}
							if (lake.waterLevel >= colWaterTopY
									&& ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, lake.waterLevel, lz).is(Blocks.WATER)) {
								blockedByLake = true;
								break;
							}
							lakeSurfaceFloor = Math.max(lakeSurfaceFloor, lake.waterLevel);
						}
					}
					if (blockedByLake) {
						continue;
					}
					if (lakeSurfaceFloor > Integer.MIN_VALUE && colWaterBotY < lakeSurfaceFloor) {
						colWaterBotY = lakeSurfaceFloor;
					}

					// Przejście rzeki przez lodowiec
					if (onGlacier) {
						if (!inWaterChannel) {
							continue;
						}
						OutflowRiverColumnWriter.writeGlacierColumn(
								chunk, sections, minY, maxWorldY, minSectionY, writtenBiomeQuarts,
								wx, lx, bx, wz, lz, topWS, colWaterTopY, bedDepth,
								bestDist, effHalfW, glacierIceTopY, glacierBedY, frozenRiverBiome, mutablePos
						);
						placedAny = true;
						continue;
					}

					if (hitGlacierIce && !inWaterChannel) {
						continue;
					}

					boolean hasExistingWaterAtLevel = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, colWaterTopY, lz).is(Blocks.WATER);

					int maxOverburden = inWaterChannel
							? (isWaterfallCol ? 28 : 22)
							: (isWaterfallCol ? 28 : 28);
					if (groundY > colWaterTopY + maxOverburden) {
						continue;
					}
					if (colWaterTopY <= OutflowRiverPathfinder.OCEAN_WATER_Y && hasExistingWaterAtLevel && groundY < colWaterTopY) {
						continue;
					}

					int bz = lz >> 2;
					int quartSlot = (bx << 2) | bz;
					Holder<Biome> biome = quartBiomes[quartSlot];
					if (biome == null) {
						biome = chunk.getBiome(lx, colWaterTopY, lz);
						quartBiomes[quartSlot] = biome;
					}
					boolean isBadlands = biome.is(BiomeTags.IS_BADLANDS);
					boolean isSwampOrJungle = biome.is(BiomeTags.IS_JUNGLE) || biome.is(BiomeTags.HAS_SWAMP_HUT);
					boolean isDesert = biome.is(BiomeTags.HAS_DESERT_PYRAMID) || !biome.value().hasPrecipitation();
					boolean isCold = biome.value().getBaseTemperature() < 0.15f;
					boolean isColdAlpine = isCold && colWaterTopY >= 92;

					boolean allowSand = isDesert || isBadlands
							|| (colWaterTopY <= OutflowRiverPathfinder.SEA_LEVEL_SURFACE + 6 && effHalfW >= 4.0 && !isColdAlpine);
					BlockState rockState = RiverbedMaterialPalette.pickCliffRockState(wx, wz, colWaterBotY, isBadlands, isDesert, origTop);
					boolean isTurbulent = isWaterfallCol || bestPool != null;
					boolean isShallowEdge = !inWaterChannel || radialDistNorm > 0.70 || bedDepth <= 1;
					BlockState bedState = RiverbedMaterialPalette.pickCoherentRiverbedState(
							wx, wz, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, isTurbulent, isShallowEdge, allowSand, rockState
					);

					if (isWaterfallCol) {
						if (OutflowRiverColumnWriter.writeWaterfallColumn(
								chunk, sections, minY, minSectionY, writtenBiomeQuarts,
								wx, lx, bx, wz, lz, bz, topWS, groundY, colWaterTopY, colWaterBotY,
								river.waterY[bestSegIdx + 1], lakeSurfaceFloor, inWaterChannel,
								isBadlands, isDesert, isCold, rockState, bedState,
								riverBiome, frozenRiverBiome, mutablePos
						)) {
							placedAny = true;
						}
					} else if (inWaterChannel) {
						OutflowRiverColumnWriter.writeChannelColumn(
								chunk, sections, minY, minSectionY, writtenBiomeQuarts,
								wx, lx, bx, wz, lz, bz, topWS, groundY, colWaterTopY, bedDepth,
								hasExistingWaterAtLevel, insideSourceLake, isDesert, isCold,
								rockState, bedState, riverBiome, frozenRiverBiome, mutablePos, random
						);
						placedAny = true;
					} else {
						float distFromEdge = bestSegIdx >= 0
								? (float) Math.max(0.0, bestDist - effHalfW)
								: (float) Math.max(0.0, bestPoolDist - bestPool.radius);
						if (OutflowRiverColumnWriter.writeBankColumn(
								chunk, sections, minY, maxWorldY, minSectionY, writtenBiomeQuarts,
								wx, lx, bx, wz, lz, bz, topWS, groundY, colWaterTopY,
								distFromEdge, effHalfW, (float) bankWidth, bankFraction,
								hasExistingWaterAtLevel, origTop, origSub, rockState, hadSnow,
								isBadlands, isSwampOrJungle, isDesert, isCold, isColdAlpine, allowSand,
								riverBiome, frozenRiverBiome, mutablePos
						)) {
							placedAny = true;
						}
					}
				}
			}
		}

		return placedAny;
	}
}
