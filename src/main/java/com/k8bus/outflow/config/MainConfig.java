package com.k8bus.outflow.config;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Główny plik konfiguracyjny Outflow ({@code config/outflow/outflow.json}).
 *
 * <p>Steruje wyborem presetu skali ({@link ScalePreset#AUTO}, {@link ScalePreset#VANILLA},
 * {@link ScalePreset#MEDIUM}, {@link ScalePreset#LARGE}, {@link ScalePreset#MEGA}),
 * regułami automatycznego wykrywania generatorów wielkoskalowych (Tectonic, Lithosphere, Terratonic,
 * JJ Thunder To The Max), skalarnym progiem przepływów między regionami oraz opcjami ogólnymi i wątkowością.
 * Surowe wymiary siatek Peta/Mega/Macro/Nano pozostają zablokowane wewnątrz presetów dla zachowania stabilności.
 */
public final class MainConfig {
	/** Opis pliku zapisywany na górze JSON-a dla wygody ręcznej edycji. */
	public String _info = "Outflow main config. Preset: AUTO (auto-detects VANILLA/MEDIUM/LARGE/MEGA), VANILLA, MEDIUM, LARGE, or MEGA.";

	/** Wybrany preset skali hierarchii i niecek: AUTO, VANILLA lub MEGA. */
	public ScalePreset preset = ScalePreset.AUTO;

	/** Reguły automatycznego włączania presetu MEGA w trybie AUTO. */
	public AutoDetectMega autoDetectMega = new AutoDetectMega();

	/**
	 * Skalarny mnożnik progów strumienia dla portali granicznych Peta/Mega (0.25..3.0).
	 * Mniejsza wartość pozwala mniejszym rzekom i lodowcom przekraczać granice regionów;
	 * większa ogranicza portale wyłącznie do głównych arterii.
	 */
	public float portalFluxScale = 1.0f;

	/** Czy chronić wioski i struktury powierzchniowe przed jeziorami, rzekami i lodowcami Outflow. */
	public boolean structureGuardEnabled = true;

	/** Czy usuwać waniliowe źródła wody (spring_water) w biomach górskich (wymaga restartu gry). */
	public boolean removeMountainWaterSprings = true;

	/**
	 * Liczba wątków roboczych do równoległego próbkowania terenu (0 = auto: clamp(rdzenie - 1, 2, 12); ręcznie 1..32).
	 */
	public int parallelWorkerThreads = 0;

	/** Ustawienia automatycznego wykrywania modów i datapacków wielkoskalowych dla presetu MEGA. */
	public static final class AutoDetectMega {
		/** Czy auto-detekcja jest aktywna w trybie {@link ScalePreset#AUTO}. */
		public boolean enabled = true;

		/** Identyfikatory modów Fabric, których obecność automatycznie uruchamia preset MEGA. */
		public List<String> modIds = defaultMegaModIds();

		/**
		 * Słowa kluczowe dopasowywane do przestrzeni nazw rejestrów (density_function, noise_settings, biome)
		 * oraz nazw aktywnych datapacków serwera (np. {@code file/JJThunder_To_The_Max.zip}, {@code file/Terratonic.zip}).
		 */
		public List<String> datapackKeywords = defaultMegaKeywords();

		/**
		 * Czy wykrywać wielkoskalowe datapacki (np. JJ Thunder To The Max nadpisujący wyłącznie przestrzeń
		 * {@code minecraft:}) na podstawie podniesionej wysokości wymiaru Overworld.
		 */
		public boolean detectByWorldHeight = true;

		/** Minimalna wysokość wymiaru Overworld (w blokach), od której tryb AUTO przełącza się na MEGA (Vanilla = 384). */
		public int megaMinWorldHeight = 768;

		public static List<String> defaultMegaModIds() {
			List<String> list = new ArrayList<>();
			list.add("tectonic");
			list.add("mr_tectonic");
			list.add("lithosphere");
			list.add("mr_lithosphere");
			list.add("terratonic");
			list.add("mr_terratonic");
			list.add("jjthunder_to_the_max");
			list.add("jjthunder-to-the-max");
			list.add("mr_jjthunder_to_the_max");
			list.add("jjthunder");
			return list;
		}

		public static List<String> defaultMegaKeywords() {
			List<String> list = new ArrayList<>();
			list.add("tectonic");
			list.add("lithosphere");
			list.add("terratonic");
			list.add("jjthunder");
			return list;
		}

		void sanitize() {
			if (modIds == null) {
				modIds = defaultMegaModIds();
			} else {
				modIds = normalizeList(modIds);
			}
			if (datapackKeywords == null) {
				datapackKeywords = defaultMegaKeywords();
			} else {
				datapackKeywords = normalizeList(datapackKeywords);
			}
			megaMinWorldHeight = Math.max(448, Math.min(4096, megaMinWorldHeight));
		}

		private static List<String> normalizeList(List<String> raw) {
			LinkedHashSet<String> cleaned = new LinkedHashSet<>();
			for (String entry : raw) {
				if (entry != null) {
					String trimmed = entry.trim().toLowerCase(Locale.ROOT);
					if (!trimmed.isEmpty()) {
						cleaned.add(trimmed);
					}
				}
			}
			return new ArrayList<>(cleaned);
		}
	}

	/** Normalizuje i przycina wartości pól do bezpiecznych zakresów po wczytaniu z JSON-a. */
	public void sanitize() {
		if (_info == null || _info.isBlank()) {
			_info = "Outflow main config. Preset: AUTO (uses MEGA when Tectonic, Lithosphere, Terratonic or JJ Thunder To The Max is detected), VANILLA, or MEGA.";
		}
		if (preset == null) {
			preset = ScalePreset.AUTO;
		}
		if (autoDetectMega == null) {
			autoDetectMega = new AutoDetectMega();
		}
		autoDetectMega.sanitize();
		portalFluxScale = clampFloat(portalFluxScale, 0.25f, 3.0f, 1.0f);
		if (parallelWorkerThreads < 0) {
			parallelWorkerThreads = 0;
		} else if (parallelWorkerThreads > 32) {
			parallelWorkerThreads = 32;
		}
	}

	static float clampFloat(float value, float min, float max, float fallback) {
		if (Float.isNaN(value) || Float.isInfinite(value)) {
			return fallback;
		}
		return Math.max(min, Math.min(max, value));
	}
}
