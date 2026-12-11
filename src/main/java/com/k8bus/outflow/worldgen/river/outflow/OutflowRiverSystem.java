package com.k8bus.outflow.worldgen.river.outflow;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.lake.BasinProfile;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Fasada i pamięć podręczna systemu rzek odpływowych A* z jezior, wodospadów klifowych
 * oraz kotłów eworsyjnych u ich podnóża.
 */
public final class OutflowRiverSystem {
	/** Pusta tablica rzek współdzielona przez komórki siatki bez rzek odpływowych. */
	public static final OutflowRiverData[] EMPTY_RIVERS = new OutflowRiverData[0];

	private record RiverCacheKey(long seed, int lakeStartX, int lakeStartZ, BasinProfile profile) {
	}

	private static final Cache<RiverCacheKey, CompletableFuture<OutflowRiverData>> RIVER_CACHE = CacheBuilder.newBuilder()
			.maximumSize(4096L)
			.concurrencyLevel(32)
			.build();

	private static final OutflowRiverData NO_RIVER = new OutflowRiverData(
			0, 0, 0,
			new float[0], new float[0], new float[0], new int[0], new float[0], new float[0], new boolean[0],
			new PlungePool[0],
			0, -1, 0, -1, 0
	);

	private OutflowRiverSystem() {
	}

	/** Czyści pamięć podręczną wyznaczonych rzek odpływowych. */
	public static void clearCache() {
		RIVER_CACHE.invalidateAll();
	}

	/**
	 * Pobiera z globalnej pamięci podręcznej lub jednorazowo (wzorzec single-flight) wyznacza
	 * optymalną rzekę odpływową dla podanego jeziora. Zwraca {@code null}, jeśli jezioro leży zbyt nisko,
	 * nie wylosowało odpływu albo nie istnieje naturalna trasa spływu.
	 */
	public static OutflowRiverData getOrComputeRiver(
			HolderGetter.Provider registryAccess,
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long worldSeed,
			LakeBasinData lake,
			BasinProfile profile
	) {
		if (lake.waterLevel < OutflowRiverPathfinder.OCEAN_WATER_Y + 2) {
			return null;
		}
		if (!OutflowRiverPathfinder.shouldLakeHaveOutflow(worldSeed, lake, profile)) {
			return null;
		}

		RiverCacheKey key = new RiverCacheKey(worldSeed, lake.startX, lake.startZ, profile);
		CompletableFuture<OutflowRiverData> existing = RIVER_CACHE.getIfPresent(key);
		if (existing != null) {
			try {
				OutflowRiverData data = existing.join();
				return data == NO_RIVER ? null : data;
			} catch (Exception ignored) {
				return null;
			}
		}

		CompletableFuture<OutflowRiverData> created = new CompletableFuture<>();
		CompletableFuture<OutflowRiverData> racer = RIVER_CACHE.asMap().putIfAbsent(key, created);
		if (racer != null) {
			try {
				OutflowRiverData data = racer.join();
				return data == NO_RIVER ? null : data;
			} catch (Exception ignored) {
				return null;
			}
		}

		try {
			OutflowRiverPathfinder.TracedOutflowPath traced = OutflowRiverPathfinder.traceCoarseOutflowPath(
					registryAccess, heightAccessor, chunkGenerator, randomState, worldSeed, lake, profile
			);
			OutflowRiverData computed = traced != null
					? OutflowRiverBuilder.buildFromCoarsePath(traced, worldSeed, lake, profile)
					: null;
			OutflowRiverData stored = computed != null ? computed : NO_RIVER;
			created.complete(stored);
			return computed;
		} catch (Throwable t) {
			RIVER_CACHE.invalidate(key);
			created.completeExceptionally(t);
			Outflow.LOGGER.error("[Outflow] Failed finding optimal outflow river for lake ({}, {})", lake.startX, lake.startZ, t);
			return null;
		}
	}

	/**
	 * Organicznie rzeźbi w danym chunku koryta rzek odpływowych, wodospady i kotły eworsyjne.
	 */
	public static boolean placeRiversInChunk(
			WorldGenLevel level,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int minSectionY,
			int chunkMinX,
			int chunkMinZ,
			OutflowRiverData[] rivers,
			int riverCount,
			LakeBasinData[] chunkLakes,
			int chunkLakeCount,
			SiaGlacierField siaGlacier,
			BlockPos.MutableBlockPos mutablePos,
			RandomSource random
	) {
		return OutflowRiverCarver.placeRiversInChunk(
				level, chunk, sections, wsHeightmap, minY, minSectionY,
				chunkMinX, chunkMinZ, rivers, riverCount, chunkLakes, chunkLakeCount,
				siaGlacier, mutablePos, random
		);
	}
}
