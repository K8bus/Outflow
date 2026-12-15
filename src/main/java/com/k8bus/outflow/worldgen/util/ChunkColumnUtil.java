package com.k8bus.outflow.worldgen.util;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Wspólne, zoptymalizowane operacje odczytu/zapisu sekcji chunka, malowania biomów w kwartetach 4×4×4,
 * czyszczenia kolumn oraz sprawdzania kolizji z chronionymi strukturami.
 */
public final class ChunkColumnUtil {
	public static final BlockState AIR_STATE = Blocks.AIR.defaultBlockState();
	public static final BlockState STONE_STATE = Blocks.STONE.defaultBlockState();
	public static final BlockState DEEPSLATE_STATE = Blocks.DEEPSLATE.defaultBlockState();

	private ChunkColumnUtil() {
	}

	/** Zwraca {@code true}, jeśli stan bloku ma pełne renderowanie stałe (odpowiednik bezparametrowego {@code isSolidRender()} z 1.21.4+). */
	public static boolean isSolidRender(BlockState state) {
		return state.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
	}

	/** Szybki odczyt stanu bloku bezpośrednio z tablicy sekcji chunka z pominięciem pustych sekcji. */
	public static BlockState getBlockFast(
			LevelChunkSection[] sections,
			int minSectionY,
			int lx,
			int y,
			int lz
	) {
		int sectionIdx = (y >> 4) - minSectionY;
		if (sectionIdx < 0 || sectionIdx >= sections.length) {
			return AIR_STATE;
		}
		LevelChunkSection section = sections[sectionIdx];
		if (section.hasOnlyAir()) {
			return AIR_STATE;
		}
		return section.getBlockState(lx, y & 15, lz);
	}

	/**
	 * Szybko ustawia podany biom we wszystkich kwartetach kolumny od wysokości {@code startY} aż po szczyt chunka,
	 * wykorzystując tablicę masek bitowych {@code writtenBiomeQuarts}, by uniknąć powtarzania zapisów
	 * w obrębie tej samej komórki 4×4×4.
	 */
	@SuppressWarnings("unchecked")
	public static void setBiomeColumnUpwardsFast(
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

	public static final int SUBGLACIAL_OVERBURDEN_MAX_DEPTH = 24;

	/** Zwraca {@code true}, jeśli stan bloku reprezentuje stałe podłoże pod lodowcem (bez lodu i drewna). */
	public static boolean isSolidGlacierSubstrate(BlockState state) {
		if (state.is(Blocks.POWDER_SNOW)) {
			return true;
		}
		return isSolidRender(state)
				&& !state.is(Blocks.ICE)
				&& !state.is(Blocks.PACKED_ICE)
				&& !state.is(Blocks.BLUE_ICE)
				&& !state.is(BlockTags.LOGS)
				&& !state.is(BlockTags.LEAVES)
				&& !state.is(BlockTags.PLANKS);
	}

	/**
	 * Zwraca {@code true}, jeśli blok stanowi wierzchnią warstwę gleby, śniegu, sypkiego śniegu lub miękkiego osadu
	 * (z wyłączeniem żwiru, który traktowany jest jak skała) do zastąpienia lodem pod stopą lodowca.
	 */
	public static boolean isSubGlacierOverburden(BlockState state) {
		return state.is(Blocks.SNOW)
				|| state.is(Blocks.SNOW_BLOCK)
				|| state.is(Blocks.POWDER_SNOW)
				|| state.is(BlockTags.DIRT)
				|| state.is(Blocks.GRASS_BLOCK)
				|| state.is(Blocks.PODZOL)
				|| state.is(Blocks.MYCELIUM)
				|| state.is(Blocks.MOSS_BLOCK)
				|| state.is(Blocks.MUD)
				|| state.is(Blocks.MUDDY_MANGROVE_ROOTS)
				|| state.is(BlockTags.SAND)
				|| state.is(Blocks.CLAY);
	}

	/**
	 * Skanuje w dół od {@code groundY} przez warstwę miękkiego podłoża (ziemia, darń, śnieg, sypki śnieg, piasek, glina)
	 * aż do napotkania litej skały, żwiru lub pustki; zwraca najwyższe Y tego niepodlegającego wymianie podłoża.
	 */
	public static int findSubGlacierRockTopY(
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int lx,
			int lz,
			int groundY
	) {
		int stopY = Math.max(minY + 2, groundY - SUBGLACIAL_OVERBURDEN_MAX_DEPTH);
		int y = groundY;
		while (y > stopY) {
			BlockState state = getBlockFast(sections, minSectionY, lx, y, lz);
			if (!isSubGlacierOverburden(state)) {
				return y;
			}
			y--;
		}
		return y;
	}

	/** Zwraca {@code true}, jeśli stan bloku reprezentuje stały teren w rzeźbieniu koryt rzecznych. */
	public static boolean isSolidRiverTerrain(BlockState state) {
		if (state.isAir() || state.is(Blocks.WATER) || state.is(Blocks.LAVA)) {
			return false;
		}
		if (state.is(BlockTags.LEAVES) || state.is(BlockTags.LOGS) || state.is(BlockTags.REPLACEABLE)) {
			return false;
		}
		return isSolidRender(state);
	}

	/** Zwraca {@code true}, jeśli stan bloku reprezentuje stały teren w rzeźbieniu rzek odpływowych A* (dopuszczając lód lodowca). */
	public static boolean isSolidOutflowTerrain(BlockState state) {
		return isSolidRender(state)
				&& !state.is(Blocks.ICE)
				&& !state.is(Blocks.POWDER_SNOW)
				&& !state.is(BlockTags.LOGS)
				&& !state.is(BlockTags.LEAVES)
				&& !state.is(BlockTags.PLANKS);
	}

	/** Wyszukuje w dół od {@code startY} pierwszą wysokość Y stałego podłoża pod lodowiec w kolumnie chunka. */
	public static int findSolidGlacierSubstrateY(
			LevelChunkSection[] sections,
			int minSectionY,
			int minY,
			int lx,
			int lz,
			int startY
	) {
		int y = startY;
		while (y > minY) {
			int secIdx = (y >> 4) - minSectionY;
			if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
				y = (y & ~15) - 1;
				continue;
			}
			BlockState state = getBlockFast(sections, minSectionY, lx, y, lz);
			if (isSolidGlacierSubstrate(state)) {
				return y;
			}
			y--;
		}
		return minY;
	}

	/** Oczyszcza miękką pokrywę śnieżną i bloki niepełne ponad {@code targetTopY}, pozostawiając pnie i liście drzew. */
	public static void clearSoftCoverAbove(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int wx,
			int lx,
			int wz,
			int lz,
			int topWS,
			int targetTopY,
			BlockPos.MutableBlockPos mutablePos
	) {
		for (int y = topWS; y > targetTopY; y--) {
			int secIdx = (y >> 4) - minSectionY;
			if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
				y = (y & ~15);
				continue;
			}
			BlockState state = getBlockFast(sections, minSectionY, lx, y, lz);
			if (state.isAir() || state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES)) {
				continue;
			}
			if (state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW) || !isSolidRender(state)) {
				mutablePos.set(wx, y, wz);
				chunk.setBlockState(mutablePos, AIR_STATE, false);
			}
		}
	}

	/** Oczyszcza wszystkie bloki poza powietrzem i wodą ponad {@code floorY} aż do {@code clearTop}. */
	public static void clearAirAbove(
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
				chunk.setBlockState(mutablePos, AIR_STATE, false);
			}
		}
	}

	/** Oczyszcza śnieg, roślinność, pnie, liście i lód ponad lustrem jeziora zaporowego {@code targetWaterY}. */
	public static void clearImpoundedWaterCover(
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			int minSectionY,
			int wx,
			int lx,
			int wz,
			int lz,
			int topClearY,
			int targetWaterY,
			BlockPos.MutableBlockPos mutablePos
	) {
		for (int y = topClearY; y > targetWaterY; y--) {
			int secIdx = (y >> 4) - minSectionY;
			if (secIdx >= 0 && secIdx < sections.length && sections[secIdx].hasOnlyAir()) {
				y = (y & ~15);
				continue;
			}
			BlockState state = getBlockFast(sections, minSectionY, lx, y, lz);
			if (state.isAir()) {
				continue;
			}
			if (state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW)
					|| state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES)
					|| state.is(Blocks.ICE) || !isSolidRender(state)) {
				mutablePos.set(wx, y, wz);
				chunk.setBlockState(mutablePos, AIR_STATE, false);
			}
		}
	}

	/** Zwraca {@code true}, jeśli blok może utrzymać warstwę śniegu {@link Blocks#SNOW} zgodnie z {@code SnowLayerBlock.canSurvive}. */
	public static boolean canSupportSnowLayer(ChunkAccess chunk, BlockPos pos, BlockState state) {
		if (state.isAir() || !state.getFluidState().isEmpty()) {
			return false;
		}
		if (state.is(BlockTags.SNOW_LAYER_CANNOT_SURVIVE_ON)) {
			return false;
		}
		if (state.is(BlockTags.SNOW_LAYER_CAN_SURVIVE_ON)) {
			return true;
		}
		if (state.is(Blocks.SNOW)) {
			return state.getValue(SnowLayerBlock.LAYERS) == 8;
		}
		return Block.isFaceFull(state.getCollisionShape(chunk, pos), Direction.UP);
	}

	/** Sprawdza kolizję kolumny 2D z chronionymi strukturami (z 2-blokowym marginesem). */
	public static boolean isInsideProtectedStructure2D(List<BoundingBox> boxes, int wx, int wz) {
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

	/** Sprawdza kolizję kolumny 3D z chronionymi strukturami (margines 2 bloki XZ, 6 bloków Y). */
	public static boolean isInsideProtectedStructure3D(
			List<BoundingBox> boxes,
			int wx,
			int minCheckY,
			int maxCheckY,
			int wz
	) {
		if (boxes == null || boxes.isEmpty()) {
			return false;
		}
		for (int i = 0, n = boxes.size(); i < n; i++) {
			BoundingBox box = boxes.get(i);
			if (wx >= box.minX() - 2 && wx <= box.maxX() + 2
					&& wz >= box.minZ() - 2 && wz <= box.maxZ() + 2
					&& box.maxY() >= minCheckY - 6 && box.minY() <= maxCheckY + 6) {
				return true;
			}
		}
		return false;
	}
}
