package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.config.OutflowConfig;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.lake.BasinProfile;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.lake.LakeWaterworksCache;
import com.k8bus.outflow.worldgen.lake.ResolvedGridWaterworks;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverData;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverSystem;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiver;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiverSystem;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;

/**
 * Konstruktor {@link MacroRegion}: łączy nadrzędny {@link MegaRegion}, rozwiązane jeziora i ich reżimy,
 * pole lodowców SIA, korytarze rzeczne, rzeki regionalne oraz przestrzenne kubełkowanie {@link NanoBucket}.
 */
final class MacroRegionBuilder {
	private MacroRegionBuilder() {
	}

	/**
	 * Oblicza kompletny {@link MacroRegion}: pobiera nadrzędny {@link MegaRegion}, rozwiązuje jeziora
	 * i ich reżimy, uruchamia solver lodowców 2D SIA, ekstrahuje korytarze rzeczne oraz strefy lodowcowe
	 * z poziomu Mega, a na koniec indeksuje wszystkie cechy w kubełkach {@link NanoBucket}.
	 */
	static MacroRegion compute(
			RegionPos.RegionContext ctx,
			int macroX,
			int macroZ,
			int hintChunkX,
			int hintChunkZ
	) {
		long startNanos = System.nanoTime();
		RegionProfile profile = ctx.profile();
		int megaX = profile.macroToMega(macroX);
		int megaZ = profile.macroToMega(macroZ);
		MegaRegion mega = MegaRegion.getOrCompute(ctx, megaX, megaZ);

		// Rozwiąż niecki jezior wyrównane 1:1 przez deduplikowaną pamięć podręczną siatki LakeWaterworksCache
		// (współdzieloną z LakeStructureGuard, z zachowaniem 9-kierunkowego równoległego rozgrzewania C2ME).
		BasinProfile basinProfile = profile.basinProfile();
		ResolvedGridWaterworks lakeWaterworks = LakeWaterworksCache.getResolvedGridWaterworks(
				ctx.registryAccess(),
				ctx.heightAccessor(),
				ctx.chunkGenerator(),
				ctx.randomState(),
				ctx.worldSeed(),
				macroX,
				macroZ,
				hintChunkX,
				hintChunkZ,
				basinProfile
		);
		LakeBasinData[] lakes = lakeWaterworks.lakes();
		CryoRegime[] lakeRegimes = lakes.length == 0 ? MacroRegion.EMPTY_REGIMES : new CryoRegime[lakes.length];
		BasinGlacierPlan[] lakeGlaciers = lakes.length == 0
				? MacroRegion.EMPTY_LAKE_GLACIERS
				: new BasinGlacierPlan[lakes.length];
		if (lakes.length > 0) {
			NoiseBiomeResolver NoiseBiomeResolver = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());
			FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
					ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
			);
			for (int i = 0; i < lakes.length; i++) {
				LakeBasinData lake = lakes[i];
				Holder<Biome> centerBiome = NoiseBiomeResolver.getNoiseBiome(
						lake.startX >> 2, lake.waterLevel >> 2, lake.startZ >> 2
				);
				// Spróbkuj 8 punktów wokół brzegu, aby jezioro otoczone zimowymi biomami (np. kieszeń łąki w grove/frozen_peaks)
				// zamarzało spójnie zamiast tworzyć nienaturalnie ciepłą dziurę w ośnieżonej niecce.
				lake.ambientTempCap = computeWinterEnclosureTempCap(NoiseBiomeResolver, lake);
				CryoRegime exactRegime = BasinGlacierSystem.classifyBasinRegime(
						ctx, mega, NoiseBiomeResolver, heightSampler, centerBiome, lake, mega.seaLevel
				);
				// Równinne ICE_SHOVE_PLAINS korzysta z brzegowych torosów BasinGlacierSystem;
				// alpejskie lodowce dolinne i klify cielenia rozwiązuje globalnie SiaGlacierField.
				BasinGlacierPlan plan = (exactRegime == CryoRegime.ICE_SHOVE_PLAINS && OutflowConfig.glaciers().iceShovesEnabled)
						? BasinGlacierSystem.getOrBuildPlan(ctx, mega, lake, exactRegime)
						: null;
				lakeRegimes[i] = exactRegime;
				lakeGlaciers[i] = plan;
			}
		}

		// Zunifikowany solver alpejskich lodowców 2D SIA na obszarze regionu Macro wraz z marginesem halo
		SiaGlacierField siaGlacier = SiaGlacierField.getOrCompute(ctx, mega, macroX, macroZ, lakeWaterworks.neighborhoodLakes());
		BasinGlacierPlan[] valleyGlaciers = MacroRegion.EMPTY_LAKE_GLACIERS;

		int minBlockX = profile.macroMinBlock(macroX);
		int minBlockZ = profile.macroMinBlock(macroZ);
		int maxBlockX = minBlockX + profile.macroSize - 1;
		int maxBlockZ = minBlockZ + profile.macroSize - 1;
		List<BoundaryPortal> portals = mega.getPortalsForMacro(macroX, macroZ);

		// Wyznacz okno zgrubnych komórek tego regionu Macro w siatce MegaRegion
		int localMacroX = macroX & profile.macrosPerMegaMask;
		int localMacroZ = macroZ & profile.macrosPerMegaMask;
		int cellsPerMacro = profile.megaCellsPerMacro;
		int startPx = mega.halo + localMacroX * cellsPerMacro;
		int startPz = mega.halo + localMacroZ * cellsPerMacro;
		int endPx = startPx + cellsPerMacro - 1;
		int endPz = startPz + cellsPerMacro - 1;
		int side = mega.side;

		int[] regimeHistogram = new int[CryoRegime.values().length];
		float maxWaterFlux = 0.0f;
		float maxIceFlux = 0.0f;

		List<MacroRiverCorridor> riverList = new ArrayList<>();
		List<MacroGlacierZone> glacierList = new ArrayList<>();

		// Przeskanuj komórki Mega tego regionu (z 1-komórkowym marginesem), aby zbudować odcinki rzek i strefy lodowcowe
		int scanMinPx = Math.max(0, startPx - 1);
		int scanMaxPx = Math.min(side - 1, endPx + 1);
		int scanMinPz = Math.max(0, startPz - 1);
		int scanMaxPz = Math.min(side - 1, endPz + 1);

		int glacialWallCells = 0;
		int plainsShoveCells = 0;
		long glacierSumX = 0L;
		long glacierSumZ = 0L;
		long glacierSumY = 0L;
		float glacierMaxFlux = 0.0f;
		float glacierPushX = 0.0f;
		float glacierPushZ = 0.0f;
		int glacierMinX = Integer.MAX_VALUE;
		int glacierMaxX = Integer.MIN_VALUE;
		int glacierMinZ = Integer.MAX_VALUE;
		int glacierMaxZ = Integer.MIN_VALUE;

		int cellHalf = profile.megaCellSize >> 1;
		for (int pz = scanMinPz; pz <= scanMaxPz; pz++) {
			int row = pz * side;
			boolean coreZ = pz >= startPz && pz <= endPz;
			for (int px = scanMinPx; px <= scanMaxPx; px++) {
				int idx = row + px;
				boolean inCore = coreZ && px >= startPx && px <= endPx;
				CryoRegime r = mega.getRegime(idx);
				float wf = mega.getWaterFlux(idx);
				float icf = mega.getIceFlux(idx);

				if (inCore) {
					regimeHistogram[r.id]++;
					if (wf > maxWaterFlux) maxWaterFlux = wf;
					if (icf > maxIceFlux) maxIceFlux = icf;
				}

				int wx0 = mega.cellCenterBlockX(px);
				int wz0 = mega.cellCenterBlockZ(pz);

				// Wyodrębnij skierowane odcinki korytarzy rzecznych nachodzące na ten region Macro
				if (RegionProfile.ENABLE_RIVERS && OutflowConfig.rivers().regionalRiversEnabled && wf >= profile.minRiverPortalFlux * OutflowConfig.main().portalFluxScale && r != CryoRegime.OCEAN_SINK) {
					int u = mega.getFlowTo(idx);
					if (u >= 0) {
						int wx1 = mega.cellCenterBlockX(u % side);
						int wz1 = mega.cellCenterBlockZ(u / side);
						float hw0 = Math.min(22.0f, 2.0f + (float) Math.sqrt(wf) * 0.72f);
						float hw1 = Math.min(22.0f, 2.0f + (float) Math.sqrt(Math.max(wf, mega.getWaterFlux(u))) * 0.72f);
						int pad = (int) Math.ceil(Math.max(hw0, hw1)) + profile.megaCellSize / 2;
						int rMinX = Math.min(wx0, wx1) - pad;
						int rMaxX = Math.max(wx0, wx1) + pad;
						int rMinZ = Math.min(wz0, wz1) - pad;
						int rMaxZ = Math.max(wz0, wz1) + pad;
						if (rMaxX >= minBlockX && rMinX <= maxBlockX && rMaxZ >= minBlockZ && rMinZ <= maxBlockZ) {
							riverList.add(new MacroRiverCorridor(
									idx,
									new int[]{wx0, wx1},
									new int[]{wz0, wz1},
									new int[]{mega.getPrelimY(idx), mega.getPrelimY(u)},
									new float[]{hw0, hw1},
									wf,
									rMinX, rMaxX, rMinZ, rMaxZ
							));
						}
					}
				}

				// Zliczaj i agreguj komórki glacjalne oraz równinnych torosów wewnątrz rdzenia tego regionu Macro
				if (inCore && (r == CryoRegime.GLACIAL_WALL || r == CryoRegime.ICE_SHOVE_PLAINS)) {
					if (r == CryoRegime.GLACIAL_WALL) {
						glacialWallCells++;
					} else {
						plainsShoveCells++;
					}
					glacierSumX += wx0;
					glacierSumZ += wz0;
					glacierSumY += mega.getPrelimY(idx);
					if (icf > glacierMaxFlux) glacierMaxFlux = icf;
					glacierPushX += mega.getPushDirX(idx);
					glacierPushZ += mega.getPushDirZ(idx);
					glacierMinX = Math.min(glacierMinX, wx0 - cellHalf);
					glacierMaxX = Math.max(glacierMaxX, wx0 + cellHalf);
					glacierMinZ = Math.min(glacierMinZ, wz0 - cellHalf);
					glacierMaxZ = Math.max(glacierMaxZ, wz0 + cellHalf);
				}
			}
		}

		// Wyznacz dominujący reżim w tym regionie Macro na podstawie histogramu komórek
		CryoRegime dominant = CryoRegime.LIQUID;
		int bestCount = -1;
		for (int i = 0; i < regimeHistogram.length; i++) {
			if (regimeHistogram[i] > bestCount) {
				bestCount = regimeHistogram[i];
				dominant = CryoRegime.byId(i);
			}
		}

		// Jeśli wykryto komórki glacjalne, utwórz podsumowującą strefę MacroGlacierZone z kierunkiem naporu i wysokością ściany
		int totalGlacialCells = glacialWallCells + plainsShoveCells;
		if (totalGlacialCells > 0) {
			MacroGlacierStyle style;
			if (glacialWallCells >= plainsShoveCells) {
				boolean hasGlacierPortal = false;
				for (int i = 0, n = portals.size(); i < n; i++) {
					if (portals.get(i).kind() == BoundaryPortal.PortalKind.GLACIER_FLOW) {
						hasGlacierPortal = true;
						break;
					}
				}
				style = hasGlacierPortal ? MacroGlacierStyle.VALLEY_WALL : MacroGlacierStyle.BASIN_ICE_CAP;
			} else {
				style = MacroGlacierStyle.PLAINS_ICE_SHOVE;
			}

			float pLen = (float) Math.hypot(glacierPushX, glacierPushZ);
			float pDirX = pLen > 1.0e-4f ? glacierPushX / pLen : 1.0f;
			float pDirZ = pLen > 1.0e-4f ? glacierPushZ / pLen : 0.0f;
			float normMass = Math.min(1.0f, (float) Math.sqrt(Math.max(1.0f, glacierMaxFlux) / 64.0f));
			float wallHeight = (style == MacroGlacierStyle.PLAINS_ICE_SHOVE ? 10.0f : 16.0f)
					+ normMass * (profile.baseMaxIceWallHeight - 12.0f);

			glacierList.add(new MacroGlacierZone(
					style,
					(int) (glacierSumX / totalGlacialCells),
					(int) (glacierSumZ / totalGlacialCells),
					(int) (glacierSumY / totalGlacialCells),
					glacierMaxFlux,
					wallHeight,
					pDirX,
					pDirZ,
					Math.max(minBlockX, glacierMinX),
					Math.min(maxBlockX, glacierMaxX),
					Math.max(minBlockZ, glacierMinZ),
					Math.min(maxBlockZ, glacierMaxZ)
			));
		}

		MacroRiverCorridor[] rivers = riverList.isEmpty() ? MacroRiverCorridor.EMPTY : riverList.toArray(new MacroRiverCorridor[0]);
		MacroGlacierZone[] glaciers = glacierList.isEmpty() ? MacroGlacierZone.EMPTY : glacierList.toArray(new MacroGlacierZone[0]);

		// Zbuduj gładkie, bezszwowe rzeki regionalne i meandry przybrzeżne (Y=63/64 -> ocean Y=62) z grafu D8 Mega
		// oraz algebraiczne rzeki wypływające ściśle z punktów przelewowych (spillover point) jezior w sąsiedztwie 3x3
		RegionalRiver[] regionalRivers = (RegionProfile.ENABLE_RIVERS && OutflowConfig.rivers().enabled && OutflowConfig.rivers().regionalRiversEnabled)
				? RegionalRiverSystem.buildForMacro(ctx, mega, macroX, macroZ, portals, lakeWaterworks.neighborhoodLakes(), siaGlacier)
				: RegionalRiverSystem.EMPTY_RIVERS;

		// Zindeksuj aktywne jeziora, rzeki, strefy lodowcowe, pole SIA i portale w kubełkach 64x64 NanoRegion dla odczytu O(1)
		int[] bucketStats = new int[2];
		NanoBucket[] buckets = buildNanoBuckets(
				profile, minBlockX, minBlockZ,
				lakes, lakeGlaciers, rivers, regionalRivers,
				lakeWaterworks.rivers(), glaciers, portals, siaGlacier,
				bucketStats
		);

		long elapsed = System.nanoTime() - startNanos;
		return new MacroRegion(
				macroX, macroZ, profile, mega, dominant,
				lakeWaterworks, lakes, lakeRegimes, lakeGlaciers, valleyGlaciers, siaGlacier,
				portals, rivers, regionalRivers, glaciers, maxWaterFlux, maxIceFlux,
				buckets, bucketStats[0], bucketStats[1], elapsed
		);
	}

	private static NanoBucket[] buildNanoBuckets(
			RegionProfile profile,
			int minBlockX,
			int minBlockZ,
			LakeBasinData[] lakes,
			BasinGlacierPlan[] lakeGlaciers,
			MacroRiverCorridor[] rivers,
			RegionalRiver[] regionalRivers,
			OutflowRiverData[] outflowRivers,
			MacroGlacierZone[] glaciers,
			List<BoundaryPortal> portals,
			SiaGlacierField siaGlacier,
			int[] outStats
	) {
		int nanoAxis = profile.nanosPerMacroAxis;
		int nanoCount = profile.nanosPerMacroCount;
		int nanoSize = profile.nanoSize;
		NanoBucket[] buckets = new NanoBucket[nanoCount];
		int activeNanoCount = 0;
		int lakeNanoCount = 0;

		List<LakeBasinData> tmpL = new ArrayList<>(4);
		List<BasinGlacierPlan> tmpLG = new ArrayList<>(4);
		List<MacroRiverCorridor> tmpR = new ArrayList<>(4);
		List<RegionalRiver> tmpRR = new ArrayList<>(4);
		List<OutflowRiverData> tmpOR = new ArrayList<>(4);
		List<MacroGlacierZone> tmpG = new ArrayList<>(2);
		List<BoundaryPortal> tmpP = new ArrayList<>(2);

		for (int nz = 0; nz < nanoAxis; nz++) {
			int nMinZ = minBlockZ + (nz << profile.nanoShift);
			int nMaxZ = nMinZ + nanoSize - 1;
			int row = nz << profile.nanosPerMacroShift;
			for (int nx = 0; nx < nanoAxis; nx++) {
				int nMinX = minBlockX + (nx << profile.nanoShift);
				int nMaxX = nMinX + nanoSize - 1;
				int localNanoIdx = row | nx;

				tmpL.clear();
				tmpLG.clear();
				for (int i = 0; i < lakes.length; i++) {
					BasinGlacierPlan gPlan = lakeGlaciers[i];
					if (lakes[i].intersectsBox(nMinX, nMaxX, nMinZ, nMaxZ)
							|| (gPlan != null && gPlan.intersectsBox(nMinX, nMaxX, nMinZ, nMaxZ))) {
						tmpL.add(lakes[i]);
						tmpLG.add(gPlan);
					}
				}
				tmpR.clear();
				for (int i = 0; i < rivers.length; i++) {
					if (rivers[i].intersectsBox(nMinX, nMaxX, nMinZ, nMaxZ)) {
						tmpR.add(rivers[i]);
					}
				}
				tmpRR.clear();
				for (int i = 0; i < regionalRivers.length; i++) {
					if (regionalRivers[i].intersectsBox(nMinX, nMaxX, nMinZ, nMaxZ)) {
						tmpRR.add(regionalRivers[i]);
					}
				}
				tmpOR.clear();
				for (int i = 0; i < outflowRivers.length; i++) {
					if (outflowRivers[i].intersectsBox(nMinX, nMaxX, nMinZ, nMaxZ)) {
						tmpOR.add(outflowRivers[i]);
					}
				}
				tmpG.clear();
				for (int i = 0; i < glaciers.length; i++) {
					if (glaciers[i].intersectsBox(nMinX, nMaxX, nMinZ, nMaxZ)) {
						tmpG.add(glaciers[i]);
					}
				}
				tmpP.clear();
				for (int i = 0, n = portals.size(); i < n; i++) {
					BoundaryPortal p = portals.get(i);
					if (p.blockX() >= nMinX - 16 && p.blockX() <= nMaxX + 16
							&& p.blockZ() >= nMinZ - 16 && p.blockZ() <= nMaxZ + 16) {
						tmpP.add(p);
					}
				}
				SiaGlacierField nanoSia = siaGlacier.isNanoActive(localNanoIdx) ? siaGlacier : null;

				if (tmpL.isEmpty() && tmpR.isEmpty() && tmpRR.isEmpty() && tmpOR.isEmpty() && tmpG.isEmpty() && tmpP.isEmpty() && nanoSia == null) {
					buckets[localNanoIdx] = NanoBucket.EMPTY;
				} else {
					activeNanoCount++;
					if (!tmpL.isEmpty()) {
						lakeNanoCount++;
					}
					buckets[localNanoIdx] = new NanoBucket(
							tmpL.isEmpty() ? LakeBasinData.EMPTY_LAKES : tmpL.toArray(new LakeBasinData[0]),
							tmpLG.isEmpty() ? MacroRegion.EMPTY_LAKE_GLACIERS : tmpLG.toArray(new BasinGlacierPlan[0]),
							MacroRegion.EMPTY_LAKE_GLACIERS,
							tmpR.isEmpty() ? MacroRiverCorridor.EMPTY : tmpR.toArray(new MacroRiverCorridor[0]),
							tmpRR.isEmpty() ? RegionalRiverSystem.EMPTY_RIVERS : tmpRR.toArray(new RegionalRiver[0]),
							tmpOR.isEmpty() ? OutflowRiverSystem.EMPTY_RIVERS : tmpOR.toArray(new OutflowRiverData[0]),
							tmpG.isEmpty() ? MacroGlacierZone.EMPTY : tmpG.toArray(new MacroGlacierZone[0]),
							tmpP.isEmpty() ? MacroRegion.EMPTY_PORTALS : tmpP.toArray(new BoundaryPortal[0]),
							nanoSia
					);
				}
			}
		}

		outStats[0] = activeNanoCount;
		outStats[1] = lakeNanoCount;
		return buckets;
	}

	/**
	 * Próbkuje 8 punktów kierunkowych tuż poza linią brzegową jeziora, aby wykryć niecki otoczone zimowymi
	 * biomami (np. kieszeń biomu {@code meadow} wewnątrz {@code grove} lub {@code frozen_peaks}).
	 * Zwraca górne ograniczenie temperatury zamarzania, gdy jezioro jest otoczone zimą, lub {@link Float#POSITIVE_INFINITY}.
	 */
	private static float computeWinterEnclosureTempCap(
			NoiseBiomeResolver NoiseBiomeResolver,
			LakeBasinData lake
	) {
		int cx = (lake.minBlockX + lake.maxBlockX) >> 1;
		int cz = (lake.minBlockZ + lake.maxBlockZ) >> 1;
		int rx = Math.max(8, (lake.maxBlockX - lake.minBlockX) >> 1) + 8;
		int rz = Math.max(8, (lake.maxBlockZ - lake.minBlockZ) >> 1) + 8;
		int drx = (rx * 78) / 100;
		int drz = (rz * 78) / 100;
		int sampleY = lake.waterLevel + 6;
		int qy = sampleY >> 2;
		float elevLapse = sampleY > 80 ? (sampleY - 80) * 0.00125f : 0.0f;

		int[] ox = {rx, -rx, 0, 0, drx, -drx, drx, -drx};
		int[] oz = {0, 0, rz, -rz, drz, drz, -drz, -drz};

		int freezingCount = 0;
		float allSum = 0.0f;
		float coldSum = 0.0f;
		for (int k = 0; k < 8; k++) {
			Holder<Biome> b = NoiseBiomeResolver.getNoiseBiome((cx + ox[k]) >> 2, qy, (cz + oz[k]) >> 2);
			float t = b.value().getBaseTemperature() - elevLapse;
			allSum += t;
			if (t < 0.15f) {
				freezingCount++;
				coldSum += t;
			}
		}
		float avgAll = allSum * 0.125f;
		if (freezingCount >= 5 || (freezingCount >= 4 && avgAll < 0.12f)) {
			return Math.min(0.0f, coldSum / freezingCount);
		}
		return Float.POSITIVE_INFINITY;
	}
}
