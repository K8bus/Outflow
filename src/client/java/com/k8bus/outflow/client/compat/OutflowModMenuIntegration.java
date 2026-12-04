package com.k8bus.outflow.client.compat;

import com.k8bus.outflow.client.gui.OutflowConfigScreen;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/**
 * Opcjonalna integracja z Mod Menu (ładowana wyłącznie wtedy, gdy Mod Menu jest obecny w grze).
 * Bez zainstalowanego Mod Menu ta klasa nie jest w ogóle ładowana, a Outflow działa w pełni samodzielnie
 * w oparciu o pliki JSON w {@code config/outflow/}.
 */
public final class OutflowModMenuIntegration implements ModMenuApi {
	@Override
	public ConfigScreenFactory<?> getModConfigScreenFactory() {
		return OutflowConfigScreen::new;
	}
}
