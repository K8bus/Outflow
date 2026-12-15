package com.k8bus.outflow.worldgen.lake;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.region.NanoRegion;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverData;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverSystem;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiver;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiverSystem;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * Główna cecha generowania świata (Feature) odpowiedzialna za orkiestrację umieszczania w chunkach
 * wykrytych niecek jezior, lodowców dolinowych i pól lodowcowych SIA oraz rzek odpływowych i regionalnych.
 */
public final class AlpineTarnFeature extends Feature<NoneFeatureConfiguration> {
	/** Singleton cechy rejestrowany w rejestrze cech Minecrafta. */
	public static final AlpineTarnFeature INSTANCE = new AlpineTarnFeature();

	private AlpineTarnFeature() {
		super(NoneFeatureConfiguration.CODEC);
	}

	/**
	 * Umieszcza w bieżącym chunku wszystkie przecinające go elementy wodno-lodowcowe z przypisanego
	 * {@link NanoRegion}: jeziora (z dopasowanym dnem, lodem, florą i biomem), ściany lodowcowe,
	 * wały piętrzenia lodu, lodowce dolinowe, pola lodowcowe SIA oraz rzeki odpływowe i regionalne.
	 */
	@Override
	public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
		WorldGenLevel level = context.level();
		ChunkGenerator chunkGenerator = context.chunkGenerator();
		RandomSource random = context.random();
		BlockPos origin = context.origin();
		ServerLevel serverLevel = level.getLevel();
		if (!Level.OVERWORLD.equals(serverLevel.dimension())) {
			return false;
		}
		RandomState randomState = serverLevel.getChunkSource().randomState();
		RegistryAccess registryAccess = level.registryAccess();
		long seed = level.getSeed();
		BasinProfile profile = BasinProfileResolver.resolveProfile(registryAccess, seed);

		int chunkX = origin.getX() >> 4;
		int chunkZ = origin.getZ() >> 4;
		int chunkMinX = chunkX << 4;
		int chunkMinZ = chunkZ << 4;

		// Pobranie wstępnie zaplanowanych danych wodnych i lodowcowych z hierarchii regionów (NanoRegion)
		RegionPos.RegionContext regionCtx = RegionPos.RegionContext.of(
				registryAccess, level, chunkGenerator, randomState, seed
		);
		NanoRegion nano = OutflowRegions.getNanoForChunk(regionCtx, chunkX, chunkZ);
		LakeBasinData[] gridLakes = nano.lakes();
		BasinGlacierPlan[] gridLakeGlaciers = nano.lakeGlaciers();
		BasinGlacierPlan[] gridValleyGlaciers = nano.valleyGlaciers();
		SiaGlacierField siaGlacier = nano.siaGlacier();
		RegionalRiver[] gridRegionalRivers = RegionProfile.ENABLE_RIVERS
				? nano.regionalRivers()
				: RegionalRiverSystem.EMPTY_RIVERS;
		OutflowRiverData[] gridRivers = LakeWaterworksCache.areOutflowRiversEnabled()
				? nano.outflowRivers()
				: OutflowRiverSystem.EMPTY_RIVERS;
		boolean hasNearbyLakeShell = hasNearbyLakesForShell(regionCtx, nano, chunkMinX, chunkMinZ);
		if (gridLakes.length == 0 && gridRivers.length == 0 && gridRegionalRivers.length == 0
				&& gridValleyGlaciers.length == 0 && siaGlacier == null && !hasNearbyLakeShell) {
			return false;
		}

		// Szybkie odrzucenie chunków niedotykających żadnej niecki, lodowca ani rzeki PRZED odpytywaniem rejestrów i sekcji chunka
		int touchingCount = 0;
		LakeBasinData singleLake = null;
		LakeBasinData[] touchingLakes = null;
		BasinGlacierPlan singleGlacier = null;
		BasinGlacierPlan[] touchingGlaciers = null;
		for (int i = 0; i < gridLakes.length; i++) {
			LakeBasinData lake = gridLakes[i];
			BasinGlacierPlan plan = i < gridLakeGlaciers.length ? gridLakeGlaciers[i] : null;
			if (lake.intersectsChunk(chunkMinX, chunkMinZ)
					|| (plan != null && plan.intersectsChunk(chunkMinX, chunkMinZ))) {
				if (touchingCount == 0) {
					singleLake = lake;
					singleGlacier = plan;
				} else {
					if (touchingLakes == null) {
						touchingLakes = new LakeBasinData[gridLakes.length];
						touchingLakes[0] = singleLake;
						touchingGlaciers = new BasinGlacierPlan[gridLakes.length];
						touchingGlaciers[0] = singleGlacier;
					}
					touchingLakes[touchingCount] = lake;
					touchingGlaciers[touchingCount] = plan;
				}
				touchingCount++;
			}
		}

		int touchingRiverCount = 0;
		OutflowRiverData singleRiver = null;
		OutflowRiverData[] touchingRivers = null;
		for (int i = 0; i < gridRivers.length; i++) {
			OutflowRiverData river = gridRivers[i];
			if (river.intersectsChunk(chunkMinX, chunkMinZ)) {
				if (touchingRiverCount == 0) {
					singleRiver = river;
				} else {
					if (touchingRivers == null) {
						touchingRivers = new OutflowRiverData[gridRivers.length];
						touchingRivers[0] = singleRiver;
					}
					touchingRivers[touchingRiverCount] = river;
				}
				touchingRiverCount++;
			}
		}

		int touchingValleyGlacierCount = 0;
		BasinGlacierPlan singleValleyGlacier = null;
		BasinGlacierPlan[] touchingValleyGlaciers = null;
		for (int i = 0; i < gridValleyGlaciers.length; i++) {
			BasinGlacierPlan vg = gridValleyGlaciers[i];
			if (vg.intersectsChunk(chunkMinX, chunkMinZ)) {
				if (touchingValleyGlacierCount == 0) {
					singleValleyGlacier = vg;
				} else {
					if (touchingValleyGlaciers == null) {
						touchingValleyGlaciers = new BasinGlacierPlan[gridValleyGlaciers.length];
						touchingValleyGlaciers[0] = singleValleyGlacier;
					}
					touchingValleyGlaciers[touchingValleyGlacierCount] = vg;
				}
				touchingValleyGlacierCount++;
			}
		}

		List<RegionalRiver> touchingRegionalRivers = null;
		for (int i = 0; i < gridRegionalRivers.length; i++) {
			RegionalRiver rr = gridRegionalRivers[i];
			if (rr.intersectsChunk(chunkMinX, chunkMinZ)) {
				if (touchingRegionalRivers == null) {
					touchingRegionalRivers = new ArrayList<>(4);
				}
				touchingRegionalRivers.add(rr);
			}
		}

		if (touchingCount == 0 && !hasNearbyLakeShell && touchingRiverCount == 0 && touchingRegionalRivers == null
				&& touchingValleyGlacierCount == 0 && siaGlacier == null) {
			return false;
		}

		ChunkAccess chunk = level.getChunk(chunkX, chunkZ);
		LevelChunkSection[] sections = chunk.getSections();
		int minY = level.getMinBuildHeight();
		int minSectionY = chunk.getMinSection();

		// Jednorazowa inicjalizacja mapy wysokości, a następnie bezpośrednie szybkie odczyty
		chunk.getHeight(Heightmap.Types.WORLD_SURFACE, 0, 0);
		Heightmap wsHeightmap = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE);

		BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();
		boolean placedAny = false;

		// Etap 1: umieszczanie niecek jezior (lub zastępujących je masywów lodowcowych GLACIAL_WALL),
		// uszczelnianie jaskiń skorupą wokół maski FLAG_LAKE oraz wały lodowe
		if (touchingCount > 0 || hasNearbyLakeShell) {
			if (LakeChunkPlacer.placeLakesInChunk(
					level, chunk, sections, wsHeightmap, regionCtx, nano,
					minY, minSectionY, chunkMinX, chunkMinZ,
					profile, touchingCount, singleLake, touchingLakes, singleGlacier, touchingGlaciers,
					mutablePos, random
			)) {
				placedAny = true;
			}
		}

		// Etap 2: umieszczanie niezależnych lodowców dolinowych przecinających ten chunk
		if (touchingValleyGlacierCount > 0) {
			for (int vgIdx = 0; vgIdx < touchingValleyGlacierCount; vgIdx++) {
				BasinGlacierPlan vgPlan = touchingValleyGlacierCount == 1
						? singleValleyGlacier
						: touchingValleyGlaciers[vgIdx];
				if (BasinGlacierSystem.placeGlacialWallInChunk(
						level, chunk, sections, wsHeightmap,
						minY, level.getMaxBuildHeight(), minSectionY,
						chunkMinX, chunkMinZ, vgPlan, mutablePos, random
				)) {
					placedAny = true;
				}
			}
		}

		// Etap 3: umieszczanie pola lodowcowego (model płytkiego lodu SIA), jeśli obejmuje ten chunk
		if (siaGlacier != null && !siaGlacier.isEmpty()) {
			if (siaGlacier.placeInChunk(
					level, chunk, sections, wsHeightmap,
					minY, level.getMaxBuildHeight(), minSectionY,
					chunkX, chunkZ, mutablePos
			)) {
				placedAny = true;
			}
		}

		// Etap 4: umieszczanie rzek odpływowych, wodospadów i kotłów eworsyjnych
		if (touchingRiverCount > 0) {
			OutflowRiverData[] riverBatch = touchingRiverCount == 1
					? new OutflowRiverData[]{singleRiver}
					: touchingRivers;
			LakeBasinData[] lakeBatch = touchingCount == 0
					? LakeBasinData.EMPTY_LAKES
					: (touchingCount == 1 ? new LakeBasinData[]{singleLake} : touchingLakes);
			if (OutflowRiverSystem.placeRiversInChunk(
					level, chunk, sections, wsHeightmap,
					minY, minSectionY, chunkMinX, chunkMinZ,
					riverBatch, touchingRiverCount,
					lakeBatch, touchingCount,
					siaGlacier,
					mutablePos, random
			)) {
				placedAny = true;
			}
		}

		// Etap 5: umieszczanie regionalnych i przybrzeżnych rzek meandrujących (Y=63/64 -> ocean Y=62)
		// Wykonywane PO lodowcach SIA i jeziorach, aby rzeki płynnie ustępowały lodowcom i wyższym jeziorom.
		if (touchingRegionalRivers != null) {
			List<LakeBasinData> chunkLakeList = null;
			if (touchingCount == 1) {
				chunkLakeList = List.of(singleLake);
			} else if (touchingCount > 1) {
				chunkLakeList = new ArrayList<>(touchingCount);
				for (int i = 0; i < touchingCount; i++) {
					chunkLakeList.add(touchingLakes[i]);
				}
			}
			if (RegionalRiverSystem.placeRiversInChunk(
					level, chunk, sections, wsHeightmap,
					minY, level.getMaxBuildHeight(), minSectionY,
					chunkX, chunkZ, chunkGenerator.getSeaLevel(),
					touchingRegionalRivers, chunkLakeList, siaGlacier,
					FastHeightSampler.forCurrentThread(chunkGenerator, level, randomState),
					mutablePos, random
			)) {
				placedAny = true;
			}
		}

		return placedAny;
	}

	private static boolean hasNearbyLakesForShell(
			RegionPos.RegionContext regionCtx,
			NanoRegion centerNano,
			int chunkMinX,
			int chunkMinZ
	) {
		int pad = LakeCaveShellSealer.MAX_SHELL_RADIUS;
		int boxMinX = chunkMinX - pad;
		int boxMaxX = chunkMinX + 15 + pad;
		int boxMinZ = chunkMinZ - pad;
		int boxMaxZ = chunkMinZ + 15 + pad;

		int nX0 = boxMinX >> NanoRegion.NANO_SHIFT;
		int nX1 = boxMaxX >> NanoRegion.NANO_SHIFT;
		int nZ0 = boxMinZ >> NanoRegion.NANO_SHIFT;
		int nZ1 = boxMaxZ >> NanoRegion.NANO_SHIFT;

		for (int nz = nZ0; nz <= nZ1; nz++) {
			for (int nx = nX0; nx <= nX1; nx++) {
				NanoRegion nr = (!centerNano.isEmpty() && centerNano.nanoX == nx && centerNano.nanoZ == nz)
						? centerNano
						: OutflowRegions.getNano(regionCtx, nx, nz);
				if (nr.isEmpty()) {
					continue;
				}
				LakeBasinData[] lakes = nr.lakes();
				for (int i = 0; i < lakes.length; i++) {
					if (lakes[i].intersectsBox(boxMinX, boxMaxX, boxMinZ, boxMaxZ)) {
						return true;
					}
				}
				SiaGlacierField sia = nr.siaGlacier();
				if (sia != null && !sia.isEmpty() && sia.hasImpoundedLakes()) {
					if (boxMaxX >= sia.minBlockX && boxMinX <= sia.maxBlockX
							&& boxMaxZ >= sia.minBlockZ && boxMinZ <= sia.maxBlockZ) {
						return true;
					}
				}
			}
		}
		return false;
	}
}
