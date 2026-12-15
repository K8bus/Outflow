package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import java.util.function.Predicate;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Paleta stanów bloków i predykatów materiałowych używanych przy budowie,
 * teksturowaniu oraz post-processingu lodowców SIA, moren i wód proglacjalnych.
 */
final class SiaBlockPalette {
	static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	static final BlockState ICE_STATE = Blocks.ICE.defaultBlockState();
	static final BlockState PACKED_ICE_STATE = Blocks.PACKED_ICE.defaultBlockState();
	static final BlockState BLUE_ICE_STATE = Blocks.BLUE_ICE.defaultBlockState();
	static final BlockState SNOW_BLOCK_STATE = Blocks.SNOW_BLOCK.defaultBlockState();
	static final BlockState POWDER_SNOW_STATE = Blocks.POWDER_SNOW.defaultBlockState();
	/** Tablica stanów cienkich warstw śniegu (0 = powietrze, 1..7 = warstwy do podblokowego wygładzania powierzchni). */
	static final BlockState[] SNOW_LAYERS = {
			Blocks.AIR.defaultBlockState(),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 1),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 3),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 4),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 5),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 6),
			Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 7)
	};
	static final BlockState GRAVEL_STATE = Blocks.GRAVEL.defaultBlockState();
	static final BlockState TUFF_STATE = Blocks.TUFF.defaultBlockState();
	static final BlockState COBBLESTONE_STATE = Blocks.COBBLESTONE.defaultBlockState();
	static final BlockState ANDESITE_STATE = Blocks.ANDESITE.defaultBlockState();
	static final BlockState COARSE_DIRT_STATE = Blocks.COARSE_DIRT.defaultBlockState();
	static final BlockState CLAY_STATE = Blocks.CLAY.defaultBlockState();
	static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();

	static final Predicate<BlockState> IS_SNOW_OR_SNOW_BLOCK = state -> state.is(Blocks.SNOW)
			|| state.is(Blocks.SNOW_BLOCK)
			|| state.is(Blocks.POWDER_SNOW);
	static final Predicate<BlockState> IS_LOG_OR_LEAVES = state -> state.is(BlockTags.LOGS)
			|| state.is(BlockTags.LEAVES);

	/** Macierz Bayera 4×4 do uporządkowanego ditheringu warstw śniegu (bez szachownicy na łagodnych stokach). */
	private static final float[] SNOW_BAYER_4X4 = {
			0.0f / 16.0f, 8.0f / 16.0f, 2.0f / 16.0f, 10.0f / 16.0f,
			12.0f / 16.0f, 4.0f / 16.0f, 14.0f / 16.0f, 6.0f / 16.0f,
			3.0f / 16.0f, 11.0f / 16.0f, 1.0f / 16.0f, 9.0f / 16.0f,
			15.0f / 16.0f, 7.0f / 16.0f, 13.0f / 16.0f, 5.0f / 16.0f
	};

	private SiaBlockPalette() {
	}

	/**
	 * Wyznacza deterministyczne przesunięcie ditheringu w jednostkach 1/8 bloku (warstw śniegu),
	 * łączące macierz Bayera 4×4, ziarno hashowe oraz drobną falę wiatrową na płaskich powierzchniach.
	 */
	static float computeSnowDitherEighths(int wx, int wz, long worldSeed, float flatWeight) {
		float bayer = SNOW_BAYER_4X4[((wz & 3) << 2) | (wx & 3)] - 0.46875f;
		long h = WorldgenMath.mix64(worldSeed ^ (wx * 73856093L) ^ (wz * 19349663L));
		float grain = (((h >>> 40) & 0xFFFFL) / 65535.0f) - 0.5f;
		float ordered = bayer * 0.55f + grain * 0.45f;
		if (flatWeight <= 0.001f) {
			return ordered;
		}
		float windMicro = (float) (WorldgenMath.fastSin(wx * 0.65 + wz * 0.48 + ((worldSeed >>> 12) & 255)) * 0.5
				+ WorldgenMath.fastCos(wx * 0.38 - wz * 0.72 + ((worldSeed >>> 20) & 255)) * 0.5);
		return ordered + windMicro * (0.48f * flatWeight);
	}

	/**
	 * Dobiera konkretny blok lodu lub śniegu dla wokselu {@code (wx, y, wz)} w obrębie lodowca,
	 * uwzględniając podwodny kil, szczeliny, pionowy klif cielenia, czapę firnową oraz pasma ogiwów i strat.
	 */
	static BlockState selectGlacierBlock(
			int wx,
			int y,
			int wz,
			int refBase,
			int waterLevel,
			int bottomY,
			int groundY,
			int topY,
			int wallSpan,
			SiaColumnSample sample,
			long seed
	) {
		long bh = WorldgenMath.mix64(seed ^ (wx * 73856093L) ^ (wz * 19349663L) ^ (y * 83492791L));

		float relY = (float) (y - refBase) / Math.max(1.0f, wallSpan);
		double strata = WorldgenMath.fastSin(y * 0.22 + sample.flowPhase * 0.10 + WorldgenMath.fastSin(wx * 0.055 - wz * 0.05) * 1.25);

		if (waterLevel != Integer.MIN_VALUE && y < waterLevel) {
			if (y == bottomY && bottomY > groundY + 1 && (bh & 3L) == 0L) {
				return ICE_STATE;
			}
			return strata < -0.58 ? PACKED_ICE_STATE : BLUE_ICE_STATE;
		}

		int cliffContactY = waterLevel != Integer.MIN_VALUE ? waterLevel : sample.cliffRefBaseY;
		boolean inThrustWall = sample.isThrustCliff && (sample.cliffRefBaseY == Integer.MIN_VALUE || y >= sample.cliffRefBaseY);
		if (!inThrustWall && sample.isCrevasse && y >= topY - 8) {
			if (strata < -0.52) {
				return ICE_STATE;
			}
			return strata > -0.35 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
		}

		boolean inCarvedUndercutWall = cliffContactY != Integer.MIN_VALUE
				&& sample.cliffWallFade > 0.05f
				&& sample.cliffFrontSigned >= 0.0f
				&& sample.cliffUndercutDepth > 1.0f
				&& y >= cliffContactY
				&& y <= cliffContactY + sample.cliffUndercutArchH + 1.0f;
		if (sample.isSheerCliff || inThrustWall || sample.isCliffBench || inCarvedUndercutWall) {
			int wallBase = (sample.isThrustCliff && !sample.isSheerCliff && sample.cliffRefBaseY != Integer.MIN_VALUE)
					? Math.max(refBase, sample.cliffRefBaseY)
					: refBase;
			float wallRelY = (sample.isThrustCliff && !sample.isSheerCliff && sample.cliffRefBaseY != Integer.MIN_VALUE)
					? (float) (y - wallBase) / Math.max(1.0f, topY - wallBase)
					: relY;
			double wallWave = WorldgenMath.fastSin(wx * 0.075 - wz * 0.065 + ((seed >>> 13) & 255)) * 0.08
					+ WorldgenMath.fastCos(wx * 0.14 + wz * 0.11 + ((seed >>> 21) & 255)) * 0.04;
			double diagStrata = WorldgenMath.fastSin(y * 0.28 + (wx * 0.095 - wz * 0.085) + WorldgenMath.fastSin(wx * 0.045 + wz * 0.05) * 1.45);
			if (y <= wallBase + 2) {
				return (y == wallBase && diagStrata < -0.28) ? PACKED_ICE_STATE : BLUE_ICE_STATE;
			}
			double vertCrackAbs = Math.abs(WorldgenMath.fastSin((wx * 0.145 - wz * 0.132) + sample.cliffWarp * 0.45 + y * 0.035));
			boolean inVertFissure = vertCrackAbs < 0.24 && y > wallBase + 1 && y < topY;

			if (sample.isCliffOverhang) {
				if (y <= bottomY + 1 || strata > 0.68 || diagStrata > 0.76) {
					return (y == bottomY && (bh & 3L) == 0L) ? ICE_STATE : BLUE_ICE_STATE;
				}
				return PACKED_ICE_STATE;
			}
			if (sample.isCliffBench && y >= topY - 1) {
				return (diagStrata > 0.10 || strata > 0.25) ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			}
			if (inCarvedUndercutWall && y <= cliffContactY + sample.cliffUndercutArchH) {
				if (y <= cliffContactY + 1) {
					return BLUE_ICE_STATE;
				}
				if (diagStrata < -0.52) {
					return ICE_STATE;
				}
				return (strata < -0.62) ? PACKED_ICE_STATE : BLUE_ICE_STATE;
			}
			// Świeże pionowe pęknięcia i szczeliny w ścianie: rdzeń BLUE_ICE + spójne obrzeża z półprzezroczystego ICE
			if (inVertFissure) {
				return vertCrackAbs < 0.14 ? BLUE_ICE_STATE : ICE_STATE;
			}
			if (sample.isFluteRecess) {
				if (wallRelY < 0.78f + (float) wallWave) {
					return diagStrata < -0.45 ? ICE_STATE : BLUE_ICE_STATE;
				}
				return PACKED_ICE_STATE;
			}
			// Wystające żebra seraków (cliffRibFactor > 0): czyste PACKED_ICE poprzecinane ukośnymi pasmami BLUE_ICE i soczewkami ICE
			float ribBias = sample.cliffRibFactor * 0.12f;
			if (wallRelY < 0.26f + (float) wallWave || strata > (0.56 - ribBias) || diagStrata > (0.48 - ribBias * 0.5)) {
				return BLUE_ICE_STATE;
			}
			if (diagStrata < -0.58 && wallRelY > 0.28f && wallRelY < 0.86f) {
				return ICE_STATE;
			}
			return PACKED_ICE_STATE;
		}

		if (!sample.hasSnowLayer && y >= topY - 1) {
			double veinWarpX = (WorldgenMath.fbm2D(wx * 0.022, wz * 0.022, seed ^ 0x39A1C5E7L, 2) - 0.5) * 10.0;
			double veinWarpZ = (WorldgenMath.fbm2D(wx * 0.022, wz * 0.022, seed ^ 0x7E42B819L, 2) - 0.5) * 10.0;
			double veinNoise = (WorldgenMath.fbm2D((wx + veinWarpX) * 0.065, (wz + veinWarpZ) * 0.065, seed ^ 0x51A8B7C3L, 3) - 0.5) * 0.95;
			double glazeNoise = WorldgenMath.fbm2D((wx - veinWarpZ) * 0.09, (wz + veinWarpX) * 0.09, seed ^ 0x19C4D6E2L, 2);
			float blueProb = (float) WorldgenMath.smoothstep(0.08, -0.58, sample.ogiveWave * 0.65 + veinNoise)
					+ sample.strainValue * 0.18f;
			float dither = (bh & 255L) / 255.0f;
			if (blueProb > dither * 0.78f + 0.14f) {
				return BLUE_ICE_STATE;
			}
			if (y == topY && glazeNoise > 0.72 && (bh & 3L) != 0L) {
				return ICE_STATE;
			}
			return PACKED_ICE_STATE;
		}
		if ((waterLevel != Integer.MIN_VALUE && y <= waterLevel) || relY < 0.38f || strata > 0.45) {
			return BLUE_ICE_STATE;
		}
		return PACKED_ICE_STATE;
	}

	/** Dobiera blok skalny/osadowy dla wału moreny na podstawie deterministycznego hasha pozycji. */
	static BlockState selectMoraineRock(long hash, boolean isTop) {
		int r = (int) (hash & 7L);
		return switch (r) {
			case 0, 1 -> GRAVEL_STATE;
			case 2, 3 -> COBBLESTONE_STATE;
			case 4 -> ANDESITE_STATE;
			case 5 -> TUFF_STATE;
			case 6 -> isTop ? COARSE_DIRT_STATE : STONE_STATE;
			default -> STONE_STATE;
		};
	}

	/** Zwraca {@code true}, jeśli stan bloku należy do lodu lub śniegu budującego ciało lodowca. */
	static boolean isGlacierSnowOrIce(BlockState state) {
		return state.is(Blocks.SNOW_BLOCK)
				|| state.is(Blocks.PACKED_ICE)
				|| state.is(Blocks.BLUE_ICE)
				|| state.is(Blocks.ICE)
				|| state.is(Blocks.POWDER_SNOW);
	}

	/** Zwraca {@code true}, jeśli stan bloku należy wyłącznie do warstwy lodu (rdzenia lodowca), bez bloków śniegu. */
	static boolean isPureIce(BlockState state) {
		return state.is(Blocks.PACKED_ICE)
				|| state.is(Blocks.BLUE_ICE)
				|| state.is(Blocks.ICE);
	}

	/**
	 * Zwraca {@code true}, jeśli blok jest naturalną glebą lub darnią — w Minecraft 26.3 tag {@code #minecraft:dirt}
	 * obejmuje wyłącznie {@code dirt / coarse_dirt / rooted_dirt} i nie zawiera {@code grass_block}, {@code podzol},
	 * {@code mycelium}, {@code moss_block}, {@code pale_moss_block} ani {@code mud}.
	 */
	static boolean isSoilOrGrass(BlockState state) {
		return state.is(BlockTags.DIRT)
				|| state.is(Blocks.GRASS_BLOCK)
				|| state.is(Blocks.PODZOL)
				|| state.is(Blocks.MYCELIUM)
				|| state.is(Blocks.MOSS_BLOCK)
				|| state.is(Blocks.PALE_MOSS_BLOCK)
				|| state.is(Blocks.MUD);
	}

	/**
	 * Zwraca {@code true}, jeśli blok stanowi naturalne podłoże terenowe (śnieg, skała, ziemia, żwir, glina)
	 * nadające się do wygładzania warstw śniegu na stokach górskich bez naruszania bloków budowli.
	 */
	static boolean isNaturalSnowSlopeBase(BlockState state) {
		return state.is(Blocks.SNOW_BLOCK)
				|| state.is(Blocks.POWDER_SNOW)
				|| state.is(BlockTags.BASE_STONE_OVERWORLD)
				|| state.is(Blocks.CALCITE)
				|| state.is(Blocks.DRIPSTONE_BLOCK)
				|| isSoilOrGrass(state)
				|| state.is(BlockTags.TERRACOTTA)
				|| state.is(Blocks.GRAVEL)
				|| state.is(Blocks.SAND)
				|| state.is(Blocks.RED_SAND)
				|| state.is(Blocks.SANDSTONE)
				|| state.is(Blocks.RED_SANDSTONE)
				|| state.is(Blocks.CLAY)
				|| state.is(Blocks.PACKED_MUD);
	}
}
