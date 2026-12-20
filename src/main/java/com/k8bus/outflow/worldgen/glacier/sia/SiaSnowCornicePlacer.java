package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SpeleothemBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SpeleothemThickness;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Formuje zawietrzne nawisy śnieżne (cornices) zintegrowane z wygładzoną powierzchnią śniegu
 * z {@link SiaSnowPostSmoother} — wyłącznie na pełnych klifach cielenia nad jeziorami oraz
 * na krawędziach ostańców / płaskowyżów lodowych.
 *
 * <p>Cechy:
 * <ul>
 *   <li>Wysokość nawisu wynika bezpośrednio z <b>wygładzonej</b> wysokości {@code smoothedH}
 *       kolumny kotwicy i łagodnie opada z odległością {@code d = 1..3} w jednostkach {@code 1/8} bloku
 *       (ciągłe przejście ze stoku bez nagłych skoków ponad krawędzią klifu).</li>
 *   <li>Odrzuca wąskie otwory/mouliny ({@code isEnclosedPit}) oraz otoczenie szczelin ({@code 5×5}).</li>
 *   <li>Nigdy nie stawia luźnych, odłączonych po przekątnej sześcianów nad nagim lodem — każdy blok
 *       wymaga solidnego podparcia z sąsiedniego śniegu/lodu ({@code hasFaceSupport}).</li>
 * </ul>
 */
final class SiaSnowCornicePlacer {
	private static final int MAX_REACH = 3;
	private static final int MIN_DROP_REACH_1 = 4;
	private static final int MIN_DROP_REACH_2 = 6;
	private static final int MIN_DROP_REACH_3 = 9;
	private static final BlockState ICICLE_TIP = Blocks.ICICLE.defaultBlockState()
			.setValue(SpeleothemBlock.TIP_DIRECTION, Direction.DOWN)
			.setValue(SpeleothemBlock.THICKNESS, SpeleothemThickness.TIP)
			.setValue(SpeleothemBlock.WATERLOGGED, false);
	private static final BlockState ICICLE_FRUSTUM = Blocks.ICICLE.defaultBlockState()
			.setValue(SpeleothemBlock.TIP_DIRECTION, Direction.DOWN)
			.setValue(SpeleothemBlock.THICKNESS, SpeleothemThickness.FRUSTUM)
			.setValue(SpeleothemBlock.WATERLOGGED, false);
	private static final BlockState ICICLE_MIDDLE = Blocks.ICICLE.defaultBlockState()
			.setValue(SpeleothemBlock.TIP_DIRECTION, Direction.DOWN)
			.setValue(SpeleothemBlock.THICKNESS, SpeleothemThickness.MIDDLE)
			.setValue(SpeleothemBlock.WATERLOGGED, false);
	private static final BlockState ICICLE_BASE = Blocks.ICICLE.defaultBlockState()
			.setValue(SpeleothemBlock.TIP_DIRECTION, Direction.DOWN)
			.setValue(SpeleothemBlock.THICKNESS, SpeleothemThickness.BASE)
			.setValue(SpeleothemBlock.WATERLOGGED, false);

	private SiaSnowCornicePlacer() {
	}

	static void placeCornicesInChunk(
			ChunkAccess centerChunk,
			SiaSnowSurfaceGrid g,
			float[] smoothedH,
			int chunkMinX,
			int chunkMinZ,
			int minY,
			int maxY,
			List<BoundingBox> structureBoxes,
			long worldSeed,
			BlockPos.MutableBlockPos pos
	) {
		final int M = SiaSnowSurfaceGrid.M;
		final int W = SiaSnowSurfaceGrid.W;

		// Ten sam deterministyczny wektor wiatru świata co w SiaGlacierField
		double windAngle = ((worldSeed >>> 16) & 0xFFFFL) * (Math.PI * 2.0 / 65536.0);
		double windX = Math.cos(windAngle);
		double windZ = Math.sin(windAngle);
		double p1 = ((worldSeed >>> 24) & 255L) * 0.13;
		double p2 = ((worldSeed >>> 32) & 255L) * 0.17;

		for (int gz = M; gz < M + 16; gz++) {
			int wz = chunkMinZ + gz - M;
			int row = gz * W;
			for (int gx = M; gx < M + 16; gx++) {
				int idx = row + gx;
				int wx = chunkMinX + gx - M;

				// Nigdy nie budujemy nawisów wewnątrz ani tuż przy szczelinach / pęknięciach lodowca
				if (hasCrevasseNearby(g, gx, gz)) {
					continue;
				}

				int curTopY = (g.valid[idx] && g.solidOrSnow[idx]) ? g.origSolidY[idx] : minY;
				int hitDist = 0;
				int hitAx = 0;
				int hitAz = 0;
				int hitAnchorIdx = -1;
				float hitAnchorH = 0.0f;
				int hitAnchorY = 0;
				int hitDrop = 0;

				for (int d = 1; d <= MAX_REACH; d++) {
					int ax = gx - (int) Math.round(windX * d);
					int az = gz - (int) Math.round(windZ * d);
					if (ax < 0 || ax >= W || az < 0 || az >= W) {
						break;
					}
					int aIdx = az * W + ax;
					if (!g.valid[aIdx] || !g.solidOrSnow[aIdx]) {
						continue;
					}
					float anchorH = resolveAnchorSmoothH(g, smoothedH, aIdx);
					int anchorY = (int) Math.floor(anchorH - 0.01f);
					int drop = anchorY - curTopY;
					if (drop < MIN_DROP_REACH_1) {
						break;
					}
					if (isCorniceAnchor(g, smoothedH, ax, az, aIdx, anchorH) && !hasCrevasseNearby(g, ax, az)) {
						hitDist = d;
						hitAx = ax;
						hitAz = az;
						hitAnchorIdx = aIdx;
						hitAnchorH = anchorH;
						hitAnchorY = anchorY;
						hitDrop = drop;
					}
					break;
				}

				if (hitAnchorIdx < 0) {
					continue;
				}
				// Odrzucamy wąskie jamy, studnie (mouliny) i rozpadliny otoczone z przeciwnych stron ścianami
				if (isEnclosedPit(g, smoothedH, gx, gz, hitAnchorY)) {
					continue;
				}

				int anchorWx = chunkMinX + hitAx - M;
				int anchorWz = chunkMinZ + hitAz - M;
				int maxReach = computeAnchorMaxReach(anchorWx, anchorWz, hitDrop, windX, windZ, p1, p2);
				if (hitDist > maxReach) {
					continue;
				}

				// Płynna kontynuacja wygładzonej powierzchni kotwicy z łagodnym opadaniem nawisu w dół
				float taperDrop = switch (hitDist) {
					case 1 -> 0.125f;
					case 2 -> 0.375f;
					default -> 0.70f;
				};
				float edgeSlopeDip = (hitDist == maxReach && maxReach >= 2) ? 0.125f : 0.0f;
				float corniceTopH = hitAnchorH - taperDrop - edgeSlopeDip;
				int targetEighths = Math.round(corniceTopH * 8.0f);
				int corniceSolidY = Math.floorDiv(targetEighths, 8) - 1;
				int topLayers = targetEighths - (corniceSolidY + 1) * 8;

				if (corniceSolidY - 1 <= minY + 3 || corniceSolidY + 1 >= maxY - 1) {
					continue;
				}
				if (ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, wx, corniceSolidY - 1, corniceSolidY + 1, wz)) {
					continue;
				}

				// Wymagaj ciągłego połączenia licem (zero wiszących po przekątnej odłamanych sześcianów)
				if (hitDist == 1 && !hasCardinalAnchorSupport(g, gx, gz, hitAx, hitAz, corniceSolidY)) {
					continue;
				}

				pos.set(wx, corniceSolidY, wz);
				if (!centerChunk.getBlockState(pos).isAir()) {
					continue;
				}
				// Jeśli d >= 2, sprawdź czy przy samej ścianie (d=1) jest ciągłość lub nie wisi samoistny klocek
				if (hitDist >= 2 && !hasFaceSolidNeighbor(centerChunk, wx, corniceSolidY, wz, chunkMinX, chunkMinZ, pos)
						&& !hasCardinalAnchorSupport(g, gx, gz, hitAx, hitAz, corniceSolidY)) {
					// Przy diagonali wiatru pozwalamy, gdy sąsiad z poprzedniego kroku w stronę kotwicy leży w tym samym lub wyższym chunku
					int prevX = wx - (int) Math.round(windX);
					int prevZ = wz - (int) Math.round(windZ);
					if (prevX < chunkMinX || prevX >= chunkMinX + 16 || prevZ < chunkMinZ || prevZ >= chunkMinZ + 16) {
						// Za granicą chunka gwarantuje to deterministyczny wzór kotwicy (d=1 <= maxReach)
					} else {
						continue;
					}
				}
				centerChunk.setBlockState(pos, SiaBlockPalette.SNOW_BLOCK_STATE, 2);

				// Pogrubiona „broda” nawisu bezpośrednio przy krawędzi klifu przy większym spadku
				if (hitDist == 1 && maxReach >= 2 && hitDrop >= MIN_DROP_REACH_2) {
					pos.set(wx, corniceSolidY - 1, wz);
					if (centerChunk.getBlockState(pos).isAir()) {
						centerChunk.setBlockState(pos, SiaBlockPalette.SNOW_BLOCK_STATE, 2);
					}
				}

				// Warstwy śniegu 1..7 wynikające bezpośrednio z wygładzonej wysokości — pełna ciągłość z klifem
				if (topLayers > 0 && corniceSolidY + 1 < maxY - 1) {
					pos.set(wx, corniceSolidY + 1, wz);
					if (centerChunk.getBlockState(pos).isAir()) {
						centerChunk.setBlockState(pos, SiaBlockPalette.SNOW_LAYERS[topLayers], 2);
					}
				}
			}
		}
	}

	private static boolean isCorniceAnchor(
			SiaSnowSurfaceGrid g,
			float[] smoothedH,
			int ax,
			int az,
			int aIdx,
			float anchorH
	) {
		if (!g.isGlacierCol[aIdx] || g.isCrevasseCol[aIdx] || g.underCanopy[aIdx] || g.isBareIceCol[aIdx]) {
			return false;
		}
		if (!g.isSheerCliffCol[aIdx] && !g.isThrustCliffCol[aIdx]) {
			return false;
		}
		if (!g.glacierSnowSurface[aIdx] && !g.canSmooth[aIdx]) {
			return false;
		}
		// Wymaga co najmniej 2 sąsiednich (4-spójnych) kolumn śniegu na podobnej wygładzonej wysokości
		// — eliminuje pojedyncze rogi, zęby nad nagim lodem i strome krawędzie moulinów
		final int W = SiaSnowSurfaceGrid.W;
		int snowNeighbors = 0;
		for (int dir = 0; dir < 4; dir++) {
			int nx = ax + (dir == 0 ? 1 : (dir == 1 ? -1 : 0));
			int nz = az + (dir == 2 ? 1 : (dir == 3 ? -1 : 0));
			if (nx < 0 || nx >= W || nz < 0 || nz >= W) continue;
			int nIdx = nz * W + nx;
			if (!g.valid[nIdx] || !g.solidOrSnow[nIdx] || !g.isGlacierCol[nIdx] || g.isBareIceCol[nIdx]) continue;
			if (Math.abs(resolveAnchorSmoothH(g, smoothedH, nIdx) - anchorH) <= 1.25f) {
				snowNeighbors++;
			}
		}
		return snowNeighbors >= 2;
	}

	/**
	 * Zwraca {@code true}, gdy punkt docelowy leży wewnątrz wąskiej jamy / studni (moulina) /
	 * rozpadliny otoczonej wysokimi ścianami z dwóch przeciwnych stron w promieniu 3 bloków.
	 */
	private static boolean isEnclosedPit(SiaSnowSurfaceGrid g, float[] smoothedH, int gx, int gz, int anchorY) {
		final int W = SiaSnowSurfaceGrid.W;
		int highThreshold = anchorY - 2;
		boolean highPosX = false, highNegX = false, highPosZ = false, highNegZ = false;
		for (int d = 1; d <= 3; d++) {
			if (gx + d < W) {
				int i = gz * W + (gx + d);
				if (g.valid[i] && g.solidOrSnow[i] && resolveAnchorSmoothH(g, smoothedH, i) >= highThreshold) highPosX = true;
			}
			if (gx - d >= 0) {
				int i = gz * W + (gx - d);
				if (g.valid[i] && g.solidOrSnow[i] && resolveAnchorSmoothH(g, smoothedH, i) >= highThreshold) highNegX = true;
			}
			if (gz + d < W) {
				int i = (gz + d) * W + gx;
				if (g.valid[i] && g.solidOrSnow[i] && resolveAnchorSmoothH(g, smoothedH, i) >= highThreshold) highPosZ = true;
			}
			if (gz - d >= 0) {
				int i = (gz - d) * W + gx;
				if (g.valid[i] && g.solidOrSnow[i] && resolveAnchorSmoothH(g, smoothedH, i) >= highThreshold) highNegZ = true;
			}
		}
		return (highPosX && highNegX) || (highPosZ && highNegZ);
	}

	private static boolean hasCardinalAnchorSupport(
			SiaSnowSurfaceGrid g,
			int gx,
			int gz,
			int ax,
			int az,
			int corniceSolidY
	) {
		// Bezpośrednie połączenie 4-spójne
		if (Math.abs(gx - ax) + Math.abs(gz - az) == 1) {
			return true;
		}
		// Przy kroku diagonalnym wymagamy solidnego bloku na jednym z dwóch narożników łączących licem
		final int W = SiaSnowSurfaceGrid.W;
		int c1 = gz * W + ax;
		int c2 = az * W + gx;
		return (g.valid[c1] && g.solidOrSnow[c1] && g.origSolidY[c1] >= corniceSolidY - 1)
				|| (g.valid[c2] && g.solidOrSnow[c2] && g.origSolidY[c2] >= corniceSolidY - 1);
	}

	private static boolean hasFaceSolidNeighbor(
			ChunkAccess centerChunk,
			int wx,
			int y,
			int wz,
			int chunkMinX,
			int chunkMinZ,
			BlockPos.MutableBlockPos pos
	) {
		for (int dir = 0; dir < 4; dir++) {
			int nx = wx + (dir == 0 ? 1 : (dir == 1 ? -1 : 0));
			int nz = wz + (dir == 2 ? 1 : (dir == 3 ? -1 : 0));
			if (nx < chunkMinX || nx >= chunkMinX + 16 || nz < chunkMinZ || nz >= chunkMinZ + 16) continue;
			BlockState st = centerChunk.getBlockState(pos.set(nx, y, nz));
			if (st.isSolidRender() || st.is(Blocks.SNOW_BLOCK)) {
				return true;
			}
		}
		return false;
	}

	private static boolean hasCrevasseNearby(SiaSnowSurfaceGrid g, int cx, int cz) {
		final int W = SiaSnowSurfaceGrid.W;
		int x0 = Math.max(0, cx - 2);
		int x1 = Math.min(W - 1, cx + 2);
		int z0 = Math.max(0, cz - 2);
		int z1 = Math.min(W - 1, cz + 2);
		for (int z = z0; z <= z1; z++) {
			int r = z * W;
			for (int x = x0; x <= x1; x++) {
				if (g.isCrevasseCol[r + x]) {
					return true;
				}
			}
		}
		return false;
	}

	private static float resolveAnchorSmoothH(SiaSnowSurfaceGrid g, float[] smoothedH, int aIdx) {
		if (g.isGlacierCol[aIdx]) {
			return smoothedH[aIdx];
		}
		return g.origSolidY[aIdx] + 1.0f;
	}

	private static int computeAnchorMaxReach(
			int anchorWx,
			int anchorWz,
			int drop,
			double windX,
			double windZ,
			double p1,
			double p2
	) {
		double along = anchorWx * windX + anchorWz * windZ;
		double across = -anchorWx * windZ + anchorWz * windX;
		double wave = 0.5 + 0.5 * (
				WorldgenMath.fastSin(across * 0.14 + along * 0.05 + p1) * 0.60
						+ WorldgenMath.fastCos(across * 0.31 - along * 0.08 + p2) * 0.40
		);
		if (wave < 0.22) {
			return 0;
		}
		if (wave >= 0.84 && drop >= MIN_DROP_REACH_3) {
			return 3;
		}
		if (wave >= 0.50 && drop >= MIN_DROP_REACH_2) {
			return 2;
		}
		return 1;
	}

	/**
	 * Wiesza sople ({@link Blocks#ICICLE}, MC 26.4) na nawisach klifów lodowcowych i krawędziach
	 * szczelin — <b>wyłącznie bezpośrednio pod prawdziwym blokiem lodu</b>
	 * ({@code ICE} / {@code PACKED_ICE} / {@code BLUE_ICE}), nigdy pod śniegiem ani skałą.
	 */
	static void placeIceCliffIciclesInChunk(
			ChunkAccess centerChunk,
			SiaSnowSurfaceGrid g,
			SiaGlacierField sia,
			int chunkMinX,
			int chunkMinZ,
			int minY,
			int maxY,
			List<BoundingBox> structureBoxes,
			long worldSeed,
			BlockPos.MutableBlockPos pos
	) {
		if (sia == null || sia.isEmpty()) {
			return;
		}
		final int M = SiaSnowSurfaceGrid.M;
		final int W = SiaSnowSurfaceGrid.W;
		SiaColumnSample sample = new SiaColumnSample();
		double phase = ((worldSeed >>> 40) & 255L) * 0.19;

		for (int gz = M; gz < M + 16; gz++) {
			int wz = chunkMinZ + gz - M;
			int row = gz * W;
			for (int gx = M; gx < M + 16; gx++) {
				int idx = row + gx;
				if (!g.isGlacierCol[idx]) {
					continue;
				}
				if (!g.isSheerCliffCol[idx] && !g.isThrustCliffCol[idx] && !g.isCrevasseCol[idx]) {
					continue;
				}
				int wx = chunkMinX + gx - M;
				if (wx < sia.minBlockX || wx > sia.maxBlockX || wz < sia.minBlockZ || wz > sia.maxBlockZ) {
					continue;
				}
				sia.evaluateColumn(wx, wz, sample);
				if (!sample.hasIce) {
					continue;
				}
				int topScanY = Math.min(maxY - 2, sample.iceTopY);
				int botScanY = Math.max(minY + 3, sample.iceBottomY - 1);
				if (topScanY <= botScanY) {
					continue;
				}
				if (ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, wx, botScanY, topScanY, wz)) {
					continue;
				}

				// Szukaj przejścia: bezpośrednio powyżej czysty blok lodu, poniżej powietrze (min. 2 bloki prześwitu)
				for (int y = topScanY; y >= botScanY; y--) {
					BlockState anchor = centerChunk.getBlockState(pos.set(wx, y, wz));
					if (!SiaBlockPalette.isPureIce(anchor)) {
						continue;
					}
					BlockState below = centerChunk.getBlockState(pos.set(wx, y - 1, wz));
					if (!below.isAir()) {
						continue;
					}
					int airClear = 1;
					int maxCheck = Math.min(5, (y - 1) - (minY + 1));
					while (airClear < maxCheck && centerChunk.getBlockState(pos.set(wx, y - 1 - airClear, wz)).isAir()) {
						airClear++;
					}
					if (airClear < 2) {
						continue;
					}

					// Naturalne kępy sopli wzdłuż krawędzi nawisu (~50–60% pokrycia)
					double cluster = 0.5 + 0.5 * WorldgenMath.fastSin(wx * 0.43 + wz * 0.37 + y * 0.21 + phase);
					long h = WorldgenMath.mix64(worldSeed ^ (wx * 73856093L) ^ (wz * 19349663L) ^ (y * 83492791L));
					double rand = ((h >>> 32) & 0xFFFFL) / 65536.0;
					if (cluster * 0.65 + rand * 0.35 < 0.46) {
						y -= airClear;
						continue;
					}
					int maxLen = Math.min(4, airClear - 1);
					int len = 1 + (int) Math.floor(Math.min(0.999, cluster * 0.55 + rand * 0.45) * maxLen);
					placeIcicleChain(centerChunk, wx, y - 1, wz, len, pos);
					y -= airClear;
				}
			}
		}
	}

	private static void placeIcicleChain(
			ChunkAccess chunk,
			int wx,
			int topY,
			int wz,
			int len,
			BlockPos.MutableBlockPos pos
	) {
		for (int i = 0; i < len; i++) {
			BlockState state;
			int rem = len - 1 - i;
			if (rem == 0) {
				state = ICICLE_TIP;
			} else if (rem == 1) {
				state = ICICLE_FRUSTUM;
			} else if (i == 0) {
				state = ICICLE_BASE;
			} else {
				state = ICICLE_MIDDLE;
			}
			chunk.setBlockState(pos.set(wx, topY - i, wz), state, 2);
		}
	}
}
