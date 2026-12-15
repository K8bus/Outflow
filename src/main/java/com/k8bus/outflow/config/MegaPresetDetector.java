package com.k8bus.outflow.config;

import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * Centralny detektor presetu skali ({@code VANILLA} vs {@code MEGA}) współdzielony przez
 * {@code RegionProfile} i {@code BasinProfileResolver}.
 *
 * <p>W trybie {@link ScalePreset#AUTO} automatycznie aktywuje preset {@code MEGA}, jeśli wykryje:
 * <ul>
 *   <li>załadowany mod Fabric z listy {@code autoDetectMega.modIds} (Tectonic, Lithosphere, Terratonic,
 *       JJ Thunder To The Max oraz ewentualne własne wpisy),</li>
 *   <li>aktywny datapack serwera, którego identyfikator zawiera słowo kluczowe z {@code datapackKeywords},</li>
 *   <li>przestrzeń nazw w rejestrach {@code density_function}, {@code noise_settings} lub {@code biome}
 *       pasującą do {@code datapackKeywords},</li>
 *   <li>lub podniesioną wysokość wymiaru Overworld ({@code height >= megaMinWorldHeight}, np. JJ Thunder To The Max).</li>
 * </ul>
 */
public final class MegaPresetDetector {
	/** Wynik rozstrzygnięcia presetu wraz z czytelnym powodem do logów i komend diagnostycznych. */
	public record DetectionResult(RegionProfile profile, String reason) {
		public boolean mega() {
			return profile.isMegaGrid();
		}

		public String presetName() {
			return profile.name();
		}
	}

	private static final ResourceKey<DimensionType> OVERWORLD_DIMENSION_TYPE = ResourceKey.create(
			Registries.DIMENSION_TYPE,
			Identifier.fromNamespaceAndPath("minecraft", "overworld")
	);

	private static volatile List<String> activeDatapackIds = List.of();
	private static volatile long cachedSeed = Long.MIN_VALUE;
	private static volatile int cachedConfigGen = -1;
	private static volatile DetectionResult cachedResult = new DetectionResult(RegionProfile.VANILLA, "default");
	private static volatile int lastLoggedGen = -1;
	private static volatile long lastLoggedSeed = Long.MIN_VALUE;

	private MegaPresetDetector() {
	}

	/**
	 * Zapisuje listę identyfikatorów aktywnych paczek danych serwera (np. {@code file/JJThunder_To_The_Max.zip})
	 * przy starcie serwera lub przeładowaniu datapacków i unieważnia cache detekcji.
	 */
	public static void updateActiveDatapacks(Collection<String> selectedPackIds) {
		if (selectedPackIds == null || selectedPackIds.isEmpty()) {
			activeDatapackIds = List.of();
		} else {
			activeDatapackIds = selectedPackIds.stream()
					.filter(id -> id != null && !id.isBlank())
					.map(id -> id.toLowerCase(Locale.ROOT))
					.toList();
		}
		invalidateCache();
	}

	/** Unieważnia zapamiętany wynik detekcji (np. po przeładowaniu konfiguracji lub zmianie presetu). */
	public static void invalidateCache() {
		cachedSeed = Long.MIN_VALUE;
		cachedConfigGen = -1;
		lastLoggedGen = -1;
	}

	/** Zwraca ostatni rozstrzygnięty wynik detekcji (do diagnostyki bez ponownego skanowania rejestrów). */
	public static DetectionResult lastResult() {
		return cachedResult;
	}

	/**
	 * Rozstrzyga, czy dla podanego świata należy użyć presetu {@code MEGA} czy {@code VANILLA},
	 * buforując wynik dla pary {@code (seed, configGeneration)}.
	 */
	public static DetectionResult resolve(HolderGetter.Provider registryAccess, long seed) {
		int gen = OutflowConfig.generation();
		if (seed == cachedSeed && gen == cachedConfigGen) {
			return cachedResult;
		}
		DetectionResult computed = compute(registryAccess);
		cachedResult = computed;
		cachedSeed = seed;
		cachedConfigGen = gen;

		if (lastLoggedGen != gen || lastLoggedSeed != seed) {
			lastLoggedGen = gen;
			lastLoggedSeed = seed;
			Outflow.LOGGER.info(
					"[Outflow] Active scale preset: {} ({}).",
					computed.presetName(), computed.reason()
			);
		}
		return computed;
	}

	/** Wylicza wynik detekcji na podstawie aktualnego {@link MainConfig}, załadowanych modów, datapacków i rejestrów. */
	private static DetectionResult compute(HolderGetter.Provider registryAccess) {
		MainConfig cfg = OutflowConfig.main();
		if (cfg.preset == ScalePreset.VANILLA) {
			return new DetectionResult(RegionProfile.VANILLA, "config preset=VANILLA");
		}
		if (cfg.preset == ScalePreset.MEDIUM) {
			return new DetectionResult(RegionProfile.MEDIUM, "config preset=MEDIUM");
		}
		if (cfg.preset == ScalePreset.LARGE) {
			return new DetectionResult(RegionProfile.LARGE, "config preset=LARGE");
		}
		if (cfg.preset == ScalePreset.MEGA) {
			return new DetectionResult(RegionProfile.MEGA, "config preset=MEGA");
		}

		MainConfig.AutoDetectMega detect = cfg.autoDetectMega;
		if (detect == null || !detect.enabled) {
			return new DetectionResult(RegionProfile.VANILLA, "AUTO (auto-detect disabled)");
		}

		// 1. Sprawdzenie załadowanych modów Fabric (Tectonic, Lithosphere, Terratonic, JJ Thunder To The Max, ...)
		String matchedMod = findLoadedMegaMod(detect.modIds);
		if (matchedMod != null) {
			RegionProfile target = classifyTerrainScale(matchedMod, registryAccess, detect);
			return new DetectionResult(target, "AUTO detected mod '" + matchedMod + "'");
		}

		// 2. Sprawdzenie aktywnych datapacków serwera (np. file/JJThunder_To_The_Max.zip, file/Terratonic.zip)
		String matchedPack = findMatchingDatapack(detect.datapackKeywords);
		if (matchedPack != null) {
			RegionProfile target = classifyTerrainScale(matchedPack, registryAccess, detect);
			return new DetectionResult(target, "AUTO detected datapack '" + matchedPack + "'");
		}

		// 3. Sprawdzenie przestrzeni nazw w rejestrach worldgenu (density_function, noise_settings, biome)
		if (registryAccess != null) {
			String matchedNs = findMatchingRegistryNamespace(registryAccess, detect.datapackKeywords);
			if (matchedNs != null) {
				RegionProfile target = classifyTerrainScale(matchedNs, registryAccess, detect);
				return new DetectionResult(target, "AUTO detected worldgen namespace '" + matchedNs + "'");
			}

			// 4. Fallback po wysokości wymiaru Overworld (np. JJ Thunder To The Max, Amplified itp.)
			if (detect.detectByWorldHeight) {
				Optional<Integer> overworldHeight = readOverworldHeight(registryAccess);
				if (overworldHeight.isPresent()) {
					int h = overworldHeight.get();
					if (h >= detect.megaMinWorldHeight) {
						return new DetectionResult(
								RegionProfile.MEGA,
								"AUTO detected extended Overworld height=" + h
										+ " (>=" + detect.megaMinWorldHeight + ")"
						);
					}
					if (h >= Math.min(detect.megaMinWorldHeight, 576)) {
						return new DetectionResult(
								RegionProfile.LARGE,
								"AUTO detected large Overworld height=" + h
						);
					}
					if (h >= 448) {
						return new DetectionResult(
								RegionProfile.MEDIUM,
								"AUTO detected raised Overworld height=" + h
						);
					}
				}
			}
		}

		return new DetectionResult(RegionProfile.VANILLA, "AUTO (no mega terrain generator detected)");
	}

	private static RegionProfile classifyTerrainScale(
			String identifier,
			HolderGetter.Provider registryAccess,
			MainConfig.AutoDetectMega detect
	) {
		String lower = identifier.toLowerCase(Locale.ROOT);
		if (lower.contains("lithosphere") || lower.contains("jjthunder")) {
			return RegionProfile.MEGA;
		}
		if (detect.detectByWorldHeight && registryAccess != null) {
			Optional<Integer> h = readOverworldHeight(registryAccess);
			if (h.isPresent() && h.get() >= detect.megaMinWorldHeight) {
				return RegionProfile.MEGA;
			}
		}
		if (lower.contains("tectonic") || lower.contains("terratonic")) {
			return RegionProfile.LARGE;
		}
		return RegionProfile.MEGA;
	}

	private static String findLoadedMegaMod(List<String> targetModIds) {
		if (targetModIds == null || targetModIds.isEmpty()) {
			return null;
		}
		FabricLoader loader = FabricLoader.getInstance();
		// Szybka ścieżka bezpośredniego odpytania FabricLoader
		for (String id : targetModIds) {
			if (loader.isModLoaded(id)) {
				return id;
			}
		}
		// Dodatkowe dopasowanie z normalizacją '-' <-> '_' oraz porównaniem bez wielkości liter
		for (ModContainer container : loader.getAllMods()) {
			String loadedId = container.getMetadata().getId().toLowerCase(Locale.ROOT);
			String loadedNorm = loadedId.replace('-', '_');
			for (String target : targetModIds) {
				String targetNorm = target.replace('-', '_');
				if (loadedId.equals(target) || loadedNorm.equals(targetNorm)) {
					return loadedId;
				}
			}
		}
		return null;
	}

	private static String findMatchingDatapack(List<String> keywords) {
		if (keywords == null || keywords.isEmpty()) {
			return null;
		}
		List<String> packs = activeDatapackIds;
		for (int i = 0; i < packs.size(); i++) {
			String packId = packs.get(i);
			String compact = packId.replace("_", "").replace("-", "").replace(" ", "");
			for (int k = 0; k < keywords.size(); k++) {
				String kw = keywords.get(k);
				String kwCompact = kw.replace("_", "").replace("-", "").replace(" ", "");
				if (packId.contains(kw) || (!kwCompact.isEmpty() && compact.contains(kwCompact))) {
					return packId;
				}
			}
		}
		return null;
	}

	private static String findMatchingRegistryNamespace(HolderGetter.Provider registryAccess, List<String> keywords) {
		if (keywords == null || keywords.isEmpty()) {
			return null;
		}
		String match = scanRegistryNamespace(registryAccess, Registries.DENSITY_FUNCTION, keywords);
		if (match != null) {
			return match;
		}
		match = scanRegistryNamespace(registryAccess, Registries.NOISE_SETTINGS, keywords);
		if (match != null) {
			return match;
		}
		return scanRegistryNamespace(registryAccess, Registries.BIOME, keywords);
	}

	private static <T> String scanRegistryNamespace(
			HolderGetter.Provider registryAccess,
			ResourceKey<Registry<T>> registryKey,
			List<String> keywords
	) {
		Optional<? extends HolderGetter<T>> getterOpt = registryAccess.lookup(registryKey);
		if (getterOpt.isEmpty() || !(getterOpt.get() instanceof HolderLookup<T> lookup)) {
			return null;
		}
		for (ResourceKey<T> key : (Iterable<ResourceKey<T>>) () -> lookup.listElementIds().iterator()) {
			String ns = key.identifier().getNamespace().toLowerCase(Locale.ROOT);
			if ("minecraft".equals(ns) || "outflow".equals(ns)) {
				continue;
			}
			for (int i = 0; i < keywords.size(); i++) {
				String kw = keywords.get(i);
				if (ns.equals(kw) || ns.contains(kw)) {
					return ns;
				}
			}
		}
		return null;
	}

	private static Optional<Integer> readOverworldHeight(HolderGetter.Provider registryAccess) {
		return registryAccess.lookup(Registries.DIMENSION_TYPE)
				.flatMap(reg -> reg.get(OVERWORLD_DIMENSION_TYPE))
				.map(holder -> holder.value().height());
	}
}
