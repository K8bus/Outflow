package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.region.NanoRegion;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Usuwa drzewa (pnie, liście oraz śnieg leżący na liściach), które wyrosły na powierzchni lodowca SIA
 * podczas etapu {@code VEGETAL_DECORATION}, zachowując drzewa lądowe, nunataki i chronione struktury.
 */
final class SiaTreeRemover {
	private SiaTreeRemover() {
	}

	static void removeTreesOnGlacierInChunk(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			RegionPos.RegionContext regionCtx,
			SiaGlacierField sia,
			boolean hasSia,
			int chunkMinX,
			int chunkMinZ,
			int minY,
			int maxY,
			List<BoundingBox> structureBoxes
	) {
		final int R = 4; // Maks. promień korony świerków (w tym 2x2) dla bezszwowego czyszczenia granic chunków
		final int TW = 16 + R * 2;
		byte[] trunkKind = new byte[TW * TW]; // 0 = brak pnia, 1 = pień na lodowcu (do usunięcia), 2 = pień na lądzie/strukturze
		short[] trunkMinY = new short[TW * TW];
		short[] trunkMaxY = new short[TW * TW];
		short[] colIceTopY = new short[TW * TW];
		boolean[] colGlacierBody = new boolean[TW * TW];
		boolean[] colGlacierSnow = new boolean[TW * TW];

		SiaColumnSample sample = new SiaColumnSample();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int lastNeighborChunkX = Integer.MIN_VALUE;
		int lastNeighborChunkZ = Integer.MIN_VALUE;
		SiaGlacierField lastNeighborSia = null;
		int glacierTrunkCount = 0;

		for (int tz = 0; tz < TW; tz++) {
			int wz = chunkMinZ + tz - R;
			int cZ = wz >> 4;
			int row = tz * TW;
			for (int tx = 0; tx < TW; tx++) {
				int wx = chunkMinX + tx - R;
				int cX = wx >> 4;
				int tIdx = row + tx;
				boolean inCenter = tx >= R && tx < R + 16 && tz >= R && tz < R + 16;
				if (!inCenter && !level.hasChunk(cX, cZ)) {
					continue;
				}
				ChunkAccess c = inCenter ? centerChunk : level.getChunk(cX, cZ);
				LevelChunkSection[] cSecs = c.getSections();
				int cMinSecY = c.getMinSection();
				int lx = wx & 15;
				int lz = wz & 15;

				boolean insideSia = hasSia && wx >= sia.minBlockX && wx <= sia.maxBlockX
						&& wz >= sia.minBlockZ && wz <= sia.maxBlockZ;
				if (insideSia) {
					sia.evaluateColumn(wx, wz, sample);
				} else if (!inCenter) {
					if (cX != lastNeighborChunkX || cZ != lastNeighborChunkZ) {
						lastNeighborChunkX = cX;
						lastNeighborChunkZ = cZ;
						NanoRegion neighborNano = OutflowRegions.getNanoForChunk(regionCtx, cX, cZ);
						lastNeighborSia = neighborNano != null ? neighborNano.siaGlacier() : null;
					}
					if (lastNeighborSia != null && !lastNeighborSia.isEmpty()
							&& wx >= lastNeighborSia.minBlockX && wx <= lastNeighborSia.maxBlockX
							&& wz >= lastNeighborSia.minBlockZ && wz <= lastNeighborSia.maxBlockZ) {
						lastNeighborSia.evaluateColumn(wx, wz, sample);
					} else {
						sample.reset();
					}
				} else {
					sample.reset();
				}

				boolean glacierBody = sample.hasIce && !sample.isIceberg && !sample.isGrowler
						&& !sample.isSubmergedShelf && sample.renderThickness >= 0.14f;
				colGlacierBody[tIdx] = glacierBody;
				colGlacierSnow[tIdx] = glacierBody && sample.hasSnowLayer;
				colIceTopY[tIdx] = (short) sample.iceTopY;

				int topWs = Math.max(
						c.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz),
						c.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz)
				);
				int topScan = Math.min(maxY - 2, glacierBody ? Math.max(topWs, sample.iceTopY + 18) : topWs + 2);
				int botScan = Math.max(minY + 2, glacierBody ? Math.min(topWs - 28, sample.iceBottomY - 2) : topWs - 28);
				int secTop = Math.min(cSecs.length - 1, (topScan >> 4) - cMinSecY);
				int secBot = Math.max(0, (botScan >> 4) - cMinSecY);

				int minLogY = Integer.MAX_VALUE;
				int maxLogY = Integer.MIN_VALUE;
				for (int s = secTop; s >= secBot; s--) {
					LevelChunkSection sec = cSecs[s];
					if (sec.hasOnlyAir() || !sec.maybeHas(SiaBlockPalette.IS_LOG_OR_LEAVES)) {
						continue;
					}
					int secBaseY = (s + cMinSecY) << 4;
					int lyHi = Math.min(15, topScan - secBaseY);
					int lyLo = Math.max(0, botScan - secBaseY);
					for (int ly = lyHi; ly >= lyLo; ly--) {
						BlockState st = sec.getBlockState(lx, ly, lz);
						if (st.is(BlockTags.LOGS)) {
							int y = secBaseY + ly;
							if (y > maxLogY) maxLogY = y;
							if (y < minLogY) minLogY = y;
						}
					}
				}

				if (minLogY <= maxLogY) {
					boolean inStruct = ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, wx, minLogY, maxLogY, wz);
					boolean onGlacier = !inStruct
							&& glacierBody
							&& minLogY <= sample.iceTopY + 4
							&& maxLogY >= sample.iceBottomY - 2;
					trunkKind[tIdx] = onGlacier ? (byte) 1 : (byte) 2;
					trunkMinY[tIdx] = (short) minLogY;
					trunkMaxY[tIdx] = (short) maxLogY;
					if (onGlacier) {
						glacierTrunkCount++;
					}
				}
			}
		}

		// 1. Usuń pnie i liście drzew na lodowcu w bieżącym chunku (oraz osierocone liście nad lodowcem bez lądowego pnia)
		for (int tz = R; tz < R + 16; tz++) {
			int wz = chunkMinZ + tz - R;
			int row = tz * TW;
			for (int tx = R; tx < R + 16; tx++) {
				int wx = chunkMinX + tx - R;
				int tIdx = row + tx;
				if (trunkKind[tIdx] == 1) {
					int loY = trunkMinY[tIdx];
					int hiY = Math.min(maxY - 2, trunkMaxY[tIdx] + 6);
					int iceTop = colIceTopY[tIdx];
					BlockState fill = colGlacierSnow[tIdx] ? SiaBlockPalette.SNOW_BLOCK_STATE : SiaBlockPalette.PACKED_ICE_STATE;
					clearGlacierTreeColumn(centerChunk, wx, wz, loY, hiY, iceTop, fill, true, pos);
					// Jeśli drzewo zamieniło blok pod pniem na DIRT/GRASS/PODZOL, przywróć powierzchnię lodowca
					for (int dy = 1; dy <= 3; dy++) {
						int by = loY - dy;
						if (by <= minY + 1 || by > iceTop + 3) break;
						BlockState below = centerChunk.getBlockState(pos.set(wx, by, wz));
						if (SiaBlockPalette.isSoilOrGrass(below)) {
							centerChunk.setBlockState(pos, fill, false);
						} else {
							break;
						}
					}
					// Oczyść także liście tego pnia przewieszone do sąsiedniego chunku (zapobiega lewitującym liściom na granicy)
					for (int dz = -R; dz <= R; dz++) {
						int ntz = tz + dz;
						int nwz = wz + dz;
						for (int dx = -R; dx <= R; dx++) {
							int ntx = tx + dx;
							int nwx = wx + dx;
							if (ntx >= R && ntx < R + 16 && ntz >= R && ntz < R + 16) continue;
							if (dx * dx + dz * dz > R * R) continue;
							int ncX = nwx >> 4;
							int ncZ = nwz >> 4;
							if (!level.hasChunk(ncX, ncZ)) continue;
							if (hasCloserLandTrunk(trunkKind, TW, ntx, ntz, dx * dx + dz * dz)) continue;
							if (ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, nwx, loY, hiY, nwz)) continue;
							ChunkAccess nChunk = level.getChunk(ncX, ncZ);
							int nIdx = ntz * TW + ntx;
							int nIceTop = colGlacierBody[nIdx] ? colIceTopY[nIdx] : Integer.MIN_VALUE;
							BlockState nFill = colGlacierSnow[nIdx] ? SiaBlockPalette.SNOW_BLOCK_STATE : SiaBlockPalette.PACKED_ICE_STATE;
							clearGlacierTreeColumn(nChunk, nwx, nwz, Math.max(minY + 2, loY - 1), hiY, nIceTop, nFill, false, pos);
						}
					}
				} else if (trunkKind[tIdx] == 0) {
					int bestGlacierDistSq = Integer.MAX_VALUE;
					int bestLandDistSq = Integer.MAX_VALUE;
					int gMinY = Integer.MAX_VALUE;
					int gMaxY = Integer.MIN_VALUE;
					for (int dz = -R; dz <= R; dz++) {
						int nRow = (tz + dz) * TW;
						for (int dx = -R; dx <= R; dx++) {
							int dSq = dx * dx + dz * dz;
							if (dSq > R * R) continue;
							int nIdx = nRow + (tx + dx);
							byte k = trunkKind[nIdx];
							if (k == 1) {
								if (dSq < bestGlacierDistSq) bestGlacierDistSq = dSq;
								if (trunkMinY[nIdx] < gMinY) gMinY = trunkMinY[nIdx];
								if (trunkMaxY[nIdx] > gMaxY) gMaxY = trunkMaxY[nIdx];
							} else if (k == 2) {
								if (dSq < bestLandDistSq) bestLandDistSq = dSq;
							}
						}
					}
					boolean clearNearGlacierTrunk = glacierTrunkCount > 0 && bestGlacierDistSq <= R * R && bestGlacierDistSq < bestLandDistSq;
					boolean clearOrphanOverGlacier = colGlacierBody[tIdx] && bestLandDistSq > R * R;
					if (clearNearGlacierTrunk || clearOrphanOverGlacier) {
						int loY = clearNearGlacierTrunk
								? Math.max(minY + 2, gMinY - 1)
								: Math.max(minY + 2, colIceTopY[tIdx] - 1);
						int hiY = clearNearGlacierTrunk
								? Math.min(maxY - 2, gMaxY + 6)
								: Math.min(maxY - 2, colIceTopY[tIdx] + 24);
						if (!ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, wx, loY, hiY, wz)) {
							int iceTop = colGlacierBody[tIdx] ? colIceTopY[tIdx] : Integer.MIN_VALUE;
							BlockState fill = colGlacierSnow[tIdx] ? SiaBlockPalette.SNOW_BLOCK_STATE : SiaBlockPalette.PACKED_ICE_STATE;
							clearGlacierTreeColumn(centerChunk, wx, wz, loY, hiY, iceTop, fill, false, pos);
							if (colGlacierBody[tIdx]) {
								for (int sy = Math.max(minY + 2, colIceTopY[tIdx] - 3); sy <= Math.min(maxY - 2, colIceTopY[tIdx] + 3); sy++) {
									BlockState st = centerChunk.getBlockState(pos.set(wx, sy, wz));
									if (SiaBlockPalette.isSoilOrGrass(st)) {
										centerChunk.setBlockState(pos, fill, false);
									}
								}
							}
						}
					}
				}
			}
		}
	}

	/** Zwraca {@code true}, jeśli w oknie {@code trunkKind} istnieje pień lądowy bliżej niż {@code maxDistSq}. */
	private static boolean hasCloserLandTrunk(byte[] trunkKind, int tw, int cx, int cz, int maxDistSq) {
		final int R = 4;
		for (int dz = -R; dz <= R; dz++) {
			int nz = cz + dz;
			if (nz < 0 || nz >= tw) continue;
			int row = nz * tw;
			for (int dx = -R; dx <= R; dx++) {
				int nx = cx + dx;
				if (nx < 0 || nx >= tw) continue;
				if (trunkKind[row + nx] == 2 && (dx * dx + dz * dz) <= maxDistSq) {
					return true;
				}
			}
		}
		return false;
	}

	/** Czyści pnie/liście (oraz śnieg zalegający bezpośrednio na nich) w pionowym zakresie kolumny chunku. */
	private static void clearGlacierTreeColumn(
			ChunkAccess chunk,
			int wx,
			int wz,
			int loY,
			int hiY,
			int iceTopY,
			BlockState glacierFill,
			boolean removeLogs,
			BlockPos.MutableBlockPos pos
	) {
		LevelChunkSection[] secs = chunk.getSections();
		int minSecY = chunk.getMinSection();
		int lx = wx & 15;
		int lz = wz & 15;
		int secTop = Math.min(secs.length - 1, (hiY >> 4) - minSecY);
		int secBot = Math.max(0, (loY >> 4) - minSecY);
		for (int s = secTop; s >= secBot; s--) {
			LevelChunkSection sec = secs[s];
			if (sec.hasOnlyAir() || !sec.maybeHas(SiaBlockPalette.IS_LOG_OR_LEAVES)) {
				continue;
			}
			int secBaseY = (s + minSecY) << 4;
			int lyHi = Math.min(15, hiY - secBaseY);
			int lyLo = Math.max(0, loY - secBaseY);
			for (int ly = lyHi; ly >= lyLo; ly--) {
				BlockState st = sec.getBlockState(lx, ly, lz);
				boolean isLog = removeLogs && st.is(BlockTags.LOGS);
				boolean isNaturalLeaf = st.is(BlockTags.LEAVES)
						&& (!st.hasProperty(LeavesBlock.PERSISTENT) || !st.getValue(LeavesBlock.PERSISTENT));
				if (isLog || isNaturalLeaf) {
					int y = secBaseY + ly;
					BlockState replacement = (y <= iceTopY) ? glacierFill : SiaBlockPalette.AIR_STATE;
					chunk.setBlockState(pos.set(wx, y, wz), replacement, false);
					if (y + 1 < chunk.getMaxBuildHeight()) {
						BlockState above = chunk.getBlockState(pos.set(wx, y + 1, wz));
						if (above.is(Blocks.SNOW)) {
							chunk.setBlockState(pos, SiaBlockPalette.AIR_STATE, false);
						}
					}
				}
			}
		}
	}
}
