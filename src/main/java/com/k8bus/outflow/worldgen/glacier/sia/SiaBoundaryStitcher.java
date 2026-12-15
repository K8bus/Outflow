package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.glacier.hydrology.GlacialHydrologyData;
import com.k8bus.outflow.worldgen.lake.LakeWaterworksCache;
import com.k8bus.outflow.worldgen.lake.ResolvedGridWaterworks;
import com.k8bus.outflow.worldgen.lake.BasinProfile;
import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import java.util.Arrays;

/**
 * Bezszwowo zszywa sąsiednie surowe pola lodowcowe SIA ({@link SiaGlacierField}) wzdłuż granic
 * regionów {@code MacroRegion}, gwarantując ciągłość C1 powierzchni lodu/śniegu i brak liniowych uskoków.
 */
final class SiaBoundaryStitcher {
	/** Szerokość strefy gładkiego wyrównywania krawędzi (4 komórki = 32 bloki w głąb każdego Macro). */
	static final int BLEND_CELLS = 4;

	private SiaBoundaryStitcher() {
	}

	/**
	 * Zszywa surowe pole {@code raw} z sąsiednimi surowymi polami Macro na granicach, gdzie występują lodowce.
	 * Nie wywołuje rekurencyjnie pól zszytych, dzięki czemu jest wolne od zakleszczeń w C2ME.
	 */
	static SiaGlacierField stitch(RegionPos.RegionContext ctx, SiaGlacierField raw) {
		if (raw == null || raw.isEmpty()) {
			return SiaGlacierField.EMPTY;
		}
		int mx = raw.macroX;
		int mz = raw.macroZ;

		SiaGlacierField fW = getRawForNeighbor(ctx, mx - 1, mz);
		SiaGlacierField fE = getRawForNeighbor(ctx, mx + 1, mz);
		SiaGlacierField fN = getRawForNeighbor(ctx, mx, mz - 1);
		SiaGlacierField fS = getRawForNeighbor(ctx, mx, mz + 1);

		boolean actW = fW != null && !fW.isEmpty() && edgeNeedsStitch(raw, fW, -1, 0);
		boolean actE = fE != null && !fE.isEmpty() && edgeNeedsStitch(raw, fE, 1, 0);
		boolean actN = fN != null && !fN.isEmpty() && edgeNeedsStitch(raw, fN, 0, -1);
		boolean actS = fS != null && !fS.isEmpty() && edgeNeedsStitch(raw, fS, 0, 1);

		if (!actW && !actE && !actN && !actS) {
			return raw;
		}

		SiaGlacierField uW = actW ? fW : null;
		SiaGlacierField uE = actE ? fE : null;
		SiaGlacierField uN = actN ? fN : null;
		SiaGlacierField uS = actS ? fS : null;

		SiaGlacierField fNW = (actW || actN) ? nonEmpty(getRawForNeighbor(ctx, mx - 1, mz - 1)) : null;
		SiaGlacierField fNE = (actE || actN) ? nonEmpty(getRawForNeighbor(ctx, mx + 1, mz - 1)) : null;
		SiaGlacierField fSW = (actW || actS) ? nonEmpty(getRawForNeighbor(ctx, mx - 1, mz + 1)) : null;
		SiaGlacierField fSE = (actE || actS) ? nonEmpty(getRawForNeighbor(ctx, mx + 1, mz + 1)) : null;

		int core = raw.coreCells;
		int storeSide = raw.storeSide;
		int area = storeSide * storeSide;
		int surfPadSide = raw.surfPadSide;

		float[] outIceH = Arrays.copyOf(raw.iceH, area);
		float[] outSurfPad = Arrays.copyOf(raw.smoothSurfPad, raw.smoothSurfPad.length);
		short[] outImpoundedW = raw.impoundedWaterY != null ? Arrays.copyOf(raw.impoundedWaterY, area) : null;
		byte[] outCalving = Arrays.copyOf(raw.calvingFactor, area);
		byte[] outCliffBack = Arrays.copyOf(raw.cliffBackDist, area);
		short[] outProglacial = Arrays.copyOf(raw.proglacialDist, area);
		short[] outProglacialPad = Arrays.copyOf(raw.proglacialPad, raw.proglacialPad.length);
		byte[] outRockDist = Arrays.copyOf(raw.rockDist, area);
		byte[] outFlowX = Arrays.copyOf(raw.flowDirX, area);
		byte[] outFlowZ = Arrays.copyOf(raw.flowDirZ, area);
		byte[] outZone = Arrays.copyOf(raw.zoneIndex, area);
		byte[] outStrain = Arrays.copyOf(raw.strainIndex, area);
		byte[] outMoraine = Arrays.copyOf(raw.moraineLoad, area);
		byte[] outSnoutMoraine = Arrays.copyOf(raw.snoutMoraine, area);
		byte[] outCollInt = Arrays.copyOf(raw.collisionIntensity, area);
		byte[] outCollSide = Arrays.copyOf(raw.collisionSide, area);

		// Wstępne wyliczenie wag Coonsa w pasie przygranicznym oraz zszycie wszystkich pól wierzchołkowych
		for (int gz = 0; gz < storeSide; gz++) {
			float wN = uN != null ? edgeWeight(gz) : 0.0f;
			float wS = uS != null ? edgeWeight(core - gz) : 0.0f;
			float wZ = Math.max(wN, wS);
			int dirZ = wN >= wS ? (wN > 0.0f ? -1 : 0) : 1;
			SiaGlacierField nZ = dirZ < 0 ? uN : (dirZ > 0 ? uS : null);

			int row = gz * storeSide;
			int surfRow = (gz + 1) * surfPadSide;
			for (int gx = 0; gx < storeSide; gx++) {
				float wW = uW != null ? edgeWeight(gx) : 0.0f;
				float wE = uE != null ? edgeWeight(core - gx) : 0.0f;
				float wX = Math.max(wW, wE);
				int dirX = wW >= wE ? (wW > 0.0f ? -1 : 0) : 1;
				if (wX <= 0.0f && wZ <= 0.0f) {
					continue;
				}
				SiaGlacierField nX = dirX < 0 ? uW : (dirX > 0 ? uE : null);
				SiaGlacierField nD = pickDiag(dirX, dirZ, fNW, fNE, fSW, fSE);

				int idx = row + gx;
				int exSelfX = dirX < 0 ? 0 : core;
				int exNbX = dirX < 0 ? core : 0;
				int ezSelfZ = dirZ < 0 ? 0 : core;
				int ezNbZ = dirZ < 0 ? core : 0;

				float bedVal = raw.bed[idx];
				float stitchedIce = Math.max(0.0f, stitchFloat(
						raw.iceH[idx],
						raw.iceH[gz * storeSide + exSelfX],
						nX != null ? nX.iceH[gz * storeSide + exNbX] : 0.0f,
						raw.iceH[ezSelfZ * storeSide + gx],
						nZ != null ? nZ.iceH[ezNbZ * storeSide + gx] : 0.0f,
						raw.iceH[ezSelfZ * storeSide + exSelfX],
						nX != null ? nX.iceH[ezSelfZ * storeSide + exNbX] : 0.0f,
						nZ != null ? nZ.iceH[ezNbZ * storeSide + exSelfX] : 0.0f,
						nD != null ? nD.iceH[ezNbZ * storeSide + exNbX] : 0.0f,
						wX, wZ
				));
				outIceH[idx] = stitchedIce;

				float stitchedSurf = stitchSurfCore(
						gx, gz, core, storeSide, raw, nX, nZ, nD,
						exSelfX, exNbX, ezSelfZ, ezNbZ, wX, wZ, bedVal
				);
				if (stitchedIce > 0.0f && stitchedSurf < bedVal) {
					stitchedSurf = bedVal;
				}
				outSurfPad[surfRow + gx + 1] = stitchedSurf;

				outCalving[idx] = stitchClampedByte(raw.calvingFactor, nX != null ? nX.calvingFactor : null,
						nZ != null ? nZ.calvingFactor : null, nD != null ? nD.calvingFactor : null,
						gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, 0, 100);
				outCliffBack[idx] = stitchClampedByte(raw.cliffBackDist, nX != null ? nX.cliffBackDist : null,
						nZ != null ? nZ.cliffBackDist : null, nD != null ? nD.cliffBackDist : null,
						gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, 0, 127);
				outRockDist[idx] = stitchClampedByte(raw.rockDist, nX != null ? nX.rockDist : null,
						nZ != null ? nZ.rockDist : null, nD != null ? nD.rockDist : null,
						gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, 0, 127);
				outZone[idx] = stitchClampedByte(raw.zoneIndex, nX != null ? nX.zoneIndex : null,
						nZ != null ? nZ.zoneIndex : null, nD != null ? nD.zoneIndex : null,
						gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, -100, 100);
				outStrain[idx] = stitchClampedByte(raw.strainIndex, nX != null ? nX.strainIndex : null,
						nZ != null ? nZ.strainIndex : null, nD != null ? nD.strainIndex : null,
						gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, 0, 100);
				outMoraine[idx] = stitchClampedByte(raw.moraineLoad, nX != null ? nX.moraineLoad : null,
						nZ != null ? nZ.moraineLoad : null, nD != null ? nD.moraineLoad : null,
						gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, 0, 100);
				outSnoutMoraine[idx] = stitchClampedByte(raw.snoutMoraine, nX != null ? nX.snoutMoraine : null,
						nZ != null ? nZ.snoutMoraine : null, nD != null ? nD.snoutMoraine : null,
						gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, 0, 100);
				outCollInt[idx] = stitchClampedByte(raw.collisionIntensity, nX != null ? nX.collisionIntensity : null,
						nZ != null ? nZ.collisionIntensity : null, nD != null ? nD.collisionIntensity : null,
						gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, 0, 100);
				outCollSide[idx] = stitchClampedByte(raw.collisionSide, nX != null ? nX.collisionSide : null,
						nZ != null ? nZ.collisionSide : null, nD != null ? nD.collisionSide : null,
						gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, -100, 100);

				float fx = stitchByte(
						raw.flowDirX, nX != null ? nX.flowDirX : null,
						nZ != null ? nZ.flowDirX : null, nD != null ? nD.flowDirX : null,
						gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, false
				);
				float fz = stitchByte(
						raw.flowDirZ, nX != null ? nX.flowDirZ : null,
						nZ != null ? nZ.flowDirZ : null, nD != null ? nD.flowDirZ : null,
						gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, false
				);
				float fLen = (float) Math.hypot(fx, fz);
				if (fLen > 127.0f) {
					float scale = 127.0f / fLen;
					fx *= scale;
					fz *= scale;
				}
				outFlowX[idx] = clampByte(Math.round(fx), -127, 127);
				outFlowZ[idx] = clampByte(Math.round(fz), -127, 127);

				float progCap = SiaGlacierConfig.PROGLACIAL_MAX_BLOCKS + 16.0f;
				float stProg = stitchProglacial(
						raw.proglacialDist,
						nX != null ? nX.proglacialDist : null,
						nZ != null ? nZ.proglacialDist : null,
						nD != null ? nD.proglacialDist : null,
						gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, progCap
				);
				outProglacial[idx] = stProg >= SiaGlacierConfig.PROGLACIAL_MAX_BLOCKS + 12.0f
						? SiaGlacierConfig.UNSET_PROGLACIAL
						: (short) Math.max(0, Math.round(stProg));

				if (outImpoundedW != null) {
					outImpoundedW[idx] = stitchImpounded(
							raw.impoundedWaterY,
							nX != null ? nX.impoundedWaterY : null,
							nZ != null ? nZ.impoundedWaterY : null,
							nD != null ? nD.impoundedWaterY : null,
							gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, bedVal
					);
				}
			}
		}

		// Zszycie zewnętrznego pierścienia 1-komórkowego w smoothSurfPad (gwarantuje dokładną zgodność Catmull-Rom C1 na granicy)
		stitchSurfPadHaloRing(core, storeSide, surfPadSide, raw, uW, uE, uN, uS, fNW, fNE, fSW, fSE, outSurfPad);

		// Kopia zszytego proglacialDist do środka proglacialPad
		int progPad = SiaGlacierConfig.PROGLACIAL_PAD_CELLS;
		int progPadSide = raw.proglacialPadSide;
		for (int gz = 0; gz < storeSide; gz++) {
			System.arraycopy(outProglacial, gz * storeSide, outProglacialPad, (gz + progPad) * progPadSide + progPad, storeSide);
		}

		// Zaktualizuj aktywność sąsiadujących przy krawędzi kafelków Nano
		boolean[] outActiveNanos = Arrays.copyOf(raw.activeNanos, raw.activeNanos.length);
		updateActiveNanosAlongEdges(raw, core, storeSide, outIceH, outProglacial, outSnoutMoraine, outImpoundedW, outActiveNanos);

		return new SiaGlacierField(
				raw.macroX,
				raw.macroZ,
				raw.profile,
				raw.worldSeed,
				raw.coreCells,
				raw.storeSide,
				raw.bed,
				outIceH,
				raw.surfPadSide,
				outSurfPad,
				raw.lakeWaterY,
				outImpoundedW,
				outCalving,
				outCliffBack,
				outProglacial,
				raw.proglacialPadSide,
				outProglacialPad,
				outRockDist,
				outFlowX,
				outFlowZ,
				outZone,
				outStrain,
				outMoraine,
				outSnoutMoraine,
				outCollInt,
				outCollSide,
				outActiveNanos,
				raw.hydrology,
				raw.glacierCellCount,
				raw.firnCellCount,
				raw.tongueCellCount,
				raw.calvingCellCount,
				raw.moraineCellCount,
				raw.impoundedCellCount,
				raw.collisionCellCount,
				raw.maxThickness,
				raw.maxTopY,
				raw.samplePeakX,
				raw.samplePeakY,
				raw.samplePeakZ,
				raw.sampleCliffX,
				raw.sampleCliffY,
				raw.sampleCliffZ,
				raw.sampleImpoundX,
				raw.sampleImpoundY,
				raw.sampleImpoundZ,
				raw.sampleCollisionX,
				raw.sampleCollisionY,
				raw.sampleCollisionZ,
				raw.computeNanos,
				raw.sampleNanos,
				raw.setupNanos,
				raw.siaLoopNanos,
				raw.impoundNanos,
				raw.postNanos
		);
	}

	private static SiaGlacierField getRawForNeighbor(RegionPos.RegionContext ctx, int nx, int nz) {
		RegionProfile profile = ctx.profile();
		int megaX = profile.macroToMega(nx);
		int megaZ = profile.macroToMega(nz);
		MegaRegion mega = MegaRegion.getOrCompute(ctx, megaX, megaZ);
		BasinProfile basinProfile = profile.basinProfile();
		int hintChunkX = profile.macroMinBlock(nx) >> 4;
		int hintChunkZ = profile.macroMinBlock(nz) >> 4;
		ResolvedGridWaterworks waterworks = LakeWaterworksCache.getResolvedGridWaterworks(
				ctx.registryAccess(),
				ctx.heightAccessor(),
				ctx.chunkGenerator(),
				ctx.randomState(),
				ctx.worldSeed(),
				nx,
				nz,
				hintChunkX,
				hintChunkZ,
				basinProfile
		);
		return SiaGlacierField.getRawOrCompute(ctx, mega, nx, nz, waterworks.neighborhoodLakes());
	}

	private static SiaGlacierField nonEmpty(SiaGlacierField f) {
		return (f == null || f.isEmpty()) ? null : f;
	}

	private static boolean edgeNeedsStitch(SiaGlacierField a, SiaGlacierField b, int dx, int dz) {
		int core = a.coreCells;
		int store = a.storeSide;
		if (dx != 0) {
			int ax = dx < 0 ? 0 : core;
			int bx = dx < 0 ? core : 0;
			for (int gz = 0; gz < store; gz++) {
				if (hasActivity(a, gz * store + ax) || hasActivity(b, gz * store + bx)) {
					return true;
				}
			}
		} else {
			int az = dz < 0 ? 0 : core;
			int bz = dz < 0 ? core : 0;
			int aRow = az * store;
			int bRow = bz * store;
			for (int gx = 0; gx < store; gx++) {
				if (hasActivity(a, aRow + gx) || hasActivity(b, bRow + gx)) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean hasActivity(SiaGlacierField f, int idx) {
		return f.iceH[idx] > 0.0f
				|| f.proglacialDist[idx] < SiaGlacierConfig.UNSET_PROGLACIAL
				|| f.snoutMoraine[idx] > 0
				|| (f.impoundedWaterY != null && f.impoundedWaterY[idx] != SiaGlacierConfig.UNSET_LAKE);
	}

	private static float edgeWeight(int distCells) {
		if (distCells >= BLEND_CELLS) {
			return 0.0f;
		}
		if (distCells <= 0) {
			return 0.5f;
		}
		float t = 1.0f - (float) distCells / (float) BLEND_CELLS;
		return 0.5f * t * t * (3.0f - 2.0f * t);
	}

	private static SiaGlacierField pickDiag(
			int dirX, int dirZ,
			SiaGlacierField nw, SiaGlacierField ne, SiaGlacierField sw, SiaGlacierField se
	) {
		if (dirX < 0 && dirZ < 0) return nw;
		if (dirX > 0 && dirZ < 0) return ne;
		if (dirX < 0 && dirZ > 0) return sw;
		if (dirX > 0 && dirZ > 0) return se;
		return null;
	}

	private static float stitchFloat(
			float self,
			float eSelfX, float eNbX,
			float eSelfZ, float eNbZ,
			float cSelf, float cX, float cZ, float cD,
			float wX, float wZ
	) {
		float dX = eNbX - eSelfX;
		float dZ = eNbZ - eSelfZ;
		float corr = cD - cX - cZ + cSelf;
		return self + wX * dX + wZ * dZ + wX * wZ * corr;
	}

	private static float stitchSurfCore(
			int gx, int gz, int core, int storeSide,
			SiaGlacierField raw, SiaGlacierField nX, SiaGlacierField nZ, SiaGlacierField nD,
			int exSelfX, int exNbX, int ezSelfZ, int ezNbZ,
			float wX, float wZ, float fallbackBed
	) {
		float self = rawSurf(raw, gx, gz, fallbackBed);
		float eSelfX = rawSurf(raw, exSelfX, gz, fallbackBed);
		float eNbX = nX != null ? rawSurf(nX, exNbX, gz, eSelfX) : eSelfX;
		float eSelfZ = rawSurf(raw, gx, ezSelfZ, fallbackBed);
		float eNbZ = nZ != null ? rawSurf(nZ, gx, ezNbZ, eSelfZ) : eSelfZ;
		float cSelf = rawSurf(raw, exSelfX, ezSelfZ, fallbackBed);
		float cX = nX != null ? rawSurf(nX, exNbX, ezSelfZ, cSelf) : cSelf;
		float cZ = nZ != null ? rawSurf(nZ, exSelfX, ezNbZ, cSelf) : cSelf;
		float cD = (nD != null) ? rawSurf(nD, exNbX, ezNbZ, cSelf)
				: (nX != null && nZ != null ? 0.5f * (cX + cZ) : (nX != null ? cX : (nZ != null ? cZ : cSelf)));
		return stitchFloat(self, eSelfX, eNbX, eSelfZ, eNbZ, cSelf, cX, cZ, cD, wX, wZ);
	}

	private static float rawSurf(SiaGlacierField f, int gx, int gz, float fallback) {
		if (f == null || f.smoothSurfPad == null) {
			return fallback;
		}
		int s = f.surfPadSide;
		return f.smoothSurfPad[(gz + 1) * s + (gx + 1)];
	}

	/**
	 * Wylicza dokładną zszytą wartość powierzchni dla zewnętrznego 1-komórkowego pierścienia
	 * {@code smoothSurfPad} (indeksy {@code -1} i {@code core + 1}), odwołując się symetrycznie
	 * do właściwego sąsiada na komórce oddalonej o 1 od granicy.
	 */
	private static void stitchSurfPadHaloRing(
			int core,
			int storeSide,
			int surfPadSide,
			SiaGlacierField raw,
			SiaGlacierField uW, SiaGlacierField uE, SiaGlacierField uN, SiaGlacierField uS,
			SiaGlacierField fNW, SiaGlacierField fNE, SiaGlacierField fSW, SiaGlacierField fSE,
			float[] outSurfPad
	) {
		float w1 = edgeWeight(1);
		// Północny pas zewnętrzny (gz = -1 -> w uN to gz' = core - 1)
		if (uN != null) {
			int zN = core - 1;
			for (int gx = 0; gx < storeSide; gx++) {
				outSurfPad[gx + 1] = evalStitchedAtNeighborRow(
						gx, zN, core, storeSide, uN, fNW, fNE, null, raw, null, null, uW, uE, w1, -1
				);
			}
		}
		// Południowy pas zewnętrzny (gz = core + 1 -> w uS to gz' = 1)
		if (uS != null) {
			int dstRow = (core + 2) * surfPadSide;
			for (int gx = 0; gx < storeSide; gx++) {
				outSurfPad[dstRow + gx + 1] = evalStitchedAtNeighborRow(
						gx, 1, core, storeSide, uS, fSW, fSE, raw, null, uW, uE, null, null, w1, 1
				);
			}
		}
		// Zachodni pas zewnętrzny (gx = -1 -> w uW to gx' = core - 1)
		if (uW != null) {
			int xW = core - 1;
			for (int gz = 0; gz < storeSide; gz++) {
				outSurfPad[(gz + 1) * surfPadSide] = evalStitchedAtNeighborCol(
						xW, gz, core, storeSide, uW, null, raw, fNW, fSW, null, null, uN, uS, w1, -1
				);
			}
		}
		// Wschodni pas zewnętrzny (gx = core + 1 -> w uE to gx' = 1)
		if (uE != null) {
			int dstCol = core + 2;
			for (int gz = 0; gz < storeSide; gz++) {
				outSurfPad[(gz + 1) * surfPadSide + dstCol] = evalStitchedAtNeighborCol(
						1, gz, core, storeSide, uE, raw, null, fNE, fSE, uN, uS, null, null, w1, 1
				);
			}
		}
		// 4 narożniki zewnętrznego pierścienia smoothSurfPad
		if (fNW != null && uW != null && uN != null) {
			outSurfPad[0] = evalStitchedAtNeighborRow(
					core - 1, core - 1, core, storeSide, fNW, null, uN, null, uW, null, null, null, raw, w1, -1
			);
		}
		if (fNE != null && uE != null && uN != null) {
			outSurfPad[core + 2] = evalStitchedAtNeighborRow(
					1, core - 1, core, storeSide, fNE, uN, null, null, uE, null, null, raw, null, w1, -1
			);
		}
		if (fSW != null && uW != null && uS != null) {
			outSurfPad[(core + 2) * surfPadSide] = evalStitchedAtNeighborRow(
					core - 1, 1, core, storeSide, fSW, null, uS, uW, null, null, raw, null, null, w1, 1
			);
		}
		if (fSE != null && uE != null && uS != null) {
			outSurfPad[(core + 2) * surfPadSide + core + 2] = evalStitchedAtNeighborRow(
					1, 1, core, storeSide, fSE, uS, null, uE, null, raw, null, null, null, w1, 1
			);
		}
	}

	private static float evalStitchedAtNeighborRow(
			int gx, int gzInNb, int core, int storeSide,
			SiaGlacierField centerNb,
			SiaGlacierField nbW, SiaGlacierField nbE,
			SiaGlacierField nbN, SiaGlacierField nbS,
			SiaGlacierField nbNW, SiaGlacierField nbNE, SiaGlacierField nbSW, SiaGlacierField nbSE,
			float wZFixed, int edgeSideOfSelf
	) {
		float wW = nbW != null ? edgeWeight(gx) : 0.0f;
		float wE = nbE != null ? edgeWeight(core - gx) : 0.0f;
		float wX = Math.max(wW, wE);
		int dirX = wW >= wE ? (wW > 0.0f ? -1 : 0) : 1;
		SiaGlacierField nX = dirX < 0 ? nbW : (dirX > 0 ? nbE : null);
		int dirZ = edgeSideOfSelf < 0 ? 1 : -1; // w uN nasza granica to jej dół (+1), w uS to góra (-1)
		SiaGlacierField nZ = dirZ < 0 ? nbN : nbS;
		SiaGlacierField nD = pickDiag(dirX, dirZ, nbNW, nbNE, nbSW, nbSE);
		int exSelfX = dirX < 0 ? 0 : core;
		int exNbX = dirX < 0 ? core : 0;
		int ezSelfZ = dirZ < 0 ? 0 : core;
		int ezNbZ = dirZ < 0 ? core : 0;
		float fb = rawSurf(centerNb, gx, gzInNb, 0.0f);
		return stitchSurfCore(gx, gzInNb, core, storeSide, centerNb, nX, nZ, nD, exSelfX, exNbX, ezSelfZ, ezNbZ, wX, wZFixed, fb);
	}

	private static float evalStitchedAtNeighborCol(
			int gxInNb, int gz, int core, int storeSide,
			SiaGlacierField centerNb,
			SiaGlacierField nbW, SiaGlacierField nbE,
			SiaGlacierField nbN, SiaGlacierField nbS,
			SiaGlacierField nbNW, SiaGlacierField nbSW, SiaGlacierField nbNE, SiaGlacierField nbSE,
			float wXFixed, int edgeSideOfSelf
	) {
		float wN = nbN != null ? edgeWeight(gz) : 0.0f;
		float wS = nbS != null ? edgeWeight(core - gz) : 0.0f;
		float wZ = Math.max(wN, wS);
		int dirZ = wN >= wS ? (wN > 0.0f ? -1 : 0) : 1;
		SiaGlacierField nZ = dirZ < 0 ? nbN : (dirZ > 0 ? nbS : null);
		int dirX = edgeSideOfSelf < 0 ? 1 : -1;
		SiaGlacierField nX = dirX < 0 ? nbW : nbE;
		SiaGlacierField nD = pickDiag(dirX, dirZ, nbNW, nbNE, nbSW, nbSE);
		int exSelfX = dirX < 0 ? 0 : core;
		int exNbX = dirX < 0 ? core : 0;
		int ezSelfZ = dirZ < 0 ? 0 : core;
		int ezNbZ = dirZ < 0 ? core : 0;
		float fb = rawSurf(centerNb, gxInNb, gz, 0.0f);
		return stitchSurfCore(gxInNb, gz, core, storeSide, centerNb, nX, nZ, nD, exSelfX, exNbX, ezSelfZ, ezNbZ, wXFixed, wZ, fb);
	}

	private static byte stitchClampedByte(
			byte[] selfArr, byte[] xArr, byte[] zArr, byte[] dArr,
			int gx, int gz,
			int exSelfX, int exNbX, int ezSelfZ, int ezNbZ,
			int storeSide, float wX, float wZ, int minVal, int maxVal
	) {
		return clampByte(Math.round(stitchByte(
				selfArr, xArr, zArr, dArr,
				gx, gz, exSelfX, exNbX, ezSelfZ, ezNbZ, storeSide, wX, wZ, false
		)), minVal, maxVal);
	}

	private static float stitchByte(
			byte[] selfArr, byte[] xArr, byte[] zArr, byte[] dArr,
			int gx, int gz,
			int exSelfX, int exNbX, int ezSelfZ, int ezNbZ,
			int storeSide, float wX, float wZ, boolean unsigned
	) {
		float self = readByte(selfArr, gz * storeSide + gx, unsigned);
		float eSelfX = readByte(selfArr, gz * storeSide + exSelfX, unsigned);
		float eNbX = xArr != null ? readByte(xArr, gz * storeSide + exNbX, unsigned) : eSelfX;
		float eSelfZ = readByte(selfArr, ezSelfZ * storeSide + gx, unsigned);
		float eNbZ = zArr != null ? readByte(zArr, ezNbZ * storeSide + gx, unsigned) : eSelfZ;
		float cSelf = readByte(selfArr, ezSelfZ * storeSide + exSelfX, unsigned);
		float cX = xArr != null ? readByte(xArr, ezSelfZ * storeSide + exNbX, unsigned) : cSelf;
		float cZ = zArr != null ? readByte(zArr, ezNbZ * storeSide + exSelfX, unsigned) : cSelf;
		float cD = dArr != null ? readByte(dArr, ezNbZ * storeSide + exNbX, unsigned)
				: (xArr != null && zArr != null ? 0.5f * (cX + cZ) : (xArr != null ? cX : (zArr != null ? cZ : cSelf)));
		return stitchFloat(self, eSelfX, eNbX, eSelfZ, eNbZ, cSelf, cX, cZ, cD, wX, wZ);
	}

	private static float readByte(byte[] arr, int idx, boolean unsigned) {
		return unsigned ? (arr[idx] & 0xFF) : arr[idx];
	}

	private static byte clampByte(int v, int min, int max) {
		if (v < min) return (byte) min;
		if (v > max) return (byte) max;
		return (byte) v;
	}

	private static float stitchProglacial(
			short[] selfArr, short[] xArr, short[] zArr, short[] dArr,
			int gx, int gz,
			int exSelfX, int exNbX, int ezSelfZ, int ezNbZ,
			int storeSide, float wX, float wZ, float cap
	) {
		float self = readProg(selfArr, gz * storeSide + gx, cap);
		float eSelfX = readProg(selfArr, gz * storeSide + exSelfX, cap);
		float eNbX = xArr != null ? readProg(xArr, gz * storeSide + exNbX, cap) : eSelfX;
		float eSelfZ = readProg(selfArr, ezSelfZ * storeSide + gx, cap);
		float eNbZ = zArr != null ? readProg(zArr, ezNbZ * storeSide + gx, cap) : eSelfZ;
		float cSelf = readProg(selfArr, ezSelfZ * storeSide + exSelfX, cap);
		float cX = xArr != null ? readProg(xArr, ezSelfZ * storeSide + exNbX, cap) : cSelf;
		float cZ = zArr != null ? readProg(zArr, ezNbZ * storeSide + exSelfX, cap) : cSelf;
		float cD = dArr != null ? readProg(dArr, ezNbZ * storeSide + exNbX, cap)
				: (xArr != null && zArr != null ? 0.5f * (cX + cZ) : (xArr != null ? cX : (zArr != null ? cZ : cSelf)));
		return stitchFloat(self, eSelfX, eNbX, eSelfZ, eNbZ, cSelf, cX, cZ, cD, wX, wZ);
	}

	private static float readProg(short[] arr, int idx, float cap) {
		short v = arr[idx];
		return v >= SiaGlacierConfig.UNSET_PROGLACIAL ? cap : Math.min(cap, v);
	}

	private static short stitchImpounded(
			short[] selfArr, short[] xArr, short[] zArr, short[] dArr,
			int gx, int gz,
			int exSelfX, int exNbX, int ezSelfZ, int ezNbZ,
			int storeSide, float wX, float wZ, float bedVal
	) {
		short self = selfArr[gz * storeSide + gx];
		short nbX = xArr != null ? xArr[gz * storeSide + exNbX] : SiaGlacierConfig.UNSET_LAKE;
		short nbZ = zArr != null ? zArr[ezNbZ * storeSide + gx] : SiaGlacierConfig.UNSET_LAKE;
		short nbD = dArr != null ? dArr[ezNbZ * storeSide + exNbX] : SiaGlacierConfig.UNSET_LAKE;
		if (self == SiaGlacierConfig.UNSET_LAKE) {
			// Na samym styku krawędzi przejmujemy wodę spiętrzoną sąsiada tylko jeśli teren leży pod jej poziomem
			if (wX >= 0.49f && nbX != SiaGlacierConfig.UNSET_LAKE && bedVal < nbX) return nbX;
			if (wZ >= 0.49f && nbZ != SiaGlacierConfig.UNSET_LAKE && bedVal < nbZ) return nbZ;
			if (wX >= 0.49f && wZ >= 0.49f && nbD != SiaGlacierConfig.UNSET_LAKE && bedVal < nbD) return nbD;
			return SiaGlacierConfig.UNSET_LAKE;
		}
		float sum = self;
		float wSum = 1.0f - wX - wZ + wX * wZ;
		sum *= wSum;
		if (wX > 0.0f && nbX != SiaGlacierConfig.UNSET_LAKE) {
			float wx = wX * (1.0f - wZ);
			sum += nbX * wx;
			wSum += wx;
		}
		if (wZ > 0.0f && nbZ != SiaGlacierConfig.UNSET_LAKE) {
			float wz = wZ * (1.0f - wX);
			sum += nbZ * wz;
			wSum += wz;
		}
		if (wX * wZ > 0.0f && nbD != SiaGlacierConfig.UNSET_LAKE) {
			float wd = wX * wZ;
			sum += nbD * wd;
			wSum += wd;
		}
		return (short) Math.round(sum / Math.max(1.0e-4f, wSum));
	}

	private static void updateActiveNanosAlongEdges(
			SiaGlacierField raw,
			int core,
			int storeSide,
			float[] iceH,
			short[] proglacialDist,
			byte[] snoutMoraine,
			short[] impoundedWaterY,
			boolean[] activeNanos
	) {
		RegionProfile profile = raw.profile;
		int nanoAxis = profile.nanosPerMacroAxis;
		int nanoShift = profile.nanoShift;
		int nanoAxisShift = profile.nanosPerMacroShift;
		for (int gz = 0; gz < storeSide; gz++) {
			int row = gz * storeSide;
			int nZ = Math.min(nanoAxis - 1, (gz << SiaGlacierConfig.CELL_SHIFT) >> nanoShift);
			int nZPrev = Math.max(0, ((gz << SiaGlacierConfig.CELL_SHIFT) - 1) >> nanoShift);
			for (int gx = 0; gx < storeSide; gx++) {
				if (gx > BLEND_CELLS && gx < core - BLEND_CELLS && gz > BLEND_CELLS && gz < core - BLEND_CELLS) {
					continue;
				}
				int idx = row + gx;
				if (iceH[idx] > 0.0f || proglacialDist[idx] < SiaGlacierConfig.UNSET_PROGLACIAL
						|| snoutMoraine[idx] > 0
						|| (impoundedWaterY != null && impoundedWaterY[idx] != SiaGlacierConfig.UNSET_LAKE)) {
					int nX = Math.min(nanoAxis - 1, (gx << SiaGlacierConfig.CELL_SHIFT) >> nanoShift);
					int nXPrev = Math.max(0, ((gx << SiaGlacierConfig.CELL_SHIFT) - 1) >> nanoShift);
					activeNanos[(nZ << nanoAxisShift) | nX] = true;
					activeNanos[(nZ << nanoAxisShift) | nXPrev] = true;
					activeNanos[(nZPrev << nanoAxisShift) | nX] = true;
					activeNanos[(nZPrev << nanoAxisShift) | nXPrev] = true;
				}
			}
		}
	}
}
