package com.k8bus.outflow.config;

/**
 * Konfiguracja podsystemu jezior Priority-Flood ({@code config/outflow/lakes.json}).
 * Udostępnia przełącznik główny oraz skalarne mnożniki gęstości, wielkości, głębokości i odstępów.
 */
public final class LakeConfig {
	/** Opis pliku zapisywany w JSON-ie. */
	public String _info = "Outflow lakes config: Priority-Flood natural lakes with scalar density, size, depth, and spacing multipliers.";

	/** Główny przełącznik generowania naturalnych jezior Outflow. */
	public boolean enabled = true;

	/** Skalarny mnożnik budżetu i maksymalnej liczby jezior na komórkę siatki (0.1..3.0). */
	public float densityScale = 1.0f;

	/** Skalarny mnożnik maksymalnej powierzchni niecki jeziora względem aktywnego presetu (0.25..2.0). */
	public float sizeScale = 1.0f;

	/** Skalarny mnożnik maksymalnej głębokości jeziora względem aktywnego presetu (0.25..2.0). */
	public float depthScale = 1.0f;

	/** Skalarny mnożnik minimalnego odstępu suchego lądu między sąsiednimi jeziorami (0.25..2.5). */
	public float spacingScale = 1.0f;

	/** Normalizuje i przycina wartości pól do bezpiecznych zakresów po wczytaniu z JSON-a. */
	public void sanitize() {
		if (_info == null || _info.isBlank()) {
			_info = "Outflow lakes config: Priority-Flood natural lakes with scalar density, size, depth, and spacing multipliers.";
		}
		densityScale = MainConfig.clampFloat(densityScale, 0.1f, 3.0f, 1.0f);
		sizeScale = MainConfig.clampFloat(sizeScale, 0.25f, 2.0f, 1.0f);
		depthScale = MainConfig.clampFloat(depthScale, 0.25f, 2.0f, 1.0f);
		spacingScale = MainConfig.clampFloat(spacingScale, 0.25f, 2.5f, 1.0f);
	}
}
