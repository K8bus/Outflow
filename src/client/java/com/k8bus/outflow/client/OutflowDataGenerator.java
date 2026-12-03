package com.k8bus.outflow.client;

import net.fabricmc.fabric.api.datagen.v1.DataGeneratorEntrypoint;
import net.fabricmc.fabric.api.datagen.v1.FabricDataGenerator;

/**
 * Punkt wejścia generatora danych (Fabric Datagen) dla moda Outflow.
 */
public class OutflowDataGenerator implements DataGeneratorEntrypoint {
	/**
	 * Konfiguruje dostawców generowanych zasobów i danych moda podczas uruchamiania zadania datagen
	 * (obecnie nie rejestruje żadnych dostawców).
	 *
	 * @param fabricDataGenerator instancja generatora danych Fabric
	 */
	@Override
	public void onInitializeDataGenerator(FabricDataGenerator fabricDataGenerator) {
	}
}
