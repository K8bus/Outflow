package com.k8bus.outflow.config;

/**
 * Konfiguracja dodatkowych cech powierzchniowych Outflow ({@code config/outflow/features.json}):
 * odsłanianie skalnych klifów na stromych zboczach oraz wielokątne kry lodowe.
 */
public final class FeatureConfig {
	/** Opis pliku zapisywany w JSON-ie. */
	public String _info = "Outflow surface features config: exposed rock cliff faces and polygonal drifting ice floes.";

	/** Czy odsłaniać gołą skałę na stromych zboczach i ścianach klifów. */
	public boolean cliffFaceEnabled = true;

	/** Maksymalna głębokość zdejmowania miękkiej warstwy wierzchniej na klifach w blokach (1..16). */
	public int cliffStripDepth = 8;

	/** Czy przekształcać płaskie tafle lodu na wodzie w wielokątne kry lodowe. */
	public boolean iceFloesEnabled = true;

	/** Skalarny mnożnik wielkości płyt kier lodowych w próbkowaniu Woronoja (0.4..2.5). */
	public float iceFloeScale = 1.0f;

	/** Normalizuje i przycina wartości pól do bezpiecznych zakresów po wczytaniu z JSON-a. */
	public void sanitize() {
		if (_info == null || _info.isBlank()) {
			_info = "Outflow surface features config: exposed rock cliff faces and polygonal drifting ice floes.";
		}
		cliffStripDepth = Math.max(1, Math.min(16, cliffStripDepth));
		iceFloeScale = MainConfig.clampFloat(iceFloeScale, 0.4f, 2.5f, 1.0f);
	}
}
