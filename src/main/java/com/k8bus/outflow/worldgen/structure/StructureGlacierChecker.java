package com.k8bus.outflow.worldgen.structure;

import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.region.MacroRegion;

/**
 * Sprawdza kolizje prostopadłościanu struktury z polami lodowcowymi 2D SIA,
 * brzegowymi torosami lodowymi oraz samodzielnymi lodowcami dolinowymi.
 */
final class StructureGlacierChecker {
	private StructureGlacierChecker() {
	}

	/**
	 * Sprawdza, czy podany prostopadłościan (poszerzony o {@code padXZ} w płaszczyźnie XZ) koliduje z lodowcem SIA
	 * (o miąższości co najmniej {@code minSiaThickness}) albo z lodowymi torosami lub lodowcami dolinowymi.
	 */
	static boolean isBoxOnGlacier(
			StructureGuardContext.ActiveContext ctx,
			int minX,
			int minY,
			int minZ,
			int maxX,
			int maxY,
			int maxZ,
			int padXZ,
			float minSiaThickness,
			boolean ignoreVertical
	) {
		if (!ignoreVertical && maxY < StructureGuardContext.MIN_OUTFLOW_WATER_Y) {
			return false;
		}
		int x0 = minX - padXZ;
		int x1 = maxX + padXZ;
		int z0 = minZ - padXZ;
		int z1 = maxZ + padXZ;

		int macroSize = ctx.regionContext.profile().macroSize;
		int minMx = Math.floorDiv(x0, macroSize);
		int maxMx = Math.floorDiv(x1, macroSize);
		int minMz = Math.floorDiv(z0, macroSize);
		int maxMz = Math.floorDiv(z1, macroSize);

		for (int mx = minMx; mx <= maxMx; mx++) {
			int macroMinX = mx * macroSize;
			int macroMaxX = macroMinX + macroSize - 1;
			int gx0 = Math.max(x0, macroMinX);
			int gx1 = Math.min(x1, macroMaxX);
			for (int mz = minMz; mz <= maxMz; mz++) {
				MacroRegion macro = ctx.getMacro(mx, mz);
				int macroMinZ = mz * macroSize;
				int macroMaxZ = macroMinZ + macroSize - 1;
				int gz0 = Math.max(z0, macroMinZ);
				int gz1 = Math.min(z1, macroMaxZ);

				// 1. Sprawdzenie zunifikowanego pola alpejskich lodowców 2D SIA
				SiaGlacierField sia = macro.siaGlacier;
				if (sia != null && !sia.isEmpty()
						&& sia.hasGlacierIceInBox(gx0, gx1, gz0, gz1, minY, maxY, minSiaThickness, ignoreVertical)) {
					return true;
				}

				// 2. Sprawdzenie brzegowych torosów lodowych (ICE_SHOVE_PLAINS) powiązanych z jeziorami
				BasinGlacierPlan[] lakeGlaciers = macro.lakeGlaciers;
				for (int i = 0; i < lakeGlaciers.length; i++) {
					BasinGlacierPlan plan = lakeGlaciers[i];
					if (plan != null && plan.hasIceInBox(gx0, gx1, gz0, gz1, minY, maxY, ignoreVertical)) {
						return true;
					}
				}

				// 3. Sprawdzenie ewentualnych samodzielnych lodowców dolinnych
				BasinGlacierPlan[] valleyGlaciers = macro.valleyGlaciers;
				for (int i = 0; i < valleyGlaciers.length; i++) {
					BasinGlacierPlan plan = valleyGlaciers[i];
					if (plan != null && plan.hasIceInBox(gx0, gx1, gz0, gz1, minY, maxY, ignoreVertical)) {
						return true;
					}
				}
			}
		}
		return false;
	}
}
