package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.config.FeatureConfig;
import com.k8bus.outflow.config.GlacierConfig;
import com.k8bus.outflow.config.LakeConfig;
import com.k8bus.outflow.config.MainConfig;
import com.k8bus.outflow.config.MegaPresetDetector;
import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.config.RiverConfig;
import com.k8bus.outflow.config.ScalePreset;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

/**
 * Handlery podkomend {@code /outflow config}: podgląd aktywnego presetu i mnożników skalarnych,
 * przeładowanie plików z {@code config/outflow/} w locie oraz zmiana presetu {@code AUTO/VANILLA/MEDIUM/LARGE/MEGA}.
 */
final class ConfigDiagnosticCommand {
	private ConfigDiagnosticCommand() {
	}

	/** Obsługuje {@code /outflow config}: wypisuje stan aktywnej konfiguracji i wykryty preset świata. */
	static int showConfig(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		ServerLevel level = source.getLevel();
		MegaPresetDetector.DetectionResult resolved = MegaPresetDetector.resolve(level.registryAccess(), level.getSeed());

		MainConfig main = OutflowConfig.main();
		GlacierConfig glaciers = OutflowConfig.glaciers();
		LakeConfig lakes = OutflowConfig.lakes();
		RiverConfig rivers = OutflowConfig.rivers();
		FeatureConfig features = OutflowConfig.features();

		String riverSummary = RegionProfile.ENABLE_RIVERS
				? String.format(
						"%s (regional=%s, legacyOutflow=%s, width=%.2fx, depth=%.2fx)",
						onOff(rivers.enabled), onOff(rivers.regionalRiversEnabled), onOff(rivers.legacyOutflowRiversEnabled),
						rivers.widthScale, rivers.depthScale
				)
				: "DISABLED (in code)";

		String summary = String.format(
				"[Outflow Config] dir=%s\n"
						+ "  Preset: configured=%s -> active=%s (%s)\n"
						+ "  Main: portalFluxScale=%.2fx, structureGuard=%s, removeMountainSprings=%s, workers=%s\n"
						+ "  Lakes: %s (density=%.2fx, depth=%.2fx, spacing=%.2fx)\n"
						+ "  Rivers: %s\n"
						+ "  Glaciers: %s (glacierWorld=%s, iceShoves=%s, hydro3D=%s, impound=%s, calving=%s, moulins=%s, wallScale=%.2fx, acc=%.2fx, elaOffset=%+.1fb, iceSmooth=%s, snowSmooth=%s)\n"
						+ "  Features: cliffs=%s (stripDepth=%d), iceFloes=%s (scale=%.2fx)",
				OutflowConfig.configDir(),
				main.preset.name(), resolved.presetName(), resolved.reason(),
				main.portalFluxScale, onOff(main.structureGuardEnabled), onOff(main.removeMountainWaterSprings),
				main.parallelWorkerThreads == 0 ? "AUTO" : Integer.toString(main.parallelWorkerThreads),
				onOff(lakes.enabled), lakes.densityScale, lakes.depthScale, lakes.spacingScale,
				riverSummary,
				onOff(glaciers.enabled), onOff(glaciers.glacierWorldEnabled), onOff(glaciers.iceShovesEnabled), onOff(RegionProfile.ENABLE_RIVERS && glaciers.glacialHydrologyEnabled),
				onOff(glaciers.iceDammedLakesEnabled), onOff(glaciers.calvingCliffsEnabled), onOff(glaciers.moulinsEnabled),
				glaciers.wallHeightScale, glaciers.accumulationScale, glaciers.elaOffsetBlocks,
				onOff(glaciers.iceLayerSmoothingEnabled), onOff(glaciers.snowSmoothingEnabled),
				onOff(features.cliffFaceEnabled), features.cliffStripDepth,
				onOff(features.iceFloesEnabled), features.iceFloeScale
		);
		source.sendSuccess(() -> Component.literal(summary), false);
		return Command.SINGLE_SUCCESS;
	}

	/** Obsługuje {@code /outflow config reload}: ponownie wczytuje pliki z {@code config/outflow/} i czyści cache. */
	static int reloadConfig(CommandContext<CommandSourceStack> ctx) {
		CommandSourceStack source = ctx.getSource();
		ServerLevel level = source.getLevel();
		OutflowConfig.reload();
		MegaPresetDetector.DetectionResult resolved = MegaPresetDetector.resolve(level.registryAccess(), level.getSeed());
		source.sendSuccess(
				() -> Component.literal(String.format(
						"[Outflow Config] Reloaded config/outflow/*.json — preset=%s -> %s (%s). Region caches cleared.",
						OutflowConfig.main().preset.name(), resolved.presetName(), resolved.reason()
				)),
				false
		);
		return Command.SINGLE_SUCCESS;
	}

	/** Obsługuje {@code /outflow config preset <auto|vanilla|medium|large|mega>}: zapisuje preset i czyści cache. */
	static int setPreset(CommandContext<CommandSourceStack> ctx, ScalePreset preset) {
		CommandSourceStack source = ctx.getSource();
		ServerLevel level = source.getLevel();
		OutflowConfig.setPreset(preset);
		MegaPresetDetector.DetectionResult resolved = MegaPresetDetector.resolve(level.registryAccess(), level.getSeed());
		source.sendSuccess(
				() -> Component.literal(String.format(
						"[Outflow Config] Saved preset=%s -> active=%s (%s). Region caches cleared for newly generated chunks.",
						preset.name(), resolved.presetName(), resolved.reason()
				)),
				false
		);
		return Command.SINGLE_SUCCESS;
	}

	private static String onOff(boolean flag) {
		return flag ? "ON" : "OFF";
	}
}
