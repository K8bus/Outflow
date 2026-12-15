package com.k8bus.outflow.config;

/**
 * Dostępne presety skali hierarchii przestrzennej oraz niecek w konfiguracji Outflow.
 * <ul>
 *   <li>{@link #AUTO} — automatycznie dobiera {@link #VANILLA}, {@link #MEDIUM}, {@link #LARGE} lub {@link #MEGA}
 *       na podstawie wykrytych modów/datapacków i wysokości wymiaru Overworld.</li>
 *   <li>{@link #VANILLA} — skala waniliowa (Macro 512 / komórki jezior 4x4, zasięg +/-176 b).</li>
 *   <li>{@link #MEDIUM} — pośrednia skala na siatce 512 / 4x4 (większe niecki dolinowe +/-240 b).</li>
 *   <li>{@link #LARGE} — duża skala (Macro 1024 / komórki jezior 8x8, zasięg +/-384 b — Tectonic, Terratonic).</li>
 *   <li>{@link #MEGA} — maksymalna skala (Macro 1024 / komórki jezior 8x8, zasięg +/-512 b — Lithosphere, JJ Thunder).</li>
 * </ul>
 */
public enum ScalePreset {
	AUTO,
	VANILLA,
	MEDIUM,
	LARGE,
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
