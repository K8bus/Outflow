package com.k8bus.outflow.worldgen.river.regional;

import com.k8bus.outflow.worldgen.river.geometry.RiverbedMaterialPalette;
import com.k8bus.outflow.worldgen.util.ChunkColumnUtil;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Zapisuje skompozytowane kolumny rzek regionalnych w chunku:
 * kanały nad-/podlodowcowe SIA, aktywne koryto rzeczne (z kotłem eworsyjnym w zlewiskach i 2-blokowym uszczelnieniem),
 * wyeksponowane łachy odkładcze Exnera oraz dyfuzyjne skarpy brzegowe.
 */
final class RegionalRiverColumnWriter {
	private static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	private static final BlockState SAND_STATE = Blocks.SAND.defaultBlockState();
	private static final BlockState GRAVEL_STATE = Blocks.GRAVEL.defaultBlockState();
	private static final BlockState COARSE_DIRT_STATE = Blocks.COARSE_DIRT.defaultBlockState();
	private static final BlockState MUD_STATE = Blocks.MUD.defaultBlockState();
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	private static final BlockState SANDSTONE_STATE = Blocks.SANDSTONE.defaultBlockState();
	private static final BlockState BLUE_ICE_STATE = Blocks.BLUE_ICE.defaultBlockState();
	private static final BlockState SNOW_LAYER_STATE = Blocks.SNOW.defaultBlockState();

	private RegionalRiverColumnWriter() {
	}

	static void writeGlacierChannelColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int maxY,
			int minSectionY,
			long[] writtenBiomeQuarts,
			int wx, int lx, int bx,
			int wz, int lz, int bz,
			int topWS,
			int glacierIceTopY,
			int glacierBedY,
			int glacWaterY,
			int glacDepthInt,
			float glacRadFrac,
			Holder<Biome> frozenRiverBiome,
			BlockPos.MutableBlockPos mutablePos
	) {
		if (glacWaterY >= glacierIceTopY - 3) {
			int surfWaterY = Math.max(minY + 3, Math.min(maxY - 2, Math.min(glacierIceTopY - 1, Math.max(glacierBedY + 1, glacWaterY))));
			if (surfWaterY <= glacierBedY) {
				return;
			}
			int surfBedY = Math.max(minY + 2, Math.max(glacierBedY, surfWaterY - Math.min(2, glacDepthInt)));
			ChunkColumnUtil.clearAirAbove(chunk, sections, minSectionY, wx, lx, wz, lz, surfWaterY,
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
			ChunkColumnUtil.clearAirAbove(chunk, sections, minSectionY, wx, lx, wz, lz, tunnelWaterY, ceilY, mutablePos);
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
				BlockState under = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, tunnelBedY - 1, lz);
				if (!ChunkColumnUtil.isSolidRiverTerrain(under)) {
					mutablePos.set(wx, tunnelBedY - 1, wz);
					chunk.setBlockState(mutablePos, tunnelBedY <= glacierBedY + 1 ? STONE_STATE : BLUE_ICE_STATE, 2);
				}
			}
		}
		ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx,
				Math.max(minY + 2, glacWaterY - glacDepthInt), bz, frozenRiverBiome);
	}

	static void writeActiveChannelColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			long[] writtenBiomeQuarts,
			int wx, int lx, int bx,
			int wz, int lz, int bz,
			int topWS,
			int chanHits,
			int chanWaterY,
			int chanBedY,
			float chanShieldsD,
			float chanMinRadial,
			boolean chanAllOxbow,
			boolean chanAllowSand,
			int chanLakeFloorClamp,
			BlockState origTop,
			boolean isCold,
			boolean isBadlands,
			boolean isSwampOrJungle,
			boolean isDesert,
			Holder<Biome> riverBiome,
			Holder<Biome> frozenRiverBiome,
			BlockPos.MutableBlockPos mutablePos
	) {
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
		BlockState rockState = RiverbedMaterialPalette.pickCliffRockState(wx, wz, chanWaterY, isBadlands, isDesert, origTop);
		BlockState bedState = RiverbedMaterialPalette.pickShieldsRiverbedState(
				wx, wz, chanShieldsD, chanAllOxbow,
				isBadlands, isSwampOrJungle, isDesert, isColdAlpine,
				chanMinRadial > 0.72f, chanAllowSand, rockState
		);
		ChunkColumnUtil.clearAirAbove(chunk, sections, minSectionY, wx, lx, wz, lz, chanWaterY, topWS, mutablePos);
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
			BlockState under = ChunkColumnUtil.getBlockFast(sections, minSectionY, lx, subY, lz);
			if (!ChunkColumnUtil.isSolidRiverTerrain(under)) {
				mutablePos.set(wx, subY, wz);
				chunk.setBlockState(mutablePos, rockState, 2);
			} else {
				break;
			}
		}
		ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, chanBedY, bz,
				isCold ? frozenRiverBiome : riverBiome);
	}

	static void writePointBarColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int minSectionY,
			long[] writtenBiomeQuarts,
			int wx, int lx, int bx,
			int wz, int lz, int bz,
			int topWS,
			int groundY,
			int pbTopY,
			int oceanWaterY,
			boolean isCold,
			boolean isSwampOrJungle,
			boolean isDesert,
			Holder<Biome> riverBiome,
			Holder<Biome> frozenRiverBiome,
			BlockPos.MutableBlockPos mutablePos
	) {
		int clampedTopY = Math.min(groundY, pbTopY);
		if (clampedTopY <= minY + 1) {
			return;
		}
		ChunkColumnUtil.clearAirAbove(chunk, sections, minSectionY, wx, lx, wz, lz, clampedTopY, topWS, mutablePos);
		float sed = WorldgenMath.valueNoise2D(wx * 0.12, wz * 0.12, 0x13198A2E03707344L);
		BlockState barMat = isSwampOrJungle
				? (sed < 0.55f ? MUD_STATE : COARSE_DIRT_STATE)
				: ((isDesert || clampedTopY <= oceanWaterY + 2)
						? (sed < 0.72f ? SAND_STATE : GRAVEL_STATE)
						: (sed < 0.58f ? GRAVEL_STATE : COARSE_DIRT_STATE));
		mutablePos.set(wx, clampedTopY, wz);
		chunk.setBlockState(mutablePos, barMat, 2);
		if (clampedTopY - 1 > minY) {
			mutablePos.set(wx, clampedTopY - 1, wz);
			chunk.setBlockState(mutablePos, isDesert ? SANDSTONE_STATE : GRAVEL_STATE, 2);
		}
		ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, clampedTopY - 1, bz,
				isCold ? frozenRiverBiome : riverBiome);
	}

	static boolean writeBankColumn(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minY,
			int maxY,
			int minSectionY,
			long[] writtenBiomeQuarts,
			int wx, int lx, int bx,
			int wz, int lz, int bz,
			int topWS,
			int groundY,
			int bankMinTargetY,
			int bankWaterYRef,
			float bankMinS,
			float bankMinInnerSign,
			boolean bankAllowSand,
			boolean bankWantsWetEdge,
			boolean bankSetBiome,
			BlockState origTop,
			BlockState origSub,
			boolean hadSnow,
			boolean isCold,
			boolean isBadlands,
			boolean isSwampOrJungle,
			boolean isDesert,
			Holder<Biome> riverBiome,
			Holder<Biome> frozenRiverBiome,
			BlockPos.MutableBlockPos mutablePos
	) {
		boolean placed = false;
		boolean isColdAlpine = isCold && bankWaterYRef >= 92;
		if (bankMinTargetY < groundY) {
			ChunkColumnUtil.clearAirAbove(chunk, sections, minSectionY, wx, lx, wz, lz, bankMinTargetY, topWS, mutablePos);
			int cutAmount = groundY - bankMinTargetY;
			BlockState rockState = RiverbedMaterialPalette.pickCliffRockState(wx, wz, bankWaterYRef, isBadlands, isDesert, origTop);
			float wallExposure = WorldgenMath.valueNoise2D(wx * 0.11, wz * 0.11, 0x94D049BB133111EBL);
			BlockState bankTop;
			if (bankMinS < 0.14f && bankMinTargetY <= bankWaterYRef + 1) {
				bankTop = RiverbedMaterialPalette.pickBankEdgeState(
						wx, wz, origTop, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, bankAllowSand
				);
			} else if ((isBadlands || isDesert) && cutAmount >= 3) {
				bankTop = rockState;
			} else if (cutAmount >= 10 && bankMinTargetY <= bankWaterYRef + 3 && bankMinS < 0.25f) {
				// Stożek piargowy u podnóża głębokich ścian kanionu/przełomu
				bankTop = wallExposure < 0.58f ? GRAVEL_STATE : rockState;
			} else if (cutAmount >= 10 && (bankMinS < 0.70f || wallExposure > 0.55f)) {
				bankTop = rockState;
			} else if (cutAmount >= 5 && bankMinS < 0.52f && (bankMinInnerSign < -0.18f || wallExposure > 0.45f)) {
				bankTop = rockState;
			} else {
				bankTop = origTop;
			}
			mutablePos.set(wx, bankMinTargetY, wz);
			chunk.setBlockState(mutablePos, bankTop, 2);
			if (bankTop != rockState && bankTop != GRAVEL_STATE) {
				for (int sub = 1; sub <= 2; sub++) {
					int subY = bankMinTargetY - sub;
					if (subY <= minY) break;
					mutablePos.set(wx, subY, wz);
					chunk.setBlockState(mutablePos, origSub, 2);
				}
			}
			if (hadSnow && bankMinS >= 0.28f && bankTop != rockState && bankTop != GRAVEL_STATE && bankMinTargetY + 1 < maxY) {
				mutablePos.set(wx, bankMinTargetY + 1, wz);
				chunk.setBlockState(mutablePos, SNOW_LAYER_STATE, 2);
			}
			placed = true;
		} else if (bankWantsWetEdge && groundY >= bankWaterYRef) {
			mutablePos.set(wx, groundY, wz);
			chunk.setBlockState(mutablePos, RiverbedMaterialPalette.pickBankEdgeState(
					wx, wz, origTop, isBadlands, isSwampOrJungle, isDesert, isColdAlpine, bankAllowSand
			), 2);
			placed = true;
		}
		if (bankSetBiome) {
			ChunkColumnUtil.setBiomeColumnUpwardsFast(sections, minSectionY, writtenBiomeQuarts, bx, bankWaterYRef, bz,
					isCold ? frozenRiverBiome : riverBiome);
		}
		return placed;
	}
}
