package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.worldgen.lake.BasinProfile;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.lake.LakeWaterworksCache;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;

/**
 * Odkrywanie i budowa planów samodzielnych lodowców dolinnych (bez powiązanego basenu jeziora)
 * w obrębie regionu Macro.
 */
final class StandaloneGlacierDiscovery {
	private static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
	private static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};

	private StandaloneGlacierDiscovery() {
	}

	/** Kandydat na samodzielny lodowiec dolinny – punkt startowy kotła, wyznaczony kręgosłup i jego ocena punktowa. */
	private record StandaloneSpineCandidate(
			int headX,
			int headZ,
			ValleySpine spine,
			float score
	) {
	}

	/**
	 * Skanuje pojedynczy region Macro w poszukiwaniu wysokich szczytów lodowcowych ({@code FROZEN_PEAKS},
	 * {@code JAGGED_PEAKS}, {@code SNOWY_SLOPES}), osadza punkty startowe w górnych kotłach polodowcowych
	 * i trasuje grawitacyjne, zakrzywione jęzory lodowcowe spływające W DÓŁ realnymi dolinami od ściany do ściany.
	 * W ciepłych lub płaskich regionach Macro (brak zimnych biomów górskich) kończy działanie w &lt;0.05 ms.
	 */
	static BasinGlacierPlan[] discoverStandaloneValleyGlaciers(
			RegionPos.RegionContext ctx,
			MegaRegion hintMega,
			int macroX,
			int macroZ
	) {
		RegionProfile profile = ctx.profile();
		int minX = profile.macroMinBlock(macroX);
		int minZ = profile.macroMinBlock(macroZ);
		int macroSize = profile.macroSize;

		NoiseBiomeResolver NoiseBiomeResolver = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());
		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
				ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
		);
		int seaLevel = heightSampler.getSeaLevel();

		// Szybki wstępny skan biomów siatką 10x10 po całym Macro (tanie odczyty noise-biome -> 0 ms na równinach/ciepłych biomach!)
		int gridN = 10;
		int stride = macroSize / gridN;
		int halfStride = stride >> 1;
		int[] seedXs = null;
		int[] seedZs = null;
		int seedCount = 0;
		boolean litho = profile == RegionProfile.MEGA;
		int highQuartY = (seaLevel + (litho ? 116 : 76)) >> 2;
		int midQuartY = (seaLevel + (litho ? 68 : 44)) >> 2;

		for (int gz = 0; gz < gridN; gz++) {
			int wz = minZ + gz * stride + halfStride;
			for (int gx = 0; gx < gridN; gx++) {
				int wx = minX + gx * stride + halfStride;
				Holder<Biome> bHigh = NoiseBiomeResolver.getNoiseBiome(wx >> 2, highQuartY, wz >> 2);
				boolean match = CryoRegimeClassifier.isColdMountainSeedBiome(bHigh);
				if (!match) {
					Holder<Biome> bMid = NoiseBiomeResolver.getNoiseBiome(wx >> 2, midQuartY, wz >> 2);
					match = CryoRegimeClassifier.isColdMountainSeedBiome(bMid);
				}
				if (match) {
					if (seedXs == null) {
						seedXs = new int[gridN * gridN];
						seedZs = new int[gridN * gridN];
					}
					seedXs[seedCount] = wx;
					seedZs[seedCount] = wz;
					seedCount++;
				}
			}
		}
		if (seedCount == 0) {
			return BasinGlacierSystem.EMPTY_PLANS;
		}

		int cirqueStep = litho ? 14 : 9;
		int minStartH = seaLevel + (litho ? 32 : 24);
		float minDrop = litho ? 12.0f : 8.0f;
		float minEntryWall = litho ? 14.0f : 9.0f;
		float maxWallScan = litho ? 180.0f : 108.0f;
		float wallStep = litho ? 10.0f : 6.0f;
		float minAnchorSpacing = litho ? 220.0f : 136.0f;
		float minAnchorSpacingSq = minAnchorSpacing * minAnchorSpacing;

		List<StandaloneSpineCandidate> candidates = new ArrayList<>(8);
		ValleySpine.CrossSectionSample csCheck = new ValleySpine.CrossSectionSample();

		// Z maksymalnie 24 równomiernie rozłożonych punktów startowych schodzimy z grzbietów w kotły i puszczamy lodowiec W DÓŁ!
		int seedStride = Math.max(1, seedCount / 24);
		for (int sIdx = 0; sIdx < seedCount; sIdx += seedStride) {
			int curX = seedXs[sIdx];
			int curZ = seedZs[sIdx];
			int curH = heightSampler.sampleHeight(curX, curZ);
			if (curH < minStartH) {
				continue;
			}

			// Schodzimy w dół z wypukłych szczytów/grzbietów aż trafimy do PRAWDZIWEJ wklęsłej doliny (zamkniętej z obu stron ścianami!)
			boolean inConcaveValley = false;
			for (int step = 0; step < 10; step++) {
				ValleySpineTracer.sampleValleyCrossSection(heightSampler, curX, curZ, curH, 1.0f, 0.0f, maxWallScan, wallStep, csCheck);
				boolean enclosedX = !csCheck.droppedLeft && !csCheck.droppedRight && csCheck.minWallRise >= minEntryWall;
				ValleySpineTracer.sampleValleyCrossSection(heightSampler, curX, curZ, curH, 0.0f, 1.0f, maxWallScan, wallStep, csCheck);
				boolean enclosedZ = !csCheck.droppedLeft && !csCheck.droppedRight && csCheck.minWallRise >= minEntryWall;
				if (enclosedX || enclosedZ) {
					inConcaveValley = true;
					break;
				}

				int bestX = curX;
				int bestZ = curZ;
				int bestH = curH;
				for (int d = 0; d < 8; d++) {
					int nx = curX + DX8[d] * cirqueStep;
					int nz = curZ + DZ8[d] * cirqueStep;
					int nh = heightSampler.sampleHeight(nx, nz);
					if (nh < bestH) {
						bestH = nh;
						bestX = nx;
						bestZ = nz;
					}
				}
				if (bestH >= curH - 1) {
					break;
				}
				curX = bestX;
				curZ = bestZ;
				curH = bestH;
				if (curH < minStartH) {
					break;
				}
			}
			if (!inConcaveValley) {
				continue; // Trzymamy się z dala od wypukłych grani, wierzchołków i otwartych zboczy zewnętrznych!
			}

			// Punkt startowy koryta musi leżeć wewnątrz tego Macro (100% deterministyczna własność!) i w zimnych górach
			if (curX < minX || curX >= minX + macroSize || curZ < minZ || curZ >= minZ + macroSize) {
				continue;
			}
			if (curH < minStartH) {
				continue;
			}
			Holder<Biome> headBiome = NoiseBiomeResolver.getNoiseBiome(curX >> 2, curH >> 2, curZ >> 2);
			if (!CryoRegimeClassifier.isColdMountainSeedBiome(headBiome)
					&& !CryoRegimeClassifier.isGlacialPeakBiome(headBiome, curH, seaLevel)
					&& !CryoRegimeClassifier.isAlpineValleyFloorBiome(headBiome, curH, seaLevel)) {
				continue;
			}

			// Szybka deduplikacja względem kotłów startowych już sprawdzonych w pobliżu
			boolean nearExisting = false;
			for (int c = 0; c < candidates.size(); c++) {
				StandaloneSpineCandidate ex = candidates.get(c);
				long ddx = curX - ex.headX;
				long ddz = curZ - ex.headZ;
				if (ddx * ddx + ddz * ddz < (minAnchorSpacingSq * 0.25f)) {
					nearExisting = true;
					break;
				}
			}
			if (nearExisting) {
				continue;
			}

			// Śledzimy z góry na dół grawitacyjny, zakrzywiony kręgosłup lodowca przez realną dolinę górską!
			ValleySpine spine = ValleySpineTracer.traceDownhillSpine(profile, heightSampler, seaLevel, curX, curZ);
			if (spine == null
					|| spine.count() < 4
					|| spine.totalDrop() < minDrop
					|| spine.maxFlankWall() < minEntryWall
					|| spine.avgFlankWall() < (litho ? 12.0f : 8.0f)) {
				continue;
			}

			// Sprawdzamy, czy środek płynącego lodowca leży w chłodnej dolinie (nigdy na płaskiej równinie ani ciepłej nizinie)
			int midIdx = spine.count() >> 1;
			int midX = Math.round(spine.x()[midIdx]);
			int midZ = Math.round(spine.z()[midIdx]);
			int midY = Math.round(spine.floorY()[midIdx]);
			Holder<Biome> midBiome = NoiseBiomeResolver.getNoiseBiome(midX >> 2, midY >> 2, midZ >> 2);
			if (!CryoRegimeClassifier.isAlpineValleyFloorBiome(midBiome, midY, seaLevel)) {
				continue;
			}

			float score = spine.maxFlankWall() * 1.1f + spine.avgFlankWall() * 1.2f + spine.totalDrop() * 0.9f + spine.totalLength() * 0.25f;
			candidates.add(new StandaloneSpineCandidate(curX, curZ, spine, score));
		}

		if (candidates.isEmpty()) {
			return BasinGlacierSystem.EMPTY_PLANS;
		}

		candidates.sort((a, b) -> Float.compare(b.score, a.score));
		int megaX = profile.macroToMega(macroX);
		int megaZ = profile.macroToMega(macroZ);
		MegaRegion mega = (hintMega != null && hintMega.megaX == megaX && hintMega.megaZ == megaZ)
				? hintMega
				: MegaRegion.getOrCompute(ctx, megaX, megaZ);

		BasinProfile basinProfile = profile == RegionProfile.MEGA
				? BasinProfile.MEGA
				: BasinProfile.VANILLA;
		LakeBasinData[] homeLakes = LakeWaterworksCache.getResolvedGridWaterworks(
				ctx.registryAccess(),
				ctx.heightAccessor(),
				ctx.chunkGenerator(),
				ctx.randomState(),
				ctx.worldSeed(),
				macroX,
				macroZ,
				minX >> 4,
				minZ >> 4,
				basinProfile
		).lakes();

		int maxStandalonePerMacro = litho ? 3 : 2;
		List<BasinGlacierPlan> built = new ArrayList<>(maxStandalonePerMacro);
		for (int i = 0; i < candidates.size() && built.size() < maxStandalonePerMacro; i++) {
			StandaloneSpineCandidate c = candidates.get(i);
			int mid = c.spine.count() >> 1;
			float midX = c.spine.x()[mid];
			float midZ = c.spine.z()[mid];
			boolean tooClose = false;
			for (int j = 0; j < built.size(); j++) {
				BasinGlacierPlan ex = built.get(j);
				float ddx = midX - ex.centroidX;
				float ddz = midZ - ex.centroidZ;
				if (ddx * ddx + ddz * ddz < minAnchorSpacingSq) {
					tooClose = true;
					break;
				}
			}
			if (tooClose) {
				continue;
			}
			BasinGlacierPlan plan = buildStandaloneValleyPlan(ctx, mega, heightSampler, c);
			if (plan == null || plan.glacierCellCount < 20) {
				continue;
			}
			// Nigdy nie zasypuj istniejącego basenu jeziora ani jeziora proglacjalnego należącego do lodowca jeziornego
			boolean overlapsLake = false;
			for (int l = 0; l < homeLakes.length; l++) {
				LakeBasinData lake = homeLakes[l];
				if (lake.intersectsBox(plan.minBlockX - 24, plan.maxBlockX + 24, plan.minBlockZ - 24, plan.maxBlockZ + 24)) {
					overlapsLake = true;
					break;
				}
			}
			if (!overlapsLake) {
				built.add(plan);
			}
		}

		return built.isEmpty() ? BasinGlacierSystem.EMPTY_PLANS : built.toArray(new BasinGlacierPlan[0]);
	}

	/**
	 * Buduje gotowy {@link BasinGlacierPlan} dla samodzielnego lodowca dolinnego (bez basenu jeziora):
	 * zalewa dolinę wokół wyznaczonego kręgosłupa i odrzuca przypadki, w których lód nie opiera się
	 * na realnych ścianach skalnych lub zbyt mocno „ucieka" na otwarte boki.
	 */
	private static BasinGlacierPlan buildStandaloneValleyPlan(
			RegionPos.RegionContext ctx,
			MegaRegion mega,
			FastHeightSampler heightSampler,
			StandaloneSpineCandidate c
	) {
		RegionProfile profile = ctx.profile();
		int cellShift = profile == RegionProfile.MEGA ? 3 : 2;
		ValleySpine spine = c.spine;
		int mid = spine.count() >> 1;
		int tip = spine.count() - 1;
		float centroidX = spine.x()[mid];
		float centroidZ = spine.z()[mid];
		int baseY = Math.round(spine.floorY()[tip]);

		float iceFlux = mega != null ? Math.max(8.0f, mega.sampleIceFlux(c.headX, c.headZ)) : 18.0f;
		long seedHash = WorldgenMath.mix64(ctx.worldSeed()
				^ ((long) c.headX * 0x9E3779B97F4A7C15L)
				^ ((long) c.headZ * 0xBF58476D1CE4E5B9L));
		float arcPhaseOffset = (((seedHash >>> 20) & 0xFFFFL) / 65536.0f) * (float) (Math.PI * 2.0);

		float peakThickness = 10.0f;
		float maxHalfW = 24.0f;
		for (int i = 0; i < spine.count(); i++) {
			if (spine.thickness()[i] > peakThickness) peakThickness = spine.thickness()[i];
			if (spine.maxHalfW()[i] > maxHalfW) maxHalfW = spine.maxHalfW()[i];
		}

		ValleyGlacierFieldBuilder.ValleyFloodResult vfr = ValleyGlacierFieldBuilder.buildCurvedValleyGlacierField(
				profile, null, baseY, cellShift, heightSampler, spine,
				centroidX, centroidZ, spine.endFlowX(), spine.endFlowZ(),
				-spine.totalLength() * 0.5f, spine.totalLength() * 0.5f, spine.totalLength() * 0.5f, maxHalfW,
				peakThickness, arcPhaseOffset
		);
		// Ścisła kontrola zamknięcia w korycie doliny: boki muszą trafić w skalne ściany (lód nie może się rozlewać poza dolinę!)
		if (vfr.glacierCellCount() < 18
				|| vfr.mask() == null
				|| vfr.wallContactCount() < 10
				|| vfr.openEscapeCount() > Math.max(8, vfr.wallContactCount() / 2)) {
			return null;
		}

		return new BasinGlacierPlan(
				CryoRegime.GLACIAL_WALL,
				null,
				baseY,
				cellShift,
				ctx.worldSeed(),
				seedHash,
				spine.endFlowX(),
				spine.endFlowZ(),
				iceFlux,
				peakThickness,
				spine.totalDrop() / Math.max(1.0f, spine.totalLength()),
				spine.totalDrop(),
				0.0f,
				centroidX,
				centroidZ,
				-spine.totalLength() * 0.5f,
				spine.totalLength() * 0.5f,
				spine.totalLength() * 0.5f,
				Math.max(maxHalfW, vfr.valleyHalfWidth()),
				1 << cellShift,
				null,
				null,
				null,
				arcPhaseOffset,
				vfr.vCellMinX(),
				vfr.vCellMinZ(),
				vfr.vGridW(),
				vfr.vGridH(),
				vfr.mask(),
				vfr.terrainH(),
				vfr.iceTopY(),
				vfr.distFromWallBlocks(),
				vfr.flowS(),
				vfr.perp(),
				spine.totalLength(),
				Math.max(maxHalfW, vfr.valleyHalfWidth()),
				vfr.glacierCellCount(),
				vfr.maxGlacierTopY()
		);
	}
}
