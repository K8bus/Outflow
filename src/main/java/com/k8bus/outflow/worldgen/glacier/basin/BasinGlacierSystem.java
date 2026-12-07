package com.k8bus.outflow.worldgen.glacier.basin;

import com.google.common.cache.Cache;
import com.k8bus.outflow.config.OutflowConfig;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Fasada systemu lodowców dolinnych i spiętrzeń lodu brzegowego (torosów), zarządzająca cache'ami
 * planów, skalowaniem wysokości ścian oraz orkiestracją klasyfikacji, budowy, ewaluacji i umieszczania w chunku.
 */
public final class BasinGlacierSystem {
	/** Mnożnik wysokości klifów lodowcowych i torosów zmieniany w locie komendą {@code /outflow glacier scale}. */
	public static volatile float wallHeightScale = 1.0f;

	/** Wspólna pusta tablica planów, żeby nie alokować nowej gdy w regionie nie ma lodowców. */
	public static final BasinGlacierPlan[] EMPTY_PLANS = new BasinGlacierPlan[0];

	/** Cache planów lodowców powiązanych z basenami jezior (kluczowany seedem, startem jeziora, profilem i skalą). */
	private static final Cache<PlanCacheKey, Optional<BasinGlacierPlan>> PLAN_CACHE = CacheBuilder.newBuilder()
			.maximumSize(1024L)
			.concurrencyLevel(32)
			.build();

	/** Cache surowych (przed deduplikacją między sąsiednimi Macro) planów samodzielnych lodowców dolinnych. */
	private static final Cache<StandaloneMacroKey, BasinGlacierPlan[]> RAW_STANDALONE_CACHE = CacheBuilder.newBuilder()
			.maximumSize(1024L)
			.concurrencyLevel(32)
			.build();

	/** Klucz cache dla planu lodowca przypisanego do konkretnego basenu jeziora. */
	private record PlanCacheKey(long seed, int startX, int startZ, RegionProfile profile, int scaleKey) {
	}

	/** Klucz cache dla surowych samodzielnych lodowców wykrytych w danym regionie Macro. */
	private record StandaloneMacroKey(long seed, int macroX, int macroZ, RegionProfile profile, int scaleKey) {
	}

	private BasinGlacierSystem() {
	}

	/** Czyści oba cache planów lodowcowych (wywoływane np. przy zmianie świata lub skali wysokości). */
	public static void clearCache() {
		PLAN_CACHE.invalidateAll();
		RAW_STANDALONE_CACHE.invalidateAll();
	}

	/** Ustawia mnożnik wysokości klifów/torosów (ograniczony do 0.25..3.0) i czyści wszystkie cache regionów. */
	public static void setWallHeightScale(float scale) {
		OutflowConfig.setGlacierWallHeightScale(scale);
	}

	public static CryoRegime classifyBasinRegime(
			Holder<Biome> centerBiome,
			LakeBasinData lake,
			int seaLevel
	) {
		return CryoRegimeClassifier.classifyBasinRegime(centerBiome, lake, seaLevel);
	}

	public static CryoRegime classifyBasinRegime(
			RegionPos.RegionContext ctx,
			MegaRegion mega,
			NoiseBiomeResolver NoiseBiomeResolver,
			FastHeightSampler heightSampler,
			Holder<Biome> centerBiome,
			LakeBasinData lake,
			int seaLevel
	) {
		return CryoRegimeClassifier.classifyBasinRegime(ctx, mega, NoiseBiomeResolver, heightSampler, centerBiome, lake, seaLevel);
	}

	/**
	 * Wyznacza wszystkie samodzielne lodowce dolinne (bez jeziora) nachodzące na region Macro {@code (macroX, macroZ)}.
	 * Zbiera surowe kandydatury z sąsiedztwa 3×3 Macro (gwarantuje 100% bezszwowość na granicach Macro),
	 * deduplikuje je w deterministycznej kolejności i pomija doliny zajęte już przez lodowce jeziorne.
	 */
	public static BasinGlacierPlan[] getResolvedStandaloneValleyGlaciers(
			RegionPos.RegionContext ctx,
			MegaRegion hintMega,
			int macroX,
			int macroZ,
			BasinGlacierPlan[] existingLakeGlaciers
	) {
		RegionProfile profile = ctx.profile();
		int macroMinX = profile.macroMinBlock(macroX);
		int macroMinZ = profile.macroMinBlock(macroZ);
		int macroMaxX = macroMinX + profile.macroSize - 1;
		int macroMaxZ = macroMinZ + profile.macroSize - 1;
		float minLakeGlacierDist = profile == RegionProfile.MEGA ? 200.0f : 128.0f;
		float minLakeGlacierDistSq = minLakeGlacierDist * minLakeGlacierDist;

		List<BasinGlacierPlan> collected = null;
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				BasinGlacierPlan[] raw = getRawStandaloneValleyGlaciers(ctx, hintMega, macroX + dx, macroZ + dz);
				for (int i = 0; i < raw.length; i++) {
					BasinGlacierPlan plan = raw[i];
					if (collected == null) {
						collected = new ArrayList<>(8);
					}
					collected.add(plan);
				}
			}
		}
		if (collected == null || collected.isEmpty()) {
			return EMPTY_PLANS;
		}
		// Deterministyczny globalny porządek priorytetów w oknie 3x3 Macro -> symetryczna deduplikacja na granicach
		collected.sort((a, b) -> {
			int cmp = Integer.compare(b.glacierCellCount, a.glacierCellCount);
			if (cmp != 0) return cmp;
			cmp = Integer.compare(a.minBlockX, b.minBlockX);
			return cmp != 0 ? cmp : Integer.compare(a.minBlockZ, b.minBlockZ);
		});
		List<BasinGlacierPlan> resolved = new ArrayList<>(4);
		List<BasinGlacierPlan> acceptedAll = new ArrayList<>(collected.size());
		for (int i = 0; i < collected.size(); i++) {
			BasinGlacierPlan plan = collected.get(i);
			boolean overlapsStandalone = false;
			if (existingLakeGlaciers != null) {
				for (int k = 0; k < existingLakeGlaciers.length; k++) {
					BasinGlacierPlan lg = existingLakeGlaciers[k];
					if (lg != null && lg.intersectsBox(plan.minBlockX - 24, plan.maxBlockX + 24, plan.minBlockZ - 24, plan.maxBlockZ + 24)) {
						overlapsStandalone = true;
						break;
					}
				}
			}
			if (overlapsStandalone) {
				continue;
			}
			for (int k = 0; k < acceptedAll.size(); k++) {
				BasinGlacierPlan ex = acceptedAll.get(k);
				float ddx = plan.centroidX - ex.centroidX;
				float ddz = plan.centroidZ - ex.centroidZ;
				if (ddx * ddx + ddz * ddz < minLakeGlacierDistSq) {
					overlapsStandalone = true;
					break;
				}
			}
			if (overlapsStandalone) {
				continue;
			}
			acceptedAll.add(plan);
			if (plan.intersectsBox(macroMinX, macroMaxX, macroMinZ, macroMaxZ)) {
				resolved.add(plan);
			}
		}
		return resolved.isEmpty() ? EMPTY_PLANS : resolved.toArray(new BasinGlacierPlan[0]);
	}

	/** Zwraca z cache (lub oblicza) listę surowych samodzielnych lodowców dolinnych startujących w danym Macro. */
	private static BasinGlacierPlan[] getRawStandaloneValleyGlaciers(
			RegionPos.RegionContext ctx,
			MegaRegion hintMega,
			int macroX,
			int macroZ
	) {
		int scaleKey = Math.round(wallHeightScale * 100.0f);
		StandaloneMacroKey key = new StandaloneMacroKey(ctx.worldSeed(), macroX, macroZ, ctx.profile(), scaleKey);
		BasinGlacierPlan[] cached = RAW_STANDALONE_CACHE.getIfPresent(key);
		if (cached != null) {
			return cached;
		}
		BasinGlacierPlan[] computed = StandaloneGlacierDiscovery.discoverStandaloneValleyGlaciers(ctx, hintMega, macroX, macroZ);
		BasinGlacierPlan[] prev = RAW_STANDALONE_CACHE.asMap().putIfAbsent(key, computed);
		return prev != null ? prev : computed;
	}

	/**
	 * Zwraca z cache (lub buduje od zera) plan lodowca / torosów powiązany z konkretnym basenem jeziora.
	 * Zwraca {@code null}, jeśli reżim to ani {@code GLACIAL_WALL}, ani {@code ICE_SHOVE_PLAINS},
	 * albo gdy niecka nie spełnia wymogów geometrycznych lodowca.
	 */
	public static BasinGlacierPlan getOrBuildPlan(
			RegionPos.RegionContext ctx,
			MegaRegion hintMega,
			LakeBasinData lake,
			CryoRegime exactRegime
	) {
		if (exactRegime != CryoRegime.GLACIAL_WALL && exactRegime != CryoRegime.ICE_SHOVE_PLAINS) {
			return null;
		}
		int scaleKey = Math.round(wallHeightScale * 100.0f);
		PlanCacheKey key = new PlanCacheKey(ctx.worldSeed(), lake.startX, lake.startZ, ctx.profile(), scaleKey);
		Optional<BasinGlacierPlan> cached = PLAN_CACHE.getIfPresent(key);
		if (cached != null) {
			return cached.orElse(null);
		}

		Optional<BasinGlacierPlan> built = Optional.ofNullable(BasinGlacierPlanBuilder.buildPlan(ctx, hintMega, lake, exactRegime));
		Optional<BasinGlacierPlan> prev = PLAN_CACHE.asMap().putIfAbsent(key, built);
		return (prev != null ? prev : built).orElse(null);
	}

	public static void evaluateColumn(BasinGlacierPlan plan, int wx, int wz, BasinGlacierColumnSample out) {
		BasinGlacierColumnEvaluator.evaluateColumn(plan, wx, wz, out);
	}

	public static boolean placeGlacialWallInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkMinX,
			int chunkMinZ,
			BasinGlacierPlan plan,
			BlockPos.MutableBlockPos mutablePos,
			RandomSource random
	) {
		return BasinGlacierPlacer.placeGlacialWallInChunk(
				level, chunk, sections, wsHeightmap, minY, maxY, minSectionY, chunkMinX, chunkMinZ, plan, mutablePos, random
		);
	}

	public static boolean placeIceShoveWallInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkX,
			int chunkZ,
			int chunkMinX,
			int chunkMinZ,
			BasinGlacierPlan plan,
			BlockPos.MutableBlockPos mutablePos
	) {
		return BasinGlacierPlacer.placeIceShoveWallInChunk(
				level, chunk, sections, wsHeightmap, minY, maxY, minSectionY, chunkX, chunkZ, chunkMinX, chunkMinZ, plan, mutablePos
		);
	}
}
