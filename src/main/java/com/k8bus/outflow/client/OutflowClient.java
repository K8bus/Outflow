package com.k8bus.outflow.client;

import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.client.gui.OutflowConfigScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/**
 * Punkt wejścia moda Outflow po stronie klienta (NeoForge).
 * Rejestruje ekran konfiguracji Outflow w menu modów.
 */
@Mod(value = Outflow.MOD_ID, dist = Dist.CLIENT)
public class OutflowClient {
	/**
	 * Rejestruje fabrykę ekranu konfiguracji dla ekranu listy modów NeoForge.
	 */
	public OutflowClient(ModContainer container) {
		container.registerExtensionPoint(
				IConfigScreenFactory.class,
				(mc, parent) -> new OutflowConfigScreen(parent)
		);
	}
}
