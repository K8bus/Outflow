package com.k8bus.outflow.config;

import com.k8bus.outflow.worldgen.region.RegionProfile;

/**
 * Konfiguracja podsystemu rzek Outflow ({@code config/outflow/rivers.json}):
 * rzeki regionalne i meandrujące, starsze rzeki odpływowe A* oraz skalarne mnożniki koryta.
 *
 * <p>Uwaga: gdy {@link RegionProfile#ENABLE_RIVERS} ma wartość {@code false}, wszystkie systemy
 * rzeczne pozostają na stałe wyłączone w kodzie niezależnie od ustawień w tym pliku.
 */
public final class RiverConfig {
	/** Opis pliku zapisywany w JSON-ie. */
	public String _info = "Outflow rivers config (currently disabled in code in this build): regional/coastal rivers, spillover routing, and scalar channel width/depth multipliers.";

	/**
	 * Główny przełącznik wszystkich niestandardowych rzek Outflow.
	 * Zsynchronizowany z komendą {@code /outflow river on|off|toggle}.
	 */
	public boolean enabled = false;

	/** Czy generować rzeki regionalne, przybrzeżne meandry i odpływy z punktów przelewowych jezior. */
	public boolean regionalRiversEnabled = false;

	/** Czy włączyć starszy system A* rzek odpływowych ({@code OutflowRiverSystem}, domyślnie wyłączony). */
	public boolean legacyOutflowRiversEnabled = false;

	/** Skalarny mnożnik szerokości koryta rzecznego w geometrii hydraulicznej (0.4..2.5). */
	public float widthScale = 1.0f;

	/** Skalarny mnożnik głębokości koryta rzecznego w geometrii hydraulicznej (0.4..2.5). */
	public float depthScale = 1.0f;

	/** Normalizuje i przycina wartości pól do bezpiecznych zakresów po wczytaniu z JSON-a. */
	public void sanitize() {
		if (_info == null || _info.isBlank()) {
			_info = "Outflow rivers config (currently disabled in code in this build): regional/coastal rivers, spillover routing, and scalar channel width/depth multipliers.";
		}
		if (!RegionProfile.ENABLE_RIVERS) {
			enabled = false;
			regionalRiversEnabled = false;
			legacyOutflowRiversEnabled = false;
		}
		widthScale = MainConfig.clampFloat(widthScale, 0.4f, 2.5f, 1.0f);
		depthScale = MainConfig.clampFloat(depthScale, 0.4f, 2.5f, 1.0f);
	}
}
