package com.k8bus.outflow.worldgen.river.regional;

import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.lake.BasinProfile;
import com.k8bus.outflow.worldgen.lake.BiomeLakeArchetype;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.lake.LakeWaterworksCache;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.river.algebra.AlgebraicReach;
import com.k8bus.outflow.worldgen.river.algebra.DrainageNetworkSolver;
import com.k8bus.outflow.worldgen.river.algebra.LakeSpilloverRouter;
import com.k8bus.outflow.worldgen.river.algebra.ReachDecompositionEngine;
import com.k8bus.outflow.worldgen.river.algebra.SolvedDrainageNetwork;
import com.k8bus.outflow.worldgen.util.ParallelRowExecutor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import com.k8bus.outflow.worldgen.feature.CachingBiomeResolver;

/**
 * Buduje kompletną sieć rzek dla całego {@link MegaRegion} oraz deterministyczne rzeki wypływające
 * z punktów przelewowych jezior za pomocą silnika algebry zlewni.
 */
final class RegionalRiverBuilder {
	/** Maksymalna liczba odcinków rzek i starorzeczy na cały {@link MegaRegion}. */
	static final int MAX_RIVERS_PER_MEGA = 96;

	private static final AtomicInteger LOGGED_NETWORKS = new AtomicInteger(0);

	private RegionalRiverBuilder() {
	}

	static void resetLogs() {
		LOGGED_NETWORKS.set(0);
	}

	static boolean shouldLakeSpawnSpilloverRiver(
			long worldSeed,
			LakeBasinData lake,
			RegionProfile profile
	) {
		if (lake.archetype != BiomeLakeArchetype.ARID
				&& (lake.waterLevel >= 88 || lake.basinCellCount >= 180)) {
			return true;
		}
		float chance = switch (lake.archetype) {
			case ALPINE -> 1.0f;
			case WETLAND_JUNGLE -> 0.92f;
			case TEMPERATE -> 0.90f;
			case TAIGA -> 0.85f;
			case TUNDRA -> 0.85f;
			case ARID -> lake.basinCellCount >= (profile == RegionProfile.MEGA ? 280 : 180) ? 0.50f : 0.25f;
		};
		if (chance >= 1.0f) {
			return true;
		}
		long h = (worldSeed ^ 0x517CC1B727220A95L)
				^ ((long) lake.startX * 0x9E3779B97F4A7C15L)
				^ ((long) lake.startZ * 0x94D049BB133111EBL);
		h ^= h >>> 30;
		h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 27;
		h *= 0x94D049BB133111EBL;
		h ^= h >>> 31;
		float roll = ((h >>> 40) & 0xFFFFFFL) / (float) (1 << 24);
		return roll <= chance;
	}

	static RegionalRiver computeLakeSpilloverRiver(
			RegionPos.RegionContext ctx,
			LakeBasinData lake,
			RegionalRiverSystem.MegaRiverBundle lakeMegaBundle,
			int seaLevel
	) {
		RegionProfile profile = ctx.profile();
		boolean isLitho = profile == RegionProfile.MEGA;
		BasinProfile basinProfile = isLitho
				? BasinProfile.MEGA
				: BasinProfile.VANILLA;
		int lakeGridX = Math.floorDiv(lake.startX, profile.macroSize);
		int lakeGridZ = Math.floorDiv(lake.startZ, profile.macroSize);
		List<LakeBasinData> allRaw = new ArrayList<>(16);
		for (int gx = lakeGridX - 1; gx <= lakeGridX + 1; gx++) {
			for (int gz = lakeGridZ - 1; gz <= lakeGridZ + 1; gz++) {
				List<LakeBasinData> raw = LakeWaterworksCache.getOrComputeRawGrid(
						ctx.registryAccess(), ctx.heightAccessor(), ctx.chunkGenerator(), ctx.randomState(),
						ctx.worldSeed(), gx, gz, basinProfile
				);
				if (!raw.isEmpty()) {
					allRaw.addAll(raw);
				}
			}
		}
		allRaw.sort(LakeBasinData::comparePriority);
		List<LakeBasinData> activeLakes = new ArrayList<>(allRaw.size());
		for (int i = 0, n = allRaw.size(); i < n; i++) {
			LakeBasinData cand = allRaw.get(i);
			boolean overlaps = false;
			for (int j = 0, m = activeLakes.size(); j < m; j++) {
				LakeBasinData ex = activeLakes.get(j);
				int pad = LakeBasinData.effectiveSpacingPad(cand, ex);
				if (cand.overlapsOrTouches(ex, pad)) {
					overlaps = true;
					break;
				}
			}
			if (!overlaps) {
				activeLakes.add(cand);
			}
		}
		List<LakeBasinData> targetLakes = new ArrayList<>(8);
		for (int i = 0, n = activeLakes.size(); i < n; i++) {
			LakeBasinData other = activeLakes.get(i);
			if (other.waterLevel < lake.waterLevel - 1
					&& !(other.startX == lake.startX && other.startZ == lake.startZ)) {
				targetLakes.add(other);
			}
		}

		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
				ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
		);
		CachingBiomeResolver biomeResolver = CachingBiomeResolver.create(ctx.chunkGenerator().getBiomeSource(), ctx.randomState());
		int oceanWaterY = seaLevel - 1;

		AlgebraicReach reach = LakeSpilloverRouter.buildLakeSpilloverReach(
				lake, targetLakes, lakeMegaBundle.rivers(), lakeMegaBundle.net(),
				heightSampler, biomeResolver, ctx.worldSeed(), isLitho, seaLevel, oceanWaterY
		);
		if (reach == null) {
			return null;
		}
		List<RegionalRiver> existingParents = lakeMegaBundle.rivers().length > 0
				? Arrays.asList(lakeMegaBundle.rivers())
				: List.of();
		return RegionalRiverFinalizer.finalizeAlgebraicReach(
				reach, existingParents, heightSampler,
				Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE,
				seaLevel, oceanWaterY
		);
	}

	/**
	 * Buduje kompletną sieć rzek dla całego {@link MegaRegion}:
	 * DAG + Priority-Flood -> macierz akumulacji M -> drzewo Strahlera/Shreve'a -> niejawny profil FastScape ->
	 * hydraulika Leopolda-Maddocka/Manninga/Shieldsa -> ewolucja meandrów IPS i starorzeczy -> splajn Catmull-Rom.
	 */
	static RegionalRiverSystem.MegaRiverBundle computeForMega(RegionPos.RegionContext ctx, MegaRegion mega) {
		long startNanos = System.nanoTime();

		SolvedDrainageNetwork net = DrainageNetworkSolver.solveMegaDrainage(ctx, mega);
		long afterDrainNanos = System.nanoTime();
		if (net.activeNodeCount == 0) {
			return new RegionalRiverSystem.MegaRiverBundle(net, RegionalRiverSystem.EMPTY_RIVERS);
		}

		List<AlgebraicReach> reaches = ReachDecompositionEngine.decomposeAndEvolveReaches(
				ctx, net, mega, ctx.worldSeed(), MAX_RIVERS_PER_MEGA
		);
		long afterRouteNanos = System.nanoTime();
		if (reaches.isEmpty()) {
			return new RegionalRiverSystem.MegaRiverBundle(net, RegionalRiverSystem.EMPTY_RIVERS);
		}

		int megaMinX = mega.minBlockX;
		int megaMinZ = mega.minBlockZ;
		int megaMaxX = megaMinX + mega.profile.megaSize - 1;
		int megaMaxZ = megaMinZ + mega.profile.megaSize - 1;
		int seaLevel = net.seaLevel;
		int oceanWaterY = net.oceanWaterY;

		// Równoległa finalizacja falami topologicznymi (główne rzeki -> dopływy 1. rzędu -> dopływy 2. rzędu...):
		// każdy dopływ odczytuje już zbudowaną rzekę główną w pełnej zgodności, a Catmull-Rom + recess biegną na wszystkich rdzeniach CPU!
		int totalReaches = reaches.size();
		boolean[] done = new boolean[totalReaches];
		int remaining = totalReaches;
		List<RegionalRiver> built = new ArrayList<>(totalReaches);
		int oxbowCount = 0;

		for (int wave = 0; remaining > 0 && built.size() < MAX_RIVERS_PER_MEGA; wave++) {
			int[] waveIdx = new int[remaining];
			int waveCount = 0;
			if (wave == 0) {
				for (int ri = 0; ri < totalReaches; ri++) {
					if (!reaches.get(ri).endsAtConfluence) {
						waveIdx[waveCount++] = ri;
					}
				}
			} else if (wave < 12) {
				for (int ri = 0; ri < totalReaches; ri++) {
					if (done[ri]) continue;
					AlgebraicReach r = reaches.get(ri);
					int last = r.x.length - 1;
					if (last >= 0 && !Float.isNaN(RegionalRiverFinalizer.lookupExactParentWaterY(built, r.x[last], r.z[last]))) {
						waveIdx[waveCount++] = ri;
					}
				}
			}
			if (waveCount == 0) {
				// Zapasowa fala końcowa (np. gdy nadrzędny odcinek został odfiltrowany lub przekroczono głębokość drzewa)
				for (int ri = 0; ri < totalReaches; ri++) {
					if (!done[ri]) {
						waveIdx[waveCount++] = ri;
					}
				}
			}

			final int fWaveCount = waveCount;
			final List<RegionalRiver> parentSnapshot = built.isEmpty() ? List.of() : new ArrayList<>(built);
			RegionalRiver[] waveOut = new RegionalRiver[fWaveCount];
			ParallelRowExecutor.runParallelRows(fWaveCount, wi -> {
				AlgebraicReach reach = reaches.get(waveIdx[wi]);
				FastHeightSampler s = FastHeightSampler.forCurrentThread(
						ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
				);
				waveOut[wi] = RegionalRiverFinalizer.finalizeAlgebraicReach(
						reach, parentSnapshot, s,
						megaMinX, megaMinZ, megaMaxX, megaMaxZ,
						seaLevel, oceanWaterY
				);
			});

			for (int wi = 0; wi < fWaveCount; wi++) {
				done[waveIdx[wi]] = true;
				remaining--;
				RegionalRiver river = waveOut[wi];
				if (river != null && built.size() < MAX_RIVERS_PER_MEGA) {
					built.add(river);
					if (river.isOxbow) {
						oxbowCount++;
					}
				}
			}
		}

		if (LOGGED_NETWORKS.get() < 6 && LOGGED_NETWORKS.getAndIncrement() < 6) {
			long endNanos = System.nanoTime();
			long drainMs = (afterDrainNanos - startNanos) / 1_000_000L;
			long routeMs = (afterRouteNanos - afterDrainNanos) / 1_000_000L;
			long finMs = (endNanos - afterRouteNanos) / 1_000_000L;
			long elapsedMs = (endNanos - startNanos) / 1_000_000L;
			Outflow.LOGGER.info(
					"[Outflow] RiverAlgebra Mega ({}, {}) [{}]: rivers={}, oxbows={}, activeCells={}, maxStrahler={}, hortonRb={} (total={} ms: drain={} ms, route+ips={} ms, finalize={} ms)",
					mega.megaX, mega.megaZ, mega.profile.name(),
					built.size() - oxbowCount, oxbowCount, net.activeNodeCount,
					net.maxStrahler, String.format("%.2f", net.hortonRb),
					elapsedMs, drainMs, routeMs, finMs
			);
		}

		RegionalRiver[] riverArr = built.isEmpty() ? RegionalRiverSystem.EMPTY_RIVERS : built.toArray(new RegionalRiver[0]);
		return new RegionalRiverSystem.MegaRiverBundle(net, riverArr);
	}
}
