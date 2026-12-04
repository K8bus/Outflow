package com.k8bus.outflow.worldgen.region;

/**
 * Dominujący styl morfologiczny strefy lodowcowej w obrębie {@link MacroRegion}.
 */
public enum MacroGlacierStyle {
	/** Lodowiec dolinny lub pływowy spływający korytarzem i zakończony pionowym klifem z niebieskiego lodu. */
	VALLEY_WALL,
	/** Bardzo zimna niecka górska lub płaskowyż wypełnione wypukłą kopułą lodowca i ścianą czołową zamiast jeziora. */
	BASIN_ICE_CAP,
	/** Stroma alpejska półka z lodowcem wiszącym lub lodospadem. */
	HANGING_ICEFALL,
	/** Bardzo zimna, płaska niecka jeziora równinnego z pionowymi spiętrzeniami lodu (torosami) na brzegach. */
	PLAINS_ICE_SHOVE
}
