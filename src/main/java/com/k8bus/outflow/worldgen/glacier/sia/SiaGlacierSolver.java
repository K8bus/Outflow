package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.config.GlacierConfig;
import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import java.util.Arrays;
import net.minecraft.world.level.biome.NoiseBiomeResolver;

/**
 * Orkiestrator kompletnego 11-etapowego solvera 2D SIA na poszerzonej siatce regionu Macro:
 * wstępne sito alpejskie, rasteryzacja jezior, próbkowanie podłoża i biomów, wieloskalowy TPI
 * i bilans masy z lawinami MFD, dyfuzja lepka SIA, piętrzenie jezior zaporowych, klify cielenia,
 * wygładzanie powierzchni i budowa pól morfologii glacjologicznej.
 */
final class SiaGlacierSolver {
	private SiaGlacierSolver() {
	}

	static SiaGlacierField compute(
			RegionPos.RegionContext ctx,
			MegaRegion mega,
			int macroX,
			int macroZ,
			LakeBasinData[] macroLakes
	) {
		GlacierConfig glacierCfg = OutflowConfig.glaciers();
		if (!glacierCfg.enabled) {
			return SiaGlacierField.EMPTY;
		}

		long startNanos = System.nanoTime();
		RegionProfile profile = ctx.profile();
		boolean isMega = profile.isMegaGrid();
		long seed = ctx.worldSeed();

		int macroMinX = profile.macroMinBlock(macroX);
		int macroMinZ = profile.macroMinBlock(macroZ);
		int coreCells = profile.macroSize >> SiaGlacierConfig.CELL_SHIFT;
		int halo = isMega ? SiaGlacierConfig.LITHOSPHERE_HALO_CELLS : SiaGlacierConfig.VANILLA_HALO_CELLS;
		int gridW = coreCells + 1 + (halo << 1);
		int gridH = gridW;
		int area = gridW * gridH;
		int originBlockX = macroMinX - (halo << SiaGlacierConfig.CELL_SHIFT);
		int originBlockZ = macroMinZ - (halo << SiaGlacierConfig.CELL_SHIFT);
		int spanBlocks = (gridW - 1) << SiaGlacierConfig.CELL_SHIFT;

		boolean glacierWorld = glacierCfg.glacierWorldEnabled;
		float baseEla = glacierWorld
				? (mega.seaLevel - 16.0f + glacierCfg.elaOffsetBlocks)
				: (profile.lerp(130.0f, 148.0f) + glacierCfg.elaOffsetBlocks);
		float minScreenElev = glacierWorld ? (mega.seaLevel - 4.0f) : (baseEla - 28.0f);

		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
				ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
		);
		NoiseBiomeResolver NoiseBiomeResolver = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());

		// 1. Ultraszybkie wstępne sito alpejskie (pomijane w trybie Glacier World)
		if (!glacierWorld && !SiaMassBalanceModel.passesAlpinePreScreen(mega, heightSampler, NoiseBiomeResolver, originBlockX, originBlockZ, spanBlocks, minScreenElev, isMega)) {
			return SiaGlacierField.EMPTY;
		}

		// 2. Rasteryzacja nakładających się jezior Priority-Flood
		short[] lakeW = new short[area];
		Arrays.fill(lakeW, SiaGlacierConfig.UNSET_LAKE);
		float[] bed = new float[area];
		Arrays.fill(bed, Float.NaN);
		SiaMassBalanceModel.rasterizeLakes(macroLakes, originBlockX, originBlockZ, gridW, gridH, bed, lakeW);

		// 3. Wypełnienie tablicy wysokości podłoża bed[] oraz tablic klimatu biomów z cache kafelków
		float[] baseTemp = new float[area];
		byte[] biomeFlags = new byte[area];
		int seaLevel = mega.seaLevel;
		long tSampleStart = System.nanoTime();
		SiaGlacierField.currentGlacierworksStatus = "Sampling alpine terrain...";
		int coldHighCells = SiaTerrainTileCache.fillGrid(
				ctx, seaLevel, originBlockX, originBlockZ, gridW, gridH, minScreenElev,
				bed, baseTemp, biomeFlags
		);
		long sampleNanos = System.nanoTime() - tSampleStart;

		if (coldHighCells == 0) {
			return SiaGlacierField.EMPTY;
		}
		long tSetupStart = System.nanoTime();

		short[] lakeShoreDist = SiaGridHelpers.computeLakeShoreDistance(lakeW, bed, gridW, gridH);
		short[] landToLakeDist = SiaGridHelpers.computeLandToLakeDistance(lakeW, bed, gridW, gridH);
		float[] hydBed = new float[area];
		for (int i = 0; i < area; i++) {
			hydBed[i] = SiaGridHelpers.hydBedAt(bed[i], lakeW[i]);
		}

		// 4–5. Wieloskalowy TPI, klimat i bilans masy M_i z lawinami MFD
		float scale = BasinGlacierSystem.wallHeightScale;
		float baseAcc = profile.lerp(0.42f, 0.50f) * scale * glacierCfg.accumulationScale;
		float maxThickness = profile.lerp(36.0f, 56.0f) * Math.max(0.5f, scale);

		SiaGlacierField.currentGlacierworksStatus = "Computing glacier mass balance...";
		SiaMassBalanceModel.MassBalanceResult mb = SiaMassBalanceModel.computeMassBalance(
				bed, baseTemp, biomeFlags, lakeW, lakeShoreDist, landToLakeDist,
				originBlockX, originBlockZ, gridW, gridH, seaLevel, seed, baseEla, baseAcc, isMega
		);
		if (!mb.anyPositiveBalance()) {
			return SiaGlacierField.EMPTY;
		}

		long setupNanos = System.nanoTime() - tSetupStart;
		long tSiaStart = System.nanoTime();

		// 6–7. Dyfuzja lepka SIA, mostkowanie konfluencji i odfiltrowanie słabych łat
		float[] nextIce = new float[area];
		float[] surf = new float[area];
		SiaGlacierField.currentGlacierworksStatus = "Solving SIA ice flow...";
		float[] ice = SiaDiffusionSolver.solveDiffusion(
				bed, hydBed, lakeW, biomeFlags, mb.effTempArr(), mb.trueRidgeArr(), mb.massBalance(),
				nextIce, surf, gridW, gridH, baseEla, maxThickness, isMega
		);
		long siaLoopNanos = System.nanoTime() - tSiaStart;
		long tImpoundStart = System.nanoTime();

		// 7b. Piętrzenie wody przez zapory lodowcowe (ice-dammed lakes)
		SiaGlacialImpoundSolver.GlacialImpoundResult impound;
		SiaGlacierField.currentGlacierworksStatus = "Sculpting calving cliffs & ice-dammed lakes...";
		if (glacierCfg.iceDammedLakesEnabled) {
			impound = SiaGlacialImpoundSolver.solveGlacialImpoundedBasins(
					bed, ice, hydBed, lakeW, biomeFlags, baseTemp, mb.effTempArr(), mb.yElaArr(), mb.massBalance(),
					seed, originBlockX, originBlockZ, gridW, gridH, seaLevel, heightSampler, isMega
			);
			if (impound.anyImpounded()) {
				lakeShoreDist = SiaGridHelpers.computeLakeShoreDistance(lakeW, bed, gridW, gridH);
			}
		} else {
			short[] noImpound = new short[area];
			Arrays.fill(noImpound, SiaGlacierConfig.UNSET_LAKE);
			impound = new SiaGlacialImpoundSolver.GlacialImpoundResult(noImpound, new boolean[area], false);
		}
		short[] impoundedWaterFull = impound.impoundedWater();
		long impoundNanos = System.nanoTime() - tImpoundStart;
		long tPostStart = System.nanoTime();

		// 8. Cielenie w głębokiej wodzie i formowanie wyniosłych klifów typu Perito Moreno
		if (glacierCfg.calvingCliffsEnabled) {
			SiaCalvingEngine.advanceAndSculptCalvingCliffs(
					ice, bed, hydBed, lakeW, lakeShoreDist, impound.damWallMask(), surf, nextIce,
					gridW, gridH, scale, maxThickness, isMega
			);
		}

		// 8b. Wygładzanie górnej powierzchni lodowca
		SiaSurfaceSmoother.smoothGlacierSurface(
				ice, bed, hydBed, lakeW, surf, nextIce, gridW, gridH, scale, maxThickness
		);

		// 9–11 & 14b. Morfologia glacjologiczna, pakowanie i hydrologia 3D
		SiaGlacierField.currentGlacierworksStatus = "Building glacier morphology & 3D hydrology...";
		return SiaMorphologyBuilder.buildField(
				macroX, macroZ, profile, seed, macroMinX, macroMinZ,
				coreCells, halo, gridW, gridH, seaLevel, isMega, baseAcc,
				bed, hydBed, ice, surf, lakeW, impoundedWaterFull,
				mb.massBalance(), mb.meanSmall(), mb.yElaArr(), mb.slopeArr(),
				startNanos, sampleNanos, setupNanos, siaLoopNanos, impoundNanos, tPostStart
		);
	}
}
