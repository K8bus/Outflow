package com.k8bus.outflow.worldgen.lake;

import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * Paleta materiałów dna jezior, skały uszczelniającej, predykaty podłoża oraz dobór roślinności wodnej
 * dopasowanej do motywu biomu {@link LakeBedTheme}.
 */
final class LakeBedPalette {
	static final BlockState GRASS_BLOCK_STATE = Blocks.GRASS_BLOCK.defaultBlockState();
	static final BlockState DIRT_STATE = Blocks.DIRT.defaultBlockState();
	static final BlockState COARSE_DIRT_STATE = Blocks.COARSE_DIRT.defaultBlockState();
	static final BlockState ROOTED_DIRT_STATE = Blocks.ROOTED_DIRT.defaultBlockState();
	static final BlockState MUD_STATE = Blocks.MUD.defaultBlockState();
	static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	static final BlockState DEEPSLATE_STATE = Blocks.DEEPSLATE.defaultBlockState();
	static final BlockState ANDESITE_STATE = Blocks.ANDESITE.defaultBlockState();
	static final BlockState TUFF_STATE = Blocks.TUFF.defaultBlockState();
	static final BlockState CALCITE_STATE = Blocks.CALCITE.defaultBlockState();
	static final BlockState COBBLESTONE_STATE = Blocks.COBBLESTONE.defaultBlockState();
	static final BlockState MOSSY_COBBLESTONE_STATE = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
	static final BlockState TERRACOTTA_STATE = Blocks.TERRACOTTA.defaultBlockState();
	static final BlockState SANDSTONE_STATE = Blocks.SANDSTONE.defaultBlockState();
	static final BlockState RED_SANDSTONE_STATE = Blocks.RED_SANDSTONE.defaultBlockState();
	static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	static final BlockState ICE_STATE = Blocks.ICE.defaultBlockState();
	static final BlockState PACKED_ICE_STATE = Blocks.PACKED_ICE.defaultBlockState();
	static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	static final BlockState SAND_STATE = Blocks.SAND.defaultBlockState();
	static final BlockState RED_SAND_STATE = Blocks.RED_SAND.defaultBlockState();
	static final BlockState GRAVEL_STATE = Blocks.GRAVEL.defaultBlockState();
	static final BlockState CLAY_STATE = Blocks.CLAY.defaultBlockState();
	static final BlockState LILY_PAD_STATE = Blocks.LILY_PAD.defaultBlockState();
	static final BlockState SEAGRASS_STATE = Blocks.SEAGRASS.defaultBlockState();

	private LakeBedPalette() {
	}

	/**
	 * Sprawdza, czy stan bloku reprezentuje stałe podłoże terenowe (wykluczając lód, sypki śnieg,
	 * pnie, liście i deski).
	 */
	static boolean isSolidTerrainBlock(BlockState state) {
		return ChunkColumnUtil.isSolidRender(state)
				&& !state.is(Blocks.ICE)
				&& !state.is(Blocks.POWDER_SNOW)
				&& !state.is(BlockTags.LOGS)
				&& !state.is(BlockTags.LEAVES)
				&& !state.is(BlockTags.PLANKS);
	}

	/**
	 * Określa, czy naturalny wierzchni blok gruntu powinien zostać zamieniony na materiał dna jeziora
	 * (np. trawa, ziemia, piasek, żwir, śnieg, glina), w odróżnieniu od odsłoniętej litej skały.
	 */
	static boolean isConvertibleLakeBedSurface(BlockState state) {
		return state.is(Blocks.GRASS_BLOCK)
				|| state.is(Blocks.DIRT)
				|| state.is(Blocks.COARSE_DIRT)
				|| state.is(Blocks.PODZOL)
				|| state.is(Blocks.ROOTED_DIRT)
				|| state.is(Blocks.MYCELIUM)
				|| state.is(Blocks.MOSS_BLOCK)
				|| state.is(Blocks.MUD)
				|| state.is(Blocks.SNOW_BLOCK)
				|| state.is(Blocks.SAND)
				|| state.is(Blocks.RED_SAND)
				|| state.is(Blocks.GRAVEL)
				|| state.is(Blocks.CLAY);
	}

	/**
	 * Dobiera naturalny blok dna jeziora dla danej pozycji {@code (wx, wz)} na podstawie motywu biomu,
	 * oryginalnego biomu, wysokości dna {@code floorY} oraz głębokości wody {@code waterDepth},
	 * wykorzystując deterministyczne szumy trygonometryczne do tworzenia płynnych łat osadów.
	 */
	static BlockState selectLakeBedState(
			LakeBedTheme theme,
			Holder<Biome> origBiome,
			int wx,
			int wz,
			int floorY,
			int waterDepth
	) {
		// Deterministyczny szum podstawowy i akcentowy urozmaicający skład osadów na dnie
		double bedNoise = Math.sin(wx * 0.137 + wz * 0.083)
				+ Math.cos(wx * 0.091 - wz * 0.173)
				+ Math.sin(wx * 0.231 + wz * 0.211)
				+ Math.cos(wx * 0.043 - wz * 0.057);
		float nNorm = (float) ((bedNoise + 3.0) / 6.0);
		if (nNorm < 0.0f) {
			nNorm = 0.0f;
		} else if (nNorm > 1.0f) {
			nNorm = 1.0f;
		}
		double accentNoise = Math.sin(wx * 0.193 - wz * 0.127 + 1.3)
				+ Math.cos(wx * 0.067 + wz * 0.149 - 0.7);
		float accent = (float) ((accentNoise + 2.0) * 0.25);
		BlockState deepRock = floorY < 0 ? DEEPSLATE_STATE : STONE_STATE;

		// Dobór warstw osadowych (płycizna -> średnia głębokość -> głębina) dla każdego motywu biomu
		return switch (theme) {
			case BADLANDS -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.65f ? RED_SAND_STATE : (accent < 0.55f ? TERRACOTTA_STATE : RED_SANDSTONE_STATE);
				} else if (waterDepth <= 7) {
					yield nNorm < 0.35f ? RED_SAND_STATE : (nNorm < 0.65f ? TERRACOTTA_STATE : (nNorm < 0.85f ? RED_SANDSTONE_STATE : CLAY_STATE));
				} else if (waterDepth <= 14) {
					yield nNorm < 0.45f ? RED_SANDSTONE_STATE : (nNorm < 0.78f ? TERRACOTTA_STATE : deepRock);
				} else {
					yield floorY < 0 ? DEEPSLATE_STATE : (nNorm < 0.45f ? TERRACOTTA_STATE : STONE_STATE);
				}
			}
			case DESERT -> {
				if (waterDepth <= 3) {
					yield nNorm < 0.75f ? SAND_STATE : (accent < 0.35f ? CLAY_STATE : SANDSTONE_STATE);
				} else if (waterDepth <= 8) {
					yield nNorm < 0.42f ? SAND_STATE : (nNorm < 0.80f ? SANDSTONE_STATE : CLAY_STATE);
				} else if (waterDepth <= 14) {
					yield nNorm < 0.68f ? SANDSTONE_STATE : deepRock;
				} else {
					yield floorY < 0 ? DEEPSLATE_STATE : (nNorm < 0.45f ? SANDSTONE_STATE : STONE_STATE);
				}
			}
			case SAVANNA -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.45f ? SAND_STATE : (nNorm < 0.80f ? COARSE_DIRT_STATE : MUD_STATE);
				} else if (waterDepth <= 6) {
					yield nNorm < 0.35f ? CLAY_STATE : (nNorm < 0.68f ? SAND_STATE : (accent < 0.45f ? TERRACOTTA_STATE : GRAVEL_STATE));
				} else if (waterDepth <= 12) {
					yield nNorm < 0.38f ? CLAY_STATE : (nNorm < 0.65f ? SANDSTONE_STATE : deepRock);
				} else {
					yield deepRock;
				}
			}
			case SWAMP -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.52f ? MUD_STATE : (nNorm < 0.82f ? ROOTED_DIRT_STATE : CLAY_STATE);
				} else if (waterDepth <= 6) {
					yield nNorm < 0.48f ? MUD_STATE : (nNorm < 0.82f ? CLAY_STATE : GRAVEL_STATE);
				} else if (waterDepth <= 12) {
					yield nNorm < 0.40f ? MUD_STATE : (nNorm < 0.70f ? CLAY_STATE : (floorY < 0 ? DEEPSLATE_STATE : TUFF_STATE));
				} else {
					yield floorY < 0 ? DEEPSLATE_STATE : (nNorm < 0.45f ? TUFF_STATE : STONE_STATE);
				}
			}
			case JUNGLE -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.42f ? SAND_STATE : (nNorm < 0.78f ? MUD_STATE : CLAY_STATE);
				} else if (waterDepth <= 6) {
					yield nNorm < 0.38f ? CLAY_STATE : (nNorm < 0.68f ? MUD_STATE : (accent < 0.55f ? MOSSY_COBBLESTONE_STATE : GRAVEL_STATE));
				} else if (waterDepth <= 12) {
					yield nNorm < 0.35f ? CLAY_STATE : (nNorm < 0.58f ? MOSSY_COBBLESTONE_STATE : deepRock);
				} else {
					yield deepRock;
				}
			}
			case PALE_GARDEN -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.50f ? GRAVEL_STATE : (nNorm < 0.80f ? MUD_STATE : CLAY_STATE);
				} else if (waterDepth <= 7) {
					yield nNorm < 0.35f ? CLAY_STATE : (nNorm < 0.70f ? TUFF_STATE : ANDESITE_STATE);
				} else {
					yield floorY < 0 ? DEEPSLATE_STATE : (nNorm < 0.55f ? TUFF_STATE : ANDESITE_STATE);
				}
			}
			case DARK_FOREST -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.45f ? MUD_STATE : (nNorm < 0.78f ? COARSE_DIRT_STATE : GRAVEL_STATE);
				} else if (waterDepth <= 6) {
					yield nNorm < 0.38f ? GRAVEL_STATE : (nNorm < 0.74f ? CLAY_STATE : MUD_STATE);
				} else if (waterDepth <= 12) {
					yield nNorm < 0.35f ? CLAY_STATE : (nNorm < 0.62f ? TUFF_STATE : deepRock);
				} else {
					yield floorY < 0 ? DEEPSLATE_STATE : (nNorm < 0.40f ? TUFF_STATE : STONE_STATE);
				}
			}
			case TAIGA -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.55f ? GRAVEL_STATE : (nNorm < 0.85f ? COARSE_DIRT_STATE : MUD_STATE);
				} else if (waterDepth <= 7) {
					yield nNorm < 0.42f ? GRAVEL_STATE : (nNorm < 0.75f ? CLAY_STATE : ANDESITE_STATE);
				} else if (waterDepth <= 13) {
					yield nNorm < 0.28f ? CLAY_STATE : (nNorm < 0.62f ? ANDESITE_STATE : deepRock);
				} else {
					yield deepRock;
				}
			}
			case FROZEN -> {
				boolean icyBiome = origBiome.is(Biomes.ICE_SPIKES) || origBiome.is(Biomes.FROZEN_PEAKS);
				if (waterDepth <= 2) {
					yield (icyBiome && accent > 0.68f) ? PACKED_ICE_STATE : (nNorm < 0.62f ? GRAVEL_STATE : ANDESITE_STATE);
				} else if (waterDepth <= 7) {
					yield (icyBiome && accent > 0.76f) ? PACKED_ICE_STATE : (nNorm < 0.45f ? GRAVEL_STATE : (nNorm < 0.76f ? CLAY_STATE : ANDESITE_STATE));
				} else if (waterDepth <= 13) {
					yield nNorm < 0.28f ? CLAY_STATE : (nNorm < 0.60f ? ANDESITE_STATE : (floorY < 0 ? DEEPSLATE_STATE : TUFF_STATE));
				} else {
					yield deepRock;
				}
			}
			case ALPINE -> {
				boolean calciteRich = origBiome.is(Biomes.STONY_PEAKS);
				if (waterDepth <= 2) {
					yield nNorm < 0.55f ? GRAVEL_STATE : (calciteRich && accent > 0.60f ? CALCITE_STATE : (nNorm < 0.82f ? ANDESITE_STATE : COBBLESTONE_STATE));
				} else if (waterDepth <= 7) {
					yield nNorm < 0.38f ? GRAVEL_STATE : (calciteRich && accent > 0.68f ? CALCITE_STATE : (nNorm < 0.68f ? CLAY_STATE : ANDESITE_STATE));
				} else if (waterDepth <= 14) {
					yield nNorm < 0.25f ? CLAY_STATE : (nNorm < 0.55f ? ANDESITE_STATE : deepRock);
				} else {
					yield deepRock;
				}
			}
			case MEADOW_CHERRY -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.50f ? SAND_STATE : (nNorm < 0.85f ? GRAVEL_STATE : CLAY_STATE);
				} else if (waterDepth <= 6) {
					yield nNorm < 0.38f ? GRAVEL_STATE : (nNorm < 0.76f ? CLAY_STATE : (accent > 0.62f ? CALCITE_STATE : STONE_STATE));
				} else if (waterDepth <= 12) {
					yield nNorm < 0.35f ? CLAY_STATE : (accent > 0.72f ? CALCITE_STATE : deepRock);
				} else {
					yield deepRock;
				}
			}
			case MUSHROOM -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.50f ? MUD_STATE : (nNorm < 0.82f ? CLAY_STATE : GRAVEL_STATE);
				} else if (waterDepth <= 7) {
					yield nNorm < 0.45f ? CLAY_STATE : (nNorm < 0.78f ? MUD_STATE : deepRock);
				} else {
					yield deepRock;
				}
			}
			case TEMPERATE -> {
				if (waterDepth <= 2) {
					yield nNorm < 0.58f ? SAND_STATE : (nNorm < 0.88f ? GRAVEL_STATE : DIRT_STATE);
				} else if (waterDepth <= 6) {
					yield nNorm < 0.38f ? GRAVEL_STATE : (nNorm < 0.78f ? CLAY_STATE : STONE_STATE);
				} else if (waterDepth <= 12) {
					yield nNorm < 0.30f ? CLAY_STATE : deepRock;
				} else {
					yield deepRock;
				}
			}
		};
	}

	/**
	 * Zwraca rodzaj skały używany do podścielenia i uszczelnienia dna jeziora przed jaskiniami pod spodem.
	 */
	static BlockState selectFloorSealRock(LakeBedTheme theme, int floorY) {
		if (floorY < 0) {
			return DEEPSLATE_STATE;
		}
		return switch (theme) {
			case BADLANDS -> floorY >= 48 ? TERRACOTTA_STATE : STONE_STATE;
			case DESERT -> floorY >= 48 ? SANDSTONE_STATE : STONE_STATE;
			default -> STONE_STATE;
		};
	}

	/**
	 * Umieszcza roślinność wodną (lilie wodne i trawę morską) w kolumnie jeziora zależnie od biomu i głębokości.
	 */
	static void placeAquaticFlora(
			ChunkAccess chunk,
			BlockPos.MutableBlockPos mutablePos,
			LakeBedTheme bedTheme,
			float temp,
			int wx,
			int wz,
			int floorY,
			int waterLevel,
			int waterDepth,
			RandomSource random
	) {
		if (temp < 0.2f) {
			return;
		}
		float lilyChance = switch (bedTheme) {
			case SWAMP -> 0.14f;
			case JUNGLE -> 0.08f;
			case TEMPERATE, MEADOW_CHERRY -> 0.04f;
			case SAVANNA, DARK_FOREST -> 0.03f;
			default -> 0.0f;
		};
		float seagrassChance = switch (bedTheme) {
			case SWAMP, JUNGLE -> 0.35f;
			case TEMPERATE, MEADOW_CHERRY -> 0.22f;
			case SAVANNA, TAIGA, DARK_FOREST -> 0.14f;
			case DESERT, MUSHROOM -> 0.08f;
			case ALPINE, PALE_GARDEN -> 0.05f;
			case BADLANDS -> 0.03f;
			case FROZEN -> 0.0f;
		};
		int maxLilyDepth = bedTheme == LakeBedTheme.SWAMP ? 3 : 2;
		if (lilyChance > 0.0f && temp >= 0.4f && waterDepth <= maxLilyDepth && random.nextFloat() < lilyChance) {
			mutablePos.set(wx, waterLevel + 1, wz);
			chunk.setBlockState(mutablePos, LILY_PAD_STATE, false);
		} else if (seagrassChance > 0.0f && waterDepth >= 2 && waterDepth <= 6 && random.nextFloat() < seagrassChance) {
			mutablePos.set(wx, floorY, wz);
			chunk.setBlockState(mutablePos, SEAGRASS_STATE, false);
		}
	}
}
