package com.k8bus.outflow.compat.dh;

import com.k8bus.outflow.compat.OutflowLodHelper;
import com.k8bus.outflow.compat.OutflowLodHelper.IceMaterialKind;
import com.k8bus.outflow.compat.OutflowLodHelper.MacroGrid;
import com.k8bus.outflow.compat.OutflowLodHelper.SurfaceCoverKind;
import com.k8bus.outflow.compat.OutflowOverworldTracker;
import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.feature.CliffFaceFeature;
import com.k8bus.outflow.worldgen.feature.IceFloeFeature;
import com.k8bus.outflow.worldgen.feature.icefloe.FloePlateSample;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierColumnSample;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.glacier.sia.SiaColumnSample;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierConfig;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.lake.AlpineTarnFeature;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.lake.LakeBedTheme;
import com.k8bus.outflow.worldgen.region.MacroRegion;
import com.k8bus.outflow.worldgen.region.NanoBucket;
import com.k8bus.outflow.worldgen.region.NanoRegion;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import java.util.WeakHashMap;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiDistantGeneratorMode;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBiomeWrapper;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBlockStateWrapper;
import com.seibel.distanthorizons.api.interfaces.override.worldGenerator.IDhApiWorldGenerator;
import com.seibel.distanthorizons.api.objects.data.DhApiTerrainDataPoint;
import com.seibel.distanthorizons.api.objects.data.IDhApiFullDataSource;
import com.seibel.distanthorizons.common.wrappers.block.BiomeWrapper;
import com.seibel.distanthorizons.common.wrappers.block.BlockStateWrapper;
import com.seibel.distanthorizons.common.wrappers.chunk.ChunkWrapper;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.DhChunkGenerator;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.mimicObject.DhLitWorldGenRegion;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.params.GlobalWorldGenParams;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.generation.DhWorldGenerator;
import com.seibel.distanthorizons.core.generation.tasks.DataSourceRetrievalResult;
import com.seibel.distanthorizons.core.generation.tasks.ERetrievalResultState;
import com.seibel.distanthorizons.core.level.IDhClientLevel;
import com.seibel.distanthorizons.core.level.IDhServerLevel;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.util.gridList.ArrayGridList;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.ILevelWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IServerLevelWrapper;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * Mostek integrujący generowanie LOD-ów Distant Horizons w szybkim trybie {@code SURFACE}
 * (zarówno dla generatora kolumnowego {@code DhRoughSurfaceGenerator}, jak i chunkowego
 * {@code DhChunkGenerator}) z deterministycznym modelem jezior, lodowców, rzek, klifów i kier Outflow.
 */
public final class DhOutflowSurfaceBridge {
	private static final Object PALETTE_LOCK = new Object();
	private static final WeakHashMap<ILevelWrapper, DhPalette> PALETTE_CACHE = new WeakHashMap<>();

	private DhOutflowSurfaceBridge() {
	}

	/**
	 * Nakłada pełny zestaw cech Outflow na batch chunków wygenerowanych przez {@code DhChunkGenerator}
	 * do etapu {@code SURFACE}/{@code TERRAIN} (z pominięciem etapu {@code FEATURES}).
	 */
	public static void applyOutflowToSurfaceChunks(
			GlobalWorldGenParams globalParams,
			DhLitWorldGenRegion region,
			ArrayGridList<ChunkWrapper> chunkWrappers
	) {
		if (globalParams == null || region == null || chunkWrappers == null || chunkWrappers.isEmpty()) {
			return;
		}
		ServerLevel serverLevel = region.serverLevel;
		if (serverLevel == null || !Level.OVERWORLD.equals(serverLevel.dimension())) {
			return;
		}
		ChunkGenerator chunkGenerator = globalParams.generator;
		if (chunkGenerator == null) {
			return;
		}

		long worldSeed = globalParams.worldSeed;
		WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(worldSeed));
		BlockPos.MutableBlockPos origin = new BlockPos.MutableBlockPos();

		// Przebieg 1: jeziora, ściany lodowcowe, torosy, pola lodowcowe SIA, rzeki oraz odsłanianie klifów
		for (int i = 0; i < chunkWrappers.size(); i++) {
			ChunkWrapper wrapper = chunkWrappers.get(i);
			if (wrapper == null || wrapper.getStatus() == ChunkStatus.EMPTY) {
				continue;
			}
			int minX = wrapper.getMinBlockX();
			int minZ = wrapper.getMinBlockZ();
			origin.set(minX, 0, minZ);

			random.setDecorationSeed(worldSeed, minX, minZ);
			AlpineTarnFeature.INSTANCE.place(NoneFeatureConfiguration.INSTANCE, region, chunkGenerator, random, origin);

			random.setDecorationSeed(worldSeed, minX, minZ);
			CliffFaceFeature.INSTANCE.place(NoneFeatureConfiguration.INSTANCE, region, chunkGenerator, random, origin);
		}

		// Przebieg 2: wielokątne kry lodowe oraz dwuwarstwowe wygładzanie lodu i śniegu
		// wykonywane po umieszczeniu lodowców i jezior we wszystkich sąsiednich chunkach batcha
		for (int i = 0; i < chunkWrappers.size(); i++) {
			ChunkWrapper wrapper = chunkWrappers.get(i);
			if (wrapper == null || wrapper.getStatus() == ChunkStatus.EMPTY) {
				continue;
			}
			int minX = wrapper.getMinBlockX();
			int minZ = wrapper.getMinBlockZ();
			origin.set(minX, 0, minZ);

			random.setDecorationSeed(worldSeed, minX, minZ);
			IceFloeFeature.INSTANCE.place(NoneFeatureConfiguration.INSTANCE, region, chunkGenerator, random, origin);
		}
	}

	/**
	 * Wstrzykuje deterministyczne jeziora, lodowce SIA, torosy, rzeki, kry i klify Outflow
	 * do źródła danych wygenerowanego przez {@code DhRoughSurfaceGenerator}.
	 */
	public static void applyOutflowToRoughSurface(
			DhChunkGenerator dhChunkGenerator,
			IServerLevelWrapper serverLevelWrapper,
			IBlockStateWrapper waterBlock,
			IBlockStateWrapper iceBlock,
			IBlockStateWrapper snowBlock,
			int chunkX,
			int chunkZ,
			byte detailLevel,
			IDhApiFullDataSource dataSource,
			EDhApiDistantGeneratorMode generatorMode
	) {
		if (dhChunkGenerator == null || dhChunkGenerator.globalParams == null
				|| serverLevelWrapper == null || dataSource == null) {
			return;
		}
		if (generatorMode == EDhApiDistantGeneratorMode.PRE_EXISTING_ONLY) {
			return;
		}
		GlobalWorldGenParams globalParams = dhChunkGenerator.globalParams;
		ServerLevel serverLevel = globalParams.mcServerLevel;
		if (serverLevel == null || !Level.OVERWORLD.equals(serverLevel.dimension())) {
			return;
		}
		if (globalParams.generator == null || globalParams.randomState == null) {
			return;
		}

		applyOutflowToFullDataSource(
				serverLevel,
				serverLevelWrapper,
				globalParams.generator,
				waterBlock,
				iceBlock,
				snowBlock,
				chunkX * 16,
				chunkZ * 16,
				detailLevel,
				dataSource
		);
	}

	/**
	 * Wstrzykuje cechy Outflow do źródeł danych produkowanych przez zewnętrzne generatory DH
	 * (np. Distant Horizons SeedGen zarejestrowany jako {@link IDhApiWorldGenerator}),
	 * pomijając domyślny {@link DhWorldGenerator} obsługiwany przez dedykowane mixiny.
	 */
	public static FullDataSourceV2 applyOutflowToExternalDataSource(
			IDhApiWorldGenerator generator,
			IDhServerLevel dhServerLevel,
			FullDataSourceV2 dataSource
	) {
		if (dataSource == null || dhServerLevel == null || generator instanceof DhWorldGenerator) {
			return dataSource;
		}
		if (Config.Common.WorldGenerator.chunkGeneratorMode.get() == EDhApiDistantGeneratorMode.PRE_EXISTING_ONLY) {
			return dataSource;
		}
		IServerLevelWrapper serverLevelWrapper = dhServerLevel.getServerLevelWrapper();
		if (serverLevelWrapper == null || !(serverLevelWrapper.getWrappedMcObject() instanceof ServerLevel serverLevel)) {
			return dataSource;
		}
		if (!Level.OVERWORLD.equals(serverLevel.dimension())) {
			return dataSource;
		}

		long pos = dataSource.getPos();
		byte detailLevel = (byte) Math.max(0, DhSectionPos.getDetailLevel(pos) - 6);
		int baseX = DhSectionPos.getMinCornerBlockX(pos);
		int baseZ = DhSectionPos.getMinCornerBlockZ(pos);

		IBlockStateWrapper waterBlock = BlockStateWrapper.getWaterBlockStateWrapper(serverLevelWrapper);
		IBlockStateWrapper iceBlock = BlockStateWrapper.getIceBlockStateWrapper(serverLevelWrapper);
		IBlockStateWrapper snowBlock = BlockStateWrapper.getSnowBlockStateWrapper(serverLevelWrapper);

		applyOutflowToFullDataSource(
				serverLevel,
				serverLevelWrapper,
				serverLevel.getChunkSource().getGenerator(),
				waterBlock,
				iceBlock,
				snowBlock,
				baseX,
				baseZ,
				detailLevel,
				dataSource
		);
		return dataSource;
	}

	/**
	 * Wstrzykuje cechy Outflow do wyników pobierania po stronie klienta ({@code RemoteWorldRetrievalQueue}),
	 * używanych m.in. przez {@code ClientRetrievalMixin} w Distant Horizons SeedGen na światach lokalnych/LAN.
	 */
	public static DataSourceRetrievalResult applyOutflowToClientRetrievalResult(
			IDhClientLevel dhClientLevel,
			DataSourceRetrievalResult result
	) {
		if (result == null || result.state != ERetrievalResultState.SUCCESS || result.dataSource == null || dhClientLevel == null) {
			return result;
		}
		if (Config.Common.WorldGenerator.chunkGeneratorMode.get() == EDhApiDistantGeneratorMode.PRE_EXISTING_ONLY) {
			return result;
		}
		ServerLevel serverLevel = OutflowOverworldTracker.getOverworld();
		if (serverLevel == null || !Level.OVERWORLD.equals(serverLevel.dimension())) {
			return result;
		}
		ILevelWrapper levelWrapper = dhClientLevel.getLevelWrapper();
		if (levelWrapper == null) {
			return result;
		}

		FullDataSourceV2 dataSource = result.dataSource;
		long pos = dataSource.getPos();
		byte detailLevel = (byte) Math.max(0, DhSectionPos.getDetailLevel(pos) - 6);
		int baseX = DhSectionPos.getMinCornerBlockX(pos);
		int baseZ = DhSectionPos.getMinCornerBlockZ(pos);

		IBlockStateWrapper waterBlock = BlockStateWrapper.getWaterBlockStateWrapper(levelWrapper);
		IBlockStateWrapper iceBlock = BlockStateWrapper.getIceBlockStateWrapper(levelWrapper);
		IBlockStateWrapper snowBlock = BlockStateWrapper.getSnowBlockStateWrapper(levelWrapper);

		applyOutflowToFullDataSource(
				serverLevel,
				levelWrapper,
				serverLevel.getChunkSource().getGenerator(),
				waterBlock,
				iceBlock,
				snowBlock,
				baseX,
				baseZ,
				detailLevel,
				dataSource
		);
		return result;
	}

	private static void applyOutflowToFullDataSource(
			ServerLevel serverLevel,
			ILevelWrapper levelWrapper,
			ChunkGenerator chunkGenerator,
			IBlockStateWrapper waterBlock,
			IBlockStateWrapper iceBlock,
			IBlockStateWrapper snowBlock,
			int baseX,
			int baseZ,
			byte detailLevel,
			IDhApiFullDataSource dataSource
	) {
		if (chunkGenerator == null) {
			return;
		}

		int width = dataSource.getWidthInDataColumns();
		if (width <= 0) {
			return;
		}

		RegionPos.RegionContext regionCtx = RegionPos.RegionContext.of(
				serverLevel.registryAccess(),
				serverLevel,
				chunkGenerator,
				serverLevel.getChunkSource().randomState(),
				serverLevel.getSeed()
		);
		RegionProfile profile = regionCtx.profile();

		int step = 1 << detailLevel;
		int maxWX = baseX + (width - 1) * step;
		int maxWZ = baseZ + (width - 1) * step;

		boolean allowComputeMacro = detailLevel <= 3 && (width << detailLevel) <= profile.macroSize;
		MacroGrid macroGrid = OutflowLodHelper.collectMacros(regionCtx, baseX, baseZ, maxWX, maxWZ, allowComputeMacro);

		boolean applyCliffs = OutflowConfig.features().cliffFaceEnabled && detailLevel <= 1;
		if (!macroGrid.anyActive() && !applyCliffs) {
			return;
		}

		int minY = levelWrapper.getMinHeight();
		int maxY = serverLevel.getMaxBuildHeight();
		int relMaxY = maxY - minY;
		long worldSeed = serverLevel.getSeed();
		boolean iceFloesEnabled = OutflowConfig.features().iceFloesEnabled;
		boolean riversEnabled = RegionProfile.ENABLE_RIVERS && OutflowConfig.rivers().enabled;

		DhPalette palette = getOrCreatePalette(serverLevel, levelWrapper);
		IDhApiBiomeWrapper glacierBiome = palette.glacierBiome;
		IDhApiBiomeWrapper lagoonBiome = palette.lagoonBiome;
		IDhApiBiomeWrapper frozenOceanBiome = palette.frozenOceanBiome;
		IDhApiBiomeWrapper oceanBiome = palette.oceanBiome;
		IDhApiBiomeWrapper lukewarmOceanBiome = palette.lukewarmOceanBiome;
		IDhApiBiomeWrapper riverBiome = palette.riverBiome;
		IDhApiBiomeWrapper frozenRiverBiome = palette.frozenRiverBiome;

		IDhApiBlockStateWrapper packedIceBlock = palette.packedIceBlock;
		IDhApiBlockStateWrapper blueIceBlock = palette.blueIceBlock;
		IDhApiBlockStateWrapper gravelBlock = palette.gravelBlock;
		IDhApiBlockStateWrapper stoneBlock = palette.stoneBlock;
		IDhApiBlockStateWrapper deepslateBlock = palette.deepslateBlock;
		IDhApiBlockStateWrapper sandBlock = palette.sandBlock;
		IDhApiBlockStateWrapper redSandBlock = palette.redSandBlock;
		IDhApiBlockStateWrapper clayBlock = palette.clayBlock;
		IDhApiBlockStateWrapper mudBlock = palette.mudBlock;

		int[] cliffTerrainHeights = applyCliffs ? new int[width * width] : null;
		boolean[] cliffEligible = applyCliffs ? new boolean[width * width] : null;

		SiaColumnSample siaSample = new SiaColumnSample();
		BasinGlacierColumnSample glacierSample = new BasinGlacierColumnSample();
		FloePlateSample floeSample = new FloePlateSample();
		ColumnSnapshot snap = new ColumnSnapshot();
		ArrayList<DhApiTerrainDataPoint> outPoints = new ArrayList<>(4);

		int lastNanoX = Integer.MIN_VALUE;
		int lastNanoZ = Integer.MIN_VALUE;
		NanoRegion cachedRiverNano = null;
		NanoBucket cachedBucket = NanoBucket.EMPTY;

		for (int i = 0; i < width; i++) {
			int wx = baseX + i * step;
			int macroX = profile.blockToMacro(wx);
			int nanoX = profile.blockToNano(wx);
			for (int j = 0; j < width; j++) {
				int wz = baseZ + j * step;
				int macroZ = profile.blockToMacro(wz);
				MacroRegion macro = macroGrid.get(macroX, macroZ);

				int nanoZ = profile.blockToNano(wz);
				if (nanoX != lastNanoX || nanoZ != lastNanoZ) {
					lastNanoX = nanoX;
					lastNanoZ = nanoZ;
					cachedBucket = macro != null ? macro.getNanoBucket(nanoX, nanoZ) : NanoBucket.EMPTY;
					cachedRiverNano = null;
				}

				if (cachedBucket.isEmpty() && !applyCliffs) {
					continue;
				}

				List<DhApiTerrainDataPoint> col = dataSource.getApiDataPointColumn(i, j);
				if (col == null || col.isEmpty()) {
					continue;
				}

				extractColumnSnapshot(col, waterBlock, iceBlock, relMaxY, snap);
				if (snap.biome == null) {
					continue;
				}
				if (applyCliffs) {
					int cIdx = i * width + j;
					cliffTerrainHeights[cIdx] = snap.terrainRelY;
					cliffEligible[cIdx] = !snap.hasWater && !snap.hasFoliage;
				}

				if (cachedBucket.isEmpty()) {
					continue;
				}

				int groundY = snap.terrainRelY > 0 ? (minY + snap.terrainRelY - 1) : minY;
				int colRelMaxY = snap.relMaxY;
				boolean modified = false;

				// 1. Pole lodowców alpejskich SIA + moreny + jeziora zaporowe + góry lodowe + strefa proglacjalna
				SiaGlacierField sia = cachedBucket.siaGlacier();
				boolean hasSiaIcePlaced = false;
				boolean siaHandledWaterOrIce = false;
				if (sia != null && !sia.isEmpty()
						&& wx >= sia.minBlockX && wx <= sia.maxBlockX
						&& wz >= sia.minBlockZ && wz <= sia.maxBlockZ) {
					sia.evaluateColumn(wx, wz, siaSample);

					if (siaSample.hasIce && !siaSample.isIceberg && !siaSample.isGrowler
							&& !siaSample.isSubmergedShelf && siaSample.renderThickness >= 0.14f) {
						float topYFloat = OutflowLodHelper.evalSiaTopYFloat(siaSample, groundY);
						int topY = Math.min(maxY - 3, (int) Math.floor(topYFloat));
						int waterLevel = siaSample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE ? siaSample.lakeWaterY : Integer.MIN_VALUE;
						boolean overWaterBasin = siaSample.isOverLake && waterLevel != Integer.MIN_VALUE && groundY < waterLevel;

						boolean crevasseDeepCut = false;
						if (!overWaterBasin && waterLevel == Integer.MIN_VALUE
								&& siaSample.isCrevasse && siaSample.crevasseCutRatio > 0.0f) {
							float crevFloor = groundY + 1.5f;
							if (crevFloor < siaSample.crevassePreTopYFloat) {
								topYFloat = siaSample.crevassePreTopYFloat
										- siaSample.crevasseCutRatio * (siaSample.crevassePreTopYFloat - crevFloor);
								topY = Math.min(maxY - 3, (int) Math.floor(topYFloat));
								crevasseDeepCut = topY <= groundY;
							}
						}

						if (crevasseDeepCut || topY > groundY || (overWaterBasin && topY >= waterLevel)) {
							boolean suppressSnow = (siaSample.isThrustCliff && !siaSample.hasSnowSurface)
									|| siaSample.isCrevasse || siaSample.isMoraineStreak
									|| siaSample.isMeltChannel || siaSample.isIcefall;
							boolean hasSnowLayer = !suppressSnow && siaSample.hasSnowLayer;
							int iceCoreTop = hasSnowLayer ? Math.min(topY - 1, siaSample.iceCoreTopY) : topY;

							IDhApiBlockStateWrapper iceMat = selectSiaIceWrapper(siaSample, packedIceBlock, blueIceBlock, gravelBlock);
							IDhApiBlockStateWrapper topCapMat = siaSample.isMoraineStreak ? gravelBlock
									: (hasSnowLayer ? snowBlock : iceMat);

							int topRelY = Math.max(1, Math.min(colRelMaxY - 1, topY + 1 - minY));
							int iceEndRelY = hasSnowLayer
									? Math.max(0, Math.min(topRelY, iceCoreTop + 1 - minY))
									: topRelY;

							buildSolidGlacierColumn(
									outPoints, snap.terrainRelY, topRelY, iceEndRelY, colRelMaxY,
									snap.surfaceBlock, snap.biome, iceMat, topCapMat, glacierBiome
							);
							modified = true;
							hasSiaIcePlaced = true;
							siaHandledWaterOrIce = true;
						}
					} else if ((siaSample.isTerminalMoraine || siaSample.isOutwashGravel)
							&& !siaSample.isOverLake && !snap.hasWater && groundY > minY + 4 && groundY < maxY - 5) {
						int mTopY = siaSample.isTerminalMoraine
								? Math.min(maxY - 3, groundY + Math.max(1, Math.round(siaSample.terminalMoraineHeight)))
								: groundY;
						int mTopRelY = Math.max(1, Math.min(colRelMaxY - 1, mTopY + 1 - minY));
						buildMoraineColumn(outPoints, snap.terrainRelY, mTopRelY, colRelMaxY, snap.surfaceBlock, gravelBlock, snap.biome);
						modified = true;
					} else if (siaSample.isImpoundedLake && siaSample.impoundedWaterY != SiaGlacierConfig.UNSET_LAKE
							&& groundY < siaSample.impoundedWaterY) {
						int waterTopRelY = Math.max(snap.terrainRelY + 1, Math.min(colRelMaxY - 1, siaSample.impoundedWaterY + 1 - minY));
						buildWaterColumn(
								outPoints, snap.terrainRelY, waterTopRelY, colRelMaxY,
								snap.surfaceBlock, gravelBlock, waterBlock, null,
								snap.biome, lagoonBiome
						);
						modified = true;
						siaHandledWaterOrIce = true;
					} else if (siaSample.isProglacialZone && (siaSample.isIceberg || siaSample.isGrowler)
							&& siaSample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE && groundY < siaSample.lakeWaterY) {
						int bTop = Math.min(maxY - 3, siaSample.iceTopY);
						if (bTop >= siaSample.lakeWaterY) {
							int topRelY = Math.max(1, Math.min(colRelMaxY - 1, bTop + 1 - minY));
							boolean snowyTop = !siaSample.isGrowler && bTop >= siaSample.lakeWaterY + 3;
							IDhApiBlockStateWrapper bergMat = siaSample.isDirtyIceberg ? gravelBlock : packedIceBlock;
							IDhApiBlockStateWrapper capMat = snowyTop ? snowBlock : bergMat;
							buildSolidGlacierColumn(
									outPoints, snap.terrainRelY, topRelY, snowyTop ? Math.max(snap.terrainRelY, topRelY - 1) : topRelY,
									colRelMaxY, snap.surfaceBlock, snap.biome, bergMat, capMat, lagoonBiome
							);
							modified = true;
							siaHandledWaterOrIce = true;
						}
					}
				}

				// 2. Torosy (ICE_SHOVE_PLAINS) oraz samodzielne ściany lodowcowe (GLACIAL_WALL)
				if (!hasSiaIcePlaced && !siaHandledWaterOrIce) {
					BasinGlacierPlan[] lakeGlaciers = cachedBucket.lakeGlaciers();
					BasinGlacierPlan[] valleyGlaciers = cachedBucket.valleyGlaciers();
					BasinGlacierPlan matchedPlan = OutflowLodHelper.findMatchingGlacierPlan(
							lakeGlaciers, valleyGlaciers, wx, wz, glacierSample
					);
					if (matchedPlan != null && glacierSample.hasIce && !glacierSample.isIceberg
							&& !glacierSample.isGrowler && !glacierSample.isSubmergedShelf
							&& glacierSample.iceTopY > groundY) {
						int topY = Math.min(maxY - 3, glacierSample.iceTopY);
						int topRelY = Math.max(1, Math.min(colRelMaxY - 1, topY + 1 - minY));
						boolean snowCap = glacierSample.snowCapLayers > 0
								|| (matchedPlan.mode == CryoRegime.GLACIAL_WALL && !glacierSample.isCrevasse && !glacierSample.isSheerFace);
						IDhApiBlockStateWrapper iceMat = glacierSample.isMoraineStreak ? gravelBlock
								: (glacierSample.isCrevasse ? blueIceBlock : packedIceBlock);
						IDhApiBlockStateWrapper capMat = glacierSample.isMoraineStreak ? gravelBlock
								: (snowCap ? snowBlock : iceMat);
						int iceEndRelY = snowCap ? Math.max(snap.terrainRelY, topRelY - 1) : topRelY;
						buildSolidGlacierColumn(
								outPoints, snap.terrainRelY, topRelY, iceEndRelY, colRelMaxY,
								snap.surfaceBlock, snap.biome, iceMat, capMat, glacierBiome
						);
						modified = true;
						siaHandledWaterOrIce = true;
					}
				}

				// 3. Naturalne jeziora Priority-Flood + kry lodowe / laguny proglacjalne
				boolean lakePlaced = false;
				if (!hasSiaIcePlaced && !siaHandledWaterOrIce && cachedBucket.lakes().length > 0) {
					LakeBasinData lake = OutflowLodHelper.findLakeAt(null, cachedBucket.lakes(), wx, wz);
					if (lake != null && groundY < lake.waterLevel) {
						int waterLevel = lake.waterLevel;
						int waterTopRelY = Math.max(snap.terrainRelY + 1, Math.min(colRelMaxY - 1, waterLevel + 1 - minY));

						Holder<Biome> origMcBiome = snap.biome instanceof BiomeWrapper bw ? bw.biome : null;
						LakeBedTheme bedTheme = origMcBiome != null ? LakeBedTheme.classify(origMcBiome, waterLevel) : LakeBedTheme.TEMPERATE;
						float temp = OutflowLodHelper.computeLakeTemp(origMcBiome, waterLevel, lake.ambientTempCap);

						boolean proglacial = sia != null && !sia.isEmpty()
								&& wx >= sia.minBlockX && wx <= sia.maxBlockX
								&& wz >= sia.minBlockZ && wz <= sia.maxBlockZ
								&& siaSample.isProglacialZone && siaSample.lakeWaterY != SiaGlacierConfig.UNSET_LAKE;

						ResourceKey<Biome> lakeBiomeKey = OutflowLodHelper.selectLakeBiomeKey(proglacial, bedTheme, temp);
						IDhApiBiomeWrapper lakeBiome = lakeBiomeKey == null ? snap.biome
								: (Biomes.COLD_OCEAN.equals(lakeBiomeKey) ? lagoonBiome
								: Biomes.FROZEN_OCEAN.equals(lakeBiomeKey) ? frozenOceanBiome
								: Biomes.LUKEWARM_OCEAN.equals(lakeBiomeKey) ? lukewarmOceanBiome
								: oceanBiome);

						SurfaceCoverKind coverKind = OutflowLodHelper.selectLakeSurfaceKind(
								wx, wz, temp, proglacial, siaSample,
								iceFloesEnabled, detailLevel, worldSeed, floeSample
						);
						IDhApiBlockStateWrapper topCover = switch (coverKind) {
							case ICE -> iceBlock;
							case PACKED_ICE -> packedIceBlock;
							case SNOW -> snowBlock;
							case NONE -> null;
						};
						IDhApiBlockStateWrapper bedMat = selectLakeBedWrapper(
								bedTheme, gravelBlock, sandBlock, redSandBlock, clayBlock, mudBlock, stoneBlock
						);

						buildWaterColumn(
								outPoints, snap.terrainRelY, waterTopRelY, colRelMaxY,
								snap.surfaceBlock, bedMat, waterBlock, topCover,
								snap.biome, lakeBiome
						);
						modified = true;
						lakePlaced = true;
					}
				}

				// 4. Rzeki regionalne i odpływowe (gdy aktywne i niezakryte przez lodowiec ani wyższe jezioro)
				if (riversEnabled && !hasSiaIcePlaced && !siaHandledWaterOrIce && !lakePlaced
						&& (cachedBucket.regionalRivers().length > 0 || cachedBucket.outflowRivers().length > 0)) {
					if (cachedRiverNano == null) {
						cachedRiverNano = OutflowRegions.getNano(regionCtx, nanoX, nanoZ);
					}
					NanoRegion nano = cachedRiverNano;
					int riverWaterY = nano.riverWaterYAt(wx, wz);
					if (riverWaterY != Short.MIN_VALUE) {
						int riverBedY = nano.riverBedYAt(wx, wz);
						if (riverBedY != Short.MIN_VALUE && riverBedY < riverWaterY) {
							int bedRelY = Math.max(1, Math.min(snap.terrainRelY, riverBedY + 1 - minY));
							int waterTopRelY = Math.max(bedRelY + 1, Math.min(colRelMaxY - 1, riverWaterY + 1 - minY));
							Holder<Biome> origMcBiome = snap.biome instanceof BiomeWrapper bw ? bw.biome : null;
							float temp = origMcBiome != null ? origMcBiome.value().getBaseTemperature() : 0.5f;
							boolean frozen = temp < 0.15f;
							IDhApiBlockStateWrapper topCover = frozen ? iceBlock : null;
							IDhApiBiomeWrapper rBiome = frozen ? frozenRiverBiome : riverBiome;

							buildWaterColumn(
									outPoints, bedRelY, waterTopRelY, colRelMaxY,
									snap.surfaceBlock, gravelBlock, waterBlock, topCover,
									snap.biome, rBiome
							);
							modified = true;
						}
					}
				}

				if (modified) {
					dataSource.setApiDataPointColumn(i, j, EDhApiWorldGenerationStep.SURFACE, outPoints);
					if (applyCliffs) {
						cliffEligible[i * width + j] = false;
					}
				}
			}
		}

		// 5. Odsłanianie skalnych klifów na stromych zboczach (CliffFacePhase) dla wysokorozdzielczych LOD-ów
		if (applyCliffs) {
			int slopeThresholdSq = 16 * step * step;
			for (int i = 0; i < width; i++) {
				int west = Math.max(i - 1, 0);
				int east = Math.min(i + 1, width - 1);
				int spanX = east - west;
				for (int j = 0; j < width; j++) {
					int cIdx = i * width + j;
					if (!cliffEligible[cIdx]) {
						continue;
					}
					int north = Math.max(j - 1, 0);
					int south = Math.min(j + 1, width - 1);
					int spanZ = south - north;
					if (spanX == 0 || spanZ == 0) {
						continue;
					}

					int diffX = cliffTerrainHeights[west * width + j] - cliffTerrainHeights[east * width + j];
					int diffZ = cliffTerrainHeights[i * width + north] - cliffTerrainHeights[i * width + south];
					int dx2 = spanX == 2 ? diffX : (diffX << 1);
					int dz2 = spanZ == 2 ? diffZ : (diffZ << 1);
					if (dx2 * dx2 + dz2 * dz2 < slopeThresholdSq) {
						continue;
					}

					List<DhApiTerrainDataPoint> col = dataSource.getApiDataPointColumn(i, j);
					if (col == null || col.isEmpty()) {
						continue;
					}
					extractColumnSnapshot(col, waterBlock, iceBlock, relMaxY, snap);
				if (snap.biome == null) {
					continue;
				}
					if (snap.terrainRelY <= 0 || snap.hasWater) {
						continue;
					}
					if (snap.biome instanceof BiomeWrapper bw && bw.biome.is(BiomeTags.IS_BADLANDS)) {
						continue;
					}

					int groundY = minY + snap.terrainRelY - 1;
					IDhApiBlockStateWrapper cliffMat = groundY < 0 ? deepslateBlock : stoneBlock;
					outPoints.clear();
					outPoints.add(DhApiTerrainDataPoint.create(
							(byte) 0, 0, 15, 0, snap.terrainRelY, cliffMat, snap.biome
					));
					outPoints.add(DhApiTerrainDataPoint.create(
							(byte) 0, 0, 15, snap.terrainRelY, snap.relMaxY, BlockStateWrapper.AIR, snap.biome
					));
					dataSource.setApiDataPointColumn(i, j, EDhApiWorldGenerationStep.SURFACE, outPoints);
				}
			}
		}
	}

	private static IDhApiBlockStateWrapper selectSiaIceWrapper(
			SiaColumnSample sample,
			IDhApiBlockStateWrapper packedIce,
			IDhApiBlockStateWrapper blueIce,
			IDhApiBlockStateWrapper gravel
	) {
		return switch (OutflowLodHelper.selectSiaIceKind(sample)) {
			case GRAVEL -> gravel;
			case BLUE_ICE -> blueIce;
			case PACKED_ICE -> packedIce;
		};
	}

	private static IDhApiBlockStateWrapper selectLakeBedWrapper(
			LakeBedTheme theme,
			IDhApiBlockStateWrapper gravel,
			IDhApiBlockStateWrapper sand,
			IDhApiBlockStateWrapper redSand,
			IDhApiBlockStateWrapper clay,
			IDhApiBlockStateWrapper mud,
			IDhApiBlockStateWrapper stone
	) {
		return switch (theme) {
			case BADLANDS -> redSand;
			case DESERT, SAVANNA, MEADOW_CHERRY -> sand;
			case SWAMP, MUSHROOM, DARK_FOREST -> mud;
			case FROZEN, ALPINE -> gravel;
			case JUNGLE, PALE_GARDEN -> clay;
			case TAIGA, TEMPERATE -> stone;
		};
	}

	private static void buildSolidGlacierColumn(
			ArrayList<DhApiTerrainDataPoint> outPoints,
			int origTerrainRelY,
			int topRelY,
			int iceEndRelY,
			int relMaxY,
			IDhApiBlockStateWrapper origSurfaceBlock,
			IDhApiBiomeWrapper origBiome,
			IDhApiBlockStateWrapper iceMat,
			IDhApiBlockStateWrapper topCapMat,
			IDhApiBiomeWrapper glacierBiome
	) {
		outPoints.clear();
		int baseRelY = Math.min(origTerrainRelY, topRelY);
		if (baseRelY > 0) {
			outPoints.add(DhApiTerrainDataPoint.create(
					(byte) 0, 0, 0, 0, baseRelY, origSurfaceBlock, origBiome
			));
		}
		if (iceEndRelY > baseRelY) {
			int sky = topRelY > iceEndRelY ? 0 : 15;
			outPoints.add(DhApiTerrainDataPoint.create(
					(byte) 0, 0, sky, baseRelY, iceEndRelY, iceMat, glacierBiome
			));
		}
		int snowStart = Math.max(baseRelY, iceEndRelY);
		if (topRelY > snowStart) {
			outPoints.add(DhApiTerrainDataPoint.create(
					(byte) 0, 0, 15, snowStart, topRelY, topCapMat, glacierBiome
			));
		}
		outPoints.add(DhApiTerrainDataPoint.create(
				(byte) 0, 0, 15, topRelY, relMaxY, BlockStateWrapper.AIR, glacierBiome
		));
	}

	private static void buildMoraineColumn(
			ArrayList<DhApiTerrainDataPoint> outPoints,
			int origTerrainRelY,
			int moraineTopRelY,
			int relMaxY,
			IDhApiBlockStateWrapper origSurfaceBlock,
			IDhApiBlockStateWrapper gravelBlock,
			IDhApiBiomeWrapper origBiome
	) {
		outPoints.clear();
		int baseEnd = Math.max(0, Math.min(origTerrainRelY - 1, moraineTopRelY - 1));
		if (baseEnd > 0) {
			outPoints.add(DhApiTerrainDataPoint.create(
					(byte) 0, 0, 0, 0, baseEnd, origSurfaceBlock, origBiome
			));
		}
		if (moraineTopRelY > baseEnd) {
			outPoints.add(DhApiTerrainDataPoint.create(
					(byte) 0, 0, 15, baseEnd, moraineTopRelY, gravelBlock, origBiome
			));
		}
		outPoints.add(DhApiTerrainDataPoint.create(
				(byte) 0, 0, 15, moraineTopRelY, relMaxY, BlockStateWrapper.AIR, origBiome
		));
	}

	private static void buildWaterColumn(
			ArrayList<DhApiTerrainDataPoint> outPoints,
			int terrainRelY,
			int waterTopRelY,
			int relMaxY,
			IDhApiBlockStateWrapper origSurfaceBlock,
			IDhApiBlockStateWrapper bedBlock,
			IBlockStateWrapper waterBlock,
			IDhApiBlockStateWrapper topCover,
			IDhApiBiomeWrapper origBiome,
			IDhApiBiomeWrapper waterBiome
	) {
		outPoints.clear();
		if (terrainRelY > 1) {
			outPoints.add(DhApiTerrainDataPoint.create(
					(byte) 0, 0, 0, 0, terrainRelY - 1, origSurfaceBlock, origBiome
			));
			outPoints.add(DhApiTerrainDataPoint.create(
					(byte) 0, 0, Math.max(0, 15 - (waterTopRelY - terrainRelY)),
					terrainRelY - 1, terrainRelY, bedBlock, waterBiome
			));
		} else if (terrainRelY == 1) {
			outPoints.add(DhApiTerrainDataPoint.create(
					(byte) 0, 0, Math.max(0, 15 - (waterTopRelY - terrainRelY)),
					0, 1, bedBlock, waterBiome
			));
		}
		if (topCover != null) {
			if (waterTopRelY - 1 > terrainRelY) {
				outPoints.add(DhApiTerrainDataPoint.create(
						(byte) 0, 0, 14, terrainRelY, waterTopRelY - 1, waterBlock, waterBiome
				));
			}
			outPoints.add(DhApiTerrainDataPoint.create(
					(byte) 0, 0, 15, Math.max(terrainRelY, waterTopRelY - 1), waterTopRelY, topCover, waterBiome
			));
		} else if (waterTopRelY > terrainRelY) {
			outPoints.add(DhApiTerrainDataPoint.create(
					(byte) 0, 0, 15, terrainRelY, waterTopRelY, waterBlock, waterBiome
			));
		}
		outPoints.add(DhApiTerrainDataPoint.create(
				(byte) 0, 0, 15, waterTopRelY, relMaxY, BlockStateWrapper.AIR, waterBiome
		));
	}

	private static DhPalette getOrCreatePalette(ServerLevel serverLevel, ILevelWrapper levelWrapper) {
		synchronized (PALETTE_LOCK) {
			DhPalette existing = PALETTE_CACHE.get(levelWrapper);
			if (existing != null) {
				return existing;
			}
			DhPalette created = new DhPalette(serverLevel.registryAccess().registryOrThrow(Registries.BIOME), levelWrapper);
			PALETTE_CACHE.put(levelWrapper, created);
			return created;
		}
	}

	private static final class DhPalette {
		final IDhApiBiomeWrapper glacierBiome;
		final IDhApiBiomeWrapper lagoonBiome;
		final IDhApiBiomeWrapper frozenOceanBiome;
		final IDhApiBiomeWrapper oceanBiome;
		final IDhApiBiomeWrapper lukewarmOceanBiome;
		final IDhApiBiomeWrapper riverBiome;
		final IDhApiBiomeWrapper frozenRiverBiome;
		final IDhApiBlockStateWrapper packedIceBlock;
		final IDhApiBlockStateWrapper blueIceBlock;
		final IDhApiBlockStateWrapper gravelBlock;
		final IDhApiBlockStateWrapper stoneBlock;
		final IDhApiBlockStateWrapper deepslateBlock;
		final IDhApiBlockStateWrapper sandBlock;
		final IDhApiBlockStateWrapper redSandBlock;
		final IDhApiBlockStateWrapper clayBlock;
		final IDhApiBlockStateWrapper mudBlock;

		DhPalette(Registry<Biome> biomeRegistry, ILevelWrapper levelWrapper) {
			this.glacierBiome = wrapBiome(biomeRegistry, Biomes.FROZEN_PEAKS, levelWrapper);
			this.lagoonBiome = wrapBiome(biomeRegistry, Biomes.COLD_OCEAN, levelWrapper);
			this.frozenOceanBiome = wrapBiome(biomeRegistry, Biomes.FROZEN_OCEAN, levelWrapper);
			this.oceanBiome = wrapBiome(biomeRegistry, Biomes.OCEAN, levelWrapper);
			this.lukewarmOceanBiome = wrapBiome(biomeRegistry, Biomes.LUKEWARM_OCEAN, levelWrapper);
			this.riverBiome = wrapBiome(biomeRegistry, Biomes.RIVER, levelWrapper);
			this.frozenRiverBiome = wrapBiome(biomeRegistry, Biomes.FROZEN_RIVER, levelWrapper);

			this.packedIceBlock = BlockStateWrapper.fromBlockState(Blocks.PACKED_ICE.defaultBlockState(), levelWrapper);
			this.blueIceBlock = BlockStateWrapper.fromBlockState(Blocks.BLUE_ICE.defaultBlockState(), levelWrapper);
			this.gravelBlock = BlockStateWrapper.fromBlockState(Blocks.GRAVEL.defaultBlockState(), levelWrapper);
			this.stoneBlock = BlockStateWrapper.fromBlockState(Blocks.STONE.defaultBlockState(), levelWrapper);
			this.deepslateBlock = BlockStateWrapper.fromBlockState(Blocks.DEEPSLATE.defaultBlockState(), levelWrapper);
			this.sandBlock = BlockStateWrapper.fromBlockState(Blocks.SAND.defaultBlockState(), levelWrapper);
			this.redSandBlock = BlockStateWrapper.fromBlockState(Blocks.RED_SAND.defaultBlockState(), levelWrapper);
			this.clayBlock = BlockStateWrapper.fromBlockState(Blocks.CLAY.defaultBlockState(), levelWrapper);
			this.mudBlock = BlockStateWrapper.fromBlockState(Blocks.MUD.defaultBlockState(), levelWrapper);
		}
	}

	private static IDhApiBiomeWrapper wrapBiome(
			Registry<Biome> biomeRegistry,
			ResourceKey<Biome> key,
			ILevelWrapper levelWrapper
	) {
		return BiomeWrapper.getBiomeWrapper(biomeRegistry.getHolderOrThrow(key), levelWrapper);
	}

	private static final class ColumnSnapshot {
		int terrainRelY;
		int relMaxY;
		boolean hasWater;
		boolean hasFoliage;
		IDhApiBlockStateWrapper surfaceBlock;
		IDhApiBiomeWrapper biome;

		void reset(int fallbackRelMaxY) {
			this.terrainRelY = 0;
			this.relMaxY = fallbackRelMaxY;
			this.hasWater = false;
			this.hasFoliage = false;
			this.surfaceBlock = BlockStateWrapper.AIR;
			this.biome = null;
		}
	}

	private static void extractColumnSnapshot(
			List<DhApiTerrainDataPoint> col,
			IBlockStateWrapper waterBlock,
			IBlockStateWrapper iceBlock,
			int fallbackRelMaxY,
			ColumnSnapshot snap
	) {
		snap.reset(fallbackRelMaxY);
		int relMaxY = fallbackRelMaxY;
		int terrainRelY = 0;
		boolean hasWater = false;
		boolean hasFoliage = false;
		IDhApiBlockStateWrapper surfaceBlock = BlockStateWrapper.AIR;
		IDhApiBiomeWrapper biome = null;

		for (int idx = 0; idx < col.size(); idx++) {
			DhApiTerrainDataPoint pt = col.get(idx);
			if (pt.topYBlockPos > relMaxY) {
				relMaxY = pt.topYBlockPos;
			}
			if (biome == null && pt.biomeWrapper != null) {
				biome = pt.biomeWrapper;
			}
			IDhApiBlockStateWrapper wrapper = pt.blockStateWrapper;
			if (wrapper == null || wrapper.equals(BlockStateWrapper.AIR)) {
				continue;
			}
			if (wrapper.equals(waterBlock) || wrapper.equals(iceBlock)) {
				hasWater = true;
				continue;
			}
			if (wrapper instanceof BlockStateWrapper bsw) {
				BlockState state = bsw.blockState;
				if (state.isAir()) {
					continue;
				}
				if (!state.getFluidState().isEmpty()) {
					hasWater = true;
					continue;
				}
				if (state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS)) {
					hasFoliage = true;
					continue;
				}
				if (state.is(Blocks.SNOW) || !state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) {
					continue;
				}
			}
			if (pt.topYBlockPos > terrainRelY) {
				terrainRelY = pt.topYBlockPos;
				surfaceBlock = wrapper;
				if (pt.biomeWrapper != null) {
					biome = pt.biomeWrapper;
				}
			}
		}
		snap.terrainRelY = terrainRelY;
		snap.relMaxY = relMaxY;
		snap.hasWater = hasWater;
		snap.hasFoliage = hasFoliage;
		snap.surfaceBlock = surfaceBlock;
		snap.biome = biome;
	}
}
