package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.worldgen.feature.AlpineTarnFeature;
import com.k8bus.outflow.worldgen.feature.OutflowRiverSystem;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.context.CommandContext;
import java.util.List;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

/**
 * Komendy diagnostyczne i strojące dostępne w grze:
 * <ul>
 *   <li>{@code /outflow region} — podsumowanie poziomów Peta / Mega / Macro / Nano oraz czasy obliczeń</li>
 *   <li>{@code /outflow region lakes} — lista wszystkich jezior w bieżącym regionie Macro wraz z ich {@link CryoRegime}</li>
 *   <li>{@code /outflow region portals} — portale graniczne na krawędziach bieżącego regionu Macro</li>
 *   <li>{@code /outflow region clear} — wyczyszczenie wszystkich pamięci podręcznych regionów, jezior i lodowców</li>
 *   <li>{@code /outflow glacier} — inspekcja aktywnych alpejskich lodowców SIA, ich 3D hydrologii (supraglacjalnej, englacjalnej, podglacjalnej) oraz torosów</li>
 *   <li>{@code /outflow glacier scale <0.25..3.0>} — zmiana w locie mnożnika grubości lodowców i wysokości torosów</li>
 *   <li>{@code /outflow river} — inspekcja regionalnych rzek, meandrów przybrzeżnych (Y=63/64 -> ocean Y=62) oraz kanałów glacjalnych</li>
 *   <li>{@code /outflow river on|off|toggle} — tymczasowe włączanie/wyłączanie wszystkich rzek Outflow (z czyszczeniem cache)</li>
 * </ul>
 */
public final class OutflowRegionCommand {
	/** Klasa narzędziowa — brak możliwości tworzenia instancji. */
	private OutflowRegionCommand() {
	}

	/** Rejestruje drzewo komend {@code /outflow} w systemie komend Fabric API. */
	public static void register() {
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
				dispatcher.register(
						Commands.literal("outflow")
								.then(Commands.literal("region")
										.executes(OutflowRegionCommand::showSummary)
										.then(Commands.literal("lakes")
												.executes(OutflowRegionCommand::showLakes))
										.then(Commands.literal("portals")
												.executes(OutflowRegionCommand::showPortals))
										.then(Commands.literal("clear")
												.executes(OutflowRegionCommand::clearCaches)))
								.then(Commands.literal("glacier")
										.executes(OutflowRegionCommand::showGlaciers)
										.then(Commands.literal("scale")
												.then(Commands.argument("multiplier", FloatArgumentType.floatArg(0.25f, 3.0f))
														.executes(OutflowRegionCommand::setGlacierScale))))
								.then(Commands.literal("river")
										.executes(OutflowRegionCommand::showRivers)
										.then(Commands.literal("on")
												.executes(ctx -> setRiversEnabled(ctx, true)))
										.then(Commands.literal("off")
												.executes(ctx -> setRiversEnabled(ctx, false)))
										.then(Commands.literal("toggle")
												.executes(ctx -> setRiversEnabled(ctx, !RegionProfile.ENABLE_RIVERS))))
				)
		);
	}

	/** Buduje kontekst zapytań {@link RegionPos.RegionContext} na podstawie bieżącego wymiaru serwera. */
	private static RegionPos.RegionContext buildContext(ServerLevel level) {
		return RegionPos.RegionContext.of(
				level.registryAccess(),
				level,
				level.getChunkSource().getGenerator(),
				level.getChunkSource().randomState(),
				level.getSeed()
		);
	}

	/** Obsługuje {@code /outflow region}: wypisuje podsumowanie Mega, Macro i Nano w pozycji wykonującego. */
	private static int showSummary(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		ServerLevel level = source.getLevel();
		BlockPos pos = BlockPos.containing(source.getPosition());
		RegionPos.RegionContext regionCtx = buildContext(level);

		String summary = OutflowRegions.formatDebugSummary(regionCtx, pos.getX(), pos.getZ());
		for (String line : summary.split("\n")) {
			source.sendSuccess(() -> Component.literal(line), false);
		}
		return Command.SINGLE_SUCCESS;
	}

	/** Obsługuje {@code /outflow region lakes}: wypisuje wszystkie jeziora wykryte w bieżącym regionie Macro. */
	private static int showLakes(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		ServerLevel level = source.getLevel();
		BlockPos pos = BlockPos.containing(source.getPosition());
		RegionPos.RegionContext regionCtx = buildContext(level);

		MacroRegion macro = OutflowRegions.getMacroAtBlock(regionCtx, pos.getX(), pos.getZ());
		AlpineTarnFeature.LakeBasinData[] lakes = macro.lakes;
		source.sendSuccess(() -> Component.literal(String.format(
				"[Outflow Lakes] Macro (%d, %d) [%s]: %d lakes across %d/%d Nano tiles",
				macro.macroX, macro.macroZ, macro.profile.name(),
				lakes.length, macro.lakeNanoCount, macro.profile.nanosPerMacroCount
		)), false);

		for (int i = 0; i < lakes.length; i++) {
			AlpineTarnFeature.LakeBasinData lake = lakes[i];
			CryoRegime regime = macro.lakeRegimes[i];
			BasinGlacierSystem.BasinGlacierPlan plan = macro.lakeGlaciers[i];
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

	/**
	 * Obsługuje {@code /outflow glacier}: wypisuje statystyki lodowców SIA i torosów w bieżącym regionie Macro,
	 * a jeśli ich brak, przeszukuje sąsiednie regiony Macro w siatce 3x3.
	 */
	private static int showGlaciers(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		ServerLevel level = source.getLevel();
		BlockPos pos = BlockPos.containing(source.getPosition());
		RegionPos.RegionContext regionCtx = buildContext(level);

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
			GlacialHydrologySystem.GlacialHydrologyData hydro = sia.hydrology;
			if (!hydro.isEmpty()) {
				String hydroLine = String.format(
						"      3D hydrology: %d conduits (supra=%d, englacial=%d, subglacial=%d, proglacial=%d)",
						hydro.conduits.length, hydro.supraglacialCount, hydro.englacialCount, hydro.subglacialCount, hydro.proglacialCount
				);
				source.sendSuccess(() -> Component.literal(hydroLine), false);
				int shown = Math.min(6, hydro.conduits.length);
				for (int hi = 0; hi < shown; hi++) {
					GlacialHydrologySystem.GlacialConduit c = hydro.conduits[hi];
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
			BasinGlacierSystem.BasinGlacierPlan plan = macro.lakeGlaciers[i];
			if (plan == null) continue;
			idx++;
			AlpineTarnFeature.LakeBasinData lake = plan.lake;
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
						BasinGlacierSystem.BasinGlacierPlan p = nb.lakeGlaciers[i];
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
	private static int setGlacierScale(CommandContext<CommandSourceStack> ctx) {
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

	/** Obsługuje {@code /outflow region portals}: wypisuje wszystkie portale graniczne na krawędziach bieżącego Macro. */
	private static int showPortals(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		ServerLevel level = source.getLevel();
		BlockPos pos = BlockPos.containing(source.getPosition());
		RegionPos.RegionContext regionCtx = buildContext(level);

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

	/**
	 * Obsługuje {@code /outflow river}: wypisuje wszystkie rzeki regionalne, meandry przybrzeżne (Y=63/64 -> ocean Y=62)
	 * oraz kanały hydrologii glacjalnej w bieżącym (lub sąsiednich 3x3) regionie Macro.
	 */
	private static int showRivers(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		if (!RegionProfile.ENABLE_RIVERS) {
			source.sendSuccess(
					() -> Component.literal("[Outflow Rivers] Rivers are currently DISABLED (RegionProfile.ENABLE_RIVERS = false). Peta/Mega/Macro regions, lakes, and glaciers remain active. Use /outflow river on to re-enable."),
					false
			);
			return Command.SINGLE_SUCCESS;
		}
		ServerLevel level = source.getLevel();
		BlockPos pos = BlockPos.containing(source.getPosition());
		RegionPos.RegionContext regionCtx = buildContext(level);

		MacroRegion macro = OutflowRegions.getMacroAtBlock(regionCtx, pos.getX(), pos.getZ());
		RegionalRiverSystem.RegionalRiver[] rivers = macro.regionalRivers;
		OutflowRiverSystem.OutflowRiverData[] outflowRivers = macro.lakeWaterworks.rivers();
		GlacialHydrologySystem.GlacialHydrologyData hydro = macro.siaGlacier.hydrology;

		source.sendSuccess(() -> Component.literal(String.format(
				"[Outflow Rivers] Macro (%d, %d) [%s]: %d regional rivers, %d outflow rivers, %d glacial conduits (sup=%d, eng=%d, sub=%d, pro=%d)",
				macro.macroX, macro.macroZ, macro.profile.name(),
				rivers.length, outflowRivers.length, hydro.conduits.length,
				hydro.supraglacialCount, hydro.englacialCount, hydro.subglacialCount, hydro.proglacialCount
		)), false);

		int listed = 0;
		for (int i = 0; i < rivers.length; i++) {
			RegionalRiverSystem.RegionalRiver r = rivers[i];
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
			OutflowRiverSystem.OutflowRiverData r = outflowRivers[i];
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
			GlacialHydrologySystem.GlacialConduit c = hydro.conduits[i];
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
						RegionalRiverSystem.RegionalRiver r = nb.regionalRivers[0];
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
						OutflowRiverSystem.OutflowRiverData r = nb.lakeWaterworks.rivers()[0];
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
	private static int setRiversEnabled(CommandContext<CommandSourceStack> ctx, boolean enabled) {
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

	/** Obsługuje {@code /outflow region clear}: unieważnia wszystkie pamięci podręczne systemu regionów. */
	private static int clearCaches(CommandContext<CommandSourceStack> ctx) {
		OutflowRegions.clearAllCaches();
		ctx.getSource().sendSuccess(
				() -> Component.literal("[Outflow Regions] Cleared Peta, Mega, Macro, Nano, SIA Glacier, and Lake caches."),
				false
		);
		return Command.SINGLE_SUCCESS;
	}
}
