package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.config.GlacierConfig;
import com.k8bus.outflow.config.OutflowConfig;

import com.k8bus.outflow.worldgen.region.NanoRegion;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Orkiestrator post-processingu etapu {@code TOP_LAYER_MODIFICATION} dla lodowców i stoków śnieżnych:
 * usuwanie drzew z lodowca ({@link SiaTreeRemover}), Etap 1 wygładzania rdzenia lodowego
 * ({@link SiaIceLayerPostSmoother}) oraz Etap 2 3-przebiegowego wygładzania warstw śniegu 1..7.
 */
final class SiaSnowPostSmoother {
	private SiaSnowPostSmoother() {
	}

	static void smoothGlacierSnowInChunk(
			WorldGenLevel level,
			ChunkGenerator chunkGenerator,
			int chunkX,
			int chunkZ
	) {
		if (!(level.getLevel() instanceof ServerLevel serverLevel)) {
			return;
		}
		ChunkAccess centerChunk = level.getChunk(chunkX, chunkZ);
		int highestSection = centerChunk.getHighestFilledSectionIndex();
		LevelChunkSection[] centerSections = centerChunk.getSections();
		boolean hasSnowInChunk = false;
		boolean hasTreeBlocksInChunk = false;
		for (int i = 0; i <= highestSection; i++) {
			LevelChunkSection sec = centerSections[i];
			if (sec.hasOnlyAir()) continue;
			if (!hasSnowInChunk && sec.maybeHas(SiaBlockPalette.IS_SNOW_OR_SNOW_BLOCK)) {
				hasSnowInChunk = true;
			}
			if (!hasTreeBlocksInChunk && sec.maybeHas(SiaBlockPalette.IS_LOG_OR_LEAVES)) {
				hasTreeBlocksInChunk = true;
			}
			if (hasSnowInChunk && hasTreeBlocksInChunk) {
				break;
			}
		}

		RandomState randomState = serverLevel.getChunkSource().randomState();
		RegistryAccess registryAccess = level.registryAccess();
		RegionPos.RegionContext regionCtx = RegionPos.RegionContext.of(
				registryAccess, level, chunkGenerator, randomState, level.getSeed()
		);
		NanoRegion nano = OutflowRegions.getNanoForChunk(regionCtx, chunkX, chunkZ);
		SiaGlacierField sia = nano != null ? nano.siaGlacier() : null;
		boolean hasSia = sia != null && !sia.isEmpty();
		if (!hasSia && !hasSnowInChunk && !hasTreeBlocksInChunk) {
			return;
		}

		int chunkMinX = chunkX << 4;
		int chunkMinZ = chunkZ << 4;
		int minY = centerChunk.getMinY();
		int maxY = centerChunk.getMaxY();

		// Szybki pre-scan: najpierw siatka 8×8 pola SIA, potem kolumny tylko jeśli w chunku występuje lód
		SiaColumnSample sample = new SiaColumnSample();
		boolean anyGlacier = false;
		if (hasSia && sia.hasGlacierIceInChunk(chunkMinX, chunkMinZ)) {
			for (int lx = 0; lx < 16 && !anyGlacier; lx++) {
				for (int lz = 0; lz < 16; lz++) {
					sia.evaluateColumn(chunkMinX + lx, chunkMinZ + lz, sample);
					if (sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf) {
						anyGlacier = true;
						break;
					}
				}
			}
		}
		boolean nearSia = hasSia && chunkMinX + 19 >= sia.minBlockX && chunkMinX - 4 <= sia.maxBlockX
				&& chunkMinZ + 19 >= sia.minBlockZ && chunkMinZ - 4 <= sia.maxBlockZ;
		if (!anyGlacier && !hasSnowInChunk && !(hasTreeBlocksInChunk && nearSia)) {
			return;
		}

		List<BoundingBox> structureBoxes = (hasSnowInChunk || anyGlacier || (hasTreeBlocksInChunk && nearSia))
				? SiaStructureProtection.collectNearbyStructureBoxes(level, chunkX, chunkZ, chunkMinX, chunkMinZ)
				: null;

		// Usuń drzewa wyrosłe na powierzchni lodowca w etapie VEGETAL_DECORATION przed wygładzaniem warstw śniegu
		if (hasTreeBlocksInChunk && (anyGlacier || nearSia)) {
			SiaTreeRemover.removeTreesOnGlacierInChunk(
					level, centerChunk, regionCtx, sia, hasSia, chunkMinX, chunkMinZ, minY, maxY, structureBoxes
			);
		}
		if (!anyGlacier && !hasSnowInChunk) {
			return;
		}

		GlacierConfig glacierCfg = OutflowConfig.glaciers();
		// ETAP 1: Niezależne 2D wygładzanie warstwy lodu (rdzenia lodowca) — wyłącznie lód z lodem
		int[] finalIceTopY = (anyGlacier && glacierCfg.iceLayerSmoothingEnabled)
				? SiaIceLayerPostSmoother.smoothGlacierIceLayerInChunk(
						level, centerChunk, regionCtx, nano, sia, hasSia, chunkMinX, chunkMinZ, minY, maxY, structureBoxes)
				: null;

		if (!glacierCfg.snowSmoothingEnabled) {
			return;
		}

		// ETAP 2: Zbierz siatkę 28×28 i wygładź warstwę śniegu nad już wygładzonym lodem
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		SiaSnowSurfaceGrid g = SiaSnowSurfaceGrid.build(
				level, centerChunk, regionCtx, nano, sia, hasSia, chunkMinX, chunkMinZ, minY, maxY, structureBoxes, sample, pos
		);
		if (!g.anySmoothable) {
			return;
		}

		final int M = SiaSnowSurfaceGrid.M;
		final int W = SiaSnowSurfaceGrid.W;
		float[] h = g.h;
		float[] nextH = new float[W * W];

		// 5 przebiegów zachowującego krawędzie 2D wygładzania w ramach istniejącego marginesu M=6 (aż do [M..M+15])
		for (int pass = 0; pass < 5; pass++) {
			System.arraycopy(h, 0, nextH, 0, W * W);
			int lo = (M - 4) + pass;
			int hi = W - (M - 4) - pass;
			for (int gz = lo; gz < hi; gz++) {
				int row = gz * W;
				for (int gx = lo; gx < hi; gx++) {
					int idx = row + gx;
					boolean isApron = g.iceApron[idx];
					if (!g.canSmooth[idx] && !isApron) continue;
					float cur = h[idx];
					boolean sheerCol = !isApron && g.isSheerCliffCol[idx];
					float ce = g.cliffEdge[idx];
					float crevE = isApron ? 0.0f : g.crevasseEdge[idx];
					float be = g.iceBorderEdge[idx];
					float centerW = isApron
							? (1.15f + 0.35f * Math.min(3.0f, g.iceApronDist[idx]))
							: (g.isGlacierCol[idx] ? Math.max(1.0f, 3.5f - 2.5f * ce - 1.7f * be - 0.85f * crevE) : 1.5f);
					float maxDiff = isApron ? 1.65f : (sheerCol ? 2.25f : (1.5f + 0.75f * ce));
					float sum = cur * centerW;
					float wSum = centerW;
					for (int dz = -1; dz <= 1; dz++) {
						int nRow = (gz + dz) * W;
						for (int dx = -1; dx <= 1; dx++) {
							if (dx == 0 && dz == 0) continue;
							int nIdx = nRow + (gx + dx);
							boolean ortho = (dx == 0 || dz == 0);
							if (!g.valid[nIdx] || !g.solidOrSnow[nIdx]) {
								if (sheerCol) {
									float wt = ortho ? 1.35f : 0.65f;
									sum += (cur - 0.90f) * wt;
									wSum += wt;
								}
								continue;
							}
							float nh = h[nIdx];
							float diff = Math.abs(nh - cur);
							if (diff > maxDiff) {
								if (!isApron && !g.isGlacierCol[idx] && diff <= 2.05f && nh > cur) {
									float wt = ortho ? 0.55f : 0.25f;
									sum += (cur + 1.0f) * wt;
									wSum += wt;
								} else if (sheerCol && cur - nh > maxDiff) {
									float wt = ortho ? 1.35f : 0.65f;
									sum += (cur - 0.90f) * wt;
									wSum += wt;
								} else if (!isApron && g.isGlacierCol[idx] && g.isCrevasseCol[nIdx] && cur - nh > maxDiff) {
									float wt = ortho ? 1.10f : 0.55f;
									sum += (cur - 0.65f) * wt;
									wSum += wt;
								} else if (!isApron && g.isGlacierCol[idx] && (g.isThrustCliffCol[nIdx] || g.isSheerCliffCol[nIdx]) && cur - nh > maxDiff) {
									float wt = ortho ? 1.25f : 0.60f;
									sum += (cur - 0.80f) * wt;
									wSum += wt;
								}
								continue;
							}
							float wt = (g.isGlacierCol[idx] && !isApron && g.isBareIceCol[nIdx] && !g.iceApron[nIdx]
									&& !g.isCrevasseCol[nIdx] && !g.isSheerCliffCol[nIdx] && !g.isThrustCliffCol[nIdx])
									? (ortho ? 2.6f : 1.3f)
									: (ortho ? 2.0f : 1.0f);
							sum += nh * wt;
							wSum += wt;
						}
					}
					float avg = sum / wSum;
					if (isApron) {
						float iceH = g.origH[idx];
						float distFade = WorldgenMath.clamp(1.0f - (g.iceApronDist[idx] - 0.5f) / 3.0f, 0.0f, 1.0f);
						nextH[idx] = WorldgenMath.clamp(avg, iceH, iceH + 0.875f * distFade);
					} else if (g.isGlacierCol[idx]) {
						float lim = 0.625f + Math.max(0.375f * ce, Math.max(0.25f * be, 0.25f * crevE));
						float loH = g.origH[idx] - lim;
						float hiH = g.origH[idx] + lim;
						if (g.minAdjacentBareIceFloor[idx] > Float.NEGATIVE_INFINITY) {
							loH = Math.max(loH, Math.min(hiH, g.minAdjacentBareIceFloor[idx]));
						}
						nextH[idx] = WorldgenMath.clamp(avg, loH, hiH);
					} else {
						nextH[idx] = WorldgenMath.clamp(avg, g.origH[idx] - 0.55f, g.origH[idx] + 0.55f);
					}
				}
			}
			float[] tmp = h;
			h = nextH;
			nextH = tmp;
		}

		final float glacierExpRef = 0.34f;
		final double glacierExpK = 5.0;
		final double glacierExpNorm = Math.expm1(glacierExpK);
		final long worldSeed = level.getSeed();

		// Zapisz dokładnie wygładzone warstwy śniegu (0..7) do kolumn 16x16 bieżącego chunku
		for (int gz = M; gz < M + 16; gz++) {
			int wz = chunkMinZ + gz - M;
			int row = gz * W;
			for (int gx = M; gx < M + 16; gx++) {
				int idx = row + gx;
				boolean isApron = g.iceApron[idx];
				if (!g.canSmooth[idx] && !isApron) continue;
				int wx = chunkMinX + gx - M;
				int baseSolidY = g.origSolidY[idx];
				int prevTopY = g.origTopBlockY[idx];

				int targetSolidY;
				int targetLayers;
				if (isApron) {
					targetSolidY = baseSolidY;
					float iceH = baseSolidY + 1.0f;
					float distFade = WorldgenMath.clamp(1.0f - (g.iceApronDist[idx] - 0.5f) / 3.0f, 0.0f, 1.0f);
					float apronH = WorldgenMath.clamp(h[idx], iceH, iceH + 0.875f * distFade);
					if (apronH <= iceH + 0.01f) {
						targetLayers = 0;
					} else {
						float dither = SiaBlockPalette.computeSnowDitherEighths(wx, wz, worldSeed, 0.35f * distFade);
						targetLayers = Math.min(7, Math.max(0, Math.round((apronH - iceH) * 8.0f + dither)));
					}
				} else if (g.isGlacierCol[idx]) {
					float ce = g.cliffEdge[idx];
					float crevE = g.crevasseEdge[idx];
					float be = g.iceBorderEdge[idx];
					float lim = 0.625f + Math.max(0.375f * ce, Math.max(0.25f * be, 0.25f * crevE));
					float rawDelta = h[idx] - g.origH[idx];
					float absDelta = Math.abs(rawDelta);
					float finalH = g.origH[idx];
					if (ce >= 0.99f) {
						finalH = WorldgenMath.clamp(h[idx], g.origH[idx] - lim, g.origH[idx] + lim);
					} else if (absDelta > 1.0e-5f) {
						float t = Math.min(1.0f, absDelta / glacierExpRef);
						float expGain = (float) (Math.expm1(glacierExpK * t) / glacierExpNorm);
						float edgeBypass = Math.max(ce, Math.max(be * 0.95f, crevE * 0.75f));
						float gain = expGain + (1.0f - expGain) * edgeBypass;
						float shapedDelta = Math.copySign(absDelta * gain, rawDelta);
						finalH = WorldgenMath.clamp(g.origH[idx] + shapedDelta, g.origH[idx] - lim, g.origH[idx] + lim);
					}
					if (g.minAdjacentBareIceFloor[idx] > Float.NEGATIVE_INFINITY) {
						finalH = Math.max(finalH, Math.min(g.origH[idx] + lim, g.minAdjacentBareIceFloor[idx]));
					}
					float dither = SiaBlockPalette.computeSnowDitherEighths(wx, wz, worldSeed, ce >= 0.5f ? 0.15f : 1.0f);
					int targetEighths = Math.round(finalH * 8.0f + dither);
					if (g.minAdjacentBareIceFloor[idx] > Float.NEGATIVE_INFINITY) {
						targetEighths = Math.max(targetEighths, (int) Math.ceil(Math.min(g.origH[idx] + lim, g.minAdjacentBareIceFloor[idx]) * 8.0f));
					}
					targetSolidY = Math.floorDiv(targetEighths, 8) - 1;
					targetLayers = targetEighths - (targetSolidY + 1) * 8;
				} else {
					targetSolidY = baseSolidY;
					BlockState baseState = centerChunk.getBlockState(pos.set(wx, baseSolidY, wz));
					boolean snowBase = baseState.is(Blocks.SNOW_BLOCK) || baseState.is(Blocks.POWDER_SNOW);
					float sm = g.slope[idx];
					float open = g.openSnow[idx];
					float plainDrift = SiaBicubicSampler.computePlainSnowDrift(wx, wz, worldSeed) * open * g.canopyOpen[idx];
					float s = h[idx] - (baseSolidY + 1.0f);
					float driftOffset = s + 0.50f * sm + plainDrift * (1.0f - 0.70f * sm);
					float dither = SiaBlockPalette.computeSnowDitherEighths(wx, wz, worldSeed, Math.max(0.25f, 1.0f - 0.75f * sm));
					// Równe kubełki 1/8 (0..7) na stoku bez kumulacji na 1 i 7 oraz z pełną wysokością 0 na SNOW_BLOCK
					int rawL = (int) Math.floor(driftOffset * 8.0f + 0.5f * (1.0f - sm) + dither);
					int minL = (!snowBase && (g.origLayers[idx] > 0 || g.underCanopy[idx])) ? 1 : 0;
					targetLayers = Math.min(7, Math.max(minL, rawL));
				}
				if (targetSolidY < baseSolidY - 1) {
					targetSolidY = baseSolidY - 1;
					targetLayers = 0;
				} else if (targetSolidY > baseSolidY + 1) {
					targetSolidY = baseSolidY + 1;
					targetLayers = 7;
				}
				if (targetSolidY < baseSolidY && !g.canLowerSolid[idx]) {
					targetSolidY = baseSolidY;
					targetLayers = 0;
				}
				// Twarda izolacja warstw: wygładzanie śniegu nigdy nie może zejść w obręb rdzenia lodowego (y <= finalIceTopY)
				if (!isApron && g.isGlacierCol[idx] && finalIceTopY != null) {
					int iceFloor = finalIceTopY[(gz - M) * 16 + (gx - M)];
					if (iceFloor != Integer.MIN_VALUE && targetSolidY < iceFloor + 1) {
						targetSolidY = iceFloor + 1;
						targetLayers = 0;
					}
				}
				if (targetSolidY <= minY + 3 || targetSolidY + 1 >= maxY - 1) {
					continue;
				}
				if (targetSolidY < baseSolidY) {
					BlockState lowerState = centerChunk.getBlockState(pos.set(wx, targetSolidY, wz));
					boolean lowerIsPowder = lowerState.is(Blocks.POWDER_SNOW);
					if ((g.isGlacierCol[idx] && SiaBlockPalette.isPureIce(lowerState))
							|| (!lowerState.isSolidRender() && !lowerIsPowder) || !lowerState.getFluidState().isEmpty()
							|| (!lowerIsPowder && !SiaBlockPalette.isGlacierSnowOrIce(lowerState) && !ChunkColumnUtil.canSupportSnowLayer(centerChunk, pos, lowerState))) {
						targetSolidY = baseSolidY;
						targetLayers = 0;
					}
				}
				if (targetSolidY == baseSolidY && targetLayers == g.origLayers[idx]) {
					continue;
				}

				for (int y = baseSolidY + 1; y <= targetSolidY; y++) {
					pos.set(wx, y, wz);
					centerChunk.setBlockState(pos, SiaBlockPalette.SNOW_BLOCK_STATE, 2);
				}
				if (targetLayers > 0 || (g.isGlacierCol[idx] && !isApron && targetSolidY <= baseSolidY)) {
					pos.set(wx, targetSolidY, wz);
					BlockState support = centerChunk.getBlockState(pos);
					if (isApron && support.is(Blocks.ICE)) {
						centerChunk.setBlockState(pos, SiaBlockPalette.PACKED_ICE_STATE, 2);
						support = SiaBlockPalette.PACKED_ICE_STATE;
					}
					int maxPowderSnapLayers = g.isGlacierCol[idx] ? 4 : 2;
					if (support.is(Blocks.POWDER_SNOW) && targetLayers > 0 && targetLayers <= maxPowderSnapLayers && g.origLayers[idx] == 0) {
						targetLayers = 0;
					}
					boolean replaceDirtWithSnow = SiaBlockPalette.isSoilOrGrass(support) && g.isGlacierCol[idx];
					boolean replaceNonGlacierIce = !g.isGlacierCol[idx] && (support.is(Blocks.PACKED_ICE) || support.is(Blocks.ICE));
					if (replaceNonGlacierIce
							|| (support.is(Blocks.POWDER_SNOW) && targetLayers > 0)
							|| support.is(Blocks.SNOW)
							|| replaceDirtWithSnow) {
						centerChunk.setBlockState(pos, SiaBlockPalette.SNOW_BLOCK_STATE, 2);
						support = SiaBlockPalette.SNOW_BLOCK_STATE;
					}
					if (targetLayers > 0 && !ChunkColumnUtil.canSupportSnowLayer(centerChunk, pos, support)) {
						targetLayers = 0;
					} else if (targetLayers > 0 && support.hasProperty(BlockStateProperties.SNOWY)
							&& !support.getValue(BlockStateProperties.SNOWY)) {
						centerChunk.setBlockState(pos, support.setValue(BlockStateProperties.SNOWY, true), 2);
					}
				}
				pos.set(wx, targetSolidY + 1, wz);
				centerChunk.setBlockState(pos, targetLayers > 0 ? SiaBlockPalette.SNOW_LAYERS[targetLayers] : SiaBlockPalette.AIR_STATE, 2);
				for (int y = targetSolidY + 2; y <= prevTopY; y++) {
					pos.set(wx, y, wz);
					BlockState old = centerChunk.getBlockState(pos);
					if (old.is(Blocks.SNOW) || old.is(Blocks.SNOW_BLOCK) || old.is(Blocks.POWDER_SNOW)) {
						centerChunk.setBlockState(pos, SiaBlockPalette.AIR_STATE, 2);
					}
				}
			}
		}

		// ETAP 3: Zawietrzne nawisy śnieżne (cornices) zintegrowane z wygładzoną powierzchnią h[]
		SiaSnowCornicePlacer.placeCornicesInChunk(
				centerChunk, g, h, chunkMinX, chunkMinZ, minY, maxY, structureBoxes, worldSeed, pos
		);
		// Sople (MC 26.4) wiszące na klifach lodowcowych wyłącznie bezpośrednio pod blokiem lodu
		if (anyGlacier && hasSia) {
			SiaSnowCornicePlacer.placeIceCliffIciclesInChunk(
					centerChunk, g, sia, chunkMinX, chunkMinZ, minY, maxY, structureBoxes, worldSeed, pos
			);
		}

		// ETAP 4: Czysto fizyczny nawiew śniegu na korony drzew, dachy/ruiny, przy ścianach/pniach i w szczelinach pod okapami
		SiaWinterCanopyAndDriftPlacer.applyInChunk(
				level, centerChunk, g, chunkMinX, chunkMinZ, minY, maxY,
				hasTreeBlocksInChunk, worldSeed, pos
		);
	}
}
