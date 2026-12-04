package com.k8bus.outflow.config;

/**
 * Dostępne presety skali hierarchii przestrzennej oraz niecek w konfiguracji Outflow.
 * <ul>
 *   <li>{@link #AUTO} — domyślnie wybiera {@link #MEGA} po wykryciu wielkoskalowego generatora terenu
 *       (Tectonic, Lithosphere, Terratonic, JJ Thunder To The Max), w przeciwnym razie {@link #VANILLA}.</li>
 *   <li>{@link #VANILLA} — wymusza skalę waniliową (Peta 32768 / Mega 4096 / Macro 512 / Nano 64).</li>
 *   <li>{@link #MEGA} — wymusza skalę wielkoskalową (Peta 65536 / Mega 8192 / Macro 1024 / Nano 64).</li>
 * </ul>
 */
public enum ScalePreset {
	AUTO,
	VANILLA,
	MEGA;

	/** Parsuje nazwę presetu bez rozróżniania wielkości liter, zwracając {@link #AUTO} dla nieznanych wartości. */
	public static ScalePreset parseOrAuto(String raw) {
		if (raw == null || raw.isBlank()) {
			return AUTO;
		}
		String upper = raw.trim().toUpperCase(java.util.Locale.ROOT);
		for (ScalePreset p : values()) {
			if (p.name().equals(upper)) {
				return p;
			}
		}
		return AUTO;
	}
}
