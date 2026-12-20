package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Etap 4 post-processingu zimowego ({@code TOP_LAYER_MODIFICATION}) — uruchamiany już po
 * wygenerowaniu wszystkich struktur ({@code SURFACE_STRUCTURES}) oraz drzew ({@code VEGETAL_DECORATION}).
 *
 * <p>Czysty, fizyczny model napędzany wyłącznie globalnym wektorem wiatru oraz faktyczną geometrią
 * bloków w świecie (bez sztucznych wykluczeń {@code BoundingBox} struktur):
 * <ol>
 *   <li>Wielopoziomowe czapy śnieżne na wszystkich piętrach gałęzi drzew zimowych
 *       ({@code SNOW[1..7]}, plus {@link Blocks#SNOW_BLOCK} w głębokim środku szerokich koron).</li>
 *   <li>Nawiewanie śniegu ({@code SNOW[1..7]}) na odsłonięte na niebo dachy, gzymsy, mury i ruiny
 *       (z wyłączeniem block entity, źródeł światła, {@code FARMLAND}, {@code DIRT_PATH}, lodu i liści).</li>
 *   <li>Lokalne zaspy wiatrowe przy pniach drzew oraz przy dowolnych pełnych ścianach o wysokości
 *       co najmniej 3 bloków (budynki, ruiny, klify, głazy), do {@code 1 SNOW_BLOCK + SNOW[5]}.</li>
 *   <li>Fizyczne zasypywanie wąskich szczelin/wgłębień pod okapami między ścianą a wyższą zaspą.</li>
 * </ol>
 */
final class SiaWinterCanopyAndDriftPlacer {
	private static final int DRIFT_MARGIN = 3;
	private static final int DRIFT_W = 16 + DRIFT_MARGIN * 2;
	private static final int CANOPY_WRITE_MARGIN = 4;
	private static final int MAX_TREE_SCAN_DEPTH = 30;

	private SiaWinterCanopyAndDriftPlacer() {
	}

	static void applyInChunk(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			SiaSnowSurfaceGrid g,
			int chunkMinX,
			int chunkMinZ,
			int minY,
			int maxY,
			boolean hasTreeBlocksInChunk,
			long worldSeed,
			BlockPos.MutableBlockPos pos
	) {
		boolean glacierWorld = OutflowConfig.glaciers().glacierWorldEnabled;
		int seaLevel = level.getSeaLevel();

		// Ten sam deterministyczny wektor wiatru świata co w SiaGlacierField i SiaSnowCornicePlacer
		double windAngle = ((worldSeed >>> 16) & 0xFFFFL) * (Math.PI * 2.0 / 65536.0);
		double windX = Math.cos(windAngle);
		double windZ = Math.sin(windAngle);
		double windPhase1 = ((worldSeed >>> 24) & 255L) * 0.17;
		double windPhase2 = ((worldSeed >>> 32) & 255L) * 0.23;

		boolean scanTrees = hasTreeBlocksInChunk || hasAnyUnderCanopy(g);
		boolean[] trunkBase = null;
		if (scanTrees) {
			trunkBase = new boolean[DRIFT_W * DRIFT_W];
			scanTrunkBasesAroundChunk(level, centerChunk, chunkMinX, chunkMinZ, minY, maxY, trunkBase, pos);
			if (hasTreeBlocksInChunk) {
				placeMultiTierCanopySnow(
						level, centerChunk, chunkMinX, chunkMinZ, minY, maxY,
						glacierWorld, seaLevel, windX, windZ, windPhase1, windPhase2, pos
				);
			}
		}

		// Nawiewanie śniegu na odsłonięte, nietypowo terenowe powierzchnie (dachy, parapety, ruiny, mosty)
		applyExposedSurfaceDrifts(
				level, centerChunk, g, chunkMinX, chunkMinZ, minY, maxY,
				glacierWorld, seaLevel, windX, windZ, windPhase1, windPhase2, pos
		);

		// Lokalne zaspy przy pniach oraz przy dowolnych pełnych ścianach min. 3 b wysokich
		applyLocalDrifts(
				level, centerChunk, g, trunkBase, chunkMinX, chunkMinZ, minY, maxY,
				glacierWorld, seaLevel, windX, windZ, windPhase1, pos
		);

		// Fizyczne dosypanie śniegu w wąskie szczeliny/zagłębienia pod okapami przy ścianach
		fillExteriorWallTrenches(
				level, centerChunk, g, chunkMinX, chunkMinZ, minY, maxY,
				glacierWorld, seaLevel, pos
		);
	}

	private static boolean hasAnyUnderCanopy(SiaSnowSurfaceGrid g) {
		boolean[] uc = g.underCanopy;
		for (int i = 0; i < uc.length; i++) {
			if (uc[i]) {
				return true;
			}
		}
		return false;
	}

	private static void scanTrunkBasesAroundChunk(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			int chunkMinX,
			int chunkMinZ,
			int minY,
			int maxY,
			boolean[] trunkBase,
			BlockPos.MutableBlockPos pos
	) {
		int centerChunkX = chunkMinX >> 4;
		int centerChunkZ = chunkMinZ >> 4;

		for (int dz = 0; dz < DRIFT_W; dz++) {
			int wz = chunkMinZ + dz - DRIFT_MARGIN;
			int cZ = wz >> 4;
			for (int dx = 0; dx < DRIFT_W; dx++) {
				int wx = chunkMinX + dx - DRIFT_MARGIN;
				int cX = wx >> 4;
				boolean inCenter = (cX == centerChunkX && cZ == centerChunkZ);
				if (!inCenter && !level.hasChunk(cX, cZ)) {
					continue;
				}
				ChunkAccess c = inCenter ? centerChunk : level.getChunk(cX, cZ);
				int topY = Math.min(maxY - 2, c.getHeight(Heightmap.Types.WORLD_SURFACE, wx & 15, wz & 15));
				int minScanY = Math.max(minY + 2, topY - MAX_TREE_SCAN_DEPTH);
				int snowBlockRun = 0;

				for (int y = topY; y >= minScanY; y--) {
					BlockState st = c.getBlockState(pos.set(wx, y, wz));
					if (st.isAir() || st.is(Blocks.SNOW) || st.is(Blocks.VINE) || st.is(BlockTags.LEAVES)) {
						snowBlockRun = 0;
						continue;
					}
					if (st.is(Blocks.SNOW_BLOCK)) {
						if (++snowBlockRun > 2) {
							break;
						}
						continue;
					}
					if (st.is(BlockTags.LOGS)) {
						int ly = y - 1;
						while (ly >= minScanY && c.getBlockState(pos.set(wx, ly, wz)).is(BlockTags.LOGS)) {
							ly--;
						}
						if (ly >= minY + 2) {
							BlockState belowLog = c.getBlockState(pos.set(wx, ly, wz));
							if (belowLog.getFluidState().isEmpty() && belowLog.isSolidRender()
									&& !belowLog.is(BlockTags.LEAVES) && !belowLog.is(BlockTags.LOGS)) {
								trunkBase[dz * DRIFT_W + dx] = true;
							}
						}
					}
					break;
				}
			}
		}
	}

	private static void placeMultiTierCanopySnow(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			int chunkMinX,
			int chunkMinZ,
			int minY,
			int maxY,
			boolean glacierWorld,
			int seaLevel,
			double windX,
			double windZ,
			double windPhase1,
			double windPhase2,
			BlockPos.MutableBlockPos pos
	) {
		int windStepX = (int) Math.round(windX);
		int windStepZ = (int) Math.round(windZ);
		if (windStepX == 0 && windStepZ == 0) {
			windStepX = 1;
		}
		int centerChunkX = chunkMinX >> 4;
		int centerChunkZ = chunkMinZ >> 4;

		// Margines ±4 b pokrywa także gałęzie wystające poza bieżący chunk, które nasze
		// VEGETAL_DECORATION zapisało w sąsiednich chunkach już po ich TOP_LAYER_MODIFICATION
		for (int lz = -CANOPY_WRITE_MARGIN; lz < 16 + CANOPY_WRITE_MARGIN; lz++) {
			int wz = chunkMinZ + lz;
			int cZ = wz >> 4;
			for (int lx = -CANOPY_WRITE_MARGIN; lx < 16 + CANOPY_WRITE_MARGIN; lx++) {
				int wx = chunkMinX + lx;
				int cX = wx >> 4;
				boolean inCenter = (cX == centerChunkX && cZ == centerChunkZ);
				ChunkAccess targetChunk;
				if (inCenter) {
					targetChunk = centerChunk;
				} else {
					if (!level.hasChunk(cX, cZ)) {
						continue;
					}
					targetChunk = level.getChunk(cX, cZ);
				}
				int localX = wx & 15;
				int localZ = wz & 15;
				int topY = Math.min(maxY - 2, targetChunk.getHeight(Heightmap.Types.WORLD_SURFACE, localX, localZ));
				int minScanY = Math.max(minY + 2, topY - MAX_TREE_SCAN_DEPTH);
				boolean skyOpen = true;
				boolean seenLeafAbove = false;
				int snowBlockRun = 0;

				for (int y = topY; y >= minScanY; y--) {
					BlockState st = targetChunk.getBlockState(pos.set(wx, y, wz));
					if (st.isAir() || st.is(Blocks.SNOW) || st.is(Blocks.VINE)) {
						continue;
					}
					if (st.is(Blocks.SNOW_BLOCK)) {
						if (!seenLeafAbove && ++snowBlockRun > 2) {
							break;
						}
						skyOpen = false;
						continue;
					}
					snowBlockRun = 0;

					if (st.is(BlockTags.LEAVES)) {
						boolean thisTierSkyOpen = !seenLeafAbove && skyOpen;
						seenLeafAbove = true;
						if (y + 1 >= maxY - 2) {
							continue;
						}
						pos.set(wx, y + 1, wz);
						if (!inCenter && !level.ensureCanWrite(pos)) {
							continue;
						}
						BlockState above = targetChunk.getBlockState(pos);
						if (!above.isAir() && !above.is(Blocks.SNOW)) {
							continue;
						}
						if (!glacierWorld && !level.getBiome(pos.set(wx, y + 1, wz)).value().coldEnoughToSnow(pos, seaLevel)) {
							continue;
						}

						int cardinal = 0;
						int diag = 0;
						for (int ndz = -1; ndz <= 1; ndz++) {
							for (int ndx = -1; ndx <= 1; ndx++) {
								if (ndx == 0 && ndz == 0) continue;
								if (isLeafOrSnowBlockAt(level, centerChunk, centerChunkX, centerChunkZ, wx + ndx, y, wz + ndz, pos)) {
									if (ndx == 0 || ndz == 0) {
										cardinal++;
									} else {
										diag++;
									}
								}
							}
						}

						boolean upwindOpen = !isLeafOrSnowBlockAt(
								level, centerChunk, centerChunkX, centerChunkZ,
								wx - windStepX, y, wz - windStepZ, pos
						);
						boolean downwindOpen = !isLeafOrSnowBlockAt(
								level, centerChunk, centerChunkX, centerChunkZ,
								wx + windStepX, y, wz + windStepZ, pos
						);

						double noise = 0.5 + 0.5 * (
								WorldgenMath.fastSin(wx * 0.41 + wz * 0.33 + y * 0.57 + windPhase1) * 0.60
										+ WorldgenMath.fastCos(wx * 0.67 - wz * 0.49 + y * 0.39 + windPhase2) * 0.40
						);

						int existingLayers = above.is(Blocks.SNOW) ? above.getValue(SnowLayerBlock.LAYERS) : 0;
						double score;
						if (thisTierSkyOpen) {
							score = 0.48 + cardinal * 0.08 + diag * 0.02 + noise * 0.24
									+ (downwindOpen ? 0.14 : 0.0) - (upwindOpen ? 0.14 : 0.0);
						} else {
							boolean outerTip = cardinal <= 2;
							score = (outerTip ? 0.34 : 0.22) + noise * 0.26
									+ (downwindOpen ? 0.14 : 0.0) - (upwindOpen ? 0.10 : 0.0);
						}

						if (thisTierSkyOpen && cardinal == 4 && diag >= 3 && score >= 0.86 && y + 2 < maxY - 1) {
							pos.set(wx, y + 2, wz);
							if (!inCenter && !level.ensureCanWrite(pos)) {
								continue;
							}
							BlockState above2 = targetChunk.getBlockState(pos);
							if (above2.isAir() || above2.is(Blocks.SNOW)) {
								targetChunk.setBlockState(pos.set(wx, y + 1, wz), SiaBlockPalette.SNOW_BLOCK_STATE, 2);
								int topL = score >= 0.98 ? 2 : 1;
								int prev2 = above2.is(Blocks.SNOW) ? above2.getValue(SnowLayerBlock.LAYERS) : 0;
								if (topL > prev2) {
									targetChunk.setBlockState(pos.set(wx, y + 2, wz), SiaBlockPalette.SNOW_LAYERS[topL], 2);
								}
								continue;
							}
						}

						int minL = thisTierSkyOpen ? 2 : 1;
						int maxL = thisTierSkyOpen ? 7 : 5;
						int targetLayers = Math.min(maxL, Math.max(minL, (int) Math.round(score * 7.2)));
						if (targetLayers > existingLayers) {
							targetChunk.setBlockState(pos.set(wx, y + 1, wz), SiaBlockPalette.SNOW_LAYERS[targetLayers], 2);
						}
						continue;
					}

					if (st.is(BlockTags.LOGS)) {
						skyOpen = false;
						continue;
					}
					break;
				}
			}
		}
	}

	/**
	 * Nawiewa śnieg ({@code SNOW[1..7]}) na odsłonięte na niebo powierzchnie niewygładzone jako
	 * naturalny stok (dachy, gzymsy, mury, mosty, ruiny). Zadaszone wnętrza zostają suche naturalnie.
	 */
	private static void applyExposedSurfaceDrifts(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			SiaSnowSurfaceGrid g,
			int chunkMinX,
			int chunkMinZ,
			int minY,
			int maxY,
			boolean glacierWorld,
			int seaLevel,
			double windX,
			double windZ,
			double windPhase1,
			double windPhase2,
			BlockPos.MutableBlockPos pos
	) {
		final int M = SiaSnowSurfaceGrid.M;
		final int W = SiaSnowSurfaceGrid.W;
		int centerChunkX = chunkMinX >> 4;
		int centerChunkZ = chunkMinZ >> 4;
		int windStepX = (int) Math.round(windX);
		int windStepZ = (int) Math.round(windZ);
		if (windStepX == 0 && windStepZ == 0) {
			windStepX = 1;
		}

		for (int lz = 0; lz < 16; lz++) {
			int wz = chunkMinZ + lz;
			int gRow = (lz + M) * W;
			for (int lx = 0; lx < 16; lx++) {
				int wx = chunkMinX + lx;
				int gIdx = gRow + (lx + M);
				// Naturalne stoki śnieżne i lodowce są już wygładzone przez SiaSnowPostSmoother
				if (g.canSmooth[gIdx] || g.isGlacierCol[gIdx]) {
					continue;
				}
				int roofY = Math.min(maxY - 2, centerChunk.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz));
				BlockState roofState = SiaBlockPalette.AIR_STATE;
				while (roofY > minY + 2) {
					roofState = centerChunk.getBlockState(pos.set(wx, roofY, wz));
					if (!roofState.isAir() && !roofState.is(Blocks.SNOW)) {
						break;
					}
					roofY--;
				}
				if (roofY <= minY + 2 || roofY + 1 >= maxY - 1) {
					continue;
				}
				if (SiaBlockPalette.isNaturalSnowSlopeBase(roofState)
						|| roofState.is(BlockTags.LEAVES)
						|| SiaBlockPalette.isPureIce(roofState)
						|| roofState.is(Blocks.FARMLAND) || roofState.is(Blocks.DIRT_PATH)
						|| roofState.is(Blocks.CAMPFIRE) || roofState.is(Blocks.SOUL_CAMPFIRE)
						|| roofState.getLightEmission() > 0
						|| !roofState.getFluidState().isEmpty()) {
					continue;
				}
				if (!glacierWorld && !level.getBiome(pos.set(wx, roofY + 1, wz)).value().coldEnoughToSnow(pos, seaLevel)) {
					continue;
				}
				pos.set(wx, roofY, wz);
				if (centerChunk.getBlockEntity(pos) != null) {
					continue;
				}
				if (!ChunkColumnUtil.canSupportSnowLayer(centerChunk, pos, roofState)) {
					continue;
				}
				BlockState above = centerChunk.getBlockState(pos.set(wx, roofY + 1, wz));
				if (!above.isAir() && !above.is(Blocks.SNOW)) {
					continue;
				}

				int upwindShelter = 0;
				for (int d = 1; d <= 3; d++) {
					int sx = wx - (int) Math.round(windX * d);
					int sz = wz - (int) Math.round(windZ * d);
					if (isWallBlockAt(level, centerChunk, centerChunkX, centerChunkZ, sx, roofY + 1, sz, pos)) {
						upwindShelter += (4 - d);
						break;
					}
				}
				int interior = 0;
				if (isBlockingAt(level, centerChunk, centerChunkX, centerChunkZ, wx - 1, roofY, wz, pos)) interior++;
				if (isBlockingAt(level, centerChunk, centerChunkX, centerChunkZ, wx + 1, roofY, wz, pos)) interior++;
				if (isBlockingAt(level, centerChunk, centerChunkX, centerChunkZ, wx, roofY, wz - 1, pos)) interior++;
				if (isBlockingAt(level, centerChunk, centerChunkX, centerChunkZ, wx, roofY, wz + 1, pos)) interior++;

				boolean upwindEdge = !isBlockingAt(
						level, centerChunk, centerChunkX, centerChunkZ, wx - windStepX, roofY, wz - windStepZ, pos
				);
				boolean downwindEdge = !isBlockingAt(
						level, centerChunk, centerChunkX, centerChunkZ, wx + windStepX, roofY, wz + windStepZ, pos
				);

				double driftNoise = 0.5 + 0.5 * (
						WorldgenMath.fastSin(wx * 0.27 + wz * 0.23 + windPhase1) * 0.60
								+ WorldgenMath.fastCos(wx * 0.49 - wz * 0.37 + windPhase2) * 0.40
				);
				double score = 0.20 + interior * 0.08 + upwindShelter * 0.18 + driftNoise * 0.30
						+ (downwindEdge ? 0.10 : 0.0) - (upwindEdge ? 0.12 : 0.0);
				int curLayers = above.is(Blocks.SNOW) ? above.getValue(SnowLayerBlock.LAYERS) : 0;
				int targetLayers = Math.min(7, Math.max(1, (int) Math.round(score * 7.0)));
				if (targetLayers > curLayers) {
					if (roofState.hasProperty(BlockStateProperties.SNOWY) && !roofState.getValue(BlockStateProperties.SNOWY)) {
						centerChunk.setBlockState(pos.set(wx, roofY, wz), roofState.setValue(BlockStateProperties.SNOWY, true), 2);
					}
					centerChunk.setBlockState(pos.set(wx, roofY + 1, wz), SiaBlockPalette.SNOW_LAYERS[targetLayers], 2);
				}
			}
		}
	}

	/**
	 * Fizycznie nawiewa zaspy wokół pni drzew oraz przy dowolnych pełnych ścianach o wysokości min. 3 b
	 * (domy, wieże, ruiny, mury, głazy, progi skalne) zgodnie z wektorem wiatru.
	 */
	private static void applyLocalDrifts(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			SiaSnowSurfaceGrid g,
			boolean[] trunkBase,
			int chunkMinX,
			int chunkMinZ,
			int minY,
			int maxY,
			boolean glacierWorld,
			int seaLevel,
			double windX,
			double windZ,
			double windPhase1,
			BlockPos.MutableBlockPos pos
	) {
		final int M = SiaSnowSurfaceGrid.M;
		final int W = SiaSnowSurfaceGrid.W;
		int centerChunkX = chunkMinX >> 4;
		int centerChunkZ = chunkMinZ >> 4;

		for (int lz = 0; lz < 16; lz++) {
			int wz = chunkMinZ + lz;
			int gRow = (lz + M) * W;
			for (int lx = 0; lx < 16; lx++) {
				int wx = chunkMinX + lx;
				int gIdx = gRow + (lx + M);
				if (!g.valid[gIdx] || !g.solidOrSnow[gIdx] || g.isGlacierCol[gIdx] || g.isCrevasseCol[gIdx]) {
					continue;
				}
				int groundY = g.origSolidY[gIdx];
				if (groundY <= minY + 3 || groundY + 2 >= maxY - 1) {
					continue;
				}

				float trunkBoost = (trunkBase != null)
						? computeTrunkDriftBoost(trunkBase, lx + DRIFT_MARGIN, lz + DRIFT_MARGIN, windX, windZ)
						: 0.0f;
				float wallBoost = computeRealWallDriftBoost(
						level, centerChunk, centerChunkX, centerChunkZ, g, lx + M, lz + M, wx, groundY, wz, windX, windZ, pos
				);
				float boost = Math.max(trunkBoost, wallBoost);
				if (boost < 0.5f) {
					continue;
				}
				if (!glacierWorld && !level.getBiome(pos.set(wx, groundY + 1, wz)).value().coldEnoughToSnow(pos, seaLevel)) {
					continue;
				}

				BlockState support = centerChunk.getBlockState(pos.set(wx, groundY, wz));
				if (!support.isSolidRender() && !support.is(Blocks.POWDER_SNOW)) {
					continue;
				}
				if (support.is(BlockTags.LEAVES) || support.is(BlockTags.LOGS) || !support.getFluidState().isEmpty()) {
					continue;
				}
				if (!support.is(Blocks.POWDER_SNOW) && !ChunkColumnUtil.canSupportSnowLayer(centerChunk, pos, support)) {
					continue;
				}

				BlockState above = centerChunk.getBlockState(pos.set(wx, groundY + 1, wz));
				if (!above.isAir() && !above.is(Blocks.SNOW)) {
					continue;
				}
				int curLayers = above.is(Blocks.SNOW) ? above.getValue(SnowLayerBlock.LAYERS) : 0;
				double wave = 0.86 + 0.24 * WorldgenMath.fastSin(wx * 0.31 + wz * 0.27 + windPhase1);
				double jitter = WorldgenMath.fastSin(wx * 0.45 + wz * 0.37 + windPhase1) * 0.25;
				int addLayers = Math.max(0, (int) Math.round((wallBoost > trunkBoost ? boost * wave : boost) + jitter));
				if (addLayers == 0) {
					continue;
				}

				boolean nearPathOrWater = isNearPathOrWater(level, centerChunk, centerChunkX, centerChunkZ, wx, groundY, wz, pos);
				int maxCap = wallBoost > trunkBoost ? (nearPathOrWater ? 6 : 13) : (nearPathOrWater ? 5 : 9);
				if (isNearDoorOrLight(level, centerChunk, centerChunkX, centerChunkZ, wx, groundY, wz, pos)) {
					maxCap = Math.min(maxCap, Math.max(curLayers, 3));
				}
				int newLayers = Math.min(maxCap, curLayers + addLayers);
				if (newLayers <= curLayers) {
					continue;
				}

				if (support.hasProperty(BlockStateProperties.SNOWY) && !support.getValue(BlockStateProperties.SNOWY)) {
					centerChunk.setBlockState(pos.set(wx, groundY, wz), support.setValue(BlockStateProperties.SNOWY, true), 2);
				}

				boolean nearDrop = nearPathOrWater || isNearSlopeDrop(g, lx + M, lz + M, groundY);
				if (newLayers <= 7 || nearDrop) {
					centerChunk.setBlockState(pos.set(wx, groundY + 1, wz), SiaBlockPalette.SNOW_LAYERS[Math.min(7, newLayers)], 2);
				} else {
					BlockState above2 = centerChunk.getBlockState(pos.set(wx, groundY + 2, wz));
					if (above2.isAir() || above2.is(Blocks.SNOW)) {
						centerChunk.setBlockState(pos.set(wx, groundY + 1, wz), SiaBlockPalette.SNOW_BLOCK_STATE, 2);
						int topL = Math.min(5, newLayers - 8);
						if (topL > 0) {
							int prev2 = above2.is(Blocks.SNOW) ? above2.getValue(SnowLayerBlock.LAYERS) : 0;
							if (topL > prev2) {
								centerChunk.setBlockState(pos.set(wx, groundY + 2, wz), SiaBlockPalette.SNOW_LAYERS[topL], 2);
							}
						}
					} else {
						centerChunk.setBlockState(pos.set(wx, groundY + 1, wz), SiaBlockPalette.SNOW_LAYERS[7], 2);
					}
				}
			}
		}
	}

	/**
	 * Fizycznie zasypuje wąskie zagłębienia/szczeliny pod okapami przy dowolnej ścianie wystającej
	 * ponad sąsiednią, odsłoniętą na niebo zaspę śnieżną.
	 */
	private static void fillExteriorWallTrenches(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			SiaSnowSurfaceGrid g,
			int chunkMinX,
			int chunkMinZ,
			int minY,
			int maxY,
			boolean glacierWorld,
			int seaLevel,
			BlockPos.MutableBlockPos pos
	) {
		final int M = SiaSnowSurfaceGrid.M;
		final int W = SiaSnowSurfaceGrid.W;
		int centerChunkX = chunkMinX >> 4;
		int centerChunkZ = chunkMinZ >> 4;

		for (int lz = 0; lz < 16; lz++) {
			int wz = chunkMinZ + lz;
			int gRow = (lz + M) * W;
			for (int lx = 0; lx < 16; lx++) {
				int wx = chunkMinX + lx;
				int maxOpenSnowY = Integer.MIN_VALUE;
				int maxOpenEighths = 0;
				int snowDir = -1;

				for (int dir = 0; dir < 4; dir++) {
					int dx = dir == 0 ? 1 : (dir == 1 ? -1 : 0);
					int dz = dir == 2 ? 1 : (dir == 3 ? -1 : 0);
					int nIdx = gRow + (dz * W) + (lx + M + dx);
					if (!g.valid[nIdx] || !g.solidOrSnow[nIdx]) continue;
					int nSolidY = g.origSolidY[nIdx];
					int nx = wx + dx;
					int nz = wz + dz;
					ChunkAccess nc = ((nx >> 4) == centerChunkX && (nz >> 4) == centerChunkZ)
							? centerChunk
							: (level.hasChunk(nx >> 4, nz >> 4) ? level.getChunk(nx >> 4, nz >> 4) : null);
					if (nc == null) continue;
					BlockState nSolid = nc.getBlockState(pos.set(nx, nSolidY, nz));
					BlockState nAbove = nSolidY + 1 < maxY ? nc.getBlockState(pos.set(nx, nSolidY + 1, nz)) : SiaBlockPalette.AIR_STATE;
					boolean neighborIsSnow = nSolid.is(Blocks.SNOW_BLOCK) || nSolid.is(Blocks.POWDER_SNOW) || nAbove.is(Blocks.SNOW);
					if (!neighborIsSnow) continue;
					int nLayers = nAbove.is(Blocks.SNOW) ? nAbove.getValue(SnowLayerBlock.LAYERS) : 0;
					int nEighths = (nSolidY + 1) * 8 + nLayers;
					if (nEighths > maxOpenEighths) {
						maxOpenEighths = nEighths;
						maxOpenSnowY = nSolidY;
						snowDir = dir;
					}
				}
				if (snowDir < 0 || maxOpenSnowY <= minY + 3 || maxOpenSnowY >= maxY - 2) {
					continue;
				}

				// Odróżnia szczelinę pod ścianą/okapem od zwykłego 1-blokowego schodka na otwartym stoku:
				// z innej strony musi stać ściana sięgająca ponad poziom sąsiedniej zaspy
				boolean hasToweringWall = false;
				for (int dir = 0; dir < 4; dir++) {
					if (dir == snowDir) continue;
					int dx = dir == 0 ? 1 : (dir == 1 ? -1 : 0);
					int dz = dir == 2 ? 1 : (dir == 3 ? -1 : 0);
					if (isWallBlockAt(level, centerChunk, centerChunkX, centerChunkZ, wx + dx, maxOpenSnowY + 1, wz + dz, pos)) {
						hasToweringWall = true;
						break;
					}
				}
				if (!hasToweringWall) {
					continue;
				}

				int startY = Math.min(maxY - 2, maxOpenSnowY + 1);
				BlockState startSt = centerChunk.getBlockState(pos.set(wx, startY, wz));
				if (!startSt.isAir() && !startSt.is(Blocks.SNOW)) {
					continue;
				}
				int floorY = startY;
				while (floorY > Math.max(minY + 2, maxOpenSnowY - 5)) {
					BlockState st = centerChunk.getBlockState(pos.set(wx, floorY, wz));
					if (!st.isAir() && !st.is(Blocks.SNOW)) {
						break;
					}
					floorY--;
				}
				if (floorY <= minY + 2 || floorY >= maxOpenSnowY) {
					continue;
				}
				BlockState floorState = centerChunk.getBlockState(pos.set(wx, floorY, wz));
				if (floorState.is(Blocks.DIRT_PATH) || floorState.is(Blocks.FARMLAND)
						|| floorState.is(BlockTags.PLANKS) || floorState.is(BlockTags.WOOL_CARPETS)
						|| floorState.is(BlockTags.LEAVES) || floorState.is(BlockTags.LOGS)
						|| floorState.is(BlockTags.DOORS) || floorState.is(BlockTags.FENCE_GATES)
						|| !floorState.getFluidState().isEmpty()
						|| (!floorState.isSolidRender() && !floorState.is(Blocks.POWDER_SNOW))) {
					continue;
				}
				if (!glacierWorld && !level.getBiome(pos.set(wx, floorY + 1, wz)).value().coldEnoughToSnow(pos, seaLevel)) {
					continue;
				}
				if (isNearDoorOrLight(level, centerChunk, centerChunkX, centerChunkZ, wx, floorY, wz, pos)) {
					continue;
				}

				int targetEighths = Math.min((floorY + 5) * 8, Math.max((floorY + 1) * 8, maxOpenEighths - 1));
				int topBlockY = Math.floorDiv(targetEighths, 8) - 1;
				int topLayers = targetEighths - (topBlockY + 1) * 8;
				int placedTopY = floorY;
				for (int y = floorY + 1; y <= topBlockY && y < maxY - 1; y++) {
					BlockState existing = centerChunk.getBlockState(pos.set(wx, y, wz));
					if (!existing.isAir() && !existing.is(Blocks.SNOW)) {
						break;
					}
					centerChunk.setBlockState(pos, SiaBlockPalette.SNOW_BLOCK_STATE, 2);
					placedTopY = y;
				}
				if (topLayers > 0 && placedTopY == topBlockY && placedTopY + 1 < maxY - 1) {
					BlockState topEx = centerChunk.getBlockState(pos.set(wx, placedTopY + 1, wz));
					if (topEx.isAir() || topEx.is(Blocks.SNOW)) {
						int prevL = topEx.is(Blocks.SNOW) ? topEx.getValue(SnowLayerBlock.LAYERS) : 0;
						if (topLayers > prevL) {
							centerChunk.setBlockState(pos, SiaBlockPalette.SNOW_LAYERS[topLayers], 2);
						}
					}
				}
			}
		}
	}

	private static boolean isNearSlopeDrop(SiaSnowSurfaceGrid g, int gx, int gz, int groundY) {
		final int W = SiaSnowSurfaceGrid.W;
		for (int dz = -1; dz <= 1; dz++) {
			int row = (gz + dz) * W;
			for (int dx = -1; dx <= 1; dx++) {
				if (dx == 0 && dz == 0) continue;
				int nIdx = row + (gx + dx);
				if (!g.valid[nIdx] || !g.solidOrSnow[nIdx] || g.origSolidY[nIdx] <= groundY - 2) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean isNearPathOrWater(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			int centerChunkX,
			int centerChunkZ,
			int wx,
			int groundY,
			int wz,
			BlockPos.MutableBlockPos pos
	) {
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				if (dx == 0 && dz == 0) continue;
				int nx = wx + dx;
				int nz = wz + dz;
				ChunkAccess c = ((nx >> 4) == centerChunkX && (nz >> 4) == centerChunkZ)
						? centerChunk
						: (level.hasChunk(nx >> 4, nz >> 4) ? level.getChunk(nx >> 4, nz >> 4) : null);
				if (c == null) continue;
				BlockState st = c.getBlockState(pos.set(nx, groundY, nz));
				if (st.is(Blocks.DIRT_PATH) || st.is(Blocks.FARMLAND) || !st.getFluidState().isEmpty()) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean isNearDoorOrLight(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			int centerChunkX,
			int centerChunkZ,
			int wx,
			int groundY,
			int wz,
			BlockPos.MutableBlockPos pos
	) {
		for (int dy = 1; dy <= 2; dy++) {
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					if (dx == 0 && dz == 0) continue;
					int nx = wx + dx;
					int nz = wz + dz;
					ChunkAccess c = ((nx >> 4) == centerChunkX && (nz >> 4) == centerChunkZ)
							? centerChunk
							: (level.hasChunk(nx >> 4, nz >> 4) ? level.getChunk(nx >> 4, nz >> 4) : null);
					if (c == null) continue;
					BlockState st = c.getBlockState(pos.set(nx, groundY + dy, nz));
					if (st.is(BlockTags.DOORS) || st.is(BlockTags.FENCE_GATES) || st.getLightEmission() >= 8) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static float computeTrunkDriftBoost(boolean[] trunkBase, int cx, int cz, double windX, double windZ) {
		float best = 0.0f;
		for (int dz = -DRIFT_MARGIN; dz <= DRIFT_MARGIN; dz++) {
			int rz = (cz + dz) * DRIFT_W;
			for (int dx = -DRIFT_MARGIN; dx <= DRIFT_MARGIN; dx++) {
				if (dx == 0 && dz == 0) continue;
				if (!trunkBase[rz + (cx + dx)]) continue;
				double vdx = -dx;
				double vdz = -dz;
				double distSq = vdx * vdx + vdz * vdz;
				if (distSq > 9.5) continue;
				double dist = Math.sqrt(distSq);
				double lee = (vdx * windX + vdz * windZ) / dist;
				float reach = lee > 0.25 ? 3.0f : (lee < -0.25 ? 1.8f : 2.2f);
				if (dist >= reach) continue;
				float t = 1.0f - (float) (dist / reach);
				float amp = lee > 0.25 ? 3.6f : (lee < -0.25 ? 1.8f : 2.4f);
				float val = t * amp;
				if (val > best) {
					best = val;
				}
			}
		}
		return best;
	}

	private static float computeRealWallDriftBoost(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			int centerChunkX,
			int centerChunkZ,
			SiaSnowSurfaceGrid g,
			int gx,
			int gz,
			int wx,
			int groundY,
			int wz,
			double windX,
			double windZ,
			BlockPos.MutableBlockPos pos
	) {
		final int W = SiaSnowSurfaceGrid.W;
		float best = 0.0f;
		int minTallY = groundY + 3;
		for (int dz = -4; dz <= 4; dz++) {
			int nRow = (gz + dz) * W;
			int nz = wz + dz;
			for (int dx = -4; dx <= 4; dx++) {
				if (dx == 0 && dz == 0) continue;
				double distSq = dx * dx + dz * dz;
				if (distSq > 20.25) continue;
				int nIdx = nRow + (gx + dx);
				// Szybki pre-filtr z gotowej siatki 28×28 (zero odczytów bloków na płaskim polu)
				if (!g.valid[nIdx] || !g.solidOrSnow[nIdx] || g.origSolidY[nIdx] < minTallY) {
					continue;
				}
				int nx = wx + dx;
				if (!isWallBlockAt(level, centerChunk, centerChunkX, centerChunkZ, nx, groundY + 1, nz, pos)
						|| !isWallBlockAt(level, centerChunk, centerChunkX, centerChunkZ, nx, groundY + 2, nz, pos)
						|| !isWallBlockAt(level, centerChunk, centerChunkX, centerChunkZ, nx, groundY + 3, nz, pos)) {
					continue;
				}
				double dist = Math.sqrt(distSq);
				double lee = (-dx * windX - dz * windZ) / dist;
				float reach = lee > 0.15 ? 4.5f : (lee < -0.15 ? 2.5f : 2.8f);
				if (dist >= reach) continue;
				float t = 1.0f - (float) (dist / reach);
				float profile = t * t;
				float amp = lee > 0.15 ? 11.5f : (lee < -0.15 ? 5.5f : 6.5f);
				float val = profile * amp;
				if (val > best) {
					best = val;
				}
			}
		}
		return best;
	}

	private static boolean isLeafOrSnowBlockAt(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			int centerChunkX,
			int centerChunkZ,
			int wx,
			int y,
			int wz,
			BlockPos.MutableBlockPos pos
	) {
		ChunkAccess c = ((wx >> 4) == centerChunkX && (wz >> 4) == centerChunkZ)
				? centerChunk
				: (level.hasChunk(wx >> 4, wz >> 4) ? level.getChunk(wx >> 4, wz >> 4) : null);
		if (c == null) return false;
		BlockState st = c.getBlockState(pos.set(wx, y, wz));
		return st.is(BlockTags.LEAVES) || st.is(Blocks.SNOW_BLOCK);
	}

	private static boolean isWallBlockAt(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			int centerChunkX,
			int centerChunkZ,
			int wx,
			int y,
			int wz,
			BlockPos.MutableBlockPos pos
	) {
		ChunkAccess c = ((wx >> 4) == centerChunkX && (wz >> 4) == centerChunkZ)
				? centerChunk
				: (level.hasChunk(wx >> 4, wz >> 4) ? level.getChunk(wx >> 4, wz >> 4) : null);
		if (c == null) return false;
		BlockState st = c.getBlockState(pos.set(wx, y, wz));
		return !st.isAir() && !st.is(Blocks.SNOW) && !st.is(Blocks.SNOW_BLOCK)
				&& !st.is(BlockTags.LEAVES) && st.getFluidState().isEmpty() && st.isSolidRender();
	}

	private static boolean isBlockingAt(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			int centerChunkX,
			int centerChunkZ,
			int wx,
			int y,
			int wz,
			BlockPos.MutableBlockPos pos
	) {
		ChunkAccess c = ((wx >> 4) == centerChunkX && (wz >> 4) == centerChunkZ)
				? centerChunk
				: (level.hasChunk(wx >> 4, wz >> 4) ? level.getChunk(wx >> 4, wz >> 4) : null);
		if (c == null) return false;
		BlockState st = c.getBlockState(pos.set(wx, y, wz));
		return !st.isAir() && !st.is(Blocks.SNOW) && st.getFluidState().isEmpty() && st.isSolidRender();
	}
}
