package com.k8bus.outflow.worldgen.region;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.feature.AlpineTarnFeature;
import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Regionalny i kontynentalny system organicznych rzek oparty na ścisłej algebrze zlewni ({@link RiverAlgebra}):
 * <ul>
 *   <li><b>Domknięte topologicznie drzewo zlewni DAG</b> na cały {@link MegaRegion} ({@code 160x160}) —
 *       każda rzeka ma rzędowość Strahlera ({@code ω}), wielkość Shreve'a ({@code μ}) oraz gwarantowaną ciągłość
 *       od źródła do prawdziwego oceanu, dokładnego zlewiska albo kontynentalnego portalu {@link PetaRegion}.</li>
 *   <li><b>Niejawna ewolucja profilu podłużnego FastScape (Braun &amp; Willett 2013)</b> — wklęsły profil równowagi
 *       Flinta ({@code S = k_s A^(-θ)}), idealnie zlicowany w każdym zlewisku i nigdy nie unoszący wody nad terenem.</li>
 *   <li><b>Hydraulika Leopolda-Maddocka, Manninga i kryterium Shieldsa</b> — fizyczne szerokości {@code W = a Q^b},
 *       głębokości {@code H = c Q^f} oraz sortowanie osadów dna na podstawie krytycznej średnicy ziarna {@code D_crit}.</li>
 *   <li><b>Meandrowanie Ikedy-Parkera-Sawaia (IPS / Howard-Knutson) + starorzecza (Neck Cutoffs)</b> —
 *       prawdziwa dynamika krzywizny {@code κ(s)} z odcinaniem starorzeczy na płaskich dolinach zalewowych.</li>
 * </ul>
 */
public final class RegionalRiverSystem {
	/** Współdzielona pusta tablica rzek regionalnych. */
	public static final RegionalRiver[] EMPTY_RIVERS = new RegionalRiver[0];

	/** Maksymalna tolerowana wysokość zbocza nad lustrem wody przy otwartym rzeźbieniu koryta (zero sztucznych kanionów!). */
	private static final int MAX_CHANNEL_OVERBURDEN = 12;
	/** Maksymalna wysokość zbocza dla skarpy — identyczna jak dla koryta, więc nigdy nie powstają suche rowy ani kamienne blizny. */
	private static final int MAX_BANK_OVERBURDEN = 12;
	/** Maksymalna liczba odcinków rzek i starorzeczy na cały {@link MegaRegion}. */
	private static final int MAX_RIVERS_PER_MEGA = 96;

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

	private static final AtomicInteger LOGGED_NETWORKS = new AtomicInteger(0);

	private record MegaRiverBundle(RiverAlgebra.SolvedDrainageNetwork net, RegionalRiver[] rivers) {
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

	/** Czyści pamięć podręczną sieci rzek regionalnych (np. przy zmianie świata lub przeładowaniu). */
	public static void clearCache() {
		MEGA_RIVER_CACHE.invalidateAll();
		LAKE_SPILLOVER_CACHE.invalidateAll();
		LOGGED_NETWORKS.set(0);
	}

	private static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	private static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	private static final BlockState SAND_STATE = Blocks.SAND.defaultBlockState();
	private static final BlockState GRAVEL_STATE = Blocks.GRAVEL.defaultBlockState();
	private static final BlockState DIRT_STATE = Blocks.DIRT.defaultBlockState();
	private static final BlockState COARSE_DIRT_STATE = Blocks.COARSE_DIRT.defaultBlockState();
	private static final BlockState MUD_STATE = Blocks.MUD.defaultBlockState();
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	private static final BlockState SANDSTONE_STATE = Blocks.SANDSTONE.defaultBlockState();
	private static final BlockState BLUE_ICE_STATE = Blocks.BLUE_ICE.defaultBlockState();
	private static final BlockState SNOW_LAYER_STATE = Blocks.SNOW.defaultBlockState();

	private RegionalRiverSystem() {
	}

	/**
	 * Niemutowalny opis pojedynczej gęsto próbkowanej (Catmull-Rom) rzeki algebraicznej lub starorzecza.
	 */
	public static final class RegionalRiver {
		public final int riverId;
		public final int strahlerOrder;
		public final int shreveMagnitude;
		public final boolean isOxbow;
		public final boolean isLakeOutflow;
		public final int sourceLakeStartX;
		public final int sourceLakeStartZ;
		public final float[] nodeX;
		public final float[] nodeZ;
		/** Ciągły profil wysokości lustra wody (FastScape + korekta brzegowa). */
		public final float[] waterYFloat;
		/** Inkluzywna wysokość Y najwyższego bloku wody w każdym węźle (dla oceanu {@code seaLevel - 1 = 62}). */
		public final int[] waterY;
		public final float[] halfWidth;
		public final float[] depth;
		/** Znakowana gładka krzywizna osi w węźle ({@code > 0} łuk w prawo -> prawa strona to łacha odkładcza). */
		public final float[] curvature;
		/** Krytyczna średnica ziarna Shieldsa {@code D_crit} [m] w każdym węźle (steruje sortowaniem osadów dna). */
		public final float[] shieldsGrainD;
		/** Czy węzeł leży w strefie estuarium/ujścia oceanicznego. */
		public final boolean[] isEstuary;
		public final float peakFlux;
		public final boolean isCoastalMeander;
		public final boolean reachesOcean;
		public final int minBlockX;
		public final int maxBlockX;
		public final int minBlockZ;
		public final int maxBlockZ;
		/** Stała bezpieczna skala difeomorficznego domain warpingu tej rzeki. */
		final float warpScale;

		public RegionalRiver(
				int riverId,
				int strahlerOrder,
				int shreveMagnitude,
				boolean isOxbow,
				float[] nodeX,
				float[] nodeZ,
				float[] waterYFloat,
				int[] waterY,
				float[] halfWidth,
				float[] depth,
				float[] curvature,
				float[] shieldsGrainD,
				boolean[] isEstuary,
				float peakFlux,
				boolean isCoastalMeander,
				boolean reachesOcean,
				int minBlockX,
				int maxBlockX,
				int minBlockZ,
				int maxBlockZ
		) {
			this(
					riverId, strahlerOrder, shreveMagnitude, isOxbow,
					false, 0, 0,
					nodeX, nodeZ, waterYFloat, waterY, halfWidth, depth, curvature, shieldsGrainD, isEstuary,
					peakFlux, isCoastalMeander, reachesOcean,
					minBlockX, maxBlockX, minBlockZ, maxBlockZ
			);
		}

		public RegionalRiver(
				int riverId,
				int strahlerOrder,
				int shreveMagnitude,
				boolean isOxbow,
				boolean isLakeOutflow,
				int sourceLakeStartX,
				int sourceLakeStartZ,
				float[] nodeX,
				float[] nodeZ,
				float[] waterYFloat,
				int[] waterY,
				float[] halfWidth,
				float[] depth,
				float[] curvature,
				float[] shieldsGrainD,
				boolean[] isEstuary,
				float peakFlux,
				boolean isCoastalMeander,
				boolean reachesOcean,
				int minBlockX,
				int maxBlockX,
				int minBlockZ,
				int maxBlockZ
		) {
			this.riverId = riverId;
			this.strahlerOrder = strahlerOrder;
			this.shreveMagnitude = shreveMagnitude;
			this.isOxbow = isOxbow;
			this.isLakeOutflow = isLakeOutflow;
			this.sourceLakeStartX = sourceLakeStartX;
			this.sourceLakeStartZ = sourceLakeStartZ;
			this.nodeX = nodeX;
			this.nodeZ = nodeZ;
			this.waterYFloat = waterYFloat;
			this.waterY = waterY;
			this.halfWidth = halfWidth;
			this.depth = depth;
			this.curvature = curvature;
			this.shieldsGrainD = shieldsGrainD;
			this.isEstuary = isEstuary;
			this.peakFlux = peakFlux;
			this.isCoastalMeander = isCoastalMeander;
			this.reachesOcean = reachesOcean;
			this.minBlockX = minBlockX;
			this.maxBlockX = maxBlockX;
			this.minBlockZ = minBlockZ;
			this.maxBlockZ = maxBlockZ;
			float meanHw = 3.0f;
			if (halfWidth.length > 0) {
				float sum = 0.0f;
				for (float hw : halfWidth) {
					sum += hw;
				}
				meanHw = sum / halfWidth.length;
			}
			this.warpScale = RiverGeometry.warpScaleForWidth(meanHw) * (isOxbow ? 0.65f : 1.0f);
		}

		public boolean intersectsBox(int x0, int x1, int z0, int z1) {
			if (maxBlockX < x0 || minBlockX > x1 || maxBlockZ < z0 || minBlockZ > z1) {
				return false;
			}
			int n = nodeX.length;
			if (n < 2) {
				return true;
			}
			float extra = RiverGeometry.MAX_BANK_PAD + warpScale + 4.0f;
			for (int s = 0; s < n - 1; s++) {
				float pad = Math.max(halfWidth[s], halfWidth[s + 1]) + extra;
				float sx0 = Math.min(nodeX[s], nodeX[s + 1]) - pad;
				float sx1 = Math.max(nodeX[s], nodeX[s + 1]) + pad;
				float sz0 = Math.min(nodeZ[s], nodeZ[s + 1]) - pad;
				float sz1 = Math.max(nodeZ[s], nodeZ[s + 1]) + pad;
				if (sx1 >= x0 && sx0 <= x1 && sz1 >= z0 && sz0 <= z1) {
					return true;
				}
			}
			return false;
		}

		public boolean intersectsChunk(int chunkMinX, int chunkMinZ) {
			return intersectsBox(chunkMinX, chunkMinX + 15, chunkMinZ, chunkMinZ + 15);
		}

		/**
		 * Sprawdza dla {@code LakeStructureGuard}, czy koryto rzeki przecina kolumnę {@code (wx, wz)}
		 * w zakresie pionowym {@code [minY, maxY]}.
		 */
		public boolean floodsVerticalRangeAt(int wx, int wz, int minY, int maxY) {
			if (wx < minBlockX || wx > maxBlockX || wz < minBlockZ || wz > maxBlockZ) {
				return false;
			}
			int n = nodeX.length;
			for (int s = 0; s < n - 1; s++) {
				float ax = nodeX[s];
				float az = nodeZ[s];
				float bx = nodeX[s + 1];
				float bz = nodeZ[s + 1];
				float maxHw = Math.max(halfWidth[s], halfWidth[s + 1]) + warpScale + 3.0f;
				if (wx < Math.min(ax, bx) - maxHw || wx > Math.max(ax, bx) + maxHw
						|| wz < Math.min(az, bz) - maxHw || wz > Math.max(az, bz) + maxHw) {
					continue;
				}
				float dx = bx - ax;
				float dz = bz - az;
				float lenSq = dx * dx + dz * dz;
				float t = lenSq > 1.0e-5f ? ((wx - ax) * dx + (wz - az) * dz) / lenSq : 0.0f;
				if (t < 0.0f) t = 0.0f;
				else if (t > 1.0f) t = 1.0f;
				float px = ax + dx * t;
				float pz = az + dz * t;
				float dist = (float) Math.hypot(wx - px, wz - pz);
				float hw = halfWidth[s] + (halfWidth[s + 1] - halfWidth[s]) * t;
				if (dist <= hw + warpScale + 1.8f) {
					int wy = Math.round(waterYFloat[s] + (waterYFloat[s + 1] - waterYFloat[s]) * t);
					float d = depth[s] + (depth[s + 1] - depth[s]) * t;
					int bedY = wy - (int) Math.ceil(d) - 1;
					if (maxY >= bedY && minY <= wy + 4) {
						return true;
					}
				}
			}
			return false;
		}
	}

	/**
	 * Zwraca wszystkie rzeki regionalne i starorzecza przecinające wskazany {@link MacroRegion}.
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
			AlpineTarnFeature.LakeBasinData[] lakes,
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
				AlpineTarnFeature.LakeBasinData lake = lakes[i];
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

	private static MegaRiverBundle getOrBuildMegaBundle(RegionPos.RegionContext ctx, MegaRegion mega) {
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
			MegaRiverBundle computed = computeForMega(ctx, mega);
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
			AlpineTarnFeature.LakeBasinData lake
	) {
		RegionProfile profile = ctx.profile();
		if (!shouldLakeSpawnSpilloverRiver(ctx.worldSeed(), lake, profile)) {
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
			RegionalRiver computed = computeLakeSpilloverRiver(ctx, lake);
			fresh.complete(computed != null ? computed : NO_LAKE_RIVER);
			return computed;
		} catch (Throwable t) {
			LAKE_SPILLOVER_CACHE.invalidate(key);
			fresh.completeExceptionally(t);
			Outflow.LOGGER.error("[Outflow] Failed computing lake spillover river at ({}, {})", lake.spillX, lake.spillZ, t);
			return null;
		}
	}

	private static boolean shouldLakeSpawnSpilloverRiver(
			long worldSeed,
			AlpineTarnFeature.LakeBasinData lake,
			RegionProfile profile
	) {
		if (lake.archetype != AlpineTarnFeature.BiomeLakeArchetype.ARID
				&& (lake.waterLevel >= 88 || lake.basinCellCount >= 180)) {
			return true;
		}
		float chance = switch (lake.archetype) {
			case ALPINE -> 1.0f;
			case WETLAND_JUNGLE -> 0.92f;
			case TEMPERATE -> 0.90f;
			case TAIGA -> 0.85f;
			case TUNDRA -> 0.85f;
			case ARID -> lake.basinCellCount >= (profile == RegionProfile.LITHOSPHERE ? 280 : 180) ? 0.50f : 0.25f;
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

	private static RegionalRiver computeLakeSpilloverRiver(
			RegionPos.RegionContext ctx,
			AlpineTarnFeature.LakeBasinData lake
	) {
		RegionProfile profile = ctx.profile();
		boolean isLitho = profile == RegionProfile.LITHOSPHERE;
		int lakeMegaX = lake.startX >> profile.megaShift;
		int lakeMegaZ = lake.startZ >> profile.megaShift;
		MegaRegion lakeMega = MegaRegion.getOrCompute(ctx, lakeMegaX, lakeMegaZ);
		MegaRiverBundle lakeMegaBundle = getOrBuildMegaBundle(ctx, lakeMega);

		AlpineTarnFeature.BasinProfile basinProfile = isLitho
				? AlpineTarnFeature.BasinProfile.LITHOSPHERE
				: AlpineTarnFeature.BasinProfile.VANILLA;
		int lakeGridX = Math.floorDiv(lake.startX, profile.macroSize);
		int lakeGridZ = Math.floorDiv(lake.startZ, profile.macroSize);
		List<AlpineTarnFeature.LakeBasinData> allRaw = new ArrayList<>(16);
		for (int gx = lakeGridX - 1; gx <= lakeGridX + 1; gx++) {
			for (int gz = lakeGridZ - 1; gz <= lakeGridZ + 1; gz++) {
				List<AlpineTarnFeature.LakeBasinData> raw = AlpineTarnFeature.getOrComputeRawGrid(
						ctx.registryAccess(), ctx.heightAccessor(), ctx.chunkGenerator(), ctx.randomState(),
						ctx.worldSeed(), gx, gz, basinProfile
				);
				if (!raw.isEmpty()) {
					allRaw.addAll(raw);
				}
			}
		}
		allRaw.sort(AlpineTarnFeature::compareLakePriority);
		List<AlpineTarnFeature.LakeBasinData> activeLakes = new ArrayList<>(allRaw.size());
		for (int i = 0, n = allRaw.size(); i < n; i++) {
			AlpineTarnFeature.LakeBasinData cand = allRaw.get(i);
			boolean overlaps = false;
			for (int j = 0, m = activeLakes.size(); j < m; j++) {
				AlpineTarnFeature.LakeBasinData ex = activeLakes.get(j);
				int pad = AlpineTarnFeature.effectiveSpacingPad(cand, ex);
				if (cand.overlapsOrTouches(ex, pad)) {
					overlaps = true;
					break;
				}
			}
			if (!overlaps) {
				activeLakes.add(cand);
			}
		}
		List<AlpineTarnFeature.LakeBasinData> targetLakes = new ArrayList<>(8);
		for (int i = 0, n = activeLakes.size(); i < n; i++) {
			AlpineTarnFeature.LakeBasinData other = activeLakes.get(i);
			if (other.waterLevel < lake.waterLevel - 1
					&& !(other.startX == lake.startX && other.startZ == lake.startZ)) {
				targetLakes.add(other);
			}
		}

		FastHeightSampler heightSampler = FastHeightSampler.forCurrentThread(
				ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
		);
		BiomeResolver biomeResolver = ctx.chunkGenerator().getBiomeSource().createCachingResolver(ctx.randomState());
		int seaLevel = lakeMega.seaLevel;
		int oceanWaterY = seaLevel - 1;

		RiverAlgebra.AlgebraicReach reach = RiverAlgebra.buildLakeSpilloverReach(
				lake, targetLakes, lakeMegaBundle.rivers(), lakeMegaBundle.net(),
				heightSampler, biomeResolver, ctx.worldSeed(), isLitho, seaLevel, oceanWaterY
		);
		if (reach == null) {
			return null;
		}
		List<RegionalRiver> existingParents = lakeMegaBundle.rivers().length > 0
				? Arrays.asList(lakeMegaBundle.rivers())
				: List.of();
		return finalizeAlgebraicReach(
				reach, existingParents, heightSampler,
				Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE,
				seaLevel, oceanWaterY
		);
	}

	/**
	 * Buduje kompletną sieć rzek dla całego {@link MegaRegion} za pomocą silnika algebry rzek ({@link RiverAlgebra}):
	 * DAG + Priority-Flood -> macierz akumulacji M -> drzewo Strahlera/Shreve'a -> niejawny profil FastScape ->
	 * hydraulika Leopolda-Maddocka/Manninga/Shieldsa -> ewolucja meandrów IPS i starorzeczy -> splajn Catmull-Rom.
	 */
	private static MegaRiverBundle computeForMega(RegionPos.RegionContext ctx, MegaRegion mega) {
		long startNanos = System.nanoTime();

		RiverAlgebra.SolvedDrainageNetwork net = RiverAlgebra.solveMegaDrainage(ctx, mega);
		long afterDrainNanos = System.nanoTime();
		if (net.activeNodeCount == 0) {
			return new MegaRiverBundle(net, EMPTY_RIVERS);
		}

		List<RiverAlgebra.AlgebraicReach> reaches = RiverAlgebra.decomposeAndEvolveReaches(
				ctx, net, mega, ctx.worldSeed(), MAX_RIVERS_PER_MEGA
		);
		long afterRouteNanos = System.nanoTime();
		if (reaches.isEmpty()) {
			return new MegaRiverBundle(net, EMPTY_RIVERS);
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
					RiverAlgebra.AlgebraicReach r = reaches.get(ri);
					int last = r.x.length - 1;
					if (last >= 0 && !Float.isNaN(lookupExactParentWaterY(built, r.x[last], r.z[last]))) {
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
			SiaTerrainTileCache.runParallelRows(fWaveCount, wi -> {
				RiverAlgebra.AlgebraicReach reach = reaches.get(waveIdx[wi]);
				FastHeightSampler s = FastHeightSampler.forCurrentThread(
						ctx.chunkGenerator(), ctx.heightAccessor(), ctx.randomState()
				);
				waveOut[wi] = finalizeAlgebraicReach(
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

		RegionalRiver[] riverArr = built.isEmpty() ? EMPTY_RIVERS : built.toArray(new RegionalRiver[0]);
		return new MegaRiverBundle(net, riverArr);
	}

	/**
	 * Finalizuje pojedynczy odcinek po ewolucji IPS: dopasowuje dokładny poziom lustra wody w węźle zlewiska
	 * z już zbudowaną rzeką główną, przedłuża estuarium w otwarty ocean, próbkuje krzywą dośrodkową Catmull-Rom
	 * (~2,5 b) oraz wykonuje korektę brzegową (zero wiszącej wody na zboczach).
	 */
	private static RegionalRiver finalizeAlgebraicReach(
			RiverAlgebra.AlgebraicReach reach,
			List<RegionalRiver> existingBuilt,
			FastHeightSampler heightSampler,
			int megaMinX,
			int megaMinZ,
			int megaMaxX,
			int megaMaxZ,
			int seaLevel,
			int oceanWaterY
	) {
		int n = reach.x.length;
		if (n < 3) {
			return null;
		}

		float[] cX = Arrays.copyOf(reach.x, n);
		float[] cZ = Arrays.copyOf(reach.z, n);
		float[] cW = Arrays.copyOf(reach.waterY, n);
		float[] cHw = Arrays.copyOf(reach.halfWidth, n);
		float[] cDepth = Arrays.copyOf(reach.depth, n);
		float[] cShields = Arrays.copyOf(reach.shieldsGrainD, n);
		boolean[] cOcean = Arrays.copyOf(reach.isOcean, n);

		// 1. Dokładne zlicowanie lustra wody w węźle zlewiska z już wyemitowaną rzeką główną!
		float endTargetFloorY = oceanWaterY;
		if (reach.endsAtConfluence && !reach.isOxbow && !existingBuilt.isEmpty()) {
			float parentY = lookupExactParentWaterY(existingBuilt, cX[n - 1], cZ[n - 1]);
			if (!Float.isNaN(parentY)) {
				endTargetFloorY = Math.max((float) oceanWaterY, parentY);
				cW[n - 1] = endTargetFloorY;
				// Łagodne domknięcie ostatnich 3 węzłów przed zlewiskiem (ściśle nierosnące do poziomu rzeki głównej!)
				for (int i = n - 2; i >= Math.max(0, n - 4); i--) {
					if (cW[i] < endTargetFloorY) {
						cW[i] = endTargetFloorY;
					}
				}
			}
		}

		// 2. Jeśli rzeka uchodzi do oceanu, upewniamy się, że estuarium wchodzi płynnie 16–20 bloków w głęboką otwartą wodę
		if (reach.endsInOcean && !reach.isOxbow && n >= 2) {
			int ref0 = Math.max(0, n - 3);
			float dirX = cX[n - 1] - cX[ref0];
			float dirZ = cZ[n - 1] - cZ[ref0];
			float dirLen = (float) Math.hypot(dirX, dirZ);
			if (dirLen > 1.0e-3f) {
				dirX /= dirLen;
				dirZ /= dirLen;
				int extraNodes = 2;
				cX = Arrays.copyOf(cX, n + extraNodes);
				cZ = Arrays.copyOf(cZ, n + extraNodes);
				cW = Arrays.copyOf(cW, n + extraNodes);
				cHw = Arrays.copyOf(cHw, n + extraNodes);
				cDepth = Arrays.copyOf(cDepth, n + extraNodes);
				cShields = Arrays.copyOf(cShields, n + extraNodes);
				cOcean = Arrays.copyOf(cOcean, n + extraNodes);
				float baseX = cX[n - 1];
				float baseZ = cZ[n - 1];
				float baseHw = cHw[n - 1];
				float baseD = cDepth[n - 1];
				for (int e = 1; e <= extraNodes; e++) {
					float ex = baseX + dirX * (e * 9.0f);
					float ez = baseZ + dirZ * (e * 9.0f);
					int eg = heightSampler.sampleHeightQuantized(Math.round(ex), Math.round(ez)) - 1;
					if (eg > seaLevel + 1) {
						break;
					}
					cX[n] = ex;
					cZ[n] = ez;
					cW[n] = oceanWaterY;
					cHw[n] = baseHw * (1.0f + e * 0.14f);
					cDepth[n] = baseD + e * 0.35f;
					cShields[n] = 0.002f;
					cOcean[n] = true;
					n++;
				}
			}
		}

		// 3. Maska estuarium (przekazywana w polu aux krzywej Catmull-Rom) + długość całkowita
		float[] arc = new float[n];
		float totalArc = 0.0f;
		int firstOceanIdx = -1;
		for (int i = 0; i < n; i++) {
			if (i > 0) {
				totalArc += (float) Math.hypot(cX[i] - cX[i - 1], cZ[i] - cZ[i - 1]);
			}
			arc[i] = totalArc;
			if (cOcean[i] && firstOceanIdx < 0) {
				firstOceanIdx = i;
			}
		}
		float minArc = reach.startsAtLake ? 12.0f : (reach.isOxbow ? 24.0f : 36.0f);
		if (totalArc < minArc && !reach.endsInOcean) {
			return null;
		}

		float[] estuaryMask = new float[n];
		if (reach.endsInOcean) {
			float mouthArc = firstOceanIdx >= 0 ? arc[firstOceanIdx] : totalArc;
			for (int i = 0; i < n; i++) {
				float distToMouth = mouthArc - arc[i];
				if (distToMouth <= 64.0f) {
					estuaryMask[i] = 1.0f - RiverGeometry.smootherstep(-8.0f, 64.0f, distToMouth);
				}
			}
		}

		// 4. Gęste próbkowanie krzywą dośrodkową Catmull-Rom (α = 0.5, krok ~2,5 b)
		RiverGeometry.ResampledCurve curve = RiverGeometry.resampleCatmullRom(
				cX, cZ, cW, cHw, cDepth, estuaryMask, n, 2.5f, (float) oceanWaterY
		);
		int denseLen = curve.x.length;
		if (denseLen < 3) {
			return null;
		}

		// Interpolacja krytycznej średnicy ziarna Shieldsa D_crit wzdłuż gęstej krzywej
		float[] denseArc = new float[denseLen];
		float denseTotalArc = 0.0f;
		for (int i = 1; i < denseLen; i++) {
			denseTotalArc += (float) Math.hypot(curve.x[i] - curve.x[i - 1], curve.z[i] - curve.z[i - 1]);
			denseArc[i] = denseTotalArc;
		}
		float[] denseShieldsD = new float[denseLen];
		int srcIdx = 0;
		for (int i = 0; i < denseLen; i++) {
			float targetA = denseTotalArc > 1.0e-3f ? (denseArc[i] / denseTotalArc) * totalArc : 0.0f;
			while (srcIdx + 1 < n - 1 && arc[srcIdx + 1] < targetA) {
				srcIdx++;
			}
			float span = Math.max(1.0e-3f, arc[srcIdx + 1] - arc[srcIdx]);
			float frac = clamp((targetA - arc[srcIdx]) / span, 0.0f, 1.0f);
			denseShieldsD[i] = cShields[srcIdx] + (cShields[srcIdx + 1] - cShields[srcIdx]) * frac;
		}

		// 5. Korekta brzegowa lustra wody (zagłębienie pod oba brzegi — zero wiszącej wody na zboczach!)
		if (!reach.isOxbow) {
			float tailFloorY = Math.max((float) oceanWaterY, Math.min(cW[n - 1], endTargetFloorY));
			int recessStart = reach.startsAtLake ? Math.min(4, denseLen - 1) : 0;
			RiverGeometry.recessWaterProfileToBanks(
					curve.x, curve.z, curve.halfWidth, curve.waterY, denseLen, recessStart, tailFloorY, heightSampler
			);
		} else {
			// Starorzecze ma stały, płaski poziom lustra wody, dopasowany do najniższego brzegu
			float minOxY = curve.waterY[0];
			for (int i = 0; i < denseLen; i++) {
				int gY = heightSampler.sampleHeightQuantized(Math.round(curve.x[i]), Math.round(curve.z[i])) - 1;
				if (gY - 1 < minOxY) {
					minOxY = Math.max((float) oceanWaterY, gY - 1.0f);
				}
			}
			Arrays.fill(curve.waterY, Math.max((float) oceanWaterY, minOxY));
		}

		int[] denseWaterY = new int[denseLen];
		boolean[] denseEstuary = new boolean[denseLen];
		int highCurvNodes = 0;
		for (int i = 0; i < denseLen; i++) {
			int wy = Math.max(oceanWaterY, Math.round(curve.waterY[i]));
			if (i > 0 && wy > denseWaterY[i - 1]) {
				wy = denseWaterY[i - 1];
			}
			denseWaterY[i] = wy;
			denseEstuary[i] = curve.aux[i] > 0.18f;
			if (Math.abs(curve.curvature[i]) >= 0.25f) {
				highCurvNodes++;
			}
		}

		// 5b. Twarda weryfikacja jakości: ZERO wodospadów (>=3 b spadku na 2,5 b kroku) i ZERO głębokiego cięcia wzgórz (>11 b)!
		if (!reach.isOxbow) {
			for (int i = 0; i < denseLen; i++) {
				if (i > 0 && (denseWaterY[i - 1] - denseWaterY[i]) >= 3) {
					return null;
				}
				if (!denseEstuary[i] && denseWaterY[i] > oceanWaterY) {
					int gCenter = heightSampler.sampleHeightQuantized(Math.round(curve.x[i]), Math.round(curve.z[i])) - 1;
					if (gCenter - denseWaterY[i] > 11) {
						return null;
					}
				} else if (denseWaterY[i] == oceanWaterY && i < denseLen - 4) {
					int gCenter = heightSampler.sampleHeightQuantized(Math.round(curve.x[i]), Math.round(curve.z[i])) - 1;
					if (gCenter - oceanWaterY > 11) {
						return null;
					}
				}
			}
		}

		// 6. Obwiednia 2D z pełnym marginesem na szerokie zbocza doliny i difeomorficzny warp
		float sumHw = 0.0f;
		for (int i = 0; i < denseLen; i++) {
			sumHw += curve.halfWidth[i];
		}
		float warpScale = RiverGeometry.warpScaleForWidth(sumHw / denseLen) * (reach.isOxbow ? 0.65f : 1.0f);

		int minX = Integer.MAX_VALUE;
		int maxX = Integer.MIN_VALUE;
		int minZ = Integer.MAX_VALUE;
		int maxZ = Integer.MIN_VALUE;
		boolean intersectsCore = false;

		for (int i = 0; i < denseLen; i++) {
			int pad = (int) Math.ceil(curve.halfWidth[i] + RiverGeometry.MAX_BANK_PAD + warpScale) + 4;
			int x0 = (int) Math.floor(curve.x[i]) - pad;
			int x1 = (int) Math.ceil(curve.x[i]) + pad;
			int z0 = (int) Math.floor(curve.z[i]) - pad;
			int z1 = (int) Math.ceil(curve.z[i]) + pad;
			if (x0 < minX) minX = x0;
			if (x1 > maxX) maxX = x1;
			if (z0 < minZ) minZ = z0;
			if (z1 > maxZ) maxZ = z1;
			if (x1 >= megaMinX && x0 <= megaMaxX && z1 >= megaMinZ && z0 <= megaMaxZ) {
				intersectsCore = true;
			}
		}
		if (!intersectsCore) {
			return null;
		}

		return new RegionalRiver(
				reach.reachId,
				reach.strahlerOrder,
				reach.shreveMagnitude,
				reach.isOxbow,
				reach.startsAtLake,
				reach.sourceLakeStartX,
				reach.sourceLakeStartZ,
				curve.x,
				curve.z,
				curve.waterY,
				denseWaterY,
				curve.halfWidth,
				curve.depth,
				curve.curvature,
				denseShieldsD,
				denseEstuary,
				reach.peakFlux,
				highCurvNodes >= 6,
				reach.endsInOcean,
				minX,
				maxX,
				minZ,
				maxZ
		);
	}

	/**
	 * Odczytuje dokładną wysokość lustra wody już sfinalizowanej rzeki głównej w punkcie zlewiska {@code (jx, jz)}.
	 */
	private static float lookupExactParentWaterY(List<RegionalRiver> built, float jx, float jz) {
		float bestDist = 12.0f;
		float bestY = Float.NaN;
		for (int r = 0, sz = built.size(); r < sz; r++) {
			RegionalRiver other = built.get(r);
			if (other.isOxbow) continue;
			if (jx < other.minBlockX - 12 || jx > other.maxBlockX + 12
					|| jz < other.minBlockZ - 12 || jz > other.maxBlockZ + 12) {
				continue;
			}
			int on = other.nodeX.length;
			for (int i = 0; i < on; i++) {
				float d = (float) Math.hypot(jx - other.nodeX[i], jz - other.nodeZ[i]);
				if (d < bestDist) {
					bestDist = d;
					bestY = other.waterYFloat[i];
				}
			}
		}
		return bestY;
	}

	/**
	 * Szuka portalu granicznego {@link BoundaryPortal} przecinanego przez segment {@code (x0,z0) -> (x1,z1)}
	 * na jednej z 4 ścian regionu {@code [minX..maxX] x [minZ..maxZ]}.
	 */
	static BoundaryPortal findCrossedPortal(
			float x0, float z0, float x1, float z1,
			int regionMinX, int regionMaxX, int regionMinZ, int regionMaxZ,
			List<BoundaryPortal> portals
	) {
		if (portals == null || portals.isEmpty()) {
			return null;
		}
		float edgeMaxX = regionMaxX + 1.0f;
		float edgeMaxZ = regionMaxZ + 1.0f;
		BoundaryPortal best = null;
		float bestDist = 96.0f;

		for (int i = 0, sz = portals.size(); i < sz; i++) {
			BoundaryPortal p = portals.get(i);
			if (p.kind() != BoundaryPortal.PortalKind.RIVER) {
				continue;
			}
			boolean crossed = false;
			float ix = 0.0f;
			float iz = 0.0f;
			switch (p.side()) {
				case WEST -> {
					if ((x0 < regionMinX) != (x1 < regionMinX)) {
						float t = (regionMinX - x0) / (x1 - x0);
						ix = regionMinX;
						iz = z0 + (z1 - z0) * t;
						crossed = true;
					}
				}
				case EAST -> {
					if ((x0 >= edgeMaxX) != (x1 >= edgeMaxX)) {
						float t = (edgeMaxX - x0) / (x1 - x0);
						ix = edgeMaxX;
						iz = z0 + (z1 - z0) * t;
						crossed = true;
					}
				}
				case NORTH -> {
					if ((z0 < regionMinZ) != (z1 < regionMinZ)) {
						float t = (regionMinZ - z0) / (z1 - z0);
						ix = x0 + (x1 - x0) * t;
						iz = regionMinZ;
						crossed = true;
					}
				}
				case SOUTH -> {
					if ((z0 >= edgeMaxZ) != (z1 >= edgeMaxZ)) {
						float t = (edgeMaxZ - z0) / (z1 - z0);
						ix = x0 + (x1 - x0) * t;
						iz = edgeMaxZ;
						crossed = true;
					}
				}
			}
			if (crossed) {
				float dist = (float) Math.hypot(p.blockX() - ix, p.blockZ() - iz);
				if (dist < bestDist) {
					bestDist = dist;
					best = p;
				}
			}
		}
		return best;
	}

	/**
	 * Organicznie rzeźbi w pojedynczym chunku {@code 16x16} wszystkie przecinające go rzeki algebraiczne i starorzecza:
	 * bezszwowe pole gładkiej rzeźby 3D ({@code 7x7} Gauss na siatce {@code 4b}), ujednolicone wielorzeczne
	 * kompozytowanie kolumn (kocioł eworsyjny w zlewiskach, zero zasypywania wody przez skarpy dopływów),
	 * płytkie strefy brzegowe, sortowanie osadów dna wg Shieldsa, łachy Exnera oraz wodoszczelne uszczelnienie dna.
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
			List<AlpineTarnFeature.LakeBasinData> chunkLakes,
			SiaGlacierField siaGlacier,
			FastHeightSampler heightSampler,
			BlockPos.MutableBlockPos mutablePos,
			RandomSource random
	) {
		if (chunkRivers == null || chunkRivers.isEmpty()) {
			return false;
		}
		int chunkMinX = chunkX << 4;
		int chunkMinZ = chunkZ << 4;
		int chunkMaxX = chunkMinX + 15;
		int chunkMaxZ = chunkMinZ + 15;
		int oceanWaterY = seaLevel - 1; // 62
		int rCount = chunkRivers.size();

		// 1. Wstępne filtrowanie segmentów każdej rzeki przecinających ten chunk (zero pracy, jeśli brak przecięć!)
		int[][] riverSegs = new int[rCount][];
		int[] riverSegCounts = new int[rCount];
		boolean anyRiverActive = false;
		for (int ri = 0; ri < rCount; ri++) {
			RegionalRiver river = chunkRivers.get(ri);
			int n = river.nodeX.length;
			if (n < 2) continue;
			float warpScale = river.warpScale;
			int[] segs = new int[32];
			int segCount = 0;
			for (int s = 0; s < n - 1; s++) {
				int pad = (int) Math.ceil(Math.max(river.halfWidth[s], river.halfWidth[s + 1]) + RiverGeometry.MAX_BANK_PAD + warpScale) + 3;
				int sx0 = (int) Math.floor(Math.min(river.nodeX[s], river.nodeX[s + 1])) - pad;
				int sx1 = (int) Math.ceil(Math.max(river.nodeX[s], river.nodeX[s + 1])) + pad;
				int sz0 = (int) Math.floor(Math.min(river.nodeZ[s], river.nodeZ[s + 1])) - pad;
				int sz1 = (int) Math.ceil(Math.max(river.nodeZ[s], river.nodeZ[s + 1])) + pad;
				if (sx1 >= chunkMinX && sx0 <= chunkMaxX && sz1 >= chunkMinZ && sz0 <= chunkMaxZ) {
					if (segCount == segs.length) {
						segs = Arrays.copyOf(segs, segs.length << 1);
					}
					segs[segCount++] = s;
				}
			}
			if (segCount > 0) {
				riverSegs[ri] = segs;
				riverSegCounts[ri] = segCount;
				anyRiverActive = true;
			}
		}
		if (!anyRiverActive) {
			return false;
		}

		List<BoundingBox> structureBoxes = SiaGlacierField.collectNearbyStructureBoxes(
				level, chunkX, chunkZ, chunkMinX, chunkMinZ
		);

		Registry<Biome> biomeRegistry = level.registryAccess().lookupOrThrow(Registries.BIOME);
		Holder.Reference<Biome> riverBiome = biomeRegistry.getOrThrow(Biomes.RIVER);
		Holder.Reference<Biome> frozenRiverBiome = biomeRegistry.getOrThrow(Biomes.FROZEN_RIVER);
		long[] writtenBiomeQuarts = new long[sections.length];

		@SuppressWarnings("unchecked")
		Holder<Biome>[] quartBiomes = new Holder[16];
		SiaGlacierField.ColumnSample glacierSample = (siaGlacier != null && !siaGlacier.empty)
				? new SiaGlacierField.ColumnSample()
				: null;

		// 2. Jednorazowy zrzut nietkniętej powierzchni 16x16 chunku (gwarantuje czyste, wielorzeczne kompozytowanie zlewisk!)
		int[] colTopWS = new int[256];
		int[] colGroundY = new int[256];
		int[] colHighestWaterY = new int[256];
		BlockState[] colOrigTop = new BlockState[256];
		BlockState[] colOrigSub = new BlockState[256];
		boolean[] colHadSnow = new boolean[256];
		boolean[] colHitGlacierIce = new boolean[256];
		boolean[] colProtected = new boolean[256];

		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				int col = (lx << 4) | lz;
				if (isInsideProtectedStructure(structureBoxes, wx, wz)) {
					colProtected[col] = true;
					continue;
				}
				int topWS = Math.min(maxY - 1, wsHeightmap.getFirstAvailable(lx, lz));
				colTopWS[col] = topWS;
				int groundY = topWS;
				BlockState origTop = Blocks.GRASS_BLOCK.defaultBlockState();
				BlockState origSub = DIRT_STATE;
				int highestWater = Integer.MIN_VALUE;
				while (groundY > minY) {
					int secIdx = (groundY >> 4) - minSectionY;
					if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
						groundY = (groundY & ~15) - 1;
						continue;
					}
					BlockState st = getBlockFast(sections, minSectionY, lx, groundY, lz);
					if (st.is(Blocks.PACKED_ICE) || st.is(Blocks.BLUE_ICE)) {
						colHitGlacierIce[col] = true;
						break;
					}
					if (st.is(Blocks.SNOW) || st.is(Blocks.POWDER_SNOW)) {
						colHadSnow[col] = true;
					}
					if (st.is(Blocks.WATER) && groundY > highestWater) {
						highestWater = groundY;
					}
					if (isSolidTerrain(st)) {
						origTop = st;
						BlockState below = getBlockFast(sections, minSectionY, lx, groundY - 1, lz);
						origSub = isSolidTerrain(below) ? below : DIRT_STATE;
						break;
					}
					groundY--;
				}
				colGroundY[col] = groundY;
				colHighestWaterY[col] = highestWater;
				colOrigTop[col] = origTop;
				colOrigSub[col] = origSub;
			}
		}

		// 3. Bezszwowe światowo-przestrzenne pole gładkiej wysokości 3D (7x7 na siatce 4b -> 5x5 Gauss -> dwuliniowa 16x16)
		//    Identyczne co do bitu po obu stronach każdej granicy chunku -> ZERO szwów i ZERO 1-blokowych ząbków linii brzegowej!
		float[] smoothH = new float[256];
		if (heightSampler != null) {
			float[][] raw7 = new float[7][7];
			for (int gx = 0; gx < 7; gx++) {
				int sx = chunkMinX - 4 + (gx << 2);
				for (int gz = 0; gz < 7; gz++) {
					int sz = chunkMinZ - 4 + (gz << 2);
					raw7[gx][gz] = heightSampler.sampleHeight(sx, sz) - 1;
				}
			}
			float[][] g5 = new float[5][5];
			for (int gx = 0; gx < 5; gx++) {
				for (int gz = 0; gz < 5; gz++) {
					int rx = gx + 1;
					int rz = gz + 1;
					g5[gx][gz] = (raw7[rx - 1][rz - 1] + 2.0f * raw7[rx][rz - 1] + raw7[rx + 1][rz - 1]
							+ 2.0f * raw7[rx - 1][rz] + 4.0f * raw7[rx][rz] + 2.0f * raw7[rx + 1][rz]
							+ raw7[rx - 1][rz + 1] + 2.0f * raw7[rx][rz + 1] + raw7[rx + 1][rz + 1]) * 0.0625f;
				}
			}
			for (int lx = 0; lx < 16; lx++) {
				int ix = lx >> 2;
				float fx = (lx & 3) * 0.25f;
				for (int lz = 0; lz < 16; lz++) {
					int iz = lz >> 2;
					float fz = (lz & 3) * 0.25f;
					float a = g5[ix][iz] + (g5[ix + 1][iz] - g5[ix][iz]) * fx;
					float b = g5[ix][iz + 1] + (g5[ix + 1][iz + 1] - g5[ix][iz + 1]) * fx;
					smoothH[(lx << 4) | lz] = a + (b - a) * fz;
				}
			}
		} else {
			for (int lx = 0; lx < 16; lx++) {
				for (int lz = 0; lz < 16; lz++) {
					int lx0 = Math.max(0, lx - 1), lx1 = Math.min(15, lx + 1);
					int lz0 = Math.max(0, lz - 1), lz1 = Math.min(15, lz + 1);
					smoothH[(lx << 4) | lz] = (colGroundY[(lx0 << 4) | lz0] + 2.0f * colGroundY[(lx << 4) | lz0] + colGroundY[(lx1 << 4) | lz0]
							+ 2.0f * colGroundY[(lx0 << 4) | lz] + 4.0f * colGroundY[(lx << 4) | lz] + 2.0f * colGroundY[(lx1 << 4) | lz]
							+ colGroundY[(lx0 << 4) | lz1] + 2.0f * colGroundY[(lx << 4) | lz1] + colGroundY[(lx1 << 4) | lz1]) * 0.0625f;
				}
			}
		}

		boolean placedAny = false;

		// 4. Ujednolicone kompozytowanie wszystkich rzek na kolumnę (lx, lz)
		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			int bx = lx >> 2;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				int col = (lx << 4) | lz;
				if (colProtected[col]) {
					continue;
				}

				int topWS = colTopWS[col];
				int groundY = colGroundY[col];
				int highestWater = colHighestWaterY[col];
				BlockState origTop = colOrigTop[col];
				BlockState origSub = colOrigSub[col];
				boolean hadSnow = colHadSnow[col];
				boolean hitGlacierIce = colHitGlacierIce[col];
				float smoothGroundY = smoothH[col];

				// Wykrywanie lodu lodowca SIA
				boolean onGlacier = false;
				int glacierIceTopY = Integer.MIN_VALUE;
				int glacierBedY = Integer.MIN_VALUE;
				if (glacierSample != null) {
					siaGlacier.evaluateColumn(wx, wz, glacierSample);
					if (glacierSample.hasIce && glacierSample.renderThickness >= 1.2f) {
						onGlacier = true;
						glacierIceTopY = glacierSample.iceTopY;
						glacierBedY = glacierSample.iceBottomY;
					}
				}

				int bz = lz >> 2;
				int quartSlot = (bx << 2) | bz;
				Holder<Biome> biome = quartBiomes[quartSlot];
				boolean biomeLoaded = (biome != null);
				boolean isCold = false;
				boolean isBadlands = false;
				boolean isSwampOrJungle = false;
				boolean isDesert = false;

				// Akumulator kanału aktywnego (woda)
				int chanHits = 0;
				int chanWaterY = Integer.MAX_VALUE;
				int chanBedY = Integer.MAX_VALUE;
				float chanShieldsD = 0.0f;
				float chanMinRadial = 1.0f;
				boolean chanAllOxbow = true;
				boolean chanAllowSand = false;
				int chanLakeFloorClamp = Integer.MIN_VALUE;

				// Akumulator wyeksponowanej łachy odkładczej Exnera (ustępuje aktywnej wodzie innego cieku!)
				boolean hasPointBar = false;
				int pbTopY = Integer.MAX_VALUE;

				// Akumulator skarpy dolinowej (ustępuje aktywnej wodzie i łasze!)
				boolean hasBank = false;
				int bankMinTargetY = groundY;
				int bankWaterYRef = oceanWaterY;
				float bankMinS = 1.0f;
				float bankMinInnerSign = 1.0f;
				boolean bankAllowSand = false;
				boolean bankWantsWetEdge = false;
				boolean bankWantsRim = false;
				int bankRimY = groundY;
				boolean bankSetBiome = false;

				// Akumulator przejścia pod/na lodowcu SIA
				boolean hasGlacierChannel = false;
				int glacWaterY = Integer.MAX_VALUE;
				int glacDepthInt = 1;
				float glacRadFrac = 1.0f;

				for (int ri = 0; ri < rCount; ri++) {
					int segCount = riverSegCounts[ri];
					if (segCount == 0) continue;
					RegionalRiver river = chunkRivers.get(ri);
					int[] segs = riverSegs[ri];
					float warpScale = river.warpScale;

					float qwx = wx + RiverGeometry.warpOffsetX(wx, wz, warpScale);
					float qwz = wz + RiverGeometry.warpOffsetZ(wx, wz, warpScale);

					float bestDist = Float.POSITIVE_INFINITY;
					float bestHw = 0.0f;
					float bestDepth = 0.0f;
					float bestCurv = 0.0f;
					float bestShieldsD = 0.02f;
					float bestSignedSide = 0.0f;
					float bestWaterYFloat = oceanWaterY;
					boolean bestHasSlope = false;
					boolean bestEstuary = false;
					int bestSeg = -1;

					for (int si = 0; si < segCount; si++) {
						int s = segs[si];
						float ax = river.nodeX[s];
						float az = river.nodeZ[s];
						float dx = river.nodeX[s + 1] - ax;
						float dz = river.nodeZ[s + 1] - az;
						float lenSq = dx * dx + dz * dz;
						float t = lenSq > 1.0e-5f ? ((qwx - ax) * dx + (qwz - az) * dz) / lenSq : 0.0f;
						if (t < 0.0f) t = 0.0f;
						else if (t > 1.0f) t = 1.0f;
						float px = ax + dx * t;
						float pz = az + dz * t;
						float vx = qwx - px;
						float vz = qwz - pz;
						float dist = (float) Math.hypot(vx, vz);
						if (dist < bestDist) {
							bestDist = dist;
							bestHw = river.halfWidth[s] + (river.halfWidth[s + 1] - river.halfWidth[s]) * t;
							bestDepth = river.depth[s] + (river.depth[s + 1] - river.depth[s]) * t;
							bestCurv = river.curvature[s] + (river.curvature[s + 1] - river.curvature[s]) * t;
							bestShieldsD = river.shieldsGrainD[s] + (river.shieldsGrainD[s + 1] - river.shieldsGrainD[s]) * t;
							float len = (float) Math.sqrt(Math.max(1.0e-5f, lenSq));
							bestSignedSide = (dx * vz - dz * vx) / len;
							bestWaterYFloat = river.waterYFloat[s] + (river.waterYFloat[s + 1] - river.waterYFloat[s]) * t;
							bestHasSlope = !river.isOxbow && (river.waterYFloat[s] - river.waterYFloat[s + 1]) > 0.12f;
							bestEstuary = river.isEstuary[s] || river.isEstuary[s + 1];
							bestSeg = s;
						}
					}

					if (bestSeg < 0 || bestDist > bestHw + RiverGeometry.MAX_BANK_PAD + 2.0f) {
						continue;
					}

					float widthJitter = RiverGeometry.shorelineWidthJitter(wx, wz, bestHw);
					float effHw = Math.max(0.95f, bestHw + widthJitter);
					int bestWaterY = RiverGeometry.organicWaterY(bestWaterYFloat, bestHasSlope, oceanWaterY, wx, wz);
					boolean hasExistingWaterAtLevel = highestWater >= bestWaterY - 1;

					// Bezszwowa modulacja linii brzegowej gładką rzeźbą 3D terenu (zero schodków i zero szwów między chunkami!)
					float smoothOver = Math.max(0.0f, smoothGroundY - bestWaterYFloat);
					if (!river.isOxbow) {
						if (smoothOver >= 1.2f) {
							float hillPush = RiverGeometry.smootherstep(1.2f, 9.5f, smoothOver)
									* Math.min(2.8f, bestHw * 0.38f);
							effHw = Math.max(Math.max(1.20f, bestHw * 0.58f), effHw - hillPush);
						} else if (smoothGroundY <= bestWaterYFloat + 1.2f) {
							float flatSpread = RiverGeometry.smootherstep(1.2f, -0.6f, smoothGroundY - bestWaterYFloat)
									* Math.min(1.35f, bestHw * 0.24f);
							effHw += flatSpread;
						}
					}

					int overburden = Math.max(0, Math.round(smoothOver));
					float bankWidth = RiverGeometry.computeNaturalBankWidth(effHw, Math.max(overburden, Math.max(0, groundY - bestWaterY)));
					if (effHw < 2.0f) {
						bankWidth *= (0.45f + 0.55f * (effHw / 2.0f));
					}
					if (river.isOxbow) {
						bankWidth *= 0.72f;
					}
					float effOuter = effHw + bankWidth;
					if (bestDist > effOuter) {
						continue;
					}

					// Współpraca z jeziorami: ustąp wyższym jeziorom oraz chroń głęboką taflę otwartej wody
					// (wypływ z własnego jeziora źródłowego swobodnie nacina próg przelewu na poziomie waterLevel!)
					boolean blockedByHigherLake = false;
					boolean inDeepOpenLakeWater = false;
					int lakeFloorClamp = Integer.MIN_VALUE;
					if (chunkLakes != null) {
						for (int l = 0, ls = chunkLakes.size(); l < ls; l++) {
							AlpineTarnFeature.LakeBasinData lake = chunkLakes.get(l);
							if (wx >= lake.minBlockX && wx <= lake.maxBlockX
									&& wz >= lake.minBlockZ && wz <= lake.maxBlockZ
									&& lake.containsBlock(wx, wz)) {
								boolean isSourceLake = river.isLakeOutflow
										&& lake.startX == river.sourceLakeStartX
										&& lake.startZ == river.sourceLakeStartZ;
								boolean hasWaterAtLakeTop = getBlockFast(sections, minSectionY, lx, lake.waterLevel, lz).is(Blocks.WATER);
								if (!isSourceLake && (lake.waterLevel > bestWaterY + 1
										|| (lake.waterLevel > bestWaterY && hasWaterAtLakeTop))) {
									blockedByHigherLake = true;
									break;
								}
								if (hasWaterAtLakeTop && lake.waterLevel >= bestWaterY - 1 && groundY < bestWaterY - 1) {
									inDeepOpenLakeWater = true;
								} else if (bestWaterY > lake.waterLevel + 1 && (lake.waterLevel - 1) > lakeFloorClamp) {
									lakeFloorClamp = lake.waterLevel - 1;
								}
							}
						}
					}
					if (blockedByHigherLake || inDeepOpenLakeWater) {
						continue;
					}

					// Przejście rzeki przez jęzor lodowca SIA
					if (onGlacier) {
						if (river.isOxbow || bestDist > effHw) {
							continue;
						}
						float radFrac = Math.min(1.0f, bestDist / Math.max(1.0f, effHw));
						int colDepthInt = Math.max(1, Math.min(3, Math.round(bestDepth * (1.0f - radFrac * radFrac * 0.65f))));
						if (!hasGlacierChannel || radFrac < glacRadFrac) {
							hasGlacierChannel = true;
							glacWaterY = bestWaterY;
							glacDepthInt = colDepthInt;
							glacRadFrac = radFrac;
						}
						continue;
					}

					if (hitGlacierIce && bestDist > effHw) {
						continue;
					}

					if (bestWaterY <= oceanWaterY && hasExistingWaterAtLevel && groundY < bestWaterY) {
						continue;
					}

					boolean inChannel = bestDist <= effHw;
					int maxAllowedGround = inChannel ? (bestWaterY + MAX_CHANNEL_OVERBURDEN) : (bestWaterY + MAX_BANK_OVERBURDEN);
					if (groundY > maxAllowedGround) {
						continue;
					}

					if (!biomeLoaded) {
						biome = chunk.getNoiseBiome(bx, bestWaterY >> 2, bz);
						quartBiomes[quartSlot] = biome;
						biomeLoaded = true;
					}
					isCold = biome.value().getBaseTemperature() < 0.15f;
					boolean isColdAlpine = isCold && bestWaterY >= 92;
					isBadlands = biome.is(BiomeTags.IS_BADLANDS);
					isSwampOrJungle = biome.is(BiomeTags.IS_JUNGLE) || biome.is(BiomeTags.HAS_SWAMP_HUT);
					isDesert = biome.is(BiomeTags.HAS_DESERT_PYRAMID) || !biome.value().hasPrecipitation();

					float radialRatio = clamp(bestDist / Math.max(1.0f, effHw), 0.0f, 1.0f);
					boolean allowSand = isDesert || isBadlands || bestEstuary
							|| (bestWaterY <= seaLevel + 10 && effHw >= 4.5f && !isColdAlpine && !river.isOxbow);

					// Znakowana strona zakola: > 0 po stronie wewnętrznej (łacha depozycyjna), < 0 po zewnętrznej (nurt podcinający)
					float innerSign = river.isOxbow ? 0.0f : (bestCurv * (bestSignedSide >= 0.0f ? 1.0f : -1.0f));
					// Wtórny prąd śrubowy moduluje denne naprężenie Shieldsa między zewnętrznym a wewnętrznym łukiem zakola!
					float helicalShearFactor = clamp(1.0f - innerSign * 0.65f, 0.28f, 1.85f);
					float effShieldsD = bestShieldsD * helicalShearFactor;

					if (inChannel) {
						int localWaterY = bestWaterY;
						if (!hasExistingWaterAtLevel && groundY < localWaterY - 2) {
							localWaterY = Math.max(oceanWaterY, groundY);
						}
						float normSigned = clamp(bestSignedSide / Math.max(1.0f, effHw), -1.0f, 1.0f);
						float thalwegShift = river.isOxbow ? 0.0f : clamp(-bestCurv * 0.48f, -0.48f, 0.48f);
						float shiftedDist = Math.abs(normSigned - thalwegShift) / Math.max(0.52f, 1.0f - Math.abs(thalwegShift) * 0.40f);
						float prof = Math.max(0.0f, 1.0f - shiftedDist * shiftedDist);

						// Depozycyjna łacha wewnętrzna (równanie Exnera przy niskim naprężeniu ścinającym na wewnętrznym łuku)
						float barFactor = river.isOxbow ? 0.0f : (RiverGeometry.smootherstep(0.18f, 0.72f, innerSign)
								* RiverGeometry.smootherstep(0.46f, 0.90f, radialRatio));
						float barNoise = (RiverGeometry.valueNoise2D(wx * 0.14, wz * 0.14, 0x243F6A8885A308D3L) - 0.5f) * 0.14f;
						boolean isExposedPointBar = !river.isOxbow && !bestEstuary && !isCold
								&& effHw >= 4.5f && localWaterY <= seaLevel + 16
								&& (barFactor + barNoise) > 0.70f
								&& groundY >= localWaterY - 1;

						if (isExposedPointBar) {
							if (!hasPointBar || localWaterY < pbTopY) {
								hasPointBar = true;
								pbTopY = localWaterY;
							}
							continue;
						}

						float bedUndulation = (RiverGeometry.valueNoise2D(wx * 0.13, wz * 0.13, 0x7F4A7C15L) - 0.5f) * 0.55f;
						float shoalScale = 1.0f - barFactor * 0.62f;
						// Naturalna płytka półka brzegowa (wading littoral shelf) po stronie łagodnej; głęboki nurt przy podcięciu zewnętrznym!
						float edgeShallow = (innerSign >= -0.15f)
								? RiverGeometry.smootherstep(0.66f, 1.0f, radialRatio)
								: 0.0f;
						float rawDepth = bestDepth * (0.22f + 0.78f * prof) * shoalScale + bedUndulation;
						float colDepth = Math.max(1.0f, rawDepth * (1.0f - edgeShallow * 0.60f) + edgeShallow * 1.0f);
						int bedY = Math.max(minY + 2, localWaterY - Math.round(colDepth));
						if (lakeFloorClamp > Integer.MIN_VALUE && bedY < lakeFloorClamp) {
							bedY = lakeFloorClamp;
						}
						if (bedY >= localWaterY) {
							bedY = Math.max(minY + 2, localWaterY - 1);
						}

						chanHits++;
						if (localWaterY < chanWaterY) chanWaterY = localWaterY;
						if (bedY < chanBedY) chanBedY = bedY;
						if (effShieldsD > chanShieldsD) chanShieldsD = effShieldsD;
						if (radialRatio < chanMinRadial) chanMinRadial = radialRatio;
						chanAllOxbow &= river.isOxbow;
						chanAllowSand |= allowSand;
						if (lakeFloorClamp > chanLakeFloorClamp) chanLakeFloorClamp = lakeFloorClamp;
					} else {
						// Dyfuzyjna skarpa doliny rzecznej (równowaga dyfuzji stokowej klasy C^2 bez ostrego uskoku krawędzi)
						float rawS = clamp((bestDist - effHw) / Math.max(1.0f, effOuter - effHw), 0.0f, 1.0f);
						float contourWobble = (RiverGeometry.valueNoise2D(wx * 0.13, wz * 0.13, 0x9E3779B97F4A7C15L) - 0.5f) * 0.08f;
						float s = clamp(rawS + contourWobble, 0.0f, 1.0f);
						float blend = RiverGeometry.smootherstep01(s);
						float bankCurve = innerSign < -0.18f ? (blend + (1.0f - blend) * blend * 0.48f) : blend;
						if (groundY > bestWaterY + 5) {
							float highFade = RiverGeometry.smootherstep(5.0f, (float) MAX_BANK_OVERBURDEN, groundY - bestWaterY);
							bankCurve = bankCurve + (1.0f - bankCurve) * highFade;
						}
						int minBankY = bestWaterY + 1;
						if (groundY > minBankY) {
							int targetY = Math.round(minBankY + (groundY - minBankY) * bankCurve);
							if (targetY < bankMinTargetY) {
								bankMinTargetY = targetY;
								bankWaterYRef = bestWaterY;
								hasBank = true;
							} else if (targetY == groundY && s < 0.12f && groundY <= bestWaterY + 1) {
								bankWantsWetEdge = true;
								bankWaterYRef = bestWaterY;
								hasBank = true;
							}
						} else if (groundY < bestWaterY && groundY >= bestWaterY - 2 && !hasExistingWaterAtLevel && s < 0.24f) {
							float rimFade = RiverGeometry.smootherstep01(s / 0.24f);
							int rimY = Math.round(bestWaterY - (bestWaterY - groundY) * rimFade);
							if (rimY > groundY && (!bankWantsRim || rimY > bankRimY)) {
								bankWantsRim = true;
								bankRimY = rimY;
								bankWaterYRef = bestWaterY;
								hasBank = true;
							}
						}
						if (s < bankMinS) bankMinS = s;
						if (innerSign < bankMinInnerSign) bankMinInnerSign = innerSign;
						bankAllowSand |= allowSand;
						if (s < 0.42f) {
							bankSetBiome = true;
							if (!hasBank) bankWaterYRef = bestWaterY;
						}
					}
				}

				// 5. Zapis JEDNEGO, bezszwowo skompozytowanego wyniku kolumny (priorytet: lodowiec -> woda -> łacha -> skarpa)!
				if (hasGlacierChannel) {
					if (glacWaterY >= glacierIceTopY - 3) {
						int surfWaterY = Math.max(minY + 3, Math.min(maxY - 2, Math.max(glacWaterY, glacierIceTopY - 1)));
						int surfBedY = Math.max(minY + 2, Math.max(glacierBedY, surfWaterY - Math.min(2, glacDepthInt)));
						clearAirAbove(chunk, sections, minSectionY, wx, lx, wz, lz, surfWaterY,
								Math.min(maxY - 1, Math.max(topWS, glacierIceTopY + 3)), mutablePos);
						for (int y = surfWaterY; y > surfBedY; y--) {
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, WATER_STATE, 2);
						}
						mutablePos.set(wx, surfBedY, wz);
						chunk.setBlockState(mutablePos, BLUE_ICE_STATE, 2);
					} else {
						int archHeight = Math.max(1, (int) Math.round(3.6 * Math.sqrt(Math.max(0.0, 1.0 - glacRadFrac * glacRadFrac))));
						int tunnelWaterY = Math.max(minY + 3, Math.min(glacierIceTopY - 2, Math.max(glacierBedY + 1, glacWaterY)));
						int ceilY = Math.min(glacierIceTopY - 1, tunnelWaterY + archHeight);
						int tunnelBedY = Math.max(minY + 2, tunnelWaterY - glacDepthInt);
						clearAirAbove(chunk, sections, minSectionY, wx, lx, wz, lz, tunnelWaterY, ceilY, mutablePos);
						if (ceilY + 1 <= glacierIceTopY && ceilY + 1 < maxY) {
							mutablePos.set(wx, ceilY + 1, wz);
							chunk.setBlockState(mutablePos, BLUE_ICE_STATE, 2);
						}
						for (int y = tunnelWaterY; y > tunnelBedY; y--) {
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, WATER_STATE, 2);
						}
						BlockState tunnelBed = tunnelBedY <= glacierBedY + 1 ? GRAVEL_STATE : BLUE_ICE_STATE;
						mutablePos.set(wx, tunnelBedY, wz);
						chunk.setBlockState(mutablePos, tunnelBed, 2);
						if (tunnelBedY - 1 > minY) {
							BlockState under = getBlockFast(sections, minSectionY, lx, tunnelBedY - 1, lz);
							if (!isSolidTerrain(under)) {
								mutablePos.set(wx, tunnelBedY - 1, wz);
								chunk.setBlockState(mutablePos, tunnelBedY <= glacierBedY + 1 ? STONE_STATE : BLUE_ICE_STATE, 2);
							}
						}
					}
					setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx,
							Math.max(minY + 2, glacWaterY - glacDepthInt), bz, frozenRiverBiome);
					placedAny = true;
				} else if (chanHits > 0) {
					// Kocioł eworsyjny w zlewisku (gdzie spotykają się >= 2 aktywne nurty!)
					if (chanHits >= 2 && chanMinRadial < 0.75f && !chanAllOxbow) {
						chanBedY = Math.max(minY + 2, chanBedY - 1);
						if (chanLakeFloorClamp > Integer.MIN_VALUE && chanBedY < chanLakeFloorClamp) {
							chanBedY = chanLakeFloorClamp;
						}
					}
					if (chanBedY >= chanWaterY) {
						chanBedY = Math.max(minY + 2, chanWaterY - 1);
					}
					boolean isColdAlpine = isCold && chanWaterY >= 92;
					BlockState rockState = RiverGeometry.pickCliffRockState(wx, wz, chanWaterY, isBadlands, isDesert, origTop);
					BlockState bedState = RiverGeometry.pickShieldsRiverbedState(
							wx, wz, chanShieldsD, chanAllOxbow,
							isBadlands, isSwampOrJungle, isDesert, isColdAlpine,
							chanMinRadial > 0.72f, chanAllowSand, rockState
					);
					clearAirAbove(chunk, sections, minSectionY, wx, lx, wz, lz, chanWaterY, topWS, mutablePos);
					for (int y = chanWaterY; y > chanBedY; y--) {
						mutablePos.set(wx, y, wz);
						chunk.setBlockState(mutablePos, WATER_STATE, 2);
					}
					mutablePos.set(wx, chanBedY, wz);
					chunk.setBlockState(mutablePos, bedState, 2);
					// Wodoszczelna 2-blokowa podbudowa dna chroniąca rzekę przed ucieczką wody do jaskiń!
					for (int d = 1; d <= 2; d++) {
						int subY = chanBedY - d;
						if (subY <= minY) break;
						BlockState under = getBlockFast(sections, minSectionY, lx, subY, lz);
						if (!isSolidTerrain(under)) {
							mutablePos.set(wx, subY, wz);
							chunk.setBlockState(mutablePos, rockState, 2);
						} else {
							break;
						}
					}
					setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, chanBedY, bz,
							isCold ? frozenRiverBiome : riverBiome);
					placedAny = true;
				} else if (hasPointBar) {
					clearAirAbove(chunk, sections, minSectionY, wx, lx, wz, lz, pbTopY, topWS, mutablePos);
					float sed = RiverGeometry.valueNoise2D(wx * 0.12, wz * 0.12, 0x13198A2E03707344L);
					BlockState barMat = isSwampOrJungle
							? (sed < 0.55f ? MUD_STATE : COARSE_DIRT_STATE)
							: ((isDesert || pbTopY <= oceanWaterY + 2)
									? (sed < 0.72f ? SAND_STATE : GRAVEL_STATE)
									: (sed < 0.58f ? GRAVEL_STATE : COARSE_DIRT_STATE));
					mutablePos.set(wx, pbTopY, wz);
					chunk.setBlockState(mutablePos, barMat, 2);
					if (pbTopY - 1 > minY) {
						mutablePos.set(wx, pbTopY - 1, wz);
						chunk.setBlockState(mutablePos, isDesert ? SANDSTONE_STATE : GRAVEL_STATE, 2);
					}
					setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, pbTopY - 1, bz,
							isCold ? frozenRiverBiome : riverBiome);
					placedAny = true;
				} else if (hasBank || bankSetBiome) {
					boolean isColdAlpine = isCold && bankWaterYRef >= 92;
					if (bankMinTargetY < groundY) {
						clearAirAbove(chunk, sections, minSectionY, wx, lx, wz, lz, bankMinTargetY, topWS, mutablePos);
						int cutAmount = groundY - bankMinTargetY;
						BlockState rockState = RiverGeometry.pickCliffRockState(wx, wz, bankWaterYRef, isBadlands, isDesert, origTop);
						BlockState bankTop;
						if (bankMinS < 0.14f && bankMinTargetY <= bankWaterYRef + 1) {
							bankTop = RiverGeometry.pickBankEdgeState(
									wx, wz, origTop, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, bankAllowSand
							);
						} else if (cutAmount >= 9 && bankMinS < 0.16f && bankMinInnerSign < -0.22f) {
							bankTop = rockState;
						} else {
							bankTop = origTop;
						}
						mutablePos.set(wx, bankMinTargetY, wz);
						chunk.setBlockState(mutablePos, bankTop, 2);
						if (bankMinTargetY - 1 > minY && bankTop != rockState) {
							mutablePos.set(wx, bankMinTargetY - 1, wz);
							chunk.setBlockState(mutablePos, origSub, 2);
						}
						if (hadSnow && bankMinS >= 0.28f && bankTop != rockState && bankMinTargetY + 1 < maxY) {
							mutablePos.set(wx, bankMinTargetY + 1, wz);
							chunk.setBlockState(mutablePos, SNOW_LAYER_STATE, 2);
						}
						placedAny = true;
					} else if (bankWantsWetEdge) {
						mutablePos.set(wx, groundY, wz);
						chunk.setBlockState(mutablePos, RiverGeometry.pickBankEdgeState(
								wx, wz, origTop, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, bankAllowSand
						), 2);
						placedAny = true;
					} else if (bankWantsRim && bankRimY > groundY) {
						BlockState rimTop = RiverGeometry.pickBankEdgeState(
								wx, wz, origTop, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, bankAllowSand
						);
						for (int y = groundY + 1; y < bankRimY; y++) {
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, origSub, 2);
						}
						mutablePos.set(wx, bankRimY, wz);
						chunk.setBlockState(mutablePos, rimTop, 2);
						placedAny = true;
					}
					if (bankSetBiome) {
						setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, bankWaterYRef, bz,
								isCold ? frozenRiverBiome : riverBiome);
					}
				}
			}
		}

		return placedAny;
	}

	private static void clearAirAbove(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int wx,
			int lx,
			int wz,
			int lz,
			int floorY,
			int clearTop,
			BlockPos.MutableBlockPos mutablePos
	) {
		for (int y = clearTop; y > floorY; y--) {
			int secIdx = (y >> 4) - minSectionY;
			if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
				y = (y & ~15);
				continue;
			}
			BlockState cur = getBlockFast(sections, minSectionY, lx, y, lz);
			if (!cur.isAir() && !cur.is(Blocks.WATER)) {
				mutablePos.set(wx, y, wz);
				chunk.setBlockState(mutablePos, AIR_STATE, 2);
			}
		}
	}

	private static boolean isInsideProtectedStructure(List<BoundingBox> boxes, int wx, int wz) {
		if (boxes == null || boxes.isEmpty()) {
			return false;
		}
		for (int i = 0, n = boxes.size(); i < n; i++) {
			BoundingBox bb = boxes.get(i);
			if (wx >= bb.minX() - 2 && wx <= bb.maxX() + 2
					&& wz >= bb.minZ() - 2 && wz <= bb.maxZ() + 2) {
				return true;
			}
		}
		return false;
	}

	private static BlockState getBlockFast(LevelChunkSection[] sections, int minSectionY, int lx, int y, int lz) {
		int secIdx = (y >> 4) - minSectionY;
		if (secIdx < 0 || secIdx >= sections.length) {
			return AIR_STATE;
		}
		LevelChunkSection sec = sections[secIdx];
		if (sec.hasOnlyAir()) {
			return AIR_STATE;
		}
		return sec.getBlockState(lx, y & 15, lz);
	}

	private static boolean isSolidTerrain(BlockState state) {
		if (state.isAir() || state.is(Blocks.WATER) || state.is(Blocks.LAVA)) return false;
		if (state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS) || state.is(BlockTags.REPLACEABLE)) return false;
		return state.isSolidRender();
	}

	@SuppressWarnings("unchecked")
	private static void setBiomeColumnUpwardsFast(
			LevelChunkSection[] sections,
			int minSectionY,
			long[] writtenBiomeQuarts,
			int bx,
			int startY,
			int bz,
			Holder<Biome> biome
	) {
		int rawSectionIdx = (startY >> 4) - minSectionY;
		int startSectionIdx = Math.max(0, rawSectionIdx);
		int startBy = rawSectionIdx < 0 ? 0 : ((startY & 15) >> 2);
		int colBase = (bz << 2) | bx;
		long fullColMask = 0x0001_0001_0001_0001L << colBase;

		for (int sectionIdx = startSectionIdx; sectionIdx < sections.length; sectionIdx++) {
			int by0 = (sectionIdx == startSectionIdx) ? startBy : 0;
			long neededBits = (by0 == 0) ? fullColMask : ((0x0001_0001_0001_0001L << (by0 << 4)) << colBase);
			long mask = writtenBiomeQuarts[sectionIdx];
			if ((mask & neededBits) == neededBits) {
				continue;
			}
			PalettedContainerRO<Holder<Biome>> biomesRO = sections[sectionIdx].getBiomes();
			if (biomesRO instanceof PalettedContainer<?>) {
				PalettedContainer<Holder<Biome>> biomes = (PalettedContainer<Holder<Biome>>) biomesRO;
				for (int by = by0; by < 4; by++) {
					long bit = 1L << ((by << 4) | colBase);
					if ((mask & bit) == 0L) {
						mask |= bit;
						biomes.set(bx, by, bz, biome);
					}
				}
				writtenBiomeQuarts[sectionIdx] = mask;
			}
		}
	}

	private static float clamp(float v, float lo, float hi) {
		return v < lo ? lo : (v > hi ? hi : v);
	}
}
