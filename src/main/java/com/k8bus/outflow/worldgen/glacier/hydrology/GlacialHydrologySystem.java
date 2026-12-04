package com.k8bus.outflow.worldgen.glacier.hydrology;

import com.k8bus.outflow.worldgen.region.RegionProfile;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Fasada trójwymiarowego systemu hydrologii glacjalnej rozwiązującego sprzężoną algebrę 3-warstwową GlaDS
 * na 8-blokowej siatce lodowców SIA oraz rzeźbiącego kanały supra-, en-, pod- i proglacjalne w chunkach.
 */
public final class GlacialHydrologySystem {
	/** Pusta tablica kanałów glacjalnych. */
	public static final GlacialConduit[] EMPTY_CONDUITS = GlacialHydrologyData.EMPTY_CONDUITS;

	private GlacialHydrologySystem() {
	}

	/**
	 * Rozwiązuje kompletną 3-warstwową sieć wód glacjalnych (sprzężony model GlaDS) na siatce lodowca SIA.
	 */
	public static GlacialHydrologyData solveOnSiaGrid(
			int macroMinX,
			int macroMinZ,
			int macroMaxX,
			int macroMaxZ,
			int gridW,
			int halo,
			int seaLevel,
			boolean isLitho,
			float[] bed,
			float[] hydBed,
			float[] ice,
			short[] lakeW,
			float[] zoneFull,
			float[] strainFull
	) {
		return GlacialGlaDSSolver.solveCoupledGlaDS(
				macroMinX, macroMinZ, macroMaxX, macroMaxZ,
				gridW, halo, seaLevel, isLitho,
				bed, hydBed, ice, lakeW, zoneFull, strainFull
		);
	}

	/**
	 * Oznacza w masce {@code activeNanos} kafelki Nano zawierające rzeki glacjalne lub proglacjalne.
	 */
	public static void markActiveNanos(
			GlacialHydrologyData data,
			int macroMinX,
			int macroMinZ,
			RegionProfile profile,
			boolean[] activeNanos
	) {
		if (data == null || data.isEmpty()) {
			return;
		}
		int nanoAxis = profile.nanosPerMacroAxis;
		int nanoShift = profile.nanoShift;
		for (int i = 0; i < data.conduits.length; i++) {
			GlacialConduit c = data.conduits[i];
			int nx0 = Math.max(0, (c.minBlockX - macroMinX) >> nanoShift);
			int nx1 = Math.min(nanoAxis - 1, (c.maxBlockX - macroMinX) >> nanoShift);
			int nz0 = Math.max(0, (c.minBlockZ - macroMinZ) >> nanoShift);
			int nz1 = Math.min(nanoAxis - 1, (c.maxBlockZ - macroMinZ) >> nanoShift);
			for (int nz = nz0; nz <= nz1; nz++) {
				int row = nz << profile.nanosPerMacroShift;
				for (int nx = nx0; nx <= nx1; nx++) {
					activeNanos[row | nx] = true;
				}
			}
		}
	}

	/**
	 * Wolumetrycznie (3D) rzeźbi wszystkie aktywne kanały glacjalne w bieżącym chunku.
	 */
	public static boolean placeInChunk(
			GlacialHydrologyData data,
			ChunkAccess chunk,
			LevelChunkSection[] sections,
			Heightmap wsHeightmap,
			int minY,
			int maxY,
			int minSectionY,
			int chunkMinX,
			int chunkMinZ,
			List<BoundingBox> structureBoxes,
			BlockPos.MutableBlockPos mutablePos
	) {
		return GlacialConduitCarver.placeInChunk(
				data, chunk, sections, wsHeightmap,
				minY, maxY, minSectionY, chunkMinX, chunkMinZ, structureBoxes, mutablePos
		);
	}
}
