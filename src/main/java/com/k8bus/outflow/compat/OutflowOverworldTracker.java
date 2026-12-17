package com.k8bus.outflow.compat;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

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
		NeoForge.EVENT_BUS.addListener((ServerStartingEvent event) -> activeServer = event.getServer());
		NeoForge.EVENT_BUS.addListener((ServerStartedEvent event) -> {
			MinecraftServer server = event.getServer();
			activeServer = server;
			activeOverworld = server.overworld();
		});
		NeoForge.EVENT_BUS.addListener((ServerStoppedEvent event) -> {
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
