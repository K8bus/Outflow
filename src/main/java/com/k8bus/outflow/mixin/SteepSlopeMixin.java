package com.k8bus.outflow.mixin;

import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.SurfaceRules;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

/**
 * Mixin zastępujący waniliowy warunek wykrywania stromych zboczy ({@code SteepMaterialCondition})
 * w regułach materiałów powierzchniowych. Naprawia asymetrię kierunkową (MC-258859), sprawdzając
 * wartość bezwzględną różnicy wysokości w osiach X i Z.
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.SurfaceRules$Context$SteepMaterialCondition")
public class SteepSlopeMixin {
	/** Minimalna wartość bezwzględna różnicy wysokości powierzchni (w osi X lub Z), powyżej której zbocze uznawane jest za strome. */
	private static final int STEEP_THRESHOLD = 4;

	/**
	 * Oblicza, czy bieżąca kolumna terenu leży na stromym zboczu,
	 * porównując symetrycznie różnicę wysokości w osiach X i Z z progiem {@link #STEEP_THRESHOLD}.
	 *
	 * @return {@code true}, jeśli nachylenie osiąga co najmniej próg stromości
	 */
	@Overwrite
	protected boolean compute() {
		SurfaceRules.Context context = ((LazyXZConditionAccessor) this).Outflow$getContext();
		int lx = context.blockX & 15;
		int lz = context.blockZ & 15;
		ChunkAccess chunk = context.chunk;

		int zNorth = Math.max(0, lz - 1);
		int zSouth = Math.min(15, lz + 1);
		int hNorth = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, zNorth);
		int hSouth = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, zSouth);
		if (Math.abs(hSouth - hNorth) >= STEEP_THRESHOLD) {
			return true;
		}

		int xWest = Math.max(0, lx - 1);
		int xEast = Math.min(15, lx + 1);
		int hWest = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, xWest, lz);
		int hEast = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, xEast, lz);
		return Math.abs(hEast - hWest) >= STEEP_THRESHOLD;
	}
}
