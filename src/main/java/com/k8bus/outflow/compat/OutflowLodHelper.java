package com.k8bus.outflow.compat;

import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.feature.icefloe.FloePlateSample;
import com.k8bus.outflow.worldgen.feature.icefloe.IceFloeVoronoiSampler;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierColumnSample;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.glacier.sia.SiaColumnSample;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierConfig;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.lake.LakeBedTheme;
import com.k8bus.outflow.worldgen.region.MacroRegion;
import com.k8bus.outflow.worldgen.region.NanoRegion;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import com.k8bus.outflow.worldgen.util.WorldgenMath;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;

/**
 * Współdzielona logika ewaluacji kolumn i materiałów Outflow na potrzeby mostka LOD
 * Distant Horizons.
 */
public final class OutflowLodHelper {
	private OutflowLodHelper() {
	}

	/** Kategoria pokrycia powierzchni jeziora dla danej kolumny LOD. */
	public enum SurfaceCoverKind {
		NONE,
		ICE,
		PACKED_ICE,
		SNOW
	}

	/** Kategoria materiału lodu / moreny dla kolumny lodowca. */
	public enum IceMaterialKind {
		GRAVEL,
		BLUE_ICE,
		PACKED_ICE
	}

	/** Kontener na pobrane regiony makro obejmujące badany wycinek LOD. */
	public record MacroGrid(
			int macroX0,
			int macroZ0,
			int macroW,
			MacroRegion[] macros,
			boolean anyActive
	) {
		public MacroRegion get(int macroX, int macroZ) {
			return this.macros[(macroZ - this.macroZ0) * this.macroW + (macroX - this.macroX0)];
		}
	}

	/**
	 * Pobiera siatkę {@link MacroRegion} pokrywającą zadany prostokąt bloków.
	 * Dla bardzo grubych poziomów LOD może ograniczać się do regionów już obecnych w cache.
	 */
	public static MacroGrid collectMacros(
			RegionPos.RegionContext regionCtx,
			int baseX,
			int baseZ,
			int maxWX,
			int maxWZ,
			boolean allowComputeMacro
	) {
		RegionProfile profile = regionCtx.profile();
		int macroX0 = profile.blockToMacro(baseX);
		int macroX1 = profile.blockToMacro(maxWX);
		int macroZ0 = profile.blockToMacro(baseZ);
		int macroZ1 = profile.blockToMacro(maxWZ);
		int macroW = macroX1 - macroX0 + 1;
		int macroH = macroZ1 - macroZ0 + 1;
		MacroRegion[] macros = new MacroRegion[macroW * macroH];
		boolean anyActive = false;

		for (int mz = macroZ0; mz <= macroZ1; mz++) {
			for (int mx = macroX0; mx <= macroX1; mx++) {
				MacroRegion macro = allowComputeMacro
						? OutflowRegions.getMacro(regionCtx, mx, mz)
						: MacroRegion.getIfCached(regionCtx, mx, mz);
				macros[(mz - macroZ0) * macroW + (mx - macroX0)] = macro;
				if (macro != null && !macro.isEmpty()) {
					anyActive = true;
				}
			}
		}
		return new MacroGrid(macroX0, macroZ0, macroW, macros, anyActive);
	}

	/** Wylicza docelową wysokość powierzchni lodowca SIA z uwzględnieniem płynnego czoła (snout). */
	public static float evalSiaTopYFloat(SiaColumnSample sample, int groundY) {
		if (sample.isSnoutEdge && !sample.isSheerCliff && !sample.isOverLake
				&& sample.lakeWaterY == SiaGlacierConfig.UNSET_LAKE && sample.renderThickness < 1.8f) {
			float blend = (float) WorldgenMath.smoothstep(0.0, 1.8, sample.renderThickness);
			float baseY = groundY + (sample.bedInterp - groundY) * blend;
			return baseY + sample.renderThickness;
		}
		return sample.topYFloat;
	}

	/** Zwraca rodzaj lodu dla kolumny lodowca alpejskiego SIA. */
	public static IceMaterialKind selectSiaIceKind(SiaColumnSample sample) {
		if (sample.isMoraineStreak) {
			return IceMaterialKind.GRAVEL;
		}
		if (sample.isCrevasse || sample.isIcefall || sample.isSheerCliff) {
			return IceMaterialKind.BLUE_ICE;
		}
		return IceMaterialKind.PACKED_ICE;
	}

	/** Wyszukuje pierwszy pasujący plan lodowca dolinnego lub zaporowego obejmujący kolumnę {@code (wx, wz)}. */
	public static BasinGlacierPlan findMatchingGlacierPlan(
			BasinGlacierPlan[] lakeGlaciers,
			BasinGlacierPlan[] valleyGlaciers,
			int wx,
			int wz,
			BasinGlacierColumnSample sample
	) {
		for (int k = 0; k < valleyGlaciers.length; k++) {
			BasinGlacierPlan plan = valleyGlaciers[k];
			if (plan != null && wx >= plan.minBlockX && wx <= plan.maxBlockX
					&& wz >= plan.minBlockZ && wz <= plan.maxBlockZ) {
				BasinGlacierSystem.evaluateColumn(plan, wx, wz, sample);
				if (sample.hasIce) {
					return plan;
				}
			}
		}
		for (int k = 0; k < lakeGlaciers.length; k++) {
			BasinGlacierPlan plan = lakeGlaciers[k];
			if (plan != null && wx >= plan.minBlockX && wx <= plan.maxBlockX
					&& wz >= plan.minBlockZ && wz <= plan.maxBlockZ) {
				BasinGlacierSystem.evaluateColumn(plan, wx, wz, sample);
				if (sample.hasIce) {
					return plan;
				}
			}
		}
		return null;
	}

	/** Sprawdza, czy punkt {@code (wx, wz)} należy do któregoś z jezior Priority-Flood w koszyku. */
	public static LakeBasinData findLakeAt(
			NanoRegion cachedNano,
			LakeBasinData[] lakes,
			int wx,
			int wz
	) {
		if (cachedNano != null && cachedNano.lakeWaterYAt(wx, wz) == Short.MIN_VALUE) {
			return null;
		}
		for (int k = 0; k < lakes.length; k++) {
			LakeBasinData lake = lakes[k];
			if (wx < lake.minBlockX || wx > lake.maxBlockX || wz < lake.minBlockZ || wz > lake.maxBlockZ) {
				continue;
			}
			int cellShift = lake.cellShift;
			int gx = (wx >> cellShift) - lake.cellMinX;
			int gz = (wz >> cellShift) - lake.cellMinZ;
			if (gx < 0 || gx + 1 >= lake.gridW || gz < 0 || gz + 1 >= lake.gridH) {
				continue;
			}
			int idx00 = gz * lake.gridW + gx;
			int idx01 = idx00 + lake.gridW;
			byte b00 = lake.inBasin[idx00];
			byte b10 = lake.inBasin[idx00 + 1];
			byte b01 = lake.inBasin[idx01];
			byte b11 = lake.inBasin[idx01 + 1];
			int basinCorners = b00 + b10 + b01 + b11;
			if (basinCorners == 0) {
				continue;
			}
			if (basinCorners == 4) {
				return lake;
			}
			int cellMask = (1 << cellShift) - 1;
			double invCellSize = 1.0 / (1 << cellShift);
			double fx = (wx & cellMask) * invCellSize;
			double fz = (wz & cellMask) * invCellSize;
			double h0 = lake.cornerHeights[idx00] + (lake.cornerHeights[idx00 + 1] - lake.cornerHeights[idx00]) * fx;
			double h1 = lake.cornerHeights[idx01] + (lake.cornerHeights[idx01 + 1] - lake.cornerHeights[idx01]) * fx;
			double interpH = h0 + (h1 - h0) * fz;
			double w0 = b00 + (b10 - b00) * fx;
			double w1 = b01 + (b11 - b01) * fx;
			double basinWeight = w0 + (w1 - w0) * fz;
			if (basinWeight >= 0.35 && interpH <= lake.waterLevel + 0.5) {
				return lake;
			}
		}
		return null;
	}

	/** Wylicza temperaturę efektywną dla tafli jeziora przy danej wysokości lustra wody. */
	public static float computeLakeTemp(Holder<Biome> origMcBiome, int waterLevel, float ambientTempCap) {
		if (OutflowConfig.glaciers().glacierWorldEnabled) {
			return -0.5f;
		}
		float baseTemp = origMcBiome != null ? origMcBiome.value().getBaseTemperature() : 0.5f;
		float elevTemp = waterLevel > 80 ? baseTemp - (waterLevel - 80) * 0.00125f : baseTemp;
		return Math.min(elevTemp, ambientTempCap);
	}

	/** Dobiera biom wodny dla jeziora (zwraca {@code null}, gdy należy zachować oryginalny biom). */
	public static ResourceKey<Biome> selectLakeBiomeKey(
			boolean proglacial,
			LakeBedTheme bedTheme,
			float temp
	) {
		if (proglacial) {
			return Biomes.COLD_OCEAN;
		}
		if (bedTheme == LakeBedTheme.SWAMP) {
			return null;
		}
		if (temp < 0.2f) {
			return Biomes.FROZEN_OCEAN;
		}
		if (temp >= 0.85f) {
			return Biomes.LUKEWARM_OCEAN;
		}
		return Biomes.OCEAN;
	}

	/** Wybiera blok powierzchniowy lustra jeziora (otwarta woda, lód, zbity lód lub śnieg na krach). */
	public static SurfaceCoverKind selectLakeSurfaceKind(
			int wx,
			int wz,
			float temp,
			boolean proglacial,
			SiaColumnSample siaSample,
			boolean iceFloesEnabled,
			int detailLevel,
			long worldSeed,
			FloePlateSample floeSample
	) {
		if (proglacial) {
			if (!siaSample.seedFloeIce && !siaSample.isBrashApron
					&& siaSample.proglacialDist <= SiaGlacierField.computeProglacialClearEdge(wx, wz, worldSeed)) {
				return SurfaceCoverKind.NONE;
			}
			if (siaSample.isBrashApron) {
				return SurfaceCoverKind.PACKED_ICE;
			}
			if (iceFloesEnabled && detailLevel <= 2) {
				IceFloeVoronoiSampler.sampleFloePlate(wx, wz, worldSeed, floeSample);
				double cellRand = ((floeSample.cellHash >>> 32) & 0xFFFFL) / 65536.0;
				return (floeSample.edgeDist < 0.115 || cellRand > 0.58)
						? SurfaceCoverKind.NONE
						: SurfaceCoverKind.PACKED_ICE;
			}
			return siaSample.seedFloeIce ? SurfaceCoverKind.PACKED_ICE : SurfaceCoverKind.NONE;
		}
		if (temp >= 0.15f) {
			return SurfaceCoverKind.NONE;
		}
		if (iceFloesEnabled && detailLevel <= 2) {
			IceFloeVoronoiSampler.sampleFloePlate(wx, wz, worldSeed, floeSample);
			double warpL = (WorldgenMath.fbm2D(wx * 0.009, wz * 0.009, worldSeed ^ 0x33A19C75L, 2) - 0.5) * 28.0;
			double warpL2 = (WorldgenMath.fbm2D(wx * 0.009, wz * 0.009, worldSeed ^ 0x77B42D19L, 2) - 0.5) * 28.0;
			double leadWave = WorldgenMath.fbm2D((wx + warpL) * 0.014, (wz + warpL2) * 0.014, worldSeed ^ 0x51F8E243L, 3);
			if (leadWave > 0.72 && floeSample.edgeDist < 0.12) {
				return SurfaceCoverKind.NONE;
			}
			return (temp <= -0.05f && floeSample.edgeDist > 0.35 && ((floeSample.cellHash >>> 8) & 3L) == 0L)
					? SurfaceCoverKind.SNOW
					: SurfaceCoverKind.ICE;
		}
		return SurfaceCoverKind.ICE;
	}
}
