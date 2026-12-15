package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.region.NanoRegion;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Etap 1 dwuwarstwowego wygładzania lodowca: niezależne 2D wygładzanie wyłącznie warstwy lodu
 * (rdzenia lodowca {@code BLUE_ICE / PACKED_ICE / ICE}) względem sąsiednich kolumn lodu,
 * z przymusowym zaokrąglaniem krawędzi klifów cielenia ({@code isSheerCliff}).
 */
final class SiaIceLayerPostSmoother {
	private SiaIceLayerPostSmoother() {
	}

	/**
	 * Wygładza wyłącznie rdzeń lodowy i zwraca tablicę 16×16 finalnych wysokości Y górnego bloku lodu
	 * w bieżącym chunku (lub {@link Integer#MIN_VALUE}, gdy kolumna nie posiada rdzenia lodowego).
	 */
	static int[] smoothGlacierIceLayerInChunk(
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
			List<BoundingBox> structureBoxes
	) {
		final int M = 3;
		final int W = 16 + M * 2;
		int[] finalIceTopY = new int[16 * 16];
		Arrays.fill(finalIceTopY, Integer.MIN_VALUE);

		float[] iceH = new float[W * W];
		float[] origIceH = new float[W * W];
		float[] nextIceH = new float[W * W];
		boolean[] validIce = new boolean[W * W];
		boolean[] canSmoothIce = new boolean[W * W];
		boolean[] iceSheerCliff = new boolean[W * W];
		boolean[] hasSnowAbove = new boolean[W * W];
		int[] origIceY = new int[W * W];

		SiaColumnSample sample = new SiaColumnSample();
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		int lastNeighborChunkX = Integer.MIN_VALUE;
		int lastNeighborChunkZ = Integer.MIN_VALUE;
		NanoRegion lastNeighborNano = null;
		SiaGlacierField lastNeighborSia = null;
		boolean anyIceSmoothable = false;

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

				boolean glacierBody = sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf;
				if (!glacierBody) {
					continue;
				}
				boolean isCrevasse = sample.isCrevasse || (colNano != null && colNano.isCrevasseAt(wx, wz));

				int topWs = Math.max(
						c.getHeight(Heightmap.Types.WORLD_SURFACE, wx & 15, wz & 15),
						c.getHeight(Heightmap.Types.WORLD_SURFACE_WG, wx & 15, wz & 15)
				);
				int surfY = Math.min(maxY - 2, Math.max(topWs, sample.iceTopY + 4));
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
				boolean isSnowLayer = !topIsFluidOrAir && topState.is(Blocks.SNOW);
				int solidY = isSnowLayer ? surfY - 1 : surfY;
				BlockState solidState = topIsFluidOrAir ? SiaBlockPalette.AIR_STATE
						: (isSnowLayer ? c.getBlockState(pos.set(wx, solidY, wz)) : topState);
				boolean isGlacierMat = SiaBlockPalette.isGlacierSnowOrIce(solidState);
				boolean isFoliage = topState.is(BlockTags.LEAVES) || topState.is(BlockTags.LOGS)
						|| solidState.is(BlockTags.LEAVES) || solidState.is(BlockTags.LOGS);
				boolean suppressSnow = (sample.isThrustCliff && !sample.hasSnowSurface) || isCrevasse || sample.isMoraineStreak
						|| sample.isMeltChannel || sample.isIcefall;
				boolean expectedSnowLayer = !suppressSnow && sample.hasSnowLayer;

				// Dla marginesu sąsiednich chunków (!inCenter) wyznacz niezmienniczą wysokość warstwy lodu wprost z SIA
				if (!inCenter) {
					float structMask = (structureBoxes != null && !structureBoxes.isEmpty())
							? SiaStructureProtection.computeStructureMask(
									structureBoxes, wx, wz, Math.min(solidY, (int) sample.bedInterp), sample.renderThickness)
							: 1.0f;
					boolean nunatakAbove = !topIsFluidOrAir && !isGlacierMat && !isFoliage
							&& ChunkColumnUtil.isSolidRender(solidState) && solidY > sample.iceCoreTopY;
					if (structMask >= 0.999f && !nunatakAbove) {
						int analyticIceY = (sample.isThrustCliff && !expectedSnowLayer) ? sample.iceTopY : sample.iceCoreTopY;
						boolean hasIceCore = analyticIceY >= sample.iceBottomY;
						if (sample.isSnoutEdge && !sample.isSheerCliff && !sample.isOverLake
								&& sample.lakeWaterY == SiaGlacierConfig.UNSET_LAKE && sample.renderThickness < 1.8f) {
							if (expectedSnowLayer) {
								hasIceCore = false;
							} else if (!topIsFluidOrAir) {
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
								analyticIceY = (int) Math.floor(baseY + sample.renderThickness);
								hasIceCore = analyticIceY > gY;
							}
						} else if (expectedSnowLayer && !sample.isOverLake && analyticIceY <= (int) Math.floor(sample.bedInterp)) {
							hasIceCore = false;
						}
						if (hasIceCore) {
							float hVal = analyticIceY + 1.0f;
							validIce[idx] = true;
							canSmoothIce[idx] = !isCrevasse && !sample.isThrustCliff;
							iceSheerCliff[idx] = sample.isSheerCliff && !isCrevasse;
							iceH[idx] = hVal;
							origIceH[idx] = hVal;
							origIceY[idx] = analyticIceY;
							hasSnowAbove[idx] = expectedSnowLayer;
						}
						continue;
					}
				}

				if (topIsFluidOrAir) {
					continue;
				}

				// Zlokalizuj rzeczywisty strop warstwy lodu pod ewentualną pokrywą SNOW / SNOW_BLOCK
				int foundIceY = Integer.MIN_VALUE;
				boolean sawSnowBlock = false;
				if (sample.isThrustCliff && !expectedSnowLayer) {
					int checkY = isSnowLayer ? solidY : surfY;
					BlockState wallTop = isSnowLayer ? solidState : topState;
					if (SiaBlockPalette.isGlacierSnowOrIce(wallTop)) {
						foundIceY = checkY;
					}
				} else {
					int scanY = surfY;
					for (int step = 0; step < 9 && scanY > minY + 2; step++) {
						BlockState st = c.getBlockState(pos.set(wx, scanY, wz));
						if (st.is(Blocks.SNOW)) {
							scanY--;
							continue;
						}
						if (st.is(Blocks.SNOW_BLOCK) || st.is(Blocks.POWDER_SNOW)) {
							sawSnowBlock = true;
							scanY--;
							continue;
						}
						if (SiaBlockPalette.isPureIce(st)) {
							foundIceY = scanY;
						}
						break;
					}
				}
				if (foundIceY == Integer.MIN_VALUE) {
					continue;
				}
				if (inCenter) {
					finalIceTopY[(gz - M) * 16 + (gx - M)] = foundIceY;
				}

				float hVal = foundIceY + 1.0f;
				validIce[idx] = true;
				origIceY[idx] = foundIceY;
				iceH[idx] = hVal;
				origIceH[idx] = hVal;
				hasSnowAbove[idx] = sawSnowBlock;
				if (!isFoliage && !isCrevasse && !sample.isThrustCliff) {
					canSmoothIce[idx] = true;
					iceSheerCliff[idx] = sample.isSheerCliff;
					if (inCenter) {
						anyIceSmoothable = true;
					}
				}
			}
		}

		if (!anyIceSmoothable) {
			return finalIceTopY;
		}

		// Maska przymusowego wzmocnionego zaokrąglania krawędzi klifów cielenia na warstwie lodu
		float[] iceCliffEdge = new float[W * W];
		for (int i = 0; i < W * W; i++) {
			if (iceSheerCliff[i]) {
				iceCliffEdge[i] = 1.0f;
			}
		}
		for (int gz = 1; gz < W - 1; gz++) {
			int row = gz * W;
			for (int gx = 1; gx < W - 1; gx++) {
				int idx = row + gx;
				if (iceCliffEdge[idx] > 0.0f || !validIce[idx]) continue;
				boolean nearSheer = false;
				for (int dz = -1; dz <= 1 && !nearSheer; dz++) {
					int nRow = (gz + dz) * W;
					for (int dx = -1; dx <= 1; dx++) {
						if (iceSheerCliff[nRow + (gx + dx)]) {
							nearSheer = true;
							break;
						}
					}
				}
				if (nearSheer) {
					iceCliffEdge[idx] = 0.65f;
				}
			}
		}

		// 3 przebiegi wygładzania 2D z zawężającym się oknem [1..W-2] -> [2..W-3] -> [3..W-4] (wyłącznie lód z lodem)
		for (int pass = 0; pass < 3; pass++) {
			System.arraycopy(iceH, 0, nextIceH, 0, W * W);
			int lo = pass + 1;
			int hi = W - 1 - pass;
			for (int gz = lo; gz < hi; gz++) {
				int row = gz * W;
				for (int gx = lo; gx < hi; gx++) {
					int idx = row + gx;
					if (!canSmoothIce[idx]) continue;
					float cur = iceH[idx];
					boolean sheerCol = iceSheerCliff[idx];
					float ce = iceCliffEdge[idx];
					float centerW = 3.5f - 2.5f * ce;
					float maxDiff = sheerCol ? 2.25f : (1.5f + 0.75f * ce);
					float sum = cur * centerW;
					float wSum = centerW;
					for (int dz = -1; dz <= 1; dz++) {
						int nRow = (gz + dz) * W;
						for (int dx = -1; dx <= 1; dx++) {
							if (dx == 0 && dz == 0) continue;
							int nIdx = nRow + (gx + dx);
							boolean ortho = (dx == 0 || dz == 0);
							if (!validIce[nIdx]) {
								if (sheerCol) {
									float wt = ortho ? 1.35f : 0.65f;
									sum += (cur - 1.15f) * wt;
									wSum += wt;
								}
								continue;
							}
							// Nie obniżaj odsłoniętego nagiego lodu przez niższy rdzeń zakryty blokami śniegu (zero dołków 1x1 na styku)
							if (!hasSnowAbove[idx] && hasSnowAbove[nIdx]) {
								continue;
							}
							float nh = iceH[nIdx];
							float diff = Math.abs(nh - cur);
							if (diff > maxDiff) {
								if (sheerCol && cur - nh > maxDiff) {
									float wt = ortho ? 1.35f : 0.65f;
									sum += (cur - 1.15f) * wt;
									wSum += wt;
								}
								continue;
							}
							float wt = ortho ? 2.0f : 1.0f;
							sum += nh * wt;
							wSum += wt;
						}
					}
					float avg = sum / wSum;
					float lim = 0.625f + 0.375f * ce;
					nextIceH[idx] = WorldgenMath.clamp(avg, origIceH[idx] - lim, origIceH[idx] + lim);
				}
			}
			float[] tmp = iceH;
			iceH = nextIceH;
			nextIceH = tmp;
		}

		final float glacierExpRef = 0.34f;
		final double glacierExpK = 5.0;
		final double glacierExpNorm = Math.expm1(glacierExpK);

		// Zapisz wygładzony kształt wyłącznie warstwy lodu w bieżącym chunku 16x16
		for (int gz = M; gz < M + 16; gz++) {
			int wz = chunkMinZ + gz - M;
			int row = gz * W;
			for (int gx = M; gx < M + 16; gx++) {
				int idx = row + gx;
				if (!canSmoothIce[idx]) continue;
				int wx = chunkMinX + gx - M;
				int baseIceY = origIceY[idx];
				float ce = iceCliffEdge[idx];
				float lim = 0.625f + 0.375f * ce;
				float rawDelta = iceH[idx] - origIceH[idx];
				float absDelta = Math.abs(rawDelta);
				float finalH = origIceH[idx];
				if (ce >= 0.99f) {
					// Przymusowe pełne zaokrąglanie warstwy lodu na krawędzi isSheerCliff
					finalH = WorldgenMath.clamp(iceH[idx], origIceH[idx] - lim, origIceH[idx] + lim);
				} else if (absDelta > 1.0e-5f) {
					float t = Math.min(1.0f, absDelta / glacierExpRef);
					float expGain = (float) (Math.expm1(glacierExpK * t) / glacierExpNorm);
					float gain = expGain + (1.0f - expGain) * ce;
					float shapedDelta = Math.copySign(absDelta * gain, rawDelta);
					finalH = WorldgenMath.clamp(origIceH[idx] + shapedDelta, origIceH[idx] - lim, origIceH[idx] + lim);
				}

				int targetIceY = Math.round(finalH) - 1;
				int maxIceY = hasSnowAbove[idx] ? baseIceY : (baseIceY + 1);
				targetIceY = Math.max(baseIceY - 1, Math.min(maxIceY, targetIceY));
				if (targetIceY == baseIceY || targetIceY <= minY + 3 || targetIceY + 1 >= maxY - 1) {
					continue;
				}

				if (targetIceY < baseIceY) {
					BlockState curIceState = centerChunk.getBlockState(pos.set(wx, baseIceY, wz));
					BlockState belowState = centerChunk.getBlockState(pos.set(wx, targetIceY, wz));
					if (!SiaBlockPalette.isPureIce(curIceState) || !ChunkColumnUtil.isSolidRender(belowState) || !belowState.getFluidState().isEmpty()) {
						continue;
					}
					if (hasSnowAbove[idx]) {
						// Lód pod czapą śnieżną: wypełnij obniżony woksel SNOW_BLOCK, aby nie powstała pustka pod śniegiem
						pos.set(wx, baseIceY, wz);
						centerChunk.setBlockState(pos, SiaBlockPalette.SNOW_BLOCK_STATE, false);
					} else {
						pos.set(wx, baseIceY, wz);
						centerChunk.setBlockState(pos, SiaBlockPalette.AIR_STATE, false);
						BlockState above = centerChunk.getBlockState(pos.set(wx, baseIceY + 1, wz));
						if (above.is(Blocks.SNOW)) {
							centerChunk.setBlockState(pos, SiaBlockPalette.AIR_STATE, false);
						}
					}
					finalIceTopY[(gz - M) * 16 + (gx - M)] = targetIceY;
				} else {
					// Podniesienie o 1 blok wyłącznie na nagim lodzie (nigdy nie nadpisuje SNOW_BLOCK ani terenu)
					BlockState above = centerChunk.getBlockState(pos.set(wx, targetIceY, wz));
					BlockState baseIceState = centerChunk.getBlockState(pos.set(wx, baseIceY, wz));
					if ((!above.isAir() && !above.is(Blocks.SNOW)) || !SiaBlockPalette.isPureIce(baseIceState)) {
						continue;
					}
					BlockState raisedIce = baseIceState.is(Blocks.ICE) ? SiaBlockPalette.PACKED_ICE_STATE : baseIceState;
					pos.set(wx, targetIceY, wz);
					centerChunk.setBlockState(pos, raisedIce, false);
					finalIceTopY[(gz - M) * 16 + (gx - M)] = targetIceY;
				}
			}
		}

		return finalIceTopY;
	}
}
