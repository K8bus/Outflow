package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Zapisuje do chunka bloki i biomy lodowców dolinnych ({@link CryoRegime#GLACIAL_WALL})
 * wraz z jeziorami proglacjalnymi oraz spiętrzeń brzegowych lodu ({@link CryoRegime#ICE_SHOVE_PLAINS}),
 * z pełną ochroną pobliskich struktur i uszczelnianiem jaskiń pod dnem laguny.
 */
final class BasinGlacierPlacer {
	private BasinGlacierPlacer() {
	}

	/**
	 * Wstawia bloki i biomy dla trybu A ({@link CryoRegime#GLACIAL_WALL} – pełnodolinowy lodowiec alpejski
	 * + jezioro proglacjalne z górami lodowymi i dnem polodowcowym) w obrębie pojedynczego chunka.
	 */
	static boolean placeGlacialWallInChunk(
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
		int waterLevel = plan.baseLevel;
		Registry<Biome> biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);
		// COLD_OCEAN nadaje wodzie w jeziorze proglacjalnym ciemny, arktyczny odcień
		Holder.Reference<Biome> lagoonBiome = biomeRegistry.getHolderOrThrow(Biomes.COLD_OCEAN);
		// FROZEN_PEAKS zapewnia opady śniegu i alpejski klimat na wierzchu lodowca dolinnego
		Holder.Reference<Biome> glacierBiome = biomeRegistry.getHolderOrThrow(Biomes.FROZEN_PEAKS);
		long[] writtenBiomeQuarts = new long[sections.length];

		List<BoundingBox> structureBoxes = SiaGlacierField.collectNearbyStructureBoxes(
				level, chunkMinX >> 4, chunkMinZ >> 4, chunkMinX, chunkMinZ
		);
		BasinGlacierColumnSample sample = new BasinGlacierColumnSample();
		boolean placedAny = false;

		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			if (wx < plan.minBlockX || wx > plan.maxBlockX) continue;
			int bx = lx >> 2;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				if (wz < plan.minBlockZ || wz > plan.maxBlockZ) continue;

				BasinGlacierColumnEvaluator.evaluateColumn(plan, wx, wz, sample);
				if (!sample.hasIce && !sample.isLagoon) {
					continue;
				}

				int topWS = wsHeightmap.getFirstAvailable(lx, lz);
				int groundY = ChunkColumnUtil.findSolidGlacierSubstrateY(sections, minSectionY, minY, lx, lz, topWS);
				int bz = lz >> 2;

				if (sample.hasIce && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf) {
					int topY = Math.min(maxY - 3, sample.iceTopY);
					if (structureBoxes != null && !structureBoxes.isEmpty()) {
						float localThick = Math.max(1.0f, topY - groundY);
						float structMask = SiaGlacierField.computeStructureMask(structureBoxes, wx, wz, groundY, localThick);
						if (structMask < 0.05f) {
							continue;
						}
						if (structMask < 0.999f) {
							topY = groundY + Math.round((topY - groundY) * structMask);
						}
					}
					// Naturalna skała/śnieg zbocza wystająca wyżej niż dach lodowca przebija się z dokładnością co do 1 bloku!
					if (topY <= groundY) {
						continue;
					}

					// Na suchych zboczach kotwiczymy na litej skale lub żwirze poniżej wierzchniej ziemi/śniegu; nad niecką jeziora ciągniemy lód w głąb wody aż do dna!
					boolean overWaterBasin = plan.lake != null && groundY < waterLevel;
					int rockGroundY = overWaterBasin
							? groundY
							: ChunkColumnUtil.findSubGlacierRockTopY(sections, minSectionY, minY, lx, lz, groundY);
					int bottomY;
					if (overWaterBasin) {
						bottomY = Math.max(minY + 3, Math.min(groundY + 1, Math.min(waterLevel - 2, sample.iceBottomY)));
					} else {
						// Wpuszczamy stopę klifu 1 blok w glebę na suchych bokach i zastępujemy podlodowcowy dirt/śnieg lodem aż do skały
						bottomY = Math.max(minY + 3, (sample.isSheerFace && rockGroundY == groundY) ? groundY : rockGroundY + 1);
					}
					if (topY < bottomY) {
						continue;
					}

					int wallSpan = Math.max(1, topY - Math.max(waterLevel, bottomY));
					if (topWS > topY) {
						ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, topY, mutablePos);
					}

					for (int y = bottomY; y <= topY; y++) {
						if (y > waterLevel && y <= rockGroundY && !(sample.isSheerFace && y == groundY)) {
							BlockState existing = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
							if (ChunkColumnUtil.isSolidGlacierSubstrate(existing)) {
								continue;
							}
						}

						// Subtelne podmycie na linii wody WYŁĄCZNIE we wklęsłych zatokach klifu stojącego nad wodą
						if (overWaterBasin && sample.isSheerFace && sample.isFluteRecess && sample.faceDist < 1.15f
								&& y >= waterLevel && y <= waterLevel + 1) {
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(
									mutablePos,
									y == waterLevel ? BasinGlacierBlockPalette.WATER_STATE : BasinGlacierBlockPalette.AIR_STATE, false);
							continue;
						}

						BlockState iceBlock = BasinGlacierBlockPalette.selectPeritoGlacierBlock(
								wx, y, wz, bottomY, waterLevel, topY, wallSpan, sample, plan.lakeSeed
						);
						mutablePos.set(wx, y, wz);
						chunk.setBlockState(mutablePos, iceBlock, false);
					}
					// Malujemy biom FROZEN_PEAKS od spodu lodowca aż po górę świata (spójny śnieg, mgła i sprawdzenia biomu)
					ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, bottomY, bz, glacierBiome);

					// Wygładzanie dachu lodowca warstwami śniegu (1..7 warstw) dla płynnej krzywizny powierzchni!
					if (!sample.isSheerFace && !sample.isCrevasse && !sample.isMoraineStreak
							&& sample.snowCapLayers > 0 && sample.snowCapLayers < BasinGlacierBlockPalette.SNOW_LAYERS.length
							&& topY + 1 < maxY) {
						mutablePos.set(wx, topY, wz);
						BlockState support = chunk.getBlockState(mutablePos);
						if (support.is(Blocks.PACKED_ICE) || support.is(Blocks.ICE)
								|| ChunkColumnUtil.isSubGlacierOverburden(support)) {
							chunk.setBlockState(mutablePos, BasinGlacierBlockPalette.SNOW_BLOCK_STATE, false);
							support = BasinGlacierBlockPalette.SNOW_BLOCK_STATE;
						}
						if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, support)) {
							mutablePos.set(wx, topY + 1, wz);
							chunk.setBlockState(mutablePos, BasinGlacierBlockPalette.SNOW_LAYERS[sample.snowCapLayers], false);
						}
					}
					placedAny = true;
				} else if (sample.isLagoon) {
					if (groundY >= waterLevel && !sample.isIceberg && !sample.isGrowler && !sample.isShoreBoulder) {
						continue;
					}
					if (topWS > waterLevel && !sample.isIceberg && !sample.isGrowler) {
						ChunkColumnUtil.clearSoftCoverAbove(chunk, sections, minSectionY, wx, lx, wz, lz, topWS, waterLevel, mutablePos);
					}

					int floorY = Math.max(minY + 4, Math.min(waterLevel, groundY + 1));
					float distInFront = -sample.faceDist;
					for (int y = floorY; y <= waterLevel; y++) {
						BlockState state;
						if (y == waterLevel && sample.isBrashApron && !sample.isIceberg) {
							// Biały śryż / gruz lodowy (brash ice) u podnóża klifu
							state = ((wx * 17 + wz * 31) & 3) == 0
									? BasinGlacierBlockPalette.PACKED_ICE_STATE
									: BasinGlacierBlockPalette.ICE_STATE;
						} else if (y == waterLevel && distInFront >= 5.5f && !sample.isIceberg && !sample.isGrowler && !sample.isSubmergedShelf) {
							// Kładziemy bazową taflę ICE_STATE na jeziorze, z której IceFloePhase wytnie wielokątne kry i ciemne pęknięcia!
							state = BasinGlacierBlockPalette.ICE_STATE;
						} else {
							// Otwarta zimna woda przy samym czole klifu oraz pod pływającymi krami
							state = BasinGlacierBlockPalette.WATER_STATE;
						}
						mutablePos.set(wx, y, wz);
						chunk.setBlockState(mutablePos, state, false);
					}
					// Malujemy biom jeziora proglacjalnego od dna aż po górę świata
					ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, floorY, bz, lagoonBiome);

					// Organiczne dno z mułu/żwiru/gliny/andezytu + uszczelnienie jaskiń pod dnem (zero szachownicy!)
					int waterDepth = waterLevel - floorY + 1;
					mutablePos.set(wx, floorY - 1, wz);
					chunk.setBlockState(
							mutablePos,
							BasinGlacierBlockPalette.selectProglacialLagoonBed(wx, wz, floorY, waterDepth, plan.lakeSeed), false);
					sealSubFloor(chunk, sections, minSectionY, minY, wx, lx, wz, lz, floorY, mutablePos);

					// Rzeźbiona góra lodowa, growler/odłam lodu albo podwodna półka niebieskiego lodu
					if (sample.isIceberg || sample.isGrowler || sample.isSubmergedShelf) {
						int bTop = Math.min(maxY - 3, sample.iceTopY);
						int bBot = Math.max(floorY, sample.iceBottomY);
						for (int y = bBot; y <= bTop; y++) {
							BlockState state = BasinGlacierBlockPalette.selectIcebergBlock(
									wx, y, wz, waterLevel, bTop, sample, plan.lakeSeed
							);
							mutablePos.set(wx, y, wz);
							chunk.setBlockState(mutablePos, state, false);
						}
						if (sample.snowCapLayers > 0
								&& sample.snowCapLayers < BasinGlacierBlockPalette.SNOW_LAYERS.length
								&& bTop + 1 < maxY) {
							mutablePos.set(wx, bTop, wz);
							BlockState support = chunk.getBlockState(mutablePos);
							if (support.is(Blocks.PACKED_ICE) || support.is(Blocks.ICE)
									|| support.is(Blocks.POWDER_SNOW)) {
								chunk.setBlockState(mutablePos, BasinGlacierBlockPalette.SNOW_BLOCK_STATE, false);
								support = BasinGlacierBlockPalette.SNOW_BLOCK_STATE;
							}
							if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, support)) {
								mutablePos.set(wx, bTop + 1, wz);
								chunk.setBlockState(mutablePos, BasinGlacierBlockPalette.SNOW_LAYERS[sample.snowCapLayers], false);
							}
						}
					} else if (sample.isShoreBoulder && groundY <= waterLevel) {
						BlockState stone = BasinGlacierBlockPalette.selectShoreBoulderBlock(wx, wz, plan.lakeSeed);
						mutablePos.set(wx, waterLevel, wz);
						chunk.setBlockState(mutablePos, stone, false);
					}
					placedAny = true;
				}
			}
		}

		return placedAny;
	}

	/**
	 * Wstawia bloki dla trybu B ({@link CryoRegime#ICE_SHOVE_PLAINS}) w chunku PO wygenerowaniu zwykłego
	 * zamarzniętego jeziora równinnego – buduje realistyczne spiętrzenia kier lodu (torosy) wzdłuż brzegu.
	 */
	static boolean placeIceShoveWallInChunk(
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
		LakeBasinData lake = plan.lake;
		int waterLevel = lake.waterLevel;
		List<BoundingBox> structureBoxes = SiaGlacierField.collectNearbyStructureBoxes(
				level, chunkX, chunkZ, chunkMinX, chunkMinZ
		);
		BasinGlacierColumnSample sample = new BasinGlacierColumnSample();
		boolean placedAny = false;

		for (int lx = 0; lx < 16; lx++) {
			int wx = chunkMinX + lx;
			if (wx < lake.minBlockX || wx > lake.maxBlockX) continue;
			for (int lz = 0; lz < 16; lz++) {
				int wz = chunkMinZ + lz;
				if (wz < lake.minBlockZ || wz > lake.maxBlockZ) continue;

				BasinGlacierColumnEvaluator.evaluateColumn(plan, wx, wz, sample);
				if (!sample.hasIce) {
					continue;
				}

				int topY = Math.min(maxY - 3, sample.iceTopY);
				if (topY < waterLevel || (topY == waterLevel && sample.snowCapLayers <= 0)) {
					continue;
				}

				int topWS = wsHeightmap.getFirstAvailable(lx, lz);
				int groundY = ChunkColumnUtil.findSolidGlacierSubstrateY(sections, minSectionY, minY, lx, lz, topWS);

				// Nie wieszaj krawędzi torosu w powietrzu nad nagłą jaskinią lub wąwozem na brzegu
				if (sample.isShoreLip && groundY < waterLevel - 4) {
					continue;
				}

				boolean hasWaterAboveGround = !sample.isShoreLip
						&& groundY + 1 <= waterLevel
						&& !ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, Math.min(waterLevel, groundY + 1), lz)
								.getFluidState().isEmpty();
				boolean grounded = sample.isShoreLip || !hasWaterAboveGround;

				int baseAnchor = grounded
						? Math.max(minY + 3, groundY + 1)
						: Math.max(minY + 3, Math.max(groundY + 1, sample.iceBottomY));
				if (structureBoxes != null && !structureBoxes.isEmpty()) {
					float localThick = Math.max(1.0f, topY - baseAnchor + 1);
					float structMask = SiaGlacierField.computeStructureMask(structureBoxes, wx, wz, groundY, localThick);
					if (structMask < 0.05f) {
						continue;
					}
					if (structMask < 0.999f) {
						topY = baseAnchor + Math.round((topY - baseAnchor) * structMask);
					}
				}
				if (topY < baseAnchor) {
					continue;
				}

				for (int y = baseAnchor; y <= topY; y++) {
					BlockState iceBlock = BasinGlacierBlockPalette.selectIceShoveBlock(
							wx, y, wz, baseAnchor, waterLevel, topY, grounded, sample, plan.lakeSeed
					);
					mutablePos.set(wx, y, wz);
					chunk.setBlockState(mutablePos, iceBlock, false);
				}

				if (sample.snowCapLayers > 0
						&& sample.snowCapLayers < BasinGlacierBlockPalette.SNOW_LAYERS.length
						&& topY + 1 < maxY) {
					mutablePos.set(wx, topY, wz);
					BlockState support = chunk.getBlockState(mutablePos);
					if (support.is(Blocks.PACKED_ICE) || support.is(Blocks.ICE)) {
						chunk.setBlockState(mutablePos, BasinGlacierBlockPalette.SNOW_BLOCK_STATE, false);
						support = BasinGlacierBlockPalette.SNOW_BLOCK_STATE;
					}
					if (ChunkColumnUtil.canSupportSnowLayer(chunk, mutablePos, support)) {
						mutablePos.set(wx, topY + 1, wz);
						chunk.setBlockState(mutablePos, BasinGlacierBlockPalette.SNOW_LAYERS[sample.snowCapLayers], false);
					}
				}

				placedAny = true;
			}
		}

		return placedAny;
	}

	/**
	 * Uszczelnia podłoże 2–4 bloki poniżej dna jeziora kamieniem lub łupkiem, jeśli wykryje tam powietrze,
	 * płyn albo sypki śnieg – zapobiega to wyciekaniu jeziora proglacjalnego do jaskiń pod spodem.
	 */
	private static void sealSubFloor(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int wx,
			int lx,
			int wz,
			int lz,
			int floorY,
			BlockPos.MutableBlockPos mutablePos
	) {
		BlockState rock = floorY < 0 ? ChunkColumnUtil.DEEPSLATE_STATE : ChunkColumnUtil.STONE_STATE;
		int solid = 0;
		for (int d = 2; d <= 4; d++) {
			int subY = floorY - d;
			if (subY <= minY) break;
			BlockState state = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, subY, lz);
			if (!ChunkColumnUtil.isSolidRender(state) || !state.getFluidState().isEmpty() || state.is(Blocks.POWDER_SNOW)) {
				mutablePos.set(wx, subY, wz);
				chunk.setBlockState(mutablePos, rock, false);
				solid = 0;
			} else if (++solid >= 2) {
				break;
			}
		}
	}
}
