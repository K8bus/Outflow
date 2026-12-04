package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.glacier.hydrology.GlacialConduit;
import com.k8bus.outflow.worldgen.glacier.hydrology.GlacialHydrologyData;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.glacier.sia.SiaTerrainTileCache;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

/**
 * Handlery podkomend {@code /outflow glacier}: inspekcja lodowców SIA, hydrologii 3D,
 * torosów oraz strojenie skali grubości w locie.
 */
final class GlacierDiagnosticCommand {
	private GlacierDiagnosticCommand() {
	}

	/**
	 * Obsługuje {@code /outflow glacier}: wypisuje statystyki lodowców SIA i torosów w bieżącym regionie Macro,
	 * a jeśli ich brak, przeszukuje sąsiednie regiony Macro w siatce 3x3.
	 */
	static int showGlaciers(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		ServerLevel level = source.getLevel();
		BlockPos pos = BlockPos.containing(source.getPosition());
		RegionPos.RegionContext regionCtx = OutflowRegionCommand.buildContext(level);

		MacroRegion macro = OutflowRegions.getMacroAtBlock(regionCtx, pos.getX(), pos.getZ());
		SiaGlacierField sia = macro.siaGlacier;
		int shoveCount = 0;
		for (int i = 0; i < macro.lakeGlaciers.length; i++) {
			if (macro.lakeGlaciers[i] != null) shoveCount++;
		}
		int finalShoveCount = shoveCount;
		source.sendSuccess(() -> Component.literal(String.format(
				"[Outflow Glaciers] Macro (%d, %d) [%s | scale=%.2fx]: SIA cells=%d (firn=%d, tongue=%d, moraine=%d, cliffs=%d, collisions=%d, maxH=%.1fb, %.2fms) + %d ice-shove lakes",
				macro.macroX, macro.macroZ, macro.profile.name(), BasinGlacierSystem.wallHeightScale,
				sia.glacierCellCount, sia.firnCellCount, sia.tongueCellCount, sia.moraineCellCount, sia.calvingCellCount, sia.collisionCellCount, sia.maxThickness, sia.computeNanos / 1_000_000.0,
				finalShoveCount
		)), false);
		if (sia.computeNanos > 0L) {
			long tHits = SiaTerrainTileCache.getCacheHits();
			long tMiss = SiaTerrainTileCache.getCacheMisses();
			long tTot = tHits + tMiss;
			double hitPct = tTot > 0L ? (tHits * 100.0 / tTot) : 0.0;
			String perfLine = String.format(
					"  perf: total=%.2fms (tiles=%.2f, setup=%.2f, sia=%.2f, impound=%.2f, post=%.2f) | tileCache=%d/%d (%.0f%% hit)",
					sia.computeNanos / 1_000_000.0,
					sia.sampleNanos / 1_000_000.0,
					sia.setupNanos / 1_000_000.0,
					sia.siaLoopNanos / 1_000_000.0,
					sia.impoundNanos / 1_000_000.0,
					sia.postNanos / 1_000_000.0,
					tHits, tTot, hitPct
			);
			source.sendSuccess(() -> Component.literal(perfLine), false);
		}

		int idx = 0;
		// Wypisz informacje o głównym polu lodowcowym SIA i ewentualnym klifie cielenia
		if (!sia.isEmpty() && sia.glacierCellCount > 0) {
			idx++;
			int areaBlocks = sia.glacierCellCount * SiaGlacierField.CELL_SIZE * SiaGlacierField.CELL_SIZE;
			String siaLine = String.format(
					"  #%d [SIA] peak@(%d, %d, %d) maxH=%.1fb topY=%d area~%db^2 (firn=%d / tongue=%d)",
					idx, sia.samplePeakX, sia.samplePeakY, sia.samplePeakZ,
					sia.maxThickness, sia.maxTopY, areaBlocks, sia.firnCellCount, sia.tongueCellCount
			);
			source.sendSuccess(() -> Component.literal(siaLine), false);
			if (sia.hasCalvingCliff()) {
				String cliffLine = String.format(
						"      calving cliff @ (%d, %d, %d) (%d cliff cells)",
						sia.sampleCliffX, sia.sampleCliffY, sia.sampleCliffZ, sia.calvingCellCount
				);
				source.sendSuccess(() -> Component.literal(cliffLine), false);
			}
			if (sia.hasCollisionThrust()) {
				String collLine = String.format(
						"      collision thrust cliff @ (%d, %d, %d) (%d collision cells)",
						sia.sampleCollisionX, sia.sampleCollisionY, sia.sampleCollisionZ, sia.collisionCellCount
				);
				source.sendSuccess(() -> Component.literal(collLine), false);
			}
			if (sia.hasImpoundedLakes()) {
				String impoundLine = String.format(
						"      ice-dammed lake @ (%d, Y=%d, %d) (%d impounded cells)",
						sia.sampleImpoundX, sia.sampleImpoundY, sia.sampleImpoundZ, sia.impoundedCellCount
				);
				source.sendSuccess(() -> Component.literal(impoundLine), false);
			}
			GlacialHydrologyData hydro = sia.hydrology;
			if (!hydro.isEmpty()) {
				String hydroLine = String.format(
						"      3D hydrology: %d conduits (supra=%d, englacial=%d, subglacial=%d, proglacial=%d)",
						hydro.conduits.length, hydro.supraglacialCount, hydro.englacialCount, hydro.subglacialCount, hydro.proglacialCount
				);
				source.sendSuccess(() -> Component.literal(hydroLine), false);
				int shown = Math.min(6, hydro.conduits.length);
				for (int hi = 0; hi < shown; hi++) {
					GlacialConduit c = hydro.conduits[hi];
					String cLine = String.format(
							"        - %s outlet@(%d, %d, %d) nodes=%d flux=%.1f",
							c.kind.name(), c.outletX, c.outletY, c.outletZ, c.nodeX.length, c.peakFlux
					);
					source.sendSuccess(() -> Component.literal(cLine), false);
				}
			}
		}

		// Wypisz wszystkie jeziora ze spiętrzeniami lodu brzegowego (torosami)
		for (int i = 0; i < macro.lakeGlaciers.length; i++) {
			BasinGlacierPlan plan = macro.lakeGlaciers[i];
			if (plan == null) continue;
			idx++;
			LakeBasinData lake = plan.lake;
			int cliffX = Math.round(plan.centroidX + plan.pushDirX * plan.frontProj);
			int cliffZ = Math.round(plan.centroidZ + plan.pushDirZ * plan.frontProj);
			String line = String.format(
					"  #%d [SHOVE] %s @ center(%d, %d, %d) rim(%d, %d) wall~%.0fb dir=(%.2f, %.2f)",
					idx,
					plan.mode.name(),
					lake.startX, lake.waterLevel, lake.startZ,
					cliffX, cliffZ,
					plan.wallHeight,
					plan.pushDirX, plan.pushDirZ
			);
			source.sendSuccess(() -> Component.literal(line), false);
		}

		// Gdy bieżący region Macro nie ma lodowców, podpowiedz najbliższe w sąsiedztwie 3x3
		if (idx == 0) {
			int nearbyFound = 0;
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					if (dx == 0 && dz == 0) continue;
					MacroRegion nb = MacroRegion.getOrCompute(regionCtx, macro.macroX + dx, macro.macroZ + dz);
					SiaGlacierField nbSia = nb.siaGlacier;
					if (!nbSia.isEmpty() && nbSia.glacierCellCount > 0) {
						nearbyFound++;
						int tx = nbSia.hasCalvingCliff() ? nbSia.sampleCliffX : nbSia.samplePeakX;
						int ty = nbSia.hasCalvingCliff() ? nbSia.sampleCliffY : nbSia.samplePeakY;
						int tz = nbSia.hasCalvingCliff() ? nbSia.sampleCliffZ : nbSia.samplePeakZ;
						int dist = (int) Math.hypot(tx - pos.getX(), tz - pos.getZ());
						String tag = nbSia.hasCalvingCliff() ? "SIA+CLIFF" : "SIA";
						String msg = String.format(
								"  nearby [%s] @ (%d, %d, %d) ~%db away (maxH=%.1fb, cells=%d)",
								tag, tx, ty, tz, dist, nbSia.maxThickness, nbSia.glacierCellCount
						);
						source.sendSuccess(() -> Component.literal(msg), false);
					}
					for (int i = 0; i < nb.lakeGlaciers.length; i++) {
						BasinGlacierPlan p = nb.lakeGlaciers[i];
						if (p == null) continue;
						nearbyFound++;
						int fx = Math.round(p.centroidX + p.pushDirX * p.frontProj);
						int fz = Math.round(p.centroidZ + p.pushDirZ * p.frontProj);
						int dist = (int) Math.hypot(fx - pos.getX(), fz - pos.getZ());
						String msg = String.format(
								"  nearby [SHOVE] %s @ (%d, %d, %d) ~%db away (wall~%.0fb)",
								p.mode.name(), fx, p.baseLevel, fz, dist, p.wallHeight
						);
						source.sendSuccess(() -> Component.literal(msg), false);
					}
				}
			}
			if (nearbyFound == 0) {
				source.sendSuccess(() -> Component.literal("  (No glaciers in surrounding 3x3 Macros — try /locate biome minecraft:frozen_peaks or snowy_slopes)"), false);
			}
		}
		return Command.SINGLE_SUCCESS;
	}

	/** Obsługuje {@code /outflow glacier scale <multiplier>}: ustawia mnożnik wysokości lodowców i czyści cache. */
	static int setGlacierScale(CommandContext<CommandSourceStack> ctx) {
		float mult = FloatArgumentType.getFloat(ctx, "multiplier");
		BasinGlacierSystem.setWallHeightScale(mult);
		ctx.getSource().sendSuccess(
				() -> Component.literal(String.format(
						"[Outflow Glaciers] Glacier thickness & wall scale set to %.2fx (caches cleared for newly generated chunks).",
						BasinGlacierSystem.wallHeightScale
				)),
				false
		);
		return Command.SINGLE_SUCCESS;
	}
}
