package com.k8bus.outflow.worldgen.region;

import com.k8bus.outflow.worldgen.glacier.sia.SiaGlacierField;
import com.k8bus.outflow.worldgen.glacier.sia.SiaTerrainTileCache;
import com.k8bus.outflow.worldgen.glacier.basin.BasinGlacierSystem;
import com.k8bus.outflow.worldgen.glacier.basin.CryoRegime;
import com.k8bus.outflow.worldgen.lake.LakeWaterworksCache;
import com.k8bus.outflow.worldgen.glacier.hydrology.GlacialHydrologyData;
import com.k8bus.outflow.worldgen.river.regional.RegionalRiverSystem;

/**
 * Zunifikowany punkt wejścia do odpytywania 4-poziomowej hierarchii przestrzennej regionów Outflow:
 * <ul>
 *   <li>{@link PetaRegion} — poziom kontynentalny (32768/65536 bloków): zgrubne min-pooling 2D, kontynentalne portale {@code Mega ↔ Mega} i ciągły budżet przepływu.</li>
 *   <li>{@link MegaRegion} — poziom zlewniowy (4096/8192 bloków): 2D Priority-Flood, akumulacja przepływów, reżimy {@link CryoRegime} oraz portale {@code Macro ↔ Macro}.</li>
 *   <li>{@link MacroRegion} — poziom dolin i niecek: rzeki regionalne i przybrzeżne meandrujące, rozwiązane jeziora, pola lodowców SIA z 3D hydrologią glacjalną oraz kubełki Nano.</li>
 *   <li>{@link NanoRegion} — lokalny kafelek rzeźbienia {@code 64x64} ({@code 4x4} chunki) w rozdzielczości kolumnowej.</li>
 * </ul>
 */
public final class OutflowRegions {
	/** Klasa narzędziowa — brak możliwości tworzenia instancji. */
	private OutflowRegions() {
	}

	/** Pobiera z pamięci podręcznej lub oblicza {@link PetaRegion} o zadanych współrzędnych Peta. */
	public static PetaRegion getPeta(RegionPos.RegionContext ctx, int petaX, int petaZ) {
		return PetaRegion.getOrCompute(ctx, petaX, petaZ);
	}

	/** Pobiera z pamięci podręcznej lub oblicza {@link PetaRegion} zawierający wskazany blok świata. */
	public static PetaRegion getPetaAtBlock(RegionPos.RegionContext ctx, int blockX, int blockZ) {
		RegionProfile p = ctx.profile();
		return PetaRegion.getOrCompute(ctx, p.blockToPeta(blockX), p.blockToPeta(blockZ));
	}

	/** Pobiera z pamięci podręcznej lub oblicza {@link MegaRegion} o zadanych współrzędnych Mega. */
	public static MegaRegion getMega(RegionPos.RegionContext ctx, int megaX, int megaZ) {
		return MegaRegion.getOrCompute(ctx, megaX, megaZ);
	}

	/** Pobiera z pamięci podręcznej lub oblicza {@link MegaRegion} zawierający wskazany blok świata. */
	public static MegaRegion getMegaAtBlock(RegionPos.RegionContext ctx, int blockX, int blockZ) {
		RegionProfile p = ctx.profile();
		return MegaRegion.getOrCompute(ctx, p.blockToMega(blockX), p.blockToMega(blockZ));
	}

	/** Pobiera z pamięci podręcznej lub oblicza {@link MacroRegion} o zadanych współrzędnych Macro. */
	public static MacroRegion getMacro(RegionPos.RegionContext ctx, int macroX, int macroZ) {
		return MacroRegion.getOrCompute(ctx, macroX, macroZ);
	}

	/** Pobiera z pamięci podręcznej lub oblicza {@link MacroRegion} dla wskazanego chunka (z przekazaniem wskazówki chunka dla C2ME). */
	public static MacroRegion getMacroForChunk(RegionPos.RegionContext ctx, int chunkX, int chunkZ) {
		RegionProfile p = ctx.profile();
		return MacroRegion.getOrCompute(ctx, p.blockToMacro(chunkX << 4), p.blockToMacro(chunkZ << 4), chunkX, chunkZ);
	}

	/** Pobiera z pamięci podręcznej lub oblicza {@link MacroRegion} zawierający wskazany blok świata. */
	public static MacroRegion getMacroAtBlock(RegionPos.RegionContext ctx, int blockX, int blockZ) {
		RegionProfile p = ctx.profile();
		return MacroRegion.getOrCompute(ctx, p.blockToMacro(blockX), p.blockToMacro(blockZ), blockX >> 4, blockZ >> 4);
	}

	public static MacroRegion getMacroIfCachedAtBlock(RegionPos.RegionContext ctx, int blockX, int blockZ) {
		RegionProfile p = ctx.profile();
		return MacroRegion.getIfCached(ctx, p.blockToMacro(blockX), p.blockToMacro(blockZ));
	}

	/** Pobiera z pamięci podręcznej lub oblicza {@link NanoRegion} o zadanych współrzędnych Nano. */
	public static NanoRegion getNano(RegionPos.RegionContext ctx, int nanoX, int nanoZ) {
		return NanoRegion.getOrCompute(ctx, nanoX, nanoZ);
	}

	/** Pobiera z pamięci podręcznej lub oblicza {@link NanoRegion} pokrywający wskazany chunk. */
	public static NanoRegion getNanoForChunk(RegionPos.RegionContext ctx, int chunkX, int chunkZ) {
		RegionProfile p = ctx.profile();
		int nanoX = p.blockToNano(chunkX << 4);
		int nanoZ = p.blockToNano(chunkZ << 4);
		return NanoRegion.getOrCompute(ctx, nanoX, nanoZ, chunkX, chunkZ);
	}

	/** Pobiera z pamięci podręcznej lub oblicza {@link NanoRegion} zawierający wskazany blok świata. */
	public static NanoRegion getNanoAtBlock(RegionPos.RegionContext ctx, int blockX, int blockZ) {
		RegionProfile p = ctx.profile();
		return NanoRegion.getOrCompute(ctx, p.blockToNano(blockX), p.blockToNano(blockZ), blockX >> 4, blockZ >> 4);
	}

	/** Czyści wszystkie pamięci podręczne hierarchii regionów, pól lodowców SIA, torosów oraz jezior. */
	public static void clearAllCaches() {
		NanoRegion.clearCache();
		MacroRegion.clearCache();
		RegionalRiverSystem.clearCache();
		SiaGlacierField.clearCache();
		SiaTerrainTileCache.clearCache();
		BasinGlacierSystem.clearCache();
		MegaRegion.clearCache();
		PetaRegion.clearCache();
		LakeWaterworksCache.clearCaches();
	}

	/**
	 * Formatuje zwięzłe, czytelne podsumowanie diagnostyczne wszystkich 4 poziomów hierarchii
	 * (Peta, Mega, Macro, Nano) dla wskazanego bloku świata.
	 */
	public static String formatDebugSummary(RegionPos.RegionContext ctx, int blockX, int blockZ) {
		RegionProfile p = ctx.profile();
		int petaX = p.blockToPeta(blockX);
		int petaZ = p.blockToPeta(blockZ);
		int megaX = p.blockToMega(blockX);
		int megaZ = p.blockToMega(blockZ);
		int macroX = p.blockToMacro(blockX);
		int macroZ = p.blockToMacro(blockZ);
		int nanoX = p.blockToNano(blockX);
		int nanoZ = p.blockToNano(blockZ);

		MegaRegion mega = getMega(ctx, megaX, megaZ);
		PetaRegion peta = mega.parentPeta;
		MacroRegion macro = getMacroAtBlock(ctx, blockX, blockZ);
		NanoRegion nano = getNanoAtBlock(ctx, blockX, blockZ);

		CryoRegime localRegime = mega.sampleCryoRegime(blockX, blockZ);
		float wf = mega.sampleWaterFlux(blockX, blockZ);
		float icf = mega.sampleIceFlux(blockX, blockZ);
		float[] push = new float[2];
		mega.samplePushVector(blockX, blockZ, push);

		int lakeY = nano.lakeWaterYAt(blockX, blockZ);
		int riverBed = nano.riverBedYAt(blockX, blockZ);
		int riverWater = nano.riverWaterYAt(blockX, blockZ);
		int iceBot = nano.iceBottomYAt(blockX, blockZ);
		int iceTop = nano.iceTopYAt(blockX, blockZ);
		SiaGlacierField sia = macro.siaGlacier;
		GlacialHydrologyData hydro = sia.hydrology;

		return String.format(
				"[Outflow Regions | %s | rivers=%s] Block (%d, %d)\n"
						+ "  PETA  (%d, %d) [%dx%d, %.2fms]: megaPortals(R=%d, G=%d), maxFlux(W=%.1f, I=%.1f)\n"
						+ "  MEGA  (%d, %d) [%dx%d, %.2fms]: regime=%s, prelimY=%d, waterFlux=%.1f (max %.1f), iceFlux=%.1f (max %.1f), push=(%.2f, %.2f), petaInOut=%d, portals(R=%d, G=%d)\n"
						+ "  MACRO (%d, %d) [%dx%d, %.2fms]: dominant=%s, lakes=%d (%d nanos), rivers=%d+%d, siaCells=%d (maxH=%.1fb, hydro=%d[sup=%d,eng=%d,sub=%d,pro=%d], %.2fms), activeNanos=%d/%d\n"
						+ "  NANO  (%d, %d) [64x64, %.2fms]: empty=%s, lakes=%d, rivers=%d+%d, flags=0x%03X, lakeY=%s, riverY=%s, iceY=%s, wallInt=%d%%",
				p.name(), RegionProfile.ENABLE_RIVERS ? "ON" : "OFF", blockX, blockZ,
				petaX, petaZ, p.petaSize, p.petaSize, peta.computeNanos / 1_000_000.0,
				peta.totalMegaRiverPortals, peta.totalMegaGlacierPortals, peta.maxWaterFlux, peta.maxIceFlux,
				megaX, megaZ, p.megaSize, p.megaSize, mega.computeNanos / 1_000_000.0,
				localRegime.name(), mega.samplePrelimY(blockX, blockZ),
				wf, mega.maxWaterFlux, icf, mega.maxIceFlux, push[0], push[1],
				mega.petaPortals.size(), mega.totalRiverPortals, mega.totalGlacierPortals,
				macroX, macroZ, p.macroSize, p.macroSize, macro.computeNanos / 1_000_000.0,
				macro.dominantRegime.name(), macro.lakes.length, macro.lakeNanoCount, macro.regionalRivers.length, macro.lakeWaterworks.rivers().length,
				sia.glacierCellCount, sia.maxThickness,
				hydro.conduits.length, hydro.supraglacialCount, hydro.englacialCount, hydro.subglacialCount, hydro.proglacialCount,
				sia.computeNanos / 1_000_000.0,
				macro.activeNanoCount, p.nanosPerMacroCount,
				nanoX, nanoZ, nano.computeNanos / 1_000_000.0,
				nano.isEmpty(), nano.lakes().length, nano.regionalRivers().length, nano.outflowRivers().length, nano.flagsAt(blockX, blockZ) & 0xFFFF,
				formatY(lakeY),
				riverWater == Short.MIN_VALUE ? "-" : (riverBed + "/" + riverWater),
				iceTop == Short.MIN_VALUE ? "-" : (iceBot + ".." + iceTop),
				nano.wallIntensityAt(blockX, blockZ)
		);
	}

	/** Formatuje wysokość Y do postaci tekstu, zastępując wartość wartowniczą {@link Short#MIN_VALUE} myślnikiem. */
	private static String formatY(int y) {
		return y == Short.MIN_VALUE ? "-" : Integer.toString(y);
	}
}
