package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.config.ScalePreset;
import com.mojang.brigadier.arguments.FloatArgumentType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerLevel;

/**
 * Rejestracja drzewa komend diagnostycznych i strojących {@code /outflow} w Fabric API.
 *
 * <p>Poszczególne grupy podkomend obsługują wyspecjalizowane klasy:
 * {@link RegionDiagnosticCommand}, {@link GlacierDiagnosticCommand}, {@link RiverDiagnosticCommand}
 * oraz {@link ConfigDiagnosticCommand}.
 */
public final class OutflowRegionCommand {
	private OutflowRegionCommand() {
	}

	/** Rejestruje drzewo komend {@code /outflow} w systemie komend Fabric API. */
	public static void register() {
		CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
				dispatcher.register(
						Commands.literal("outflow")
								.then(Commands.literal("config")
										.executes(ConfigDiagnosticCommand::showConfig)
										.then(Commands.literal("reload")
												.executes(ConfigDiagnosticCommand::reloadConfig))
										.then(Commands.literal("preset")
												.then(Commands.literal("auto")
														.executes(ctx -> ConfigDiagnosticCommand.setPreset(ctx, ScalePreset.AUTO)))
												.then(Commands.literal("vanilla")
														.executes(ctx -> ConfigDiagnosticCommand.setPreset(ctx, ScalePreset.VANILLA)))
												.then(Commands.literal("medium")
														.executes(ctx -> ConfigDiagnosticCommand.setPreset(ctx, ScalePreset.MEDIUM)))
												.then(Commands.literal("large")
														.executes(ctx -> ConfigDiagnosticCommand.setPreset(ctx, ScalePreset.LARGE)))
												.then(Commands.literal("mega")
														.executes(ctx -> ConfigDiagnosticCommand.setPreset(ctx, ScalePreset.MEGA)))))
								.then(Commands.literal("region")
										.executes(RegionDiagnosticCommand::showSummary)
										.then(Commands.literal("lakes")
												.executes(RegionDiagnosticCommand::showLakes))
										.then(Commands.literal("portals")
												.executes(RegionDiagnosticCommand::showPortals))
										.then(Commands.literal("clear")
												.executes(RegionDiagnosticCommand::clearCaches)))
								.then(Commands.literal("glacier")
										.executes(GlacierDiagnosticCommand::showGlaciers)
										.then(Commands.literal("scale")
												.then(Commands.argument("multiplier", FloatArgumentType.floatArg(0.25f, 3.0f))
														.executes(GlacierDiagnosticCommand::setGlacierScale))))
								.then(Commands.literal("river")
										.executes(RiverDiagnosticCommand::showRivers)
										.then(Commands.literal("on")
												.executes(ctx -> RiverDiagnosticCommand.setRiversEnabled(ctx, true)))
										.then(Commands.literal("off")
												.executes(ctx -> RiverDiagnosticCommand.setRiversEnabled(ctx, false)))
										.then(Commands.literal("toggle")
												.executes(ctx -> RiverDiagnosticCommand.setRiversEnabled(ctx, !RegionProfile.ENABLE_RIVERS))))
				)
		);
	}

	/** Buduje kontekst zapytań {@link RegionPos.RegionContext} na podstawie bieżącego wymiaru serwera. */
	static RegionPos.RegionContext buildContext(ServerLevel level) {
		return RegionPos.RegionContext.of(
				level.registryAccess(),
				level,
				level.getChunkSource().getGenerator(),
				level.getChunkSource().randomState(),
				level.getSeed()
		);
	}
}
