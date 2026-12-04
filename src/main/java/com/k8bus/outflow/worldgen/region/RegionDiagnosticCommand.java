package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

/**
 * Handlery podkomend {@code /outflow region}: podsumowanie hierarchii, lista jezior,
 * lista portali granicznych oraz czyszczenie pamięci podręcznych.
 */
final class RegionDiagnosticCommand {
	private RegionDiagnosticCommand() {
	}

	/** Obsługuje {@code /outflow region}: wypisuje podsumowanie Peta, Mega, Macro i Nano w pozycji wykonującego. */
	static int showSummary(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		ServerLevel level = source.getLevel();
		BlockPos pos = BlockPos.containing(source.getPosition());
		RegionPos.RegionContext regionCtx = OutflowRegionCommand.buildContext(level);

		String summary = OutflowRegions.formatDebugSummary(regionCtx, pos.getX(), pos.getZ());
		for (String line : summary.split("\n")) {
			source.sendSuccess(() -> Component.literal(line), false);
		}
		return Command.SINGLE_SUCCESS;
	}

	/** Obsługuje {@code /outflow region lakes}: wypisuje wszystkie jeziora wykryte w bieżącym regionie Macro. */
	static int showLakes(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		ServerLevel level = source.getLevel();
		BlockPos pos = BlockPos.containing(source.getPosition());
		RegionPos.RegionContext regionCtx = OutflowRegionCommand.buildContext(level);

		MacroRegion macro = OutflowRegions.getMacroAtBlock(regionCtx, pos.getX(), pos.getZ());
		LakeBasinData[] lakes = macro.lakes;
		source.sendSuccess(() -> Component.literal(String.format(
				"[Outflow Lakes] Macro (%d, %d) [%s]: %d lakes across %d/%d Nano tiles",
				macro.macroX, macro.macroZ, macro.profile.name(),
				lakes.length, macro.lakeNanoCount, macro.profile.nanosPerMacroCount
		)), false);

		for (int i = 0; i < lakes.length; i++) {
			LakeBasinData lake = lakes[i];
			CryoRegime regime = macro.lakeRegimes[i];
			BasinGlacierPlan plan = macro.lakeGlaciers[i];
			int cellArea = (1 << lake.cellShift) * (1 << lake.cellShift);
			int approxArea = lake.basinCellCount * cellArea;
			String glacierInfo = plan != null
					? String.format(" | shove~%.0fb", plan.wallHeight)
					: "";
			String line = String.format(
					"  #%d @ (%d, %d, %d) [%s | %s%s] depth=%db, area~%db^2",
					i + 1,
					lake.startX, lake.waterLevel, lake.startZ,
					lake.archetype.name(),
					regime.name(),
					glacierInfo,
					lake.waterLevel - lake.minBasinY,
					approxArea
			);
			source.sendSuccess(() -> Component.literal(line), false);
		}
		return Command.SINGLE_SUCCESS;
	}

	/** Obsługuje {@code /outflow region portals}: wypisuje wszystkie portale graniczne na krawędziach bieżącego Macro. */
	static int showPortals(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		ServerLevel level = source.getLevel();
		BlockPos pos = BlockPos.containing(source.getPosition());
		RegionPos.RegionContext regionCtx = OutflowRegionCommand.buildContext(level);

		MacroRegion macro = OutflowRegions.getMacroAtBlock(regionCtx, pos.getX(), pos.getZ());
		List<BoundaryPortal> portals = macro.portals;
		source.sendSuccess(() -> Component.literal(String.format(
				"[Outflow Portals] Macro (%d, %d) [%s]: %d portals",
				macro.macroX, macro.macroZ, macro.profile.name(), portals.size()
		)), false);

		for (int i = 0; i < portals.size(); i++) {
			BoundaryPortal p = portals.get(i);
			String metric = p.kind() == BoundaryPortal.PortalKind.RIVER
					? String.format("wFlux=%.1f (~hw=%.1fb)", p.waterFlux(), p.estimatedRiverHalfWidth())
					: String.format("iFlux=%.1f (~wall=%.1fb)", p.iceFlux(), p.estimatedGlacierWallHeight(macro.profile));
			String line = String.format(
					"  #%d %s %s %s @ (%d, %d, %d) %s",
					i + 1,
					p.kind().name(),
					p.outgoing() ? "OUT" : "IN ",
					p.side().name(),
					p.blockX(), p.surfaceY(), p.blockZ(),
					metric
			);
			source.sendSuccess(() -> Component.literal(line), false);
		}
		return Command.SINGLE_SUCCESS;
	}

	/** Obsługuje {@code /outflow region clear}: unieważnia wszystkie pamięci podręczne systemu regionów. */
	static int clearCaches(CommandContext<CommandSourceStack> ctx) {
		OutflowRegions.clearAllCaches();
		ctx.getSource().sendSuccess(
				() -> Component.literal("[Outflow Regions] Cleared Peta, Mega, Macro, Nano, SIA Glacier, and Lake caches."),
				false
		);
		return Command.SINGLE_SUCCESS;
	}
}
