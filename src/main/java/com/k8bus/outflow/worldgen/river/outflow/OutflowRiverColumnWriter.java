package com.k8bus.outflow.worldgen.river.outflow;

import com.k8bus.outflow.worldgen.river.geometry.RiverbedMaterialPalette;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Zapisuje kolumny bloków i biomów rzek odpływowych: kanały/tunele w lodowcu SIA,
 * kurtyny wodospadów i wilgotne flanki klifów, standardowe koryta / kotły eworsyjne oraz zbocza doliny.
 */
final class OutflowRiverColumnWriter {
	private static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	private static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	private static final BlockState COBBLESTONE_STATE = Blocks.COBBLESTONE.defaultBlockState();
	private static final BlockState MOSSY_COBBLESTONE_STATE = Blocks.MOSSY_COBBLESTONE.defaultBlockState();
	private static final BlockState GRAVEL_STATE = Blocks.GRAVEL.defaultBlockState();
	private static final BlockState SNOW_LAYER_STATE = Blocks.SNOW.defaultBlockState();
	private static final BlockState SEAGRASS_STATE = Blocks.SEAGRASS.defaultBlockState();
	private static final BlockState BLUE_ICE_STATE = Blocks.BLUE_ICE.defaultBlockState();

	private OutflowRiverColumnWriter() {
	}

	static void writeGlacierColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int maxWorldY,
			int minSectionY,
			long[] writtenBiomeQuarts,
			int wx, int lx, int bx,
			int wz, int lz,
			int topWS,
			int colWaterTopY,
			int bedDepth,
			double bestDist,
			float effHalfW,
			int glacierIceTopY,
			int glacierBedY,
			Holder<Biome> frozenRiverBiome,
			BlockPos.MutableBlockPos mutablePos
	) {
		if (colWaterTopY >= glacierIceTopY - 3) {
			int surfWaterY = WorldgenMath.clampInt(Math.max(colWaterTopY, glacierIceTopY - 1), minY + 3, maxWorldY - 2);
			int surfBedY = Math.max(minY + 2, Math.max(glacierBedY, surfWaterY - Math.min(2, bedDepth)));
			int clearTop = Math.min(maxWorldY, Math.max(topWS, glacierIceTopY + 3));
			for (int y = clearTop; y > surfWaterY; y--) {
				BlockState cur = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
				if (!cur.isAir() && !cur.is(Blocks.WATER)) {
					mutablePos.set(wx, y, wz);
					chunk.setBlockState(mutablePos, AIR_STATE, false);
				}
			}
			for (int y = surfWaterY; y > surfBedY; y--) {
				mutablePos.set(wx, y, wz);
				chunk.setBlockState(mutablePos, WATER_STATE, false);
			}
			mutablePos.set(wx, surfBedY, wz);
			chunk.setBlockState(mutablePos, BLUE_ICE_STATE, false);
		} else {
			double rad = Math.min(1.0, bestDist / Math.max(1.0, effHalfW));
			int archHeight = Math.max(1, (int) Math.round(3.4 * Math.sqrt(Math.max(0.0, 1.0 - rad * rad))));
			int tunnelWaterY = WorldgenMath.clampInt(Math.max(glacierBedY + 1, colWaterTopY), minY + 3, glacierIceTopY - 2);
			int ceilY = Math.min(glacierIceTopY - 1, tunnelWaterY + archHeight);
			int tunnelBedY = Math.max(minY + 2, tunnelWaterY - Math.min(2, bedDepth));
			for (int y = ceilY; y > tunnelWaterY; y--) {
				BlockState cur = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
				if (!cur.isAir() && !cur.is(Blocks.WATER)) {
					mutablePos.set(wx, y, wz);
					chunk.setBlockState(mutablePos, AIR_STATE, false);
				}
			}
			if (ceilY + 1 <= glacierIceTopY && ceilY + 1 <= maxWorldY) {
				mutablePos.set(wx, ceilY + 1, wz);
				chunk.setBlockState(mutablePos, BLUE_ICE_STATE, false);
			}
			for (int y = tunnelWaterY; y > tunnelBedY; y--) {
				mutablePos.set(wx, y, wz);
				chunk.setBlockState(mutablePos, WATER_STATE, false);
			}
			BlockState tunnelBed = tunnelBedY <= glacierBedY + 1 ? GRAVEL_STATE : BLUE_ICE_STATE;
			mutablePos.set(wx, tunnelBedY, wz);
			chunk.setBlockState(mutablePos, tunnelBed, false);
			if (tunnelBedY - 1 > minY) {
				BlockState sub = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, tunnelBedY - 1, lz);
				if (!ChunkColumnUtil.isSolidOutflowTerrain(sub)) {
					mutablePos.set(wx, tunnelBedY - 1, wz);
					chunk.setBlockState(mutablePos, tunnelBedY <= glacierBedY + 1 ? STONE_STATE : BLUE_ICE_STATE, false);
				}
			}
		}
		ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx,
				Math.max(minY + 2, colWaterTopY - bedDepth), lz >> 2, frozenRiverBiome);
	}

	static boolean writeWaterfallColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			long[] writtenBiomeQuarts,
			int wx, int lx, int bx,
			int wz, int lz, int bz,
			int topWS,
			int groundY,
			int colWaterTopY,
			int colWaterBotY,
			int nextSegWaterY,
			int lakeSurfaceFloor,
			boolean inWaterChannel,
			boolean isBadlands,
			boolean isDesert,
			boolean isCold,
			BlockState rockState,
			BlockState bedState,
			Holder<Biome> riverBiome,
			Holder<Biome> frozenRiverBiome,
			BlockPos.MutableBlockPos mutablePos
	) {
		if (inWaterChannel) {
			int effectiveBotY = colWaterBotY;
			if (groundY < effectiveBotY && groundY >= nextSegWaterY - 2) {
				effectiveBotY = Math.max(nextSegWaterY, groundY);
			}
			if (lakeSurfaceFloor > Integer.MIN_VALUE && effectiveBotY < lakeSurfaceFloor) {
				effectiveBotY = lakeSurfaceFloor;
			}

			for (int y = colWaterTopY + 1; y <= topWS; y++) {
				BlockState cur = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
				if (!cur.isAir() && !cur.is(Blocks.WATER)) {
					mutablePos.set(wx, y, wz);
					chunk.setBlockState(mutablePos, AIR_STATE, false);
				}
			}

			for (int y = colWaterTopY; y >= effectiveBotY; y--) {
				if (y <= minY + 1) {
					break;
				}
				mutablePos.set(wx, y, wz);
				chunk.setBlockState(mutablePos, WATER_STATE, false);
			}

			int splashY = effectiveBotY - 1;
			if (splashY > minY && lakeSurfaceFloor == Integer.MIN_VALUE) {
				BlockState below = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, splashY, lz);
				if (!ChunkColumnUtil.isSolidOutflowTerrain(below) && !below.is(Blocks.WATER)) {
					mutablePos.set(wx, splashY, wz);
					chunk.setBlockState(mutablePos, bedState, false);
				}
			}
			ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, effectiveBotY, bz,
					isCold ? frozenRiverBiome : riverBiome);
			return true;
		} else if (groundY >= colWaterBotY - 1 && groundY <= colWaterTopY + 5) {
			float flankNoise = WorldgenMath.valueNoise2D(wx * 0.22, wz * 0.22, 0xC6A4A7935BD1E995L);
			BlockState flank = (isBadlands || isDesert)
					? rockState
					: (flankNoise < 0.34f ? MOSSY_COBBLESTONE_STATE : (flankNoise < 0.64f ? COBBLESTONE_STATE : rockState));
			mutablePos.set(wx, groundY, wz);
			chunk.setBlockState(mutablePos, flank, false);
			return true;
		}
		return false;
	}

	static void writeChannelColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			long[] writtenBiomeQuarts,
			int wx, int lx, int bx,
			int wz, int lz, int bz,
			int topWS,
			int groundY,
			int colWaterTopY,
			int bedDepth,
			boolean hasExistingWaterAtLevel,
			boolean insideSourceLake,
			boolean isDesert,
			boolean isCold,
			BlockState rockState,
			BlockState bedState,
			Holder<Biome> riverBiome,
			Holder<Biome> frozenRiverBiome,
			BlockPos.MutableBlockPos mutablePos,
			RandomSource random
	) {
		int waterLevel = colWaterTopY;
		if (!hasExistingWaterAtLevel && groundY < waterLevel - 2) {
			waterLevel = Math.max(OutflowRiverPathfinder.OCEAN_WATER_Y, groundY);
		}
		int bedY = Math.max(minY + 2, waterLevel - bedDepth);

		ChunkColumnUtil.clearAirAbove(chunk, sections, minSectionY, wx, lx, wz, lz, waterLevel, topWS, mutablePos);

		boolean preserveSourceLakeDepth = insideSourceLake
				&& hasExistingWaterAtLevel
				&& groundY < bedY;
		if (!preserveSourceLakeDepth) {
			for (int y = waterLevel; y > bedY; y--) {
				mutablePos.set(wx, y, wz);
				chunk.setBlockState(mutablePos, WATER_STATE, false);
			}

			mutablePos.set(wx, bedY, wz);
			chunk.setBlockState(mutablePos, bedState, false);
			if (bedY - 1 > minY) {
				BlockState sub = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, bedY - 1, lz);
				if (!ChunkColumnUtil.isSolidOutflowTerrain(sub)) {
					mutablePos.set(wx, bedY - 1, wz);
					chunk.setBlockState(mutablePos, rockState, false);
				}
			}
		}

		if (bedDepth >= 2 && waterLevel < 105 && !isDesert && random.nextInt(14) == 0) {
			mutablePos.set(wx, bedY + 1, wz);
			if (ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, bedY + 1, lz).is(Blocks.WATER)) {
				chunk.setBlockState(mutablePos, SEAGRASS_STATE, false);
			}
		}
		ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, bedY, bz,
				isCold ? frozenRiverBiome : riverBiome);
	}

	static boolean writeBankColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int maxWorldY,
			int minSectionY,
			long[] writtenBiomeQuarts,
			int wx, int lx, int bx,
			int wz, int lz, int bz,
			int topWS,
			int groundY,
			int waterLevel,
			double bankFraction,
			boolean hasExistingWaterAtLevel,
			BlockState origTop,
			BlockState origSub,
			BlockState rockState,
			boolean hadSnow,
			boolean isBadlands,
			boolean isSwampOrJungle,
			boolean isDesert,
			boolean isCold,
			boolean isColdAlpine,
			boolean allowSand,
			Holder<Biome> riverBiome,
			Holder<Biome> frozenRiverBiome,
			BlockPos.MutableBlockPos mutablePos
	) {
		boolean placed = false;
		float contourWobble = (WorldgenMath.valueNoise2D(wx * 0.14, wz * 0.14, 0x9E3779B97F4A7C15L) - 0.5f) * 0.10f;
		float s = WorldgenMath.clamp((float) bankFraction + contourWobble, 0.0f, 1.0f);
		float smooth = WorldgenMath.smootherstep01(s);
		if (groundY > waterLevel + 14) {
			float fade = WorldgenMath.smootherstep(14.0f, 24.0f, (float) (groundY - waterLevel));
			smooth = smooth + (1.0f - smooth) * (fade * 0.72f);
		}

		if (groundY > waterLevel) {
			int desiredY = waterLevel + Math.round(smooth * (groundY - waterLevel));
			if (desiredY < groundY) {
				for (int y = topWS; y > desiredY; y--) {
					BlockState cur = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, y, lz);
					if (!cur.isAir() && !cur.is(Blocks.WATER)) {
						mutablePos.set(wx, y, wz);
						chunk.setBlockState(mutablePos, AIR_STATE, false);
					}
				}
				int cutAmount = groundY - desiredY;
				BlockState bankTop;
				if (s < 0.22f && desiredY <= waterLevel + 1) {
					bankTop = RiverbedMaterialPalette.pickBankEdgeState(
							wx, wz, origTop, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, allowSand
					);
				} else if (cutAmount >= 9 && s < 0.25f
						&& WorldgenMath.valueNoise2D(wx * 0.12, wz * 0.12, 0x94D049BB133111EBL) > 0.45f) {
					bankTop = rockState;
				} else {
					bankTop = origTop;
				}
				mutablePos.set(wx, desiredY, wz);
				chunk.setBlockState(mutablePos, bankTop, false);
				if (desiredY - 1 > minY && bankTop != rockState) {
					mutablePos.set(wx, desiredY - 1, wz);
					chunk.setBlockState(mutablePos, origSub, false);
				}
				if (hadSnow && s >= 0.28f && bankTop != rockState && desiredY + 1 <= maxWorldY) {
					mutablePos.set(wx, desiredY + 1, wz);
					chunk.setBlockState(mutablePos, SNOW_LAYER_STATE, false);
				}
				placed = true;
			} else if (s < 0.20f && groundY <= waterLevel + 1) {
				mutablePos.set(wx, groundY, wz);
				chunk.setBlockState(mutablePos, RiverbedMaterialPalette.pickBankEdgeState(
						wx, wz, origTop, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, allowSand
				), false);
				placed = true;
			}
		} else if (groundY < waterLevel && groundY >= waterLevel - 2 && s < 0.26f && !hasExistingWaterAtLevel) {
			float rimFade = WorldgenMath.smootherstep01(s / 0.26f);
			int rimY = Math.round(waterLevel - (waterLevel - groundY) * rimFade);
			if (rimY > groundY) {
				BlockState rimTop = RiverbedMaterialPalette.pickBankEdgeState(
						wx, wz, origTop, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, allowSand
				);
				for (int y = groundY + 1; y < rimY; y++) {
					mutablePos.set(wx, y, wz);
					chunk.setBlockState(mutablePos, origSub, false);
				}
				mutablePos.set(wx, rimY, wz);
				chunk.setBlockState(mutablePos, rimTop, false);
				placed = true;
			}
		}
		if (s < 0.35f) {
			ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, waterLevel, bz,
					isCold ? frozenRiverBiome : riverBiome);
		}
		return placed;
	}
}
