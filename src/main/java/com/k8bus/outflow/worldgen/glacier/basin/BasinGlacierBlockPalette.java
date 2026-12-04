package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.worldgen.util.WorldgenMath;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Palety stanów bloków dla lodowców dolinnych, den jezior proglacjalnych, gór lodowych / growlerów
 * oraz równinnych spiętrzeń brzegowych (torosów).
 */
final class BasinGlacierBlockPalette {
	static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	static final BlockState WATER_STATE = Blocks.WATER.defaultBlockState();
	static final BlockState ICE_STATE = Blocks.ICE.defaultBlockState();
	static final BlockState PACKED_ICE_STATE = Blocks.PACKED_ICE.defaultBlockState();
	static final BlockState BLUE_ICE_STATE = Blocks.BLUE_ICE.defaultBlockState();
	static final BlockState SNOW_BLOCK_STATE = Blocks.SNOW_BLOCK.defaultBlockState();

	/** Tablica stanów warstw śniegu (indeks 0 = powietrze, indeksy 1..7 = 1..7 warstw śniegu do wygładzania dachu lodowca). */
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

	private static final BlockState GRAVEL_STATE = Blocks.GRAVEL.defaultBlockState();
	private static final BlockState CLAY_STATE = Blocks.CLAY.defaultBlockState();
	private static final BlockState ANDESITE_STATE = Blocks.ANDESITE.defaultBlockState();
	private static final BlockState TUFF_STATE = Blocks.TUFF.defaultBlockState();
	private static final BlockState BASALT_STATE = Blocks.BASALT.defaultBlockState();
	private static final BlockState BLACKSTONE_STATE = Blocks.BLACKSTONE.defaultBlockState();
	private static final BlockState COBBLESTONE_STATE = Blocks.COBBLESTONE.defaultBlockState();
	private static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	private static final BlockState DEEPSLATE_STATE = Blocks.DEEPSLATE.defaultBlockState();

	private BasinGlacierBlockPalette() {
	}

	/**
	 * Dobiera konkretny blok dla woksela lodowca {@code GLACIAL_WALL}:
	 * żwir/tuf/bruk na smugach moreny, niebieski lód w szczelinach, wgłębieniach klifu i głębokim rdzeniu,
	 * a zbity lód i bloki śniegu na wystających filarach i grzbietach powierzchni.
	 */
	static BlockState selectPeritoGlacierBlock(
			int wx,
			int y,
			int wz,
			int bottomY,
			int waterLevel,
			int topY,
			int wallSpan,
			BasinGlacierColumnSample sample,
			long lakeSeed
	) {
		// Ciemne smugi gruzu moreny bocznej i środkowej na wierzchu lodowca
		if (sample.isMoraineStreak && y >= topY - 1) {
			long h = WorldgenMath.mix64(lakeSeed ^ (wx * 73856093L) ^ (wz * 19349663L) ^ y);
			int pick = (int) (h & 3L);
			return switch (pick) {
				case 0 -> GRAVEL_STATE;
				case 1 -> TUFF_STATE;
				case 2 -> COBBLESTONE_STATE;
				default -> PACKED_ICE_STATE;
			};
		}

		int refBase = Math.max(waterLevel, bottomY);
		float relY = (float) (y - refBase) / Math.max(1.0f, wallSpan);
		double strata = Math.sin(y * 0.26 + sample.flowProj * 0.14 + Math.sin(wx * 0.08 - wz * 0.07) * 1.6);

		// Głębokie szczeliny lodowcowe i wklęsłe pionowe żłobienia klifu świecą niebieskim lodem (BLUE_ICE)
		if (sample.isCrevasse && y >= topY - 6) {
			return strata > -0.45 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
		}
		if (sample.isSheerFace) {
			if (y <= refBase + 2) {
				return BLUE_ICE_STATE;
			}
			if (sample.isFluteRecess) {
				// Wklęsłe pionowe żłobienia są z niebieskiego lodu aż do ~80% wysokości klifu!
				return relY < 0.80f ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			}
			// Wystające pionowe filary seraków to jasny zbity lód + czapa śniegu z żyłami niebieskiego lodu!
			if (y >= topY - 1 && relY > 0.72f) {
				return SNOW_BLOCK_STATE;
			}
			if (relY < 0.26f || strata > 0.70) {
				return BLUE_ICE_STATE;
			}
			return PACKED_ICE_STATE;
		}

		// Wnętrze i powierzchnia lodowca za klifem:
		// jasny śnieg na górnych 1-2 blokach, zbity lód pod spodem, niebieski lód w głębokim rdzeniu i żyłach
		if (y >= topY - 1) {
			if (y == topY && sample.snowCapLayers > 0) {
				return SNOW_BLOCK_STATE;
			}
			return strata < -0.52 ? PACKED_ICE_STATE : SNOW_BLOCK_STATE;
		}
		if (y <= waterLevel || relY < 0.30f || strata > 0.62) {
			return BLUE_ICE_STATE;
		}
		return PACKED_ICE_STATE;
	}

	/**
	 * Organiczny, wielooktawowy selektor bloków dna jeziora proglacjalnego zależny od głębokości wody:
	 * płytko – żwir i andezyt, średnio – glina/muł lodowcowy i andezyt, głęboko – tuf oraz kamień/łupek
	 * (bez efektu szachownicy, spójne z naturalnymi jeziorami {@code AlpineTarnFeature}).
	 */
	static BlockState selectProglacialLagoonBed(int wx, int wz, int floorY, int waterDepth, long lakeSeed) {
		double phaseA = ((lakeSeed >>> 8) & 0xFFL) * 0.025;
		double phaseB = ((lakeSeed >>> 24) & 0xFFL) * 0.025;
		double warpX = wx + Math.sin(wz * 0.055 + phaseA) * 3.8;
		double warpZ = wz + Math.cos(wx * 0.055 + phaseB) * 3.8;
		double n = 0.50 * Math.sin(warpX * 0.085 + warpZ * 0.042 + phaseA)
				+ 0.35 * Math.cos(warpZ * 0.092 - warpX * 0.051 + phaseB)
				+ 0.15 * Math.sin((warpX - warpZ) * 0.16);
		double nNorm = 0.5 + 0.5 * Math.max(-1.0, Math.min(1.0, n));
		// Minimalny mikro-dither na granicach łat, żeby przejścia były miękkie
		long h = WorldgenMath.mix64(lakeSeed ^ (wx * 73856093L) ^ (wz * 19349663L));
		double dither = (((h & 0xFFL) / 255.0) - 0.5) * 0.08;
		double v = nNorm + dither;

		BlockState deepRock = floorY < 0 ? DEEPSLATE_STATE : STONE_STATE;
		if (waterDepth <= 2) {
			return v < 0.62 ? GRAVEL_STATE : (v < 0.86 ? ANDESITE_STATE : TUFF_STATE);
		} else if (waterDepth <= 7) {
			return v < 0.42 ? GRAVEL_STATE : (v < 0.72 ? CLAY_STATE : ANDESITE_STATE);
		} else if (waterDepth <= 14) {
			return v < 0.28 ? CLAY_STATE : (v < 0.58 ? ANDESITE_STATE : (v < 0.80 ? TUFF_STATE : deepRock));
		} else {
			return v < 0.35 ? TUFF_STATE : deepRock;
		}
	}

	/** Dobiera blok woksela cielonej góry lodowej, growlera lub podwodnej półki. */
	static BlockState selectIcebergBlock(
			int wx,
			int y,
			int wz,
			int waterLevel,
			int bTop,
			BasinGlacierColumnSample sample,
			long lakeSeed
	) {
		long bh = WorldgenMath.mix64(lakeSeed ^ (wx * 73856093L) ^ (wz * 19349663L) ^ (y * 83492791L));
		int r4 = (int) (bh & 3L);
		if (sample.isGrowler) {
			if (y < waterLevel) {
				return (bh & 1L) == 0L ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			} else if (y == waterLevel) {
				return r4 == 0 ? BLUE_ICE_STATE : (r4 == 1 ? ICE_STATE : PACKED_ICE_STATE);
			} else if (sample.isDirtyIceberg && y == bTop && r4 != 0) {
				return ((bh >>> 2) & 1L) == 0L ? TUFF_STATE : GRAVEL_STATE;
			} else if (y == bTop && sample.snowCapLayers == 0) {
				return r4 == 0 ? SNOW_BLOCK_STATE : PACKED_ICE_STATE;
			} else {
				return r4 == 0 ? ICE_STATE : PACKED_ICE_STATE;
			}
		} else {
			if (y < waterLevel) {
				return BLUE_ICE_STATE;
			} else if (y == waterLevel) {
				return sample.isSubmergedShelf ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			} else if (sample.isDirtyIceberg && y >= bTop - 1 && r4 != 0) {
				return ((bh >>> 2) & 1L) == 0L ? TUFF_STATE : GRAVEL_STATE;
			} else if (y == bTop && bTop >= waterLevel + 2) {
				return r4 == 0 ? PACKED_ICE_STATE : SNOW_BLOCK_STATE;
			} else {
				return (y == waterLevel + 1 && r4 == 0) ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			}
		}
	}

	/** Dobiera blok ciemnego głazu brzegowego na płytkiej krawędzi jeziora proglacjalnego. */
	static BlockState selectShoreBoulderBlock(int wx, int wz, long lakeSeed) {
		long sh = WorldgenMath.mix64(lakeSeed ^ (wx * 73856093L) ^ (wz * 19349663L));
		return (sh & 1L) == 0L ? BLACKSTONE_STATE : BASALT_STATE;
	}

	/**
	 * Paleta bloków dla spiętrzonych kier brzegowych (torosów):
	 * na brzegu lity {@code BLUE_ICE}/{@code PACKED_ICE} aż do gruntu (z blokiem śniegu na płaskich szczytach),
	 * a nad wodą płyty śnieżno-lodowe ze zwężającym się podwodnym kilem z niebieskiego/zwykłego lodu.
	 */
	static BlockState selectIceShoveBlock(
			int wx,
			int y,
			int wz,
			int baseAnchor,
			int waterLevel,
			int topY,
			boolean grounded,
			BasinGlacierColumnSample sample,
			long lakeSeed
	) {
		long h = WorldgenMath.mix64(lakeSeed ^ (wx * 73856093L) ^ (wz * 19349663L) ^ (y * 83492791L));
		int r4 = (int) (h & 3L);

		if (grounded) {
			if (y == topY) {
				if (sample.isFluteRecess || sample.isCrevasse) {
					return r4 == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
				}
				return SNOW_BLOCK_STATE;
			}
			if (y <= baseAnchor + 1) {
				return r4 <= 1 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			}
			return r4 == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
		}

		if (y <= waterLevel - 1) {
			if (y == baseAnchor && baseAnchor <= waterLevel - 2 && r4 <= 1) {
				return ICE_STATE;
			}
			return BLUE_ICE_STATE;
		}
		if (sample.isFluteRecess) {
			if (y == waterLevel) return ICE_STATE;
			return r4 == 0 ? BLUE_ICE_STATE : (r4 == 1 ? ICE_STATE : PACKED_ICE_STATE);
		}
		if (y == topY) {
			if (sample.isCrevasse) {
				return r4 == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
			}
			return SNOW_BLOCK_STATE;
		}
		if (y == waterLevel) {
			return r4 == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
		}
		return r4 == 0 ? BLUE_ICE_STATE : PACKED_ICE_STATE;
	}
}
