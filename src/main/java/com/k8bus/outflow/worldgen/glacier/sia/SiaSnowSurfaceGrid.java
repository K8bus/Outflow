package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.region.NanoRegion;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Zbiera siatkę powierzchniową 28×28 (16×16 chunka + 6-blokowy margines) oraz maski stoków,
 * koron drzew, krawędzi klifów, granic śnieg/lód i 3-blokowego fartucha śnieżnego na nagim lodzie
 * dla Etapu 2 wygładzania śniegu.
 */
final class SiaSnowSurfaceGrid {
	static final int M = 6; // 6-blokowy margines (3 bloki na fartuch śniegu na lodzie + 3 przebiegi wygładzania = 100% bezszwowość granic 16x16)
	static final int W = 16 + M * 2;

	float[] h = new float[W * W];
	final float[] origH = new float[W * W];
	final boolean[] valid = new boolean[W * W];
	final boolean[] canSmooth = new boolean[W * W];
	final boolean[] solidOrSnow = new boolean[W * W];
	final boolean[] canLowerSolid = new boolean[W * W];
	final boolean[] isGlacierCol = new boolean[W * W];
	final boolean[] isBareIceCol = new boolean[W * W];
	final boolean[] canIceApron = new boolean[W * W];
	final boolean[] iceApron = new boolean[W * W];
	final float[] iceApronDist = new float[W * W];
	final boolean[] glacierSnowSurface = new boolean[W * W];
	final boolean[] isSheerCliffCol = new boolean[W * W];
	final boolean[] isThrustCliffCol = new boolean[W * W];
	final boolean[] isCrevasseCol = new boolean[W * W];
	final boolean[] snowZone = new boolean[W * W];
	final boolean[] underCanopy = new boolean[W * W];
	final int[] origSolidY = new int[W * W];
	final int[] origTopBlockY = new int[W * W];
	final int[] origLayers = new int[W * W];
	boolean anySmoothable;

	float[] slope;
	float[] openSnow;
	float[] canopyOpen;
	float[] cliffEdge;
	float[] crevasseEdge;
	float[] iceBorderEdge;
	float[] minAdjacentBareIceFloor;

	private SiaSnowSurfaceGrid() {
	}

	static SiaSnowSurfaceGrid build(
			WorldGenLevel level,
			ChunkAccess centerChunk,
			RegionPos.RegionContext regionCtx,
			NanoRegion centerNano,
			SiaGlacierField sia,
			boolean hasSia,
			int chunkMinX,
			int chunkMinZ,
			int minY,
			int maxY,
			List<BoundingBox> structureBoxes,
			SiaColumnSample sample,
			BlockPos.MutableBlockPos pos
	) {
		SiaSnowSurfaceGrid g = new SiaSnowSurfaceGrid();
		int lastNeighborChunkX = Integer.MIN_VALUE;
		int lastNeighborChunkZ = Integer.MIN_VALUE;
		NanoRegion lastNeighborNano = null;
		SiaGlacierField lastNeighborSia = null;
		int seaLevel = level.getSeaLevel();

		for (int gz = 0; gz < W; gz++) {
			int wz = chunkMinZ + gz - M;
			int cZ = wz >> 4;
			for (int gx = 0; gx < W; gx++) {
				int wx = chunkMinX + gx - M;
				int cX = wx >> 4;
				int idx = gz * W + gx;
				boolean inCenter = gx >= M && gx < M + 16 && gz >= M && gz < M + 16;
				if (!inCenter && !level.hasChunk(cX, cZ)) {
					continue;
				}
				ChunkAccess c = inCenter ? centerChunk : level.getChunk(cX, cZ);
				NanoRegion colNano;
				if (inCenter) {
					colNano = centerNano;
				} else {
					if (cX != lastNeighborChunkX || cZ != lastNeighborChunkZ) {
						lastNeighborChunkX = cX;
						lastNeighborChunkZ = cZ;
						lastNeighborNano = OutflowRegions.getNanoForChunk(regionCtx, cX, cZ);
						lastNeighborSia = lastNeighborNano != null ? lastNeighborNano.siaGlacier() : null;
					}
					colNano = lastNeighborNano;
				}
				boolean insideSia = hasSia && wx >= sia.minBlockX && wx <= sia.maxBlockX
						&& wz >= sia.minBlockZ && wz <= sia.maxBlockZ;
				if (insideSia) {
					sia.evaluateColumn(wx, wz, sample);
				} else if (!inCenter && lastNeighborSia != null && !lastNeighborSia.isEmpty()
						&& wx >= lastNeighborSia.minBlockX && wx <= lastNeighborSia.maxBlockX
						&& wz >= lastNeighborSia.minBlockZ && wz <= lastNeighborSia.maxBlockZ) {
					lastNeighborSia.evaluateColumn(wx, wz, sample);
				} else {
					sample.reset();
				}
				boolean nanoCrevasse = colNano != null && colNano.isCrevasseAt(wx, wz);
				boolean nanoIceShove = colNano != null && colNano.hasFlag(wx, wz, NanoRegion.FLAG_ICE_SHOVE);

				int topWs = Math.max(
						c.getHeight(Heightmap.Types.WORLD_SURFACE, wx & 15, wz & 15),
						c.getHeight(Heightmap.Types.WORLD_SURFACE_WG, wx & 15, wz & 15)
				);
				int surfY = Math.min(maxY - 2, sample.hasIce ? Math.max(topWs, sample.iceTopY + 4) : topWs);
				while (surfY < maxY - 2 && !c.getBlockState(pos.set(wx, surfY + 1, wz)).isAir()) {
					surfY++;
				}
				BlockState topState = SiaBlockPalette.AIR_STATE;
				while (surfY > minY + 2) {
					pos.set(wx, surfY, wz);
					topState = c.getBlockState(pos);
					if (!topState.isAir()) {
						break;
					}
					surfY--;
				}
				boolean topIsFluidOrAir = topState.isAir() || !topState.getFluidState().isEmpty();
				boolean glacierBody = sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf
						&& (!inCenter || surfY >= sample.iceBottomY - 4 || sample.isCrevasse);
				if (topIsFluidOrAir && (inCenter || !glacierBody)) {
					continue;
				}

				boolean isSnowLayer = !topIsFluidOrAir && topState.is(Blocks.SNOW);
				int existingLayers = isSnowLayer ? topState.getValue(SnowLayerBlock.LAYERS) : 0;
				int solidY = isSnowLayer ? surfY - 1 : surfY;
				BlockState solidState = topIsFluidOrAir ? SiaBlockPalette.AIR_STATE
						: (isSnowLayer ? c.getBlockState(pos.set(wx, solidY, wz)) : topState);
				if (!topIsFluidOrAir && !solidState.getFluidState().isEmpty() && (inCenter || !glacierBody)) {
					continue;
				}
				float exactH = topIsFluidOrAir ? (sample.topYFloat + 1.0f)
						: (isSnowLayer ? (surfY + existingLayers * 0.125f) : (surfY + 1.0f));

				boolean isGlacierMat = SiaBlockPalette.isGlacierSnowOrIce(solidState);
				boolean isFoliage = topState.is(BlockTags.LEAVES) || topState.is(BlockTags.LOGS)
						|| solidState.is(BlockTags.LEAVES) || solidState.is(BlockTags.LOGS);
				boolean isBareIceMat = SiaBlockPalette.isPureIce(solidState);

				boolean isCrevasse = sample.isCrevasse || nanoCrevasse;
				boolean suppressSnow = (sample.isThrustCliff && !sample.hasSnowSurface) || isCrevasse || sample.isMoraineStreak
						|| sample.isMeltChannel || sample.isIcefall;
				boolean hasSnowLayer = glacierBody && !suppressSnow && sample.hasSnowLayer;
				if (inCenter && glacierBody && !isFoliage && !topIsFluidOrAir
						&& sample.renderThickness >= 0.45f
						&& solidY >= sample.iceBottomY - 2 && solidY <= sample.iceTopY + 2
						&& SiaBlockPalette.isSoilOrGrass(solidState)
						&& !ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, wx, solidY, surfY, wz)) {
					BlockState healed = hasSnowLayer ? SiaBlockPalette.SNOW_BLOCK_STATE : SiaBlockPalette.PACKED_ICE_STATE;
					centerChunk.setBlockState(pos.set(wx, solidY, wz), healed, false);
					solidState = healed;
					if (!isSnowLayer) {
						topState = healed;
					}
					isGlacierMat = true;
					isBareIceMat = !hasSnowLayer;
				}
				boolean apronAllowed = glacierBody && !hasSnowLayer && !topIsFluidOrAir && !isFoliage
						&& !sample.isSheerCliff && !sample.isThrustCliff && !isCrevasse
						&& !sample.isMeltChannel && !sample.isIcefall && !sample.isMoraineStreak;

				// Dla marginesu sąsiednich chunków (!inCenter) wyznacz niezmienniczą wysokość lodowca z SIA
				if (!inCenter && glacierBody) {
					float structMask = (structureBoxes != null && !structureBoxes.isEmpty())
							? SiaStructureProtection.computeStructureMask(
									structureBoxes, wx, wz, Math.min(solidY, (int) sample.bedInterp), sample.renderThickness)
							: 1.0f;
					boolean nunatakAbove = !topIsFluidOrAir && !isGlacierMat && !isFoliage
							&& (ChunkColumnUtil.isSolidRender(solidState) || solidState.is(Blocks.POWDER_SNOW)) && solidY > sample.iceTopY;
					if (structMask >= 0.999f && !nunatakAbove) {
						float analyticTop = sample.topYFloat;
						if (sample.isSnoutEdge && !sample.isSheerCliff && !sample.isOverLake
								&& sample.lakeWaterY == SiaGlacierConfig.UNSET_LAKE && sample.renderThickness < 1.8f && !topIsFluidOrAir) {
							int gY = solidY;
							if (isGlacierMat) {
								for (int step = 0; step < 4 && gY > minY + 2; step++) {
									BlockState st = c.getBlockState(pos.set(wx, gY, wz));
									if (!SiaBlockPalette.isGlacierSnowOrIce(st) && !st.is(Blocks.SNOW)) {
										break;
									}
									gY--;
								}
							}
							float blend = (float) WorldgenMath.smoothstep(0.0, 1.8, sample.renderThickness);
							float baseY = gY + (sample.bedInterp - gY) * blend;
							analyticTop = baseY + sample.renderThickness;
						}
						if (!hasSnowLayer) {
							exactH = (int) Math.floor(analyticTop) + 1.0f;
							g.isBareIceCol[idx] = true;
							g.canIceApron[idx] = apronAllowed && solidState.getFluidState().isEmpty();
						} else {
							exactH = analyticTop + 1.0f;
							g.canSmooth[idx] = true;
							g.isSheerCliffCol[idx] = sample.isSheerCliff || sample.isThrustCliff;
						}
						g.valid[idx] = true;
						g.solidOrSnow[idx] = true;
						g.isGlacierCol[idx] = true;
						g.isThrustCliffCol[idx] = sample.isThrustCliff;
						g.isCrevasseCol[idx] = isCrevasse;
						g.glacierSnowSurface[idx] = hasSnowLayer && sample.hasSnowSurface;
						g.canLowerSolid[idx] = hasSnowLayer;
						g.h[idx] = exactH;
						g.origH[idx] = exactH;
						g.origSolidY[idx] = solidY;
						g.origTopBlockY[idx] = surfY;
						g.origLayers[idx] = existingLayers;
						continue;
					}
				}

				if (glacierBody && !hasSnowLayer) {
					// Nagi lód (wygładzony już niezależnie w Etapie 1): usuń niechcianą warstwę SNOW ze szczelin, klifów i nagiego lodu
					g.isBareIceCol[idx] = true;
					g.canIceApron[idx] = apronAllowed && isBareIceMat;
					if (isSnowLayer && (existingLayers == 1 || isCrevasse) && (isBareIceMat || sample.isThrustCliff || sample.isSheerCliff || isCrevasse)) {
						if (inCenter) {
							pos.set(wx, surfY, wz);
							centerChunk.setBlockState(pos, SiaBlockPalette.AIR_STATE, false);
						}
						exactH = solidY + 1.0f;
						isSnowLayer = false;
						existingLayers = 0;
						surfY = solidY;
					}
				} else if (glacierBody && hasSnowLayer && !isFoliage && !isBareIceMat
						&& (solidState.is(Blocks.SNOW_BLOCK) || solidState.is(Blocks.POWDER_SNOW)
						|| (isSnowLayer && ChunkColumnUtil.canSupportSnowLayer(c, pos.set(wx, solidY, wz), solidState)))) {
					boolean thinSnout = sample.isSnoutEdge && !sample.isSheerCliff && !sample.isOverLake
							&& sample.lakeWaterY == SiaGlacierConfig.UNSET_LAKE && sample.renderThickness < 1.8f;
					float idealH = sample.topYFloat + 1.0f;
					float tol = (sample.isSheerCliff || sample.isThrustCliff) ? 1.5f : 1.25f;
					if (!solidState.is(Blocks.POWDER_SNOW) && !thinSnout && Math.abs(exactH - idealH) <= tol) {
						exactH = idealH;
					} else if (isSnowLayer && existingLayers == 1 && sample.snowCapLayers == 0 && solidY == sample.iceTopY) {
						exactH = solidY + 1.0f;
					}
					g.canSmooth[idx] = true;
					g.isSheerCliffCol[idx] = sample.isSheerCliff || sample.isThrustCliff;
					if (inCenter) {
						g.anySmoothable = true;
					}
				} else if (!glacierBody && nanoCrevasse) {
					g.isCrevasseCol[idx] = true;
					if (isSnowLayer) {
						if (inCenter) {
							pos.set(wx, surfY, wz);
							centerChunk.setBlockState(pos, SiaBlockPalette.AIR_STATE, false);
						}
						isSnowLayer = false;
						existingLayers = 0;
						surfY = solidY;
					}
					exactH = solidY + 1.0f;
				} else if (!glacierBody) {
					// Stoki naturalne poza lodowcem: niezmiennicza wysokość bazowa solidY (nigdy nie zmieniamy pełnych bloków)
					if (isFoliage) {
						int minSearchY = Math.max(minY + 2, solidY - 42);
						int groundY = solidY;
						BlockState groundState = solidState;
						BlockState aboveGroundState = topState;
						int y = solidY - 1;
						BlockState prev = solidState;
						while (y >= minSearchY) {
							BlockState st = c.getBlockState(pos.set(wx, y, wz));
							if (st.isAir() || st.is(BlockTags.LEAVES) || st.is(BlockTags.LOGS)
									|| st.is(Blocks.SNOW) || st.is(Blocks.VINE)) {
								prev = st;
								y--;
								continue;
							}
							groundY = y;
							groundState = st;
							aboveGroundState = prev;
							break;
						}
						if (y < minSearchY || !groundState.getFluidState().isEmpty()) {
							continue;
						}
						g.underCanopy[idx] = true;
						isFoliage = false;
						if (!ChunkColumnUtil.isSolidRender(groundState) && !groundState.is(Blocks.POWDER_SNOW)) {
							int terrainY = groundY;
							BlockState terrainState = groundState;
							for (int step = 0; step < 2 && terrainY > minY + 2
									&& !ChunkColumnUtil.isSolidRender(terrainState) && !terrainState.is(Blocks.POWDER_SNOW); step++) {
								terrainY--;
								terrainState = c.getBlockState(pos.set(wx, terrainY, wz));
							}
							if (!terrainState.getFluidState().isEmpty()) {
								continue;
							}
							solidY = terrainY;
							solidState = terrainState;
							surfY = terrainY;
							isSnowLayer = false;
							existingLayers = 0;
							exactH = solidY + 1.0f;
							boolean nearProglacialWater = sample.isProglacialZone
									&& sample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE && solidY <= sample.lakeWaterY + 3;
							if (!sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf
									&& !nearProglacialWater && !sample.isImpoundedLake
									&& !sample.isTerminalMoraine && !sample.isOutwashGravel
									&& SiaBlockPalette.isNaturalSnowSlopeBase(solidState)
									&& !ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, wx, solidY, surfY, wz)
									&& level.getBiome(pos.set(wx, solidY + 1, wz)).value().coldEnoughToSnow(pos)) {
								g.snowZone[idx] = true;
							}
						} else {
							solidY = groundY;
							solidState = groundState;
							boolean groundHasSnow = aboveGroundState.is(Blocks.SNOW);
							boolean groundOpenAir = aboveGroundState.isAir();
							isSnowLayer = groundHasSnow;
							existingLayers = groundHasSnow ? aboveGroundState.getValue(SnowLayerBlock.LAYERS) : 0;
							surfY = groundHasSnow ? groundY + 1 : groundY;
							exactH = solidY + 1.0f;
							boolean nearProglacialWater = sample.isProglacialZone
									&& sample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE && solidY <= sample.lakeWaterY + 3;
							boolean coldAtGround = level.getBiome(pos.set(wx, solidY + 1, wz)).value()
									.coldEnoughToSnow(pos);
							boolean naturalColdGround = !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf
									&& !nearProglacialWater && !sample.isImpoundedLake
									&& !sample.isTerminalMoraine && !sample.isOutwashGravel
									&& (groundHasSnow || coldAtGround)
									&& SiaBlockPalette.isNaturalSnowSlopeBase(solidState)
									&& !ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, wx, solidY, surfY, wz);
							if (naturalColdGround) {
								g.snowZone[idx] = true;
								if ((groundOpenAir || groundHasSnow)
										&& (solidState.is(Blocks.POWDER_SNOW)
										|| ChunkColumnUtil.canSupportSnowLayer(c, pos.set(wx, solidY, wz), solidState))) {
									g.canSmooth[idx] = true;
									if (inCenter) {
										g.anySmoothable = true;
									}
								}
							}
						}
					} else if (!isSnowLayer && !ChunkColumnUtil.isSolidRender(solidState) && !solidState.is(Blocks.POWDER_SNOW)) {
						int terrainY = solidY;
						BlockState terrainState = solidState;
						for (int step = 0; step < 2 && terrainY > minY + 2
								&& !ChunkColumnUtil.isSolidRender(terrainState) && !terrainState.is(Blocks.POWDER_SNOW); step++) {
							terrainY--;
							terrainState = c.getBlockState(pos.set(wx, terrainY, wz));
						}
						if (!terrainState.getFluidState().isEmpty()) {
							continue;
						}
						solidY = terrainY;
						solidState = terrainState;
						surfY = terrainY;
						exactH = solidY + 1.0f;
						boolean nearProglacialWater = sample.isProglacialZone
								&& sample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE && solidY <= sample.lakeWaterY + 3;
						if (!sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf
								&& !nearProglacialWater && !sample.isImpoundedLake
								&& !sample.isTerminalMoraine && !sample.isOutwashGravel
								&& SiaBlockPalette.isNaturalSnowSlopeBase(solidState)
								&& !ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, wx, solidY, surfY, wz)
								&& level.getBiome(pos.set(wx, solidY + 1, wz)).value().coldEnoughToSnow(pos)) {
							g.snowZone[idx] = true;
						}
					} else {
						boolean hasSnowOnSlope = isSnowLayer || topState.is(Blocks.SNOW_BLOCK) || topState.is(Blocks.POWDER_SNOW);
						boolean nearProglacialWater = sample.isProglacialZone
								&& sample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE && solidY <= sample.lakeWaterY + 3;
						boolean coldMargin = !inCenter && !hasSnowOnSlope
								&& !c.getPersistedStatus().isOrAfter(ChunkStatus.FEATURES)
								&& SiaBlockPalette.isNaturalSnowSlopeBase(solidState)
								&& level.getBiome(pos.set(wx, solidY + 1, wz)).value()
										.coldEnoughToSnow(pos);
						if (!sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf
								&& !nearProglacialWater && !sample.isImpoundedLake
								&& !sample.isTerminalMoraine && !sample.isOutwashGravel
								&& (hasSnowOnSlope || coldMargin)
								&& SiaBlockPalette.isNaturalSnowSlopeBase(solidState)
								&& (solidState.is(Blocks.POWDER_SNOW) || ChunkColumnUtil.canSupportSnowLayer(c, pos.set(wx, solidY, wz), solidState))
								&& !ChunkColumnUtil.isInsideProtectedStructure3D(structureBoxes, wx, solidY, surfY, wz)) {
							g.canSmooth[idx] = true;
							g.snowZone[idx] = !nanoIceShove;
							if (inCenter) {
								g.anySmoothable = true;
							}
						}
						exactH = solidY + 1.0f;
					}
				}

				g.valid[idx] = true;
				g.solidOrSnow[idx] = !isFoliage && (isGlacierMat || isSnowLayer
						|| ChunkColumnUtil.isSolidRender(solidState) || solidState.is(Blocks.POWDER_SNOW));
				g.isGlacierCol[idx] = glacierBody;
				g.isThrustCliffCol[idx] = sample.isThrustCliff;
				g.isCrevasseCol[idx] = isCrevasse;
				g.glacierSnowSurface[idx] = hasSnowLayer && sample.hasSnowSurface;
				g.canLowerSolid[idx] = hasSnowLayer && (solidState.is(Blocks.SNOW_BLOCK) || solidState.is(Blocks.POWDER_SNOW));
				g.h[idx] = exactH;
				g.origH[idx] = exactH;
				g.origSolidY[idx] = solidY;
				g.origTopBlockY[idx] = surfY;
				g.origLayers[idx] = existingLayers;
			}
		}

		// Fartuch śnieżny na pierwszych 2-3 blokach nagiego lodu tuż przy czapie śnieżnej
		for (int gz = 3; gz < W - 3; gz++) {
			int row = gz * W;
			for (int gx = 3; gx < W - 3; gx++) {
				int idx = row + gx;
				if (!g.canIceApron[idx] || g.isCrevasseCol[idx]) continue;
				float bestDistSq = 100.0f;
				for (int dz = -3; dz <= 3; dz++) {
					int nRow = (gz + dz) * W;
					for (int dx = -3; dx <= 3; dx++) {
						int dSq = dx * dx + dz * dz;
						if (dSq == 0 || dSq > 10 || dSq >= bestDistSq) continue;
						if (dSq > 2 && g.isCrevasseCol[(gz + (dz / 2)) * W + (gx + (dx / 2))]) continue;
						int nIdx = nRow + (gx + dx);
						if (g.isGlacierCol[nIdx] && !g.isBareIceCol[nIdx] && g.canSmooth[nIdx]) {
							bestDistSq = dSq;
						}
					}
				}
				if (bestDistSq <= 10.0f) {
					g.iceApron[idx] = true;
					g.iceApronDist[idx] = (float) Math.sqrt(bestDistSq);
					if (gx >= M && gx < M + 16 && gz >= M && gz < M + 16) {
						g.anySmoothable = true;
					}
				}
			}
		}

		if (g.anySmoothable) {
			g.computeMasks();
		}
		return g;
	}

	private void computeMasks() {
		float[] slope = new float[W * W];
		float[] nextSlope = new float[W * W];
		float[] openSnow = new float[W * W];
		float[] nextOpenSnow = new float[W * W];
		float[] canopyOpen = new float[W * W];
		float[] nextCanopyOpen = new float[W * W];
		for (int i = 0; i < W * W; i++) {
			openSnow[i] = snowZone[i] ? 1.0f : 0.0f;
			canopyOpen[i] = underCanopy[i] ? 0.60f : 1.0f;
		}
		for (int op = 0; op < 2; op++) {
			System.arraycopy(openSnow, 0, nextOpenSnow, 0, W * W);
			System.arraycopy(canopyOpen, 0, nextCanopyOpen, 0, W * W);
			int oLo = op + 1;
			int oHi = W - 1 - op;
			for (int gz = oLo; gz < oHi; gz++) {
				int row = gz * W;
				for (int gx = oLo; gx < oHi; gx++) {
					int idx = row + gx;
					if (isGlacierCol[idx] || !snowZone[idx]) continue;
					float oSum = openSnow[idx] * 2.0f;
					float cSum = canopyOpen[idx] * 2.0f;
					float oWSum = 2.0f;
					for (int dz = -1; dz <= 1; dz++) {
						int nRow = (gz + dz) * W;
						for (int dx = -1; dx <= 1; dx++) {
							if (dx == 0 && dz == 0) continue;
							float wt = (dx == 0 || dz == 0) ? 2.0f : 1.0f;
							oSum += openSnow[nRow + (gx + dx)] * wt;
							cSum += canopyOpen[nRow + (gx + dx)] * wt;
							oWSum += wt;
						}
					}
					nextOpenSnow[idx] = oSum / oWSum;
					nextCanopyOpen[idx] = cSum / oWSum;
				}
			}
			float[] oTmp = openSnow;
			openSnow = nextOpenSnow;
			nextOpenSnow = oTmp;
			float[] cTmp = canopyOpen;
			canopyOpen = nextCanopyOpen;
			nextCanopyOpen = cTmp;
		}

		for (int gz = 1; gz < W - 1; gz++) {
			int row = gz * W;
			for (int gx = 1; gx < W - 1; gx++) {
				int idx = row + gx;
				if (!valid[idx] || !solidOrSnow[idx] || isGlacierCol[idx]) continue;
				float cur = origH[idx];
				boolean step = false;
				for (int dz = -1; dz <= 1 && !step; dz++) {
					int nRow = (gz + dz) * W;
					for (int dx = -1; dx <= 1; dx++) {
						if (dx == 0 && dz == 0) continue;
						int nIdx = nRow + (gx + dx);
						if (!valid[nIdx] || !solidOrSnow[nIdx]) continue;
						float diff = Math.abs(origH[nIdx] - cur);
						if (diff > 0.5f && diff <= 2.05f) {
							step = true;
							break;
						}
					}
				}
				slope[idx] = step ? 1.0f : 0.0f;
			}
		}
		for (int sp = 0; sp < 2; sp++) {
			System.arraycopy(slope, 0, nextSlope, 0, W * W);
			int sLo = sp + 2;
			int sHi = W - 2 - sp;
			for (int gz = sLo; gz < sHi; gz++) {
				int row = gz * W;
				for (int gx = sLo; gx < sHi; gx++) {
					int idx = row + gx;
					if (!valid[idx] || !solidOrSnow[idx] || isGlacierCol[idx]) continue;
					float sSum = slope[idx] * 2.0f;
					float sWSum = 2.0f;
					for (int dz = -1; dz <= 1; dz++) {
						int nRow = (gz + dz) * W;
						for (int dx = -1; dx <= 1; dx++) {
							if (dx == 0 && dz == 0) continue;
							int nIdx = nRow + (gx + dx);
							if (!valid[nIdx] || !solidOrSnow[nIdx]) continue;
							float wt = (dx == 0 || dz == 0) ? 2.0f : 1.0f;
							sSum += slope[nIdx] * wt;
							sWSum += wt;
						}
					}
					nextSlope[idx] = sSum / sWSum;
				}
			}
			float[] sTmp = slope;
			slope = nextSlope;
			nextSlope = sTmp;
		}

		float[] cliffEdge = new float[W * W];
		for (int i = 0; i < W * W; i++) {
			if (isSheerCliffCol[i]) {
				cliffEdge[i] = 1.0f;
			}
		}
		for (int gz = 1; gz < W - 1; gz++) {
			int row = gz * W;
			for (int gx = 1; gx < W - 1; gx++) {
				int idx = row + gx;
				if (cliffEdge[idx] > 0.0f || !isGlacierCol[idx] || isBareIceCol[idx] || !valid[idx] || !solidOrSnow[idx]) continue;
				boolean nearSheer = false;
				for (int dz = -1; dz <= 1 && !nearSheer; dz++) {
					int nRow = (gz + dz) * W;
					for (int dx = -1; dx <= 1; dx++) {
						int nIdx = nRow + (gx + dx);
						if (isSheerCliffCol[nIdx] || isThrustCliffCol[nIdx]) {
							nearSheer = true;
							break;
						}
					}
				}
				if (nearSheer) {
					cliffEdge[idx] = 0.65f;
				}
			}
		}

		float[] crevasseEdge = new float[W * W];
		for (int gz = 1; gz < W - 1; gz++) {
			int row = gz * W;
			for (int gx = 1; gx < W - 1; gx++) {
				int idx = row + gx;
				if (!isGlacierCol[idx] || isBareIceCol[idx] || !canSmooth[idx] || isCrevasseCol[idx]) continue;
				boolean nearCrevasse = false;
				for (int dz = -1; dz <= 1 && !nearCrevasse; dz++) {
					int nRow = (gz + dz) * W;
					for (int dx = -1; dx <= 1; dx++) {
						if (dx == 0 && dz == 0) continue;
						if (isCrevasseCol[nRow + (gx + dx)]) {
							nearCrevasse = true;
							break;
						}
					}
				}
				if (nearCrevasse) {
					crevasseEdge[idx] = 1.0f;
				}
			}
		}

		float[] iceBorderEdge = new float[W * W];
		float[] minAdjacentBareIceFloor = new float[W * W];
		for (int gz = 1; gz < W - 1; gz++) {
			int row = gz * W;
			for (int gx = 1; gx < W - 1; gx++) {
				int idx = row + gx;
				minAdjacentBareIceFloor[idx] = Float.NEGATIVE_INFINITY;
				if (!isGlacierCol[idx] || isBareIceCol[idx] || !canSmooth[idx]) continue;
				boolean touchesBareIce = false;
				float maxSameLevelIce = Float.NEGATIVE_INFINITY;
				for (int dz = -1; dz <= 1; dz++) {
					int nRow = (gz + dz) * W;
					for (int dx = -1; dx <= 1; dx++) {
						if (dx == 0 && dz == 0) continue;
						int nIdx = nRow + (gx + dx);
						if (isBareIceCol[nIdx] && !isCrevasseCol[nIdx] && !isSheerCliffCol[nIdx] && !isThrustCliffCol[nIdx]) {
							touchesBareIce = true;
							if (origH[nIdx] <= origH[idx] + 0.125f && origH[nIdx] > maxSameLevelIce) {
								maxSameLevelIce = origH[nIdx];
							}
						}
					}
				}
				if (touchesBareIce) {
					iceBorderEdge[idx] = 1.0f;
					minAdjacentBareIceFloor[idx] = maxSameLevelIce;
				}
			}
		}

		this.slope = slope;
		this.openSnow = openSnow;
		this.canopyOpen = canopyOpen;
		this.cliffEdge = cliffEdge;
		this.crevasseEdge = crevasseEdge;
		this.iceBorderEdge = iceBorderEdge;
		this.minAdjacentBareIceFloor = minAdjacentBareIceFloor;
	}
}
