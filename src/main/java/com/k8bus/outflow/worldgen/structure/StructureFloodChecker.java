package com.k8bus.outflow.worldgen.structure;

import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.lake.ResolvedGridWaterworks;
import com.k8bus.outflow.worldgen.region.MacroRegion;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverData;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverSystem;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiver;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiverSystem;

/**
 * Sprawdza kolizje prostopadłościanu struktury z jeziorami wysokogórskimi, jeziorami spiętrzonymi
 * przez zapory lodowcowe SIA, rzekami odpływowymi oraz rzekami regionalnymi.
 */
final class StructureFloodChecker {
	private StructureFloodChecker() {
	}

	/**
	 * Sprawdza, czy podany prostopadłościan (opcjonalnie poszerzony o {@code padXZ} w płaszczyźnie XZ)
	 * przecina zalany obszar dowolnego jeziora, jeziora spiętrzonego lub rzeki w obejmowanych komórkach siatki.
	 */
	static boolean isBoxFlooded(
			StructureGuardContext.ActiveContext ctx,
			int minX,
			int minY,
			int minZ,
			int maxX,
			int maxY,
			int maxZ,
			int padXZ,
			double shoreHeightMargin,
			boolean ignoreTopLimit,
			boolean snapsToSurface
	) {
		if (!snapsToSurface && maxY < StructureGuardContext.MIN_OUTFLOW_WATER_Y) {
			return false;
		}
		int x0 = minX - padXZ;
		int x1 = maxX + padXZ;
		int z0 = minZ - padXZ;
		int z1 = maxZ + padXZ;

		// Wyznaczenie zakresu komórek siatki wodnej pokrywających badany prostokąt
		int gridSize = ctx.profile.gridSize;
		int minGx = Math.floorDiv(x0, gridSize);
		int maxGx = Math.floorDiv(x1, gridSize);
		int minGz = Math.floorDiv(z0, gridSize);
		int maxGz = Math.floorDiv(z1, gridSize);

		for (int gx = minGx; gx <= maxGx; gx++) {
			int gridMinX = gx * gridSize;
			int gridMaxX = gridMinX + gridSize - 1;
			int gx0 = Math.max(x0, gridMinX);
			int gx1 = Math.min(x1, gridMaxX);
			for (int gz = minGz; gz <= maxGz; gz++) {
				MacroRegion macro = ctx.getMacro(gx, gz);
				ResolvedGridWaterworks ww = macro.lakeWaterworks;
				LakeBasinData[] lakes = ww.lakes();
				OutflowRiverData[] rivers = RegionProfile.ENABLE_RIVERS ? ww.rivers() : OutflowRiverSystem.EMPTY_RIVERS;
				RegionalRiver[] regionalRivers = RegionProfile.ENABLE_RIVERS ? macro.regionalRivers : RegionalRiverSystem.EMPTY_RIVERS;
				SiaGlacierField sia = macro.siaGlacier;
				boolean hasImpounded = sia != null && sia.hasImpoundedLakes();
				if (lakes.length == 0 && rivers.length == 0 && regionalRivers.length == 0 && !hasImpounded) {
					continue;
				}
				int gridMinZ = gz * gridSize;
				int gridMaxZ = gridMinZ + gridSize - 1;
				int gz0 = Math.max(z0, gridMinZ);
				int gz1 = Math.min(z1, gridMaxZ);

				// Weryfikacja kolizji z jeziorami spiętrzonymi przez zapory lodowcowe SIA
				if (hasImpounded && sia.hasImpoundedWaterInBox(gx0, gx1, gz0, gz1, minY, maxY, snapsToSurface || ignoreTopLimit)) {
					return true;
				}

				// Weryfikacja kolizji z jeziorami w bieżącej komórce siatki
				for (int i = 0; i < lakes.length; i++) {
					LakeBasinData lake = lakes[i];
					if (gx1 < lake.minBlockX || gx0 > lake.maxBlockX || gz1 < lake.minBlockZ || gz0 > lake.maxBlockZ) {
						continue;
					}
					if (!snapsToSurface && (maxY < lake.minBasinY - 4 || (!ignoreTopLimit && minY > lake.waterLevel + 8))) {
						continue;
					}
					int lx0 = Math.max(gx0, lake.minBlockX);
					int lx1 = Math.min(gx1, lake.maxBlockX);
					int lz0 = Math.max(gz0, lake.minBlockZ);
					int lz1 = Math.min(gz1, lake.maxBlockZ);
					int step = Math.min(4, 1 << lake.cellShift);
					if (sampleLakeFloods(lake, lx0, lx1, lz0, lz1, step, minY, maxY, shoreHeightMargin, ignoreTopLimit, snapsToSurface)) {
						return true;
					}
				}

				// Weryfikacja kolizji z rzekami odpływowymi w bieżącej komórce siatki
				for (int i = 0; i < rivers.length; i++) {
					OutflowRiverData river = rivers[i];
					if (!river.intersectsBox(gx0, gx1, gz0, gz1)) {
						continue;
					}
					int rx0 = Math.max(gx0, river.minBlockX);
					int rx1 = Math.min(gx1, river.maxBlockX);
					int rz0 = Math.max(gz0, river.minBlockZ);
					int rz1 = Math.min(gz1, river.maxBlockZ);
					if (sampleRiverFloods(river, rx0, rx1, rz0, rz1, minY, maxY, ignoreTopLimit, snapsToSurface)) {
						return true;
					}
				}

				// Weryfikacja kolizji z rzekami regionalnymi i przybrzeżnymi meandrami
				for (int i = 0; i < regionalRivers.length; i++) {
					RegionalRiver rRiver = regionalRivers[i];
					if (!rRiver.intersectsBox(gx0, gx1, gz0, gz1)) {
						continue;
					}
					int rx0 = Math.max(gx0, rRiver.minBlockX);
					int rx1 = Math.min(gx1, rRiver.maxBlockX);
					int rz0 = Math.max(gz0, rRiver.minBlockZ);
					int rz1 = Math.min(gz1, rRiver.maxBlockZ);
					int checkMinY = (snapsToSurface || ignoreTopLimit) ? -512 : minY;
					int checkMaxY = (snapsToSurface || ignoreTopLimit) ? 512 : maxY;
					for (int wx = rx0; ; wx += 4) {
						if (wx > rx1) wx = rx1;
						for (int wz = rz0; ; wz += 4) {
							if (wz > rz1) wz = rz1;
							if (rRiver.floodsVerticalRangeAt(wx, wz, checkMinY, checkMaxY)) {
								return true;
							}
							if (wz == rz1) break;
						}
						if (wx == rx1) break;
					}
				}
			}
		}
		return false;
	}

	/**
	 * Próbkuje prostokątny obszar co {@code step} bloków (włącznie z krawędziami {@code x1} i {@code z1}),
	 * sprawdzając, czy jezioro zalewa podany zakres pionowy.
	 */
	private static boolean sampleLakeFloods(
			LakeBasinData lake,
			int x0,
			int x1,
			int z0,
			int z1,
			int step,
			int minY,
			int maxY,
			double shoreHeightMargin,
			boolean ignoreTopLimit,
			boolean snapsToSurface
	) {
		for (int x = x0; ; x += step) {
			if (x > x1) {
				x = x1;
			}
			for (int z = z0; ; z += step) {
				if (z > z1) {
					z = z1;
				}
				if (lake.floodsVerticalRangeAt(x, z, minY, maxY, shoreHeightMargin, ignoreTopLimit, snapsToSurface)) {
					return true;
				}
				if (z == z1) {
					break;
				}
			}
			if (x == x1) {
				break;
			}
		}
		return false;
	}

	/**
	 * Próbkuje prostokątny obszar co 3 bloki (włącznie z krawędziami {@code x1} i {@code z1}),
	 * sprawdzając, czy rzeka odpływowa lub jej kocioł eworsyjny zalewa podany zakres pionowy.
	 */
	private static boolean sampleRiverFloods(
			OutflowRiverData river,
			int x0,
			int x1,
			int z0,
			int z1,
			int minY,
			int maxY,
			boolean ignoreTopLimit,
			boolean snapsToSurface
	) {
		for (int x = x0; ; x += 3) {
			if (x > x1) {
				x = x1;
			}
			for (int z = z0; ; z += 3) {
				if (z > z1) {
					z = z1;
				}
				if (river.floodsVerticalRangeAt(x, z, minY, maxY, ignoreTopLimit, snapsToSurface)) {
					return true;
				}
				if (z == z1) {
					break;
				}
			}
			if (x == x1) {
				break;
			}
		}
		return false;
	}
}
