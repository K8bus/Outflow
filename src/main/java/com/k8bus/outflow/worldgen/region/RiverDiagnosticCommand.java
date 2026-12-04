package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.worldgen.glacier.hydrology.GlacialConduit;
import com.k8bus.outflow.worldgen.glacier.hydrology.GlacialHydrologyData;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverData;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiver;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

/**
 * Handlery podkomend {@code /outflow river}: inspekcja rzek regionalnych, odpływowych
 * i kanałów glacjalnych oraz przełączanie aktywności rzek w locie.
 */
final class RiverDiagnosticCommand {
	private RiverDiagnosticCommand() {
	}

	/**
	 * Obsługuje {@code /outflow river}: wypisuje wszystkie rzeki regionalne, meandry przybrzeżne (Y=63/64 -> ocean Y=62)
	 * oraz kanały hydrologii glacjalnej w bieżącym (lub sąsiednich 3x3) regionie Macro.
	 */
	static int showRivers(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		if (!RegionProfile.ENABLE_RIVERS) {
			source.sendSuccess(
					() -> Component.literal("[Outflow Rivers] Rivers are DISABLED in code in this build (RegionProfile.ENABLE_RIVERS = false). Peta/Mega/Macro regions, lakes, and glaciers remain active."),
					false
			);
			return Command.SINGLE_SUCCESS;
		}
		ServerLevel level = source.getLevel();
		BlockPos pos = BlockPos.containing(source.getPosition());
		RegionPos.RegionContext regionCtx = OutflowRegionCommand.buildContext(level);

		MacroRegion macro = OutflowRegions.getMacroAtBlock(regionCtx, pos.getX(), pos.getZ());
		RegionalRiver[] rivers = macro.regionalRivers;
		OutflowRiverData[] outflowRivers = macro.lakeWaterworks.rivers();
		GlacialHydrologyData hydro = macro.siaGlacier.hydrology;

		source.sendSuccess(() -> Component.literal(String.format(
				"[Outflow Rivers] Macro (%d, %d) [%s]: %d regional rivers, %d outflow rivers, %d glacial conduits (sup=%d, eng=%d, sub=%d, pro=%d)",
				macro.macroX, macro.macroZ, macro.profile.name(),
				rivers.length, outflowRivers.length, hydro.conduits.length,
				hydro.supraglacialCount, hydro.englacialCount, hydro.subglacialCount, hydro.proglacialCount
		)), false);

		int listed = 0;
		for (int i = 0; i < rivers.length; i++) {
			RegionalRiver r = rivers[i];
			listed++;
			int last = r.nodeX.length - 1;
			String baseTag = r.isLakeOutflow
					? "LAKE_SPILLOVER"
					: (r.isOxbow ? "OXBOW" : (r.isCoastalMeander ? "COASTAL_MEANDER" : "REGIONAL"));
			String tags = baseTag
					+ (r.reachesOcean ? "+OCEAN_Y62" : "");
			String line = String.format(
					"  #%d [%s] start(%d, Y=%d, %d) -> end(%d, Y=%d, %d) nodes=%d maxHW=%.1fb flux=%.1f",
					listed, tags,
					Math.round(r.nodeX[0]), r.waterY[0], Math.round(r.nodeZ[0]),
					Math.round(r.nodeX[last]), r.waterY[last], Math.round(r.nodeZ[last]),
					r.nodeX.length, r.halfWidth[last], r.peakFlux
			);
			source.sendSuccess(() -> Component.literal(line), false);
		}

		for (int i = 0; i < outflowRivers.length; i++) {
			OutflowRiverData r = outflowRivers[i];
			listed++;
			int last = r.nodeX.length - 1;
			String line = String.format(
					"  #%d [OUTFLOW] start(%d, Y=%d, %d) -> end(%d, Y=%d, %d) nodes=%d falls=%d",
					listed,
					Math.round(r.nodeX[0]), r.waterY[0], Math.round(r.nodeZ[0]),
					Math.round(r.nodeX[last]), r.waterY[last], Math.round(r.nodeZ[last]),
					r.nodeX.length, r.waterfallCount
			);
			source.sendSuccess(() -> Component.literal(line), false);
		}

		for (int i = 0; i < hydro.conduits.length; i++) {
			GlacialConduit c = hydro.conduits[i];
			listed++;
			String line = String.format(
					"  #%d [GLACIAL:%s] start(%d, %d, %d) -> outlet(%d, %d, %d) nodes=%d flux=%.1f",
					listed, c.kind.name(),
					Math.round(c.nodeX[0]), Math.round(c.nodeY[0]), Math.round(c.nodeZ[0]),
					c.outletX, c.outletY, c.outletZ,
					c.nodeX.length, c.peakFlux
			);
			source.sendSuccess(() -> Component.literal(line), false);
		}

		if (listed == 0) {
			int nearby = 0;
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					if (dx == 0 && dz == 0) continue;
					MacroRegion nb = MacroRegion.getOrCompute(regionCtx, macro.macroX + dx, macro.macroZ + dz);
					if (nb.regionalRivers.length > 0) {
						RegionalRiver r = nb.regionalRivers[0];
						int mid = r.nodeX.length / 2;
						int tx = Math.round(r.nodeX[mid]);
						int ty = r.waterY[mid];
						int tz = Math.round(r.nodeZ[mid]);
						int dist = (int) Math.hypot(tx - pos.getX(), tz - pos.getZ());
						nearby++;
						String baseTag = r.isLakeOutflow
								? "LAKE_SPILLOVER"
								: (r.isOxbow ? "OXBOW" : (r.isCoastalMeander ? "COASTAL_MEANDER" : "REGIONAL"));
						String tag = baseTag
								+ (r.reachesOcean ? "+OCEAN" : "");
						String msg = String.format(
								"  nearby [%s] @ (%d, %d, %d) ~%db away (%d rivers in Macro)",
								tag, tx, ty, tz, dist, nb.regionalRivers.length
						);
						source.sendSuccess(() -> Component.literal(msg), false);
					} else if (nb.lakeWaterworks.rivers().length > 0) {
						OutflowRiverData r = nb.lakeWaterworks.rivers()[0];
						int mid = r.nodeX.length / 2;
						int tx = Math.round(r.nodeX[mid]);
						int ty = r.waterY[mid];
						int tz = Math.round(r.nodeZ[mid]);
						int dist = (int) Math.hypot(tx - pos.getX(), tz - pos.getZ());
						nearby++;
						String msg = String.format(
								"  nearby [OUTFLOW] @ (%d, %d, %d) ~%db away (%d outflow rivers in Macro)",
								tx, ty, tz, dist, nb.lakeWaterworks.rivers().length
						);
						source.sendSuccess(() -> Component.literal(msg), false);
					}
				}
			}
			if (nearby == 0) {
				source.sendSuccess(() -> Component.literal("  (No rivers in surrounding 3x3 Macros — try larger watersheds, lakes or coastlines)"), false);
			}
		}
		return Command.SINGLE_SUCCESS;
	}

	/** Obsługuje {@code /outflow river on|off|toggle}: przełącza wszystkie rzeki Outflow i czyści cache. */
	static int setRiversEnabled(CommandContext<CommandSourceStack> ctx, boolean enabled) {
		if (!RegionProfile.ENABLE_RIVERS) {
			ctx.getSource().sendSuccess(
					() -> Component.literal("[Outflow Rivers] Rivers are disabled in code in this build (RegionProfile.ENABLE_RIVERS = false)."),
					false
			);
			return Command.SINGLE_SUCCESS;
		}
		RegionProfile.setRiversEnabled(enabled);
		ctx.getSource().sendSuccess(
				() -> Component.literal(String.format(
						"[Outflow Rivers] All custom rivers %s (RegionProfile.ENABLE_RIVERS = %s; caches cleared for newly generated chunks).",
						enabled ? "ENABLED" : "DISABLED",
						enabled
				)),
				false
		);
		return Command.SINGLE_SUCCESS;
	}
}
