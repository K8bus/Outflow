package com.k8bus.outflow.worldgen.river.regional;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.region.BoundaryPortal;
import com.k8bus.outflow.worldgen.region.MegaRegion;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.river.algebra.SolvedDrainageNetwork;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Fasada i pamięć podręczna regionalnego systemu organicznych rzek opartego na ścisłej algebrze zlewni
 * (DAG Strahlera/Shreve'a, profil FastScape, hydraulika Leopolda-Maddocka/Manninga/Shieldsa, meandrowanie IPS).
 */
public final class RegionalRiverSystem {
	/** Współdzielona pusta tablica rzek regionalnych. */
	public static final RegionalRiver[] EMPTY_RIVERS = new RegionalRiver[0];

	/** Pamięć podręczna sieci rzek budowanej raz na cały {@link MegaRegion} (zero cięć na granicach MacroRegion!). */
	private static final Cache<MegaRiverCacheKey, CompletableFuture<MegaRiverBundle>> MEGA_RIVER_CACHE =
			CacheBuilder.newBuilder()
					.maximumSize(32L)
					.concurrencyLevel(32)
					.build();

	/** Globalna pamięć podręczna rzek wypływających z punktów przelewowych jezior (single-flight, 100% ciągłości między Macro/Mega). */
	private static final Cache<LakeSpilloverKey, CompletableFuture<RegionalRiver>> LAKE_SPILLOVER_CACHE =
			CacheBuilder.newBuilder()
					.maximumSize(4096L)
					.concurrencyLevel(32)
					.build();

	record MegaRiverBundle(SolvedDrainageNetwork net, RegionalRiver[] rivers) {
	}

	private record MegaRiverCacheKey(long seed, int megaX, int megaZ, RegionProfile profile) {
	}

	private record LakeSpilloverKey(long seed, int lakeStartX, int lakeStartZ, RegionProfile profile) {
	}

	private static final RegionalRiver NO_LAKE_RIVER = new RegionalRiver(
			0, 0, 0, false, false, 0, 0,
			new float[0], new float[0], new float[0], new int[0],
			new float[0], new float[0], new float[0], new float[0], new boolean[0],
			0.0f, false, false, 0, -1, 0, -1
	);

	private RegionalRiverSystem() {
	}

	/** Czyści pamięć podręczną sieci rzek regionalnych (np. przy zmianie świata lub przeładowaniu). */
	public static void clearCache() {
		MEGA_RIVER_CACHE.invalidateAll();
		LAKE_SPILLOVER_CACHE.invalidateAll();
		RegionalRiverBuilder.resetLogs();
	}

	/**
	 * Zwraca wszystkie rzeki regionalne i starorzecza przecinające wskazany {@link com.k8bus.outflow.worldgen.region.MacroRegion}.
	 * Cała algebraiczna sieć drzewa zlewni jest rozwiązywana i buforowana RAZ dla całego {@link MegaRegion}.
	 * Dodatkowo dla każdego kwalifikującego się jeziora w sąsiedztwie 3x3 generowana jest (raz globalnie)
	 * algebraiczna rzeka startująca ściśle w jego punkcie przelewowym (spillover point).
	 */
	public static RegionalRiver[] buildForMacro(
			RegionPos.RegionContext ctx,
			MegaRegion mega,
			int macroX,
			int macroZ,
			List<BoundaryPortal> portals,
			LakeBasinData[] lakes,
			SiaGlacierField siaGlacier
	) {
		MegaRiverBundle bundle = getOrBuildMegaBundle(ctx, mega);
		RegionalRiver[] allMegaRivers = bundle.rivers();
		RegionProfile profile = ctx.profile();
		int macroMinX = profile.macroMinBlock(macroX);
		int macroMinZ = profile.macroMinBlock(macroZ);
		int macroMaxX = macroMinX + profile.macroSize - 1;
		int macroMaxZ = macroMinZ + profile.macroSize - 1;

		List<RegionalRiver> filtered = new ArrayList<>(4);
		for (RegionalRiver river : allMegaRivers) {
			if (river.intersectsBox(macroMinX - 24, macroMaxX + 24, macroMinZ - 24, macroMaxZ + 24)) {
				filtered.add(river);
			}
		}

		// Rzeki algebraiczne wypływające ściśle z topologicznych punktów przelewowych (spillover point) jezior
		if (lakes != null && lakes.length > 0) {
			int reachPad = profile.macroSize;
			int minSpillWaterY = mega.seaLevel + 1;
			for (int i = 0; i < lakes.length; i++) {
				LakeBasinData lake = lakes[i];
				if (lake == null || !lake.hasSpillPoint || lake.waterLevel < minSpillWaterY) {
					continue;
				}
				if (lake.spillX + reachPad < macroMinX || lake.spillX - reachPad > macroMaxX
						|| lake.spillZ + reachPad < macroMinZ || lake.spillZ - reachPad > macroMaxZ) {
					continue;
				}
				RegionalRiver lakeRiver = getOrBuildLakeSpilloverRiver(ctx, lake);
				if (lakeRiver != null
						&& lakeRiver.intersectsBox(macroMinX - 24, macroMaxX + 24, macroMinZ - 24, macroMaxZ + 24)) {
					filtered.add(lakeRiver);
				}
			}
		}

		return filtered.isEmpty() ? EMPTY_RIVERS : filtered.toArray(new RegionalRiver[0]);
	}

	/**
	 * Organicznie rzeźbi w pojedynczym chunku {@code 16x16} wszystkie przecinające go rzeki algebraiczne i starorzecza.
	 */
	public static boolean placeRiversInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkX,
			int chunkZ,
			int seaLevel,
			List<RegionalRiver> chunkRivers,
			List<LakeBasinData> chunkLakes,
			SiaGlacierField siaGlacier,
			FastHeightSampler heightSampler,
			BlockPos.MutableBlockPos mutablePos,
			RandomSource random
	) {
		return RegionalRiverCarver.placeRiversInChunk(
				level, chunk, sections, wsHeightmap, minY, maxY, minSectionY,
				chunkX, chunkZ, seaLevel, chunkRivers, chunkLakes, siaGlacier, heightSampler, mutablePos, random
		);
	}

	static MegaRiverBundle getOrBuildMegaBundle(RegionPos.RegionContext ctx, MegaRegion mega) {
		MegaRiverCacheKey key = new MegaRiverCacheKey(ctx.worldSeed(), mega.megaX, mega.megaZ, mega.profile);
		CompletableFuture<MegaRiverBundle> existing = MEGA_RIVER_CACHE.getIfPresent(key);
		if (existing != null) {
			return existing.join();
		}
		CompletableFuture<MegaRiverBundle> fresh = new CompletableFuture<>();
		CompletableFuture<MegaRiverBundle> raced = MEGA_RIVER_CACHE.asMap().putIfAbsent(key, fresh);
		if (raced != null) {
			return raced.join();
		}
		try {
			MegaRiverBundle computed = RegionalRiverBuilder.computeForMega(ctx, mega);
			fresh.complete(computed);
			return computed;
		} catch (Throwable t) {
			MEGA_RIVER_CACHE.invalidate(key);
			fresh.completeExceptionally(t);
			throw t;
		}
	}

	private static RegionalRiver getOrBuildLakeSpilloverRiver(
			RegionPos.RegionContext ctx,
			LakeBasinData lake
	) {
		RegionProfile profile = ctx.profile();
		if (!RegionalRiverBuilder.shouldLakeSpawnSpilloverRiver(ctx.worldSeed(), lake, profile)) {
			return null;
		}
		LakeSpilloverKey key = new LakeSpilloverKey(ctx.worldSeed(), lake.startX, lake.startZ, profile);
		CompletableFuture<RegionalRiver> existing = LAKE_SPILLOVER_CACHE.getIfPresent(key);
		if (existing != null) {
			RegionalRiver res = existing.join();
			return res == NO_LAKE_RIVER ? null : res;
		}
		CompletableFuture<RegionalRiver> fresh = new CompletableFuture<>();
		CompletableFuture<RegionalRiver> raced = LAKE_SPILLOVER_CACHE.asMap().putIfAbsent(key, fresh);
		if (raced != null) {
			RegionalRiver res = raced.join();
			return res == NO_LAKE_RIVER ? null : res;
		}
		try {
			int lakeMegaX = lake.startX >> profile.megaShift;
			int lakeMegaZ = lake.startZ >> profile.megaShift;
			MegaRegion lakeMega = MegaRegion.getOrCompute(ctx, lakeMegaX, lakeMegaZ);
			MegaRiverBundle lakeMegaBundle = getOrBuildMegaBundle(ctx, lakeMega);
			RegionalRiver computed = RegionalRiverBuilder.computeLakeSpilloverRiver(ctx, lake, lakeMegaBundle, lakeMega.seaLevel);
			fresh.complete(computed != null ? computed : NO_LAKE_RIVER);
			return computed;
		} catch (Throwable t) {
			LAKE_SPILLOVER_CACHE.invalidate(key);
			fresh.completeExceptionally(t);
			Outflow.LOGGER.error("[Outflow] Failed computing lake spillover river at ({}, {})", lake.spillX, lake.spillZ, t);
			return null;
		}
	}
}
