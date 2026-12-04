package com.k8bus.outflow.worldgen.river.geometry;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Fizyczny i biomowy dobór materiałów dna rzeki (kryterium Shieldsa / spójny szum 2D),
 * linii brzegowej oraz odsłoniętych skarp skalnych.
 */
public final class RiverbedMaterialPalette {
	private static final BlockState SAND_STATE = Blocks.SAND.defaultBlockState();
	private static final BlockState RED_SAND_STATE = Blocks.RED_SAND.defaultBlockState();
	private static final BlockState GRAVEL_STATE = Blocks.GRAVEL.defaultBlockState();
	private static final BlockState CLAY_STATE = Blocks.CLAY.defaultBlockState();
	private static final BlockState DIRT_STATE = Blocks.DIRT.defaultBlockState();
	private static final BlockState COARSE_DIRT_STATE = Blocks.COARSE_DIRT.defaultBlockState();
	private static final BlockState MUD_STATE = Blocks.MUD.defaultBlockState();
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	private static final BlockState ANDESITE_STATE = Blocks.ANDESITE.defaultBlockState();
	private static final BlockState DEEPSLATE_STATE = Blocks.DEEPSLATE.defaultBlockState();
	private static final BlockState SANDSTONE_STATE = Blocks.SANDSTONE.defaultBlockState();
	private static final BlockState TERRACOTTA_STATE = Blocks.TERRACOTTA.defaultBlockState();
	private static final BlockState COBBLESTONE_STATE = Blocks.COBBLESTONE.defaultBlockState();
	private static final BlockState MOSSY_COBBLESTONE_STATE = Blocks.MOSSY_COBBLESTONE.defaultBlockState();

	private RiverbedMaterialPalette() {
	}

	public static BlockState pickShieldsRiverbedState(
			int wx,
			int wz,
			float effectiveShieldsGrainD,
			boolean isOxbow,
			boolean isBadlands,
			boolean isSwampOrJungle,
			boolean isDesert,
			boolean isColdAlpine,
			boolean isShallowEdge,
			boolean allowSand,
			BlockState rockState
	) {
		float patch = WorldgenMath.valueNoise2D(wx * 0.11, wz * 0.11, 0xA54FF53A5F1D36F1L);
		float detail = WorldgenMath.valueNoise2D(wx * 0.29 + 11.3, wz * 0.29 - 5.7, 0x510E527FADE682D1L);
		float n = patch * 0.72f + detail * 0.28f;

		if (isBadlands) {
			if (effectiveShieldsGrainD > 0.14f) return n < 0.55f ? TERRACOTTA_STATE : rockState;
			return (isShallowEdge || n < 0.45f) ? RED_SAND_STATE : TERRACOTTA_STATE;
		}
		if (isDesert) {
			if (effectiveShieldsGrainD > 0.16f) return n < 0.40f ? SAND_STATE : SANDSTONE_STATE;
			return n < 0.74f ? SAND_STATE : SANDSTONE_STATE;
		}
		if (isOxbow || isSwampOrJungle) {
			if (n < 0.48f) return MUD_STATE;
			if (n < 0.78f) return CLAY_STATE;
			return n < 0.92f ? DIRT_STATE : COARSE_DIRT_STATE;
		}
		if (effectiveShieldsGrainD > 0.14f) {
			if (n < 0.28f) return isColdAlpine ? ANDESITE_STATE : MOSSY_COBBLESTONE_STATE;
			if (n < 0.56f) return COBBLESTONE_STATE;
			if (n < 0.80f) return GRAVEL_STATE;
			return rockState;
		}
		if (effectiveShieldsGrainD > 0.035f) {
			if (isColdAlpine) {
				if (n < 0.52f) return GRAVEL_STATE;
				if (n < 0.78f) return ANDESITE_STATE;
				return COBBLESTONE_STATE;
			}
			if (n < 0.54f) return GRAVEL_STATE;
			if (n < 0.78f) return COARSE_DIRT_STATE;
			if (n < 0.90f) return COBBLESTONE_STATE;
			return MOSSY_COBBLESTONE_STATE;
		}
		if (effectiveShieldsGrainD > 0.008f) {
			if (allowSand && n < (isShallowEdge ? 0.34f : 0.42f)) return SAND_STATE;
			if (n < 0.50f) return GRAVEL_STATE;
			if (n < 0.74f) return COARSE_DIRT_STATE;
			if (n < 0.88f) return CLAY_STATE;
			return DIRT_STATE;
		}
		if (allowSand && n < 0.36f) return SAND_STATE;
		if (n < 0.42f) return CLAY_STATE;
		if (n < 0.68f) return MUD_STATE;
		if (n < 0.86f) return DIRT_STATE;
		return COARSE_DIRT_STATE;
	}

	public static BlockState pickCoherentRiverbedState(
			int wx,
			int wz,
			boolean isBadlands,
			boolean isSwampOrJungle,
			boolean isDesert,
			boolean isColdAlpine,
			boolean isTurbulent,
			boolean isShallowEdge,
			boolean allowSand,
			BlockState rockState
	) {
		float patch = WorldgenMath.valueNoise2D(wx * 0.11, wz * 0.11, 0xA54FF53A5F1D36F1L);
		float detail = WorldgenMath.valueNoise2D(wx * 0.29 + 11.3, wz * 0.29 - 5.7, 0x510E527FADE682D1L);
		float n = patch * 0.72f + detail * 0.28f;

		if (isBadlands) {
			if (isShallowEdge && n < 0.52f) return RED_SAND_STATE;
			return n < 0.30f ? RED_SAND_STATE : (n < 0.55f ? TERRACOTTA_STATE : rockState);
		}
		if (isDesert) {
			if (isShallowEdge) return n < 0.78f ? SAND_STATE : SANDSTONE_STATE;
			return n < 0.62f ? SAND_STATE : SANDSTONE_STATE;
		}
		if (isSwampOrJungle) {
			if (n < 0.44f) return MUD_STATE;
			if (n < 0.74f) return CLAY_STATE;
			return n < 0.90f ? DIRT_STATE : GRAVEL_STATE;
		}
		if (isTurbulent) {
			if (n < 0.28f) return isColdAlpine ? ANDESITE_STATE : MOSSY_COBBLESTONE_STATE;
			if (n < 0.56f) return COBBLESTONE_STATE;
			if (n < 0.82f) return GRAVEL_STATE;
			return rockState;
		}
		if (isColdAlpine) {
			if (n < 0.48f) return GRAVEL_STATE;
			if (n < 0.74f) return ANDESITE_STATE;
			if (n < 0.90f) return CLAY_STATE;
			return COBBLESTONE_STATE;
		}
		if (isShallowEdge) {
			if (allowSand && n < 0.36f) return SAND_STATE;
			if (n < 0.44f) return GRAVEL_STATE;
			if (n < 0.70f) return COARSE_DIRT_STATE;
			if (n < 0.86f) return DIRT_STATE;
			return CLAY_STATE;
		}
		if (n < 0.44f) return GRAVEL_STATE;
		if (allowSand && n < 0.64f) return SAND_STATE;
		if (n < 0.72f) return CLAY_STATE;
		if (n < 0.86f) return COARSE_DIRT_STATE;
		return detail > 0.55f ? MOSSY_COBBLESTONE_STATE : COBBLESTONE_STATE;
	}

	public static BlockState pickBankEdgeState(
			int wx,
			int wz,
			BlockState origTop,
			boolean isBadlands,
			boolean isSwampOrJungle,
			boolean isDesert,
			boolean isColdAlpine,
			boolean allowSand
	) {
		float patch = WorldgenMath.valueNoise2D(wx * 0.13 + 3.1, wz * 0.13 - 8.4, 0x3C6EF372FE94F82BL);
		float detail = WorldgenMath.valueNoise2D(wx * 0.31 - 4.7, wz * 0.31 + 6.2, 0xBB67AE8584CAA73BL);
		float n = patch * 0.74f + detail * 0.26f;

		if (isDesert) {
			return n < 0.78f ? SAND_STATE : SANDSTONE_STATE;
		}
		if (isBadlands) {
			return n < 0.55f ? RED_SAND_STATE : TERRACOTTA_STATE;
		}
		if (isSwampOrJungle) {
			if (n < 0.38f) return origTop;
			if (n < 0.72f) return MUD_STATE;
			return COARSE_DIRT_STATE;
		}
		if (isColdAlpine) {
			if (n < 0.40f) return origTop;
			if (n < 0.74f) return GRAVEL_STATE;
			return n < 0.90f ? COARSE_DIRT_STATE : ANDESITE_STATE;
		}
		if (n < 0.68f) return origTop;
		if (n < 0.82f) return COARSE_DIRT_STATE;
		if (n < 0.91f) return GRAVEL_STATE;
		if (allowSand && n > 0.94f) return SAND_STATE;
		return n < 0.96f ? DIRT_STATE : MUD_STATE;
	}

	public static BlockState pickCliffRockState(int wx, int wz, int y, boolean isBadlands, boolean isDesert, BlockState origTop) {
		if (y < 0) return DEEPSLATE_STATE;
		if (isBadlands && y >= 48) return TERRACOTTA_STATE;
		if ((isDesert || origTop.is(Blocks.SAND) || origTop.is(Blocks.SANDSTONE)) && y >= 48) return SANDSTONE_STATE;
		float n = WorldgenMath.valueNoise2D(wx * 0.19, wz * 0.19, 0x6A09E667F3BCC909L);
		if (n < 0.44f) return STONE_STATE;
		if (n < 0.72f) return ANDESITE_STATE;
		if (n < 0.88f) return GRAVEL_STATE;
		return COARSE_DIRT_STATE;
	}

	public static BlockState pickRockState(int y, boolean isBadlands, boolean isDesert, BlockState origTop) {
		if (y < 0) return DEEPSLATE_STATE;
		if (isBadlands && y >= 48) return TERRACOTTA_STATE;
		if ((isDesert || origTop.is(Blocks.SAND) || origTop.is(Blocks.SANDSTONE)) && y >= 48) return SANDSTONE_STATE;
		return STONE_STATE;
	}
}
