package com.k8bus.outflow.config;

/**
 * Konfiguracja podsystemu lodowców ({@code config/outflow/glaciers.json}):
 * lodowce alpejskie 2D SIA, brzegowe torosy lodowe, 3D hydrologia glacjalna GlaDS,
 * jeziora zaporowe, klify cielenia oraz globalne wygładzanie warstw lodu i śniegu.
 */
public final class GlacierConfig {
	/** Opis pliku zapisywany w JSON-ie. */
	public String _info = "Outflow glaciers config: SIA alpine glaciers, ice-shoves, 3D glacial hydrology, calving cliffs, and ice/snow smoothing.";

	/** Główny przełącznik alpejskich pól lodowcowych 2D SIA. */
	public boolean enabled = true;

	/** Czy generować brzegowe spiętrzenia lodu (torosy) na zamarzniętych jeziorach równinnych. */
	public boolean iceShovesEnabled = true;

	/** Czy rozwiązywać i rzeźbić 3D kanały hydrologii glacjalnej (supra-/en-/pod-/proglacjalne GlaDS). */
	public boolean glacialHydrologyEnabled = true;

	/** Czy lodowce SIA mogą piętrzyć naturalne jeziora zaporowe (ice-dammed lakes) w przegrodzonych dolinach. */
	public boolean iceDammedLakesEnabled = true;

	/** Czy formować strome klify cielenia (typu Perito Moreno) na styku lodowca z głęboką wodą. */
	public boolean calvingCliffsEnabled = true;

	/** Czy drążyć pionowe studnie lodowcowe (mouliny) przebijające lód i skałę aż do podziemnych jaskiń. */
	public boolean moulinsEnabled = true;

	/**
	 * Skalarny mnożnik wysokości ścian i miąższości lodu lodowców (0.25..3.0).
	 * Zsynchronizowany z komendą {@code /outflow glacier scale <multiplier>}.
	 */
	public float wallHeightScale = 1.0f;

	/** Skalarny mnożnik akumulacji bilansu masy śniegu/firnu w solverze SIA (0.25..2.5). */
	public float accumulationScale = 1.0f;

	/**
	 * Przesunięcie linii równowagi (ELA) w blokach (-48.0..+64.0).
	 * Wartości ujemne obniżają granicę lodowców (więcej lodu w niższych dolinach),
	 * wartości dodatnie ograniczają lodowce do najwyższych szczytów.
	 */
	public float elaOffsetBlocks = 0.0f;

	/** Czy uruchamiać Etap 1 wygładzania rdzenia lodowego (wygładzanie schodków lodu na lodowcach). */
	public boolean iceLayerSmoothingEnabled = true;

	/** Czy uruchamiać Etap 2 globalnego wygładzania warstw śniegu (1..7) w całym Overworldzie. */
	public boolean snowSmoothingEnabled = true;

	/**
	 * Tryb „Glacier World” (epoka lodowcowa): zdejmuje ograniczenia termiczne i biomowe,
	 * dzięki czemu cały świat pokrywa się śniegiem, zamarzniętymi jeziorami i lodowcami
	 * (w tym w ciepłych biomach, pustyniach i na szczytach {@code STONY_PEAKS}).
	 */
	public boolean glacierWorldEnabled = false;

	/** Normalizuje i przycina wartości pól do bezpiecznych zakresów po wczytaniu z JSON-a. */
	public void sanitize() {
		if (_info == null || _info.isBlank()) {
			_info = "Outflow glaciers config: SIA alpine glaciers, ice-shoves, 3D glacial hydrology, calving cliffs, and ice/snow smoothing.";
		}
		wallHeightScale = MainConfig.clampFloat(wallHeightScale, 0.25f, 3.0f, 1.0f);
		accumulationScale = MainConfig.clampFloat(accumulationScale, 0.25f, 2.5f, 1.0f);
		elaOffsetBlocks = MainConfig.clampFloat(elaOffsetBlocks, -48.0f, 64.0f, 0.0f);
	}
}
