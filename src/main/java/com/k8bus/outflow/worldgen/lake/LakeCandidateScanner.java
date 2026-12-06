package com.k8bus.outflow.worldgen.lake;

import com.k8bus.outflow.worldgen.feature.FastHeightSampler;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Etap 1 wykrywania jezior: równoległe wygrzewanie kafelków wysokości {@link LakeHeightTileCache} (32x32 komórki),
 * zgrubne skanowanie siatki (66x66), wyszukiwanie lokalnych minimów z pominięciem wnętrz płaskich równin
 * oraz losowe uzupełnianie puli kandydatów (w tym wysokogórskich cyrków >= Y=98).
 */
final class LakeCandidateScanner {
	private LakeCandidateScanner() {
	}

	/**
	 * Zbiera i deterministycznie tasuje listę kandydackich komórek startowych {@code {cx, cz, h}}
	 * dla pojedynczej komórki siatki {@code (curGx, curGz)}.
	 */
	static List<int[]> scanCandidates(
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long worldSeed,
			int curGx,
			int curGz,
			BasinProfile profile,
			FastHeightSampler heightSampler,
			LakeHeightCache heightCache,
			RandomSource rand,
			int seaLevel,
			int maxLakeY
	) {
		int cellShift = profile.cellShift;
		int stepCells = profile.scanStepCells;
		int gridCells = profile.gridSize >> cellShift; // 128 komórek w obu profilach
		int samples = gridCells / stepCells; // 64
		int padded = samples + 2; // 66
		int gridCellOriginX = (curGx * profile.gridSize) >> cellShift;
		int gridCellOriginZ = (curGz * profile.gridSize) >> cellShift;
		int[][] heightGrid = new int[padded][padded];

		if (chunkGenerator instanceof NoiseBasedChunkGenerator) {
			// Wstępne wygrzanie rdzeniowych kafelków 32x32 tej siatki (natychmiastowy no-op, jeśli LakeWaterworksCache już wygrzał sąsiedztwo 3x3)
			int tileX0 = gridCellOriginX >> LakeHeightTileCache.TILE_CELLS_SHIFT;
			int tileZ0 = gridCellOriginZ >> LakeHeightTileCache.TILE_CELLS_SHIFT;
			int tilesAxis = Math.max(1, gridCells >> LakeHeightTileCache.TILE_CELLS_SHIFT);
			LakeHeightTileCache.ensureTiles(
					heightAccessor, chunkGenerator, randomState, worldSeed, cellShift, seaLevel,
					tileX0, tileZ0, tileX0 + tilesAxis - 1, tileZ0 + tilesAxis - 1
			);
		}

		for (int i = 0; i < padded; i++) {
			int cx = gridCellOriginX + (i - 1) * stepCells;
			int[] col = heightGrid[i];
			for (int j = 0; j < padded; j++) {
				int cz = gridCellOriginZ + (j - 1) * stepCells;
				col[j] = heightCache.getCellHeight(cx, cz, heightSampler);
			}
		}

		List<int[]> candidates = new ArrayList<>();
		for (int i = 1; i <= samples; i++) {
			for (int j = 1; j <= samples; j++) {
				int h = heightGrid[i][j];
				if (h > 63 && h <= maxLakeY) {
					int hL = heightGrid[i - 1][j];
					int hR = heightGrid[i + 1][j];
					int hU = heightGrid[i][j - 1];
					int hD = heightGrid[i][j + 1];
					if (h <= hL && h <= hR && h <= hU && h <= hD
							&& !(h == hL && h == hR && h == hU && h == hD)) {
						int cx = gridCellOriginX + (i - 1) * stepCells;
						int cz = gridCellOriginZ + (j - 1) * stepCells;
						candidates.add(new int[]{cx, cz, h});
					}
				}
			}
		}

		// Uzupełnienie puli kandydatów losowymi punktami, jeśli na zgrubnej siatce znaleziono mało minimów
		if (candidates.size() < 24) {
			for (int i = 0; i < 24; i++) {
				int cx = gridCellOriginX + rand.nextInt(gridCells);
				int cz = gridCellOriginZ + rand.nextInt(gridCells);
				int rh = heightCache.getCellHeight(cx, cz, heightSampler);
				if (rh > 63 && rh <= maxLakeY) {
					candidates.add(new int[]{cx, cz, rh});
				}
			}
		}
		// Dodatkowe próbkowanie wysokogórskich cyrków i progów polodowcowych (>= Y=98), aby jeziora pięły się aż do granicy lodowców
		for (int i = 0; i < 16; i++) {
			int cx = gridCellOriginX + rand.nextInt(gridCells);
			int cz = gridCellOriginZ + rand.nextInt(gridCells);
			int rh = heightCache.getCellHeight(cx, cz, heightSampler);
			if (rh >= 98 && rh <= maxLakeY) {
				candidates.add(new int[]{cx, cz, rh});
			}
		}

		// Deterministyczne przetasowanie kandydatów, aby niecki ze wszystkich ćwiartek regionu były badane równomiernie
		for (int i = candidates.size() - 1; i > 0; i--) {
			int j = rand.nextInt(i + 1);
			int[] tmp = candidates.get(i);
			candidates.set(i, candidates.get(j));
			candidates.set(j, tmp);
		}
		return candidates;
	}
}
