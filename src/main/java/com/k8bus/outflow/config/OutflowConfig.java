package com.k8bus.outflow.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionProfile;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Zarządca konfiguracji Outflow zapisujący i wczytujący pliki JSON w standardowym katalogu
 * konfiguracyjnym Minecrafta ({@code config/outflow/}):
 * <ul>
 *   <li>{@code outflow.json} — konfiguracja główna (presety {@code AUTO/VANILLA/MEGA}, auto-detekcja, ochrona struktur, wątki),</li>
 *   <li>{@code glaciers.json} — lodowce SIA, torosy, hydrologia 3D, wygładzanie lodu i śniegu,</li>
 *   <li>{@code lakes.json} — jeziora Priority-Flood oraz ich skalarne mnożniki,</li>
 *   <li>{@code rivers.json} — rzeki regionalne/odpływowe oraz skalarne wymiary koryt,</li>
 *   <li>{@code features.json} — skalne klify oraz wielokątne kry lodowe.</li>
 * </ul>
 */
public final class OutflowConfig {
	private static final Gson GSON = new GsonBuilder()
			.setPrettyPrinting()
			.disableHtmlEscaping()
			.create();

	private static final String DIR_NAME = "outflow";
	private static final String MAIN_FILE = "outflow.json";
	private static final String GLACIERS_FILE = "glaciers.json";
	private static final String LAKES_FILE = "lakes.json";
	private static final String RIVERS_FILE = "rivers.json";
	private static final String FEATURES_FILE = "features.json";

	private static final AtomicInteger GENERATION = new AtomicInteger(0);

	private static volatile MainConfig mainConfig = new MainConfig();
	private static volatile GlacierConfig glacierConfig = new GlacierConfig();
	private static volatile LakeConfig lakeConfig = new LakeConfig();
	private static volatile RiverConfig riverConfig = new RiverConfig();
	private static volatile FeatureConfig featureConfig = new FeatureConfig();
	private static volatile boolean initialized = false;

	private OutflowConfig() {
	}

	/** Zwraca ścieżkę do katalogu konfiguracji Outflow ({@code <configDir>/outflow}). */
	public static Path configDir() {
		return FabricLoader.getInstance().getConfigDir().resolve(DIR_NAME);
	}

	/** Zwraca bieżący numer generacji konfiguracji (rośnie przy każdym wczytaniu/zmianie). */
	public static int generation() {
		return GENERATION.get();
	}

	/** Zwraca aktualnie załadowaną konfigurację główną ({@code outflow.json}). */
	public static MainConfig main() {
		return mainConfig;
	}

	/** Zwraca aktualnie załadowaną konfigurację lodowców ({@code glaciers.json}). */
	public static GlacierConfig glaciers() {
		return glacierConfig;
	}

	/** Zwraca aktualnie załadowaną konfigurację jezior ({@code lakes.json}). */
	public static LakeConfig lakes() {
		return lakeConfig;
	}

	/** Zwraca aktualnie załadowaną konfigurację rzek ({@code rivers.json}). */
	public static RiverConfig rivers() {
		return riverConfig;
	}

	/** Zwraca aktualnie załadowaną konfigurację cech powierzchniowych ({@code features.json}). */
	public static FeatureConfig features() {
		return featureConfig;
	}

	/** Tworzy głęboką kopię obiektu konfiguracyjnego na potrzeby bezpiecznej edycji w GUI. */
	public static <T> T copyOf(T source, Class<T> type) {
		return GSON.fromJson(GSON.toJson(source), type);
	}

	/**
	 * Wczytuje wszystkie pliki konfiguracyjne przy starcie moda (lub tworzy domyślne, jeśli nie istnieją),
	 * waliduje ich zawartość oraz synchronizuje flagi runtime.
	 */
	public static synchronized void load() {
		Path dir = configDir();
		try {
			Files.createDirectories(dir);
		} catch (IOException e) {
			Outflow.LOGGER.error("[Outflow] Failed to create config directory {}", dir, e);
		}

		MainConfig loadedMain = readOrCreate(dir.resolve(MAIN_FILE), MainConfig.class, MainConfig::new);
		loadedMain.sanitize();

		GlacierConfig loadedGlaciers = readOrCreate(dir.resolve(GLACIERS_FILE), GlacierConfig.class, GlacierConfig::new);
		loadedGlaciers.sanitize();

		LakeConfig loadedLakes = readOrCreate(dir.resolve(LAKES_FILE), LakeConfig.class, LakeConfig::new);
		loadedLakes.sanitize();

		RiverConfig loadedRivers = readOrCreate(dir.resolve(RIVERS_FILE), RiverConfig.class, RiverConfig::new);
		loadedRivers.sanitize();

		FeatureConfig loadedFeatures = readOrCreate(dir.resolve(FEATURES_FILE), FeatureConfig.class, FeatureConfig::new);
		loadedFeatures.sanitize();

		mainConfig = loadedMain;
		glacierConfig = loadedGlaciers;
		lakeConfig = loadedLakes;
		riverConfig = loadedRivers;
		featureConfig = loadedFeatures;

		// Zapisz po sanityzacji, aby nowe pola dodane w kolejnych wersjach moda pojawiły się automatycznie w plikach
		writeFile(dir.resolve(MAIN_FILE), loadedMain);
		writeFile(dir.resolve(GLACIERS_FILE), loadedGlaciers);
		writeFile(dir.resolve(LAKES_FILE), loadedLakes);
		writeFile(dir.resolve(RIVERS_FILE), loadedRivers);
		writeFile(dir.resolve(FEATURES_FILE), loadedFeatures);

		syncRuntimeFlags();
		GENERATION.incrementAndGet();
		MegaPresetDetector.invalidateCache();
		initialized = true;

		Outflow.LOGGER.info(
				"[Outflow] Loaded config from {} (preset={}, lakes={}, rivers={}, glaciers={}, cliffs={}, iceFloes={}).",
				dir, loadedMain.preset, loadedLakes.enabled, RegionProfile.ENABLE_RIVERS && loadedRivers.enabled,
				loadedGlaciers.enabled, loadedFeatures.cliffFaceEnabled, loadedFeatures.iceFloesEnabled
		);
	}

	/**
	 * Przeładowuje wszystkie pliki z dysku w locie i czyści pamięci podręczne regionów,
	 * dzięki czemu nowo generowane chunki natychmiast korzystają z nowych ustawień.
	 */
	public static synchronized void reload() {
		load();
		OutflowRegions.clearAllCaches();
	}

	/**
	 * Zatwierdza i zapisuje wszystkie pięć sekcji konfiguracji (np. po zapisaniu z ekranu Mod Menu),
	 * normalizuje wartości, synchronizuje flagi runtime oraz czyści pamięci podręczne regionów.
	 */
	public static synchronized void applyAndSave(
			MainConfig newMain,
			GlacierConfig newGlaciers,
			LakeConfig newLakes,
			RiverConfig newRivers,
			FeatureConfig newFeatures
	) {
		MainConfig sanitizedMain = newMain != null ? copyOf(newMain, MainConfig.class) : new MainConfig();
		GlacierConfig sanitizedGlaciers = newGlaciers != null ? copyOf(newGlaciers, GlacierConfig.class) : new GlacierConfig();
		LakeConfig sanitizedLakes = newLakes != null ? copyOf(newLakes, LakeConfig.class) : new LakeConfig();
		RiverConfig sanitizedRivers = newRivers != null ? copyOf(newRivers, RiverConfig.class) : new RiverConfig();
		FeatureConfig sanitizedFeatures = newFeatures != null ? copyOf(newFeatures, FeatureConfig.class) : new FeatureConfig();

		sanitizedMain.sanitize();
		sanitizedGlaciers.sanitize();
		sanitizedLakes.sanitize();
		sanitizedRivers.sanitize();
		sanitizedFeatures.sanitize();

		mainConfig = sanitizedMain;
		glacierConfig = sanitizedGlaciers;
		lakeConfig = sanitizedLakes;
		riverConfig = sanitizedRivers;
		featureConfig = sanitizedFeatures;

		Path dir = configDir();
		writeFile(dir.resolve(MAIN_FILE), sanitizedMain);
		writeFile(dir.resolve(GLACIERS_FILE), sanitizedGlaciers);
		writeFile(dir.resolve(LAKES_FILE), sanitizedLakes);
		writeFile(dir.resolve(RIVERS_FILE), sanitizedRivers);
		writeFile(dir.resolve(FEATURES_FILE), sanitizedFeatures);

		syncRuntimeFlags();
		GENERATION.incrementAndGet();
		MegaPresetDetector.invalidateCache();
		OutflowRegions.clearAllCaches();
		initialized = true;

		Outflow.LOGGER.info(
				"[Outflow] Saved config to {} (preset={}, lakes={}, rivers={}, glaciers={}, cliffs={}, iceFloes={}).",
				dir, sanitizedMain.preset, sanitizedLakes.enabled, RegionProfile.ENABLE_RIVERS && sanitizedRivers.enabled,
				sanitizedGlaciers.enabled, sanitizedFeatures.cliffFaceEnabled, sanitizedFeatures.iceFloesEnabled
		);
	}

	/** Zmienia preset w konfiguracji głównej, zapisuje {@code outflow.json} i czyści cache. */
	public static synchronized void setPreset(ScalePreset preset) {
		mainConfig.preset = preset != null ? preset : ScalePreset.AUTO;
		mainConfig.sanitize();
		writeFile(configDir().resolve(MAIN_FILE), mainConfig);
		GENERATION.incrementAndGet();
		MegaPresetDetector.invalidateCache();
		OutflowRegions.clearAllCaches();
	}

	/** Aktualizuje {@code rivers.enabled} (gdy rzeki nie są wyłączone w kodzie) i zapisuje {@code rivers.json}. */
	public static synchronized void setRiversEnabled(boolean enabled) {
		riverConfig.enabled = RegionProfile.ENABLE_RIVERS && enabled;
		riverConfig.sanitize();
		if (initialized) {
			writeFile(configDir().resolve(RIVERS_FILE), riverConfig);
		}
		GENERATION.incrementAndGet();
		OutflowRegions.clearAllCaches();
	}

	/** Aktualizuje {@code glaciers.wallHeightScale}, synchronizuje {@link BasinGlacierSystem#wallHeightScale} i zapisuje {@code glaciers.json}. */
	public static synchronized void setGlacierWallHeightScale(float scale) {
		float clamped = MainConfig.clampFloat(scale, 0.25f, 3.0f, 1.0f);
		glacierConfig.wallHeightScale = clamped;
		BasinGlacierSystem.wallHeightScale = clamped;
		if (initialized) {
			writeFile(configDir().resolve(GLACIERS_FILE), glacierConfig);
		}
		GENERATION.incrementAndGet();
		OutflowRegions.clearAllCaches();
	}

	private static void syncRuntimeFlags() {
		BasinGlacierSystem.wallHeightScale = glacierConfig.wallHeightScale;
	}

	private static <T> T readOrCreate(Path path, Class<T> type, Supplier<T> defaultFactory) {
		if (!Files.exists(path)) {
			return defaultFactory.get();
		}
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			T parsed = GSON.fromJson(reader, type);
			return parsed != null ? parsed : defaultFactory.get();
		} catch (IOException | JsonParseException e) {
			Outflow.LOGGER.warn("[Outflow] Failed to parse config file {}, falling back to defaults: {}", path.getFileName(), e.getMessage());
			return defaultFactory.get();
		}
	}

	private static void writeFile(Path path, Object payload) {
		try {
			Files.createDirectories(path.getParent());
			try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
				GSON.toJson(payload, writer);
			}
		} catch (IOException e) {
			Outflow.LOGGER.error("[Outflow] Failed to write config file {}", path, e);
		}
	}
}
