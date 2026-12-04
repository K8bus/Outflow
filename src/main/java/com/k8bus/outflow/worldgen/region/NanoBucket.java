package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierPlan;
import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.lake.LakeBasinData;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverData;
import com.k8bus.outflow.worldgen.river.outflow.OutflowRiverSystem;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiver;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiverSystem;

/**
 * Przestrzenny wycinek cech {@link MacroRegion} nakładających się na pojedynczy kafelek {@code 64x64} {@link NanoRegion}.
 *
 * @param lakes          jeziora zachodzące na kafelek Nano
 * @param lakeGlaciers   plany torosów/lodowców odpowiadające 1:1 tablicy {@code lakes} (element może być {@code null})
 * @param valleyGlaciers samodzielne lodowce dolinne (obecnie puste — obsługiwane przez {@code siaGlacier})
 * @param rivers         korytarze rzeczne przecinające kafelek Nano
 * @param regionalRivers zagęszczone rzeki regionalne przecinające kafelek Nano
 * @param outflowRivers  rzeki odpływowe z jezior przecinające kafelek Nano
 * @param glaciers       strefy lodowcowe z poziomu Mega przecinające kafelek Nano
 * @param portals        portale graniczne leżące w obrębie kafelka lub jego 16-blokowego marginesu
 * @param siaGlacier     pole lodowcowe SIA, jeśli kafelek zawiera lód SIA lub wodę proglacjalną (w przeciwnym razie {@code null})
 */
public record NanoBucket(
		LakeBasinData[] lakes,
		BasinGlacierPlan[] lakeGlaciers,
		BasinGlacierPlan[] valleyGlaciers,
		MacroRiverCorridor[] rivers,
		RegionalRiver[] regionalRivers,
		OutflowRiverData[] outflowRivers,
		MacroGlacierZone[] glaciers,
		BoundaryPortal[] portals,
		SiaGlacierField siaGlacier
) {
	/** Współdzielony pusty kubełek Nano używany dla kafelków bez żadnych cech. */
	public static final NanoBucket EMPTY = new NanoBucket(
			LakeBasinData.EMPTY_LAKES,
			MacroRegion.EMPTY_LAKE_GLACIERS,
			MacroRegion.EMPTY_LAKE_GLACIERS,
			MacroRiverCorridor.EMPTY,
			RegionalRiverSystem.EMPTY_RIVERS,
			OutflowRiverSystem.EMPTY_RIVERS,
			MacroGlacierZone.EMPTY,
			MacroRegion.EMPTY_PORTALS,
			null
	);

	/** Zwraca {@code true}, jeśli w kubełku nie ma żadnych aktywnych cech do rasteryzacji. */
	public boolean isEmpty() {
		return lakes.length == 0
				&& valleyGlaciers.length == 0
				&& rivers.length == 0
				&& regionalRivers.length == 0
				&& outflowRivers.length == 0
				&& glaciers.length == 0
				&& portals.length == 0
				&& siaGlacier == null;
	}
}
