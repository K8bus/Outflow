package com.k8bus.outflow.compat;

import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

/**
 * Lekki rejestr aktywnego poziomu {@link Level#OVERWORLD} po stronie serwera.
 * Pozwala opcjonalnym mostkom LOD (np. po stronie klienta DH) pobrać generator, seed i rejestry biomów
 * bez twardych zależności od zewnętrznych modów.
 */
public final class OutflowOverworldTracker {
	private static volatile MinecraftServer activeServer;
	private static volatile ServerLevel activeOverworld;

	private OutflowOverworldTracker() {
	}

	/**
	 * Rejestruje nasłuchiwacze cyklu życia serwera śledzące aktywny Overworld.
	 */
	public static void register() {
		ServerLifecycleEvents.SERVER_STARTING.register(server -> activeServer = server);
		ServerLifecycleEvents.SERVER_STARTED.register(server -> {
			activeServer = server;
			activeOverworld = server.overworld();
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			activeOverworld = null;
			activeServer = null;
		});
	}

	/**
	 * Zwraca aktualnie załadowany poziom {@link Level#OVERWORLD} albo {@code null}, jeśli żaden nie działa.
	 */
	public static ServerLevel getOverworld() {
		ServerLevel cached = activeOverworld;
		if (cached != null) {
			return cached;
		}
		MinecraftServer server = activeServer;
		return server != null ? server.overworld() : null;
	}
}
