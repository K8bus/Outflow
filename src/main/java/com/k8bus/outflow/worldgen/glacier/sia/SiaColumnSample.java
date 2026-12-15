package com.k8bus.outflow.worldgen.glacier.sia;

import com.k8bus.outflow.worldgen.feature.icefloe.FloePlateSample;
import com.k8bus.outflow.worldgen.region.NanoRegion;

/**
 * Wielokrotnego użytku struktura wynikowa ewaluacji pojedynczej kolumny bloku {@code (wx, wz)}
 * w polu lodowcowym SIA bez dodatkowych alokacji na stercie.
 */
public final class SiaColumnSample {
	/** Czy w kolumnie występuje lód (lodowiec, klif, góra lodowa lub odłamek). */
	public boolean hasIce;
	/** Czy kolumna należy do pionowej ściany czołowej klifu cielenia. */
	public boolean isSheerCliff;
	/** Czy kolumna stanowi górną przewieszkę lodową klifu wysuniętą nad otwartą wodę przed progiem 2D. */
	public boolean isCliffOverhang;
	/** Czy kolumna należy do klifu nasunięcia z białego lodu na kolizji dwóch lodowców. */
	public boolean isThrustCliff;
	/** Czy kolumna leży na półce/uskoku w połowie wysokości ściany klifu cielenia. */
	public boolean isCliffBench;
	/** Czy kolumna leży w żłobionej wnęce klifu cielenia (podcinanej przy linii wody). */
	public boolean isFluteRecess;
	/** Czy w kolumnie wycięto poprzeczną szczelinę lodowcową (crevasse). */
	public boolean isCrevasse;
	/** Czy kolumna oznacza szczelinę brzeżną (bergschrund). */
	public boolean isBergschrund;
	/** Czy kolumna należy do stromego lodospadu (icefall). */
	public boolean isIcefall;
	/** Czy kolumna oznacza powierzchniowy kanał wód roztopowych. */
	public boolean isMeltChannel;
	/** Czy w kolumnie przebiega smuga moreny bocznej lub środkowej. */
	public boolean isMoraineStreak;
	/** Czy kolumna leży w górnej strefie akumulacji (polu firnowym). */
	public boolean isFirnField;
	/** Czy wierzch lodowca w tej kolumnie powinien być przykryty blokami i warstwami śniegu. */
	public boolean hasSnowSurface;
	/** Czy nad rdzeniem lodowym tej kolumny leży osobna warstwa pokrywy śnieżnej (SNOW_BLOCK + warstwy 1..7). */
	public boolean hasSnowLayer;
	/** Czy kolumna leży na cienkim, wygaszającym się brzegu lądowego czoła lodowca. */
	public boolean isSnoutEdge;
	/** Czy w kolumnie należy postawić wał lądowej moreny czołowej. */
	public boolean isTerminalMoraine;
	/** Czy na powierzchni kolumny należy umieścić osad żwirowo-piaszczysty (sandr). */
	public boolean isOutwashGravel;
	/** Czy kolumna leży nad obszarem jeziora Priority-Flood. */
	public boolean isOverLake;
	/** Czy w kolumnie występuje woda podniesiona lub spiętrzona przez zaporę lodowcową. */
	public boolean isImpoundedLake;
	/** Czy kolumna leży w strefie proglacjalnej przed klifem cielenia. */
	public boolean isProglacialZone;
	/** Czy na lustrze wody bezpośrednio pod klifem występuje kasza lodowa (brash ice). */
	public boolean isBrashApron;
	/** Czy w kolumnie znajduje się wyrzeźbiona dryfująca góra lodowa. */
	public boolean isIceberg;
	/** Czy w kolumnie znajduje się mniejszy świeżo odłamany kawał lodu (growler). */
	public boolean isGrowler;
	/** Czy góra lodowa ma domieszkę osadów morenowych. */
	public boolean isDirtyIceberg;
	/** Czy kolumna stanowi zanurzoną półkę lodową pod powierzchnią wody. */
	public boolean isSubmergedShelf;
	/** Czy na powierzchni wody należy zasiać lód dla fazy {@link IceFloePhase} (wielokątne kry). */
	public boolean seedFloeIce;
	/** Surowa, zinterpolowana dwuliniowo miąższość lodu przed wygaszaniem krawędzi. */
	public float rawThickness;
	/** Efektywna miąższość lodu używana przy umieszczaniu bloków. */
	public float renderThickness;
	/** Zinterpolowana dwuliniowo wysokość podłoża skalnego B. */
	public float bedInterp;
	/** Zinterpolowany wskaźnik strefy (-1 = ablacja, +1 = pole firnowe). */
	public float zoneValue;
	/** Zinterpolowany wskaźnik naprężeń rozciągających (0..1). */
	public float strainValue;
	/** Zinterpolowany ładunek morenowy (0..1). */
	public float moraineValue;
	/** Wartość fali ogiwów (łukowatych pasm przepływu lodu) z zakresu -1..1. */
	public float ogiveWave;
	/** Docelowa wysokość wału lądowej moreny czołowej w blokach. */
	public float terminalMoraineHeight;
	/** Dokładna zmiennoprzecinkowa wysokość górnej powierzchni lodu (używana do doboru 1..7 warstw śniegu). */
	public float topYFloat;
	/** Całkowitoliczbowa wysokość Y górnego pełnego bloku lodu/śniegu. */
	public int iceTopY;
	/** Dokładna zmiennoprzecinkowa wysokość górnej powierzchni warstwy lodu (rdzenia pod śniegiem). */
	public float iceCoreTopYFloat;
	/** Całkowitoliczbowa wysokość Y górnego pełnego bloku warstwy lodu (rdzenia pod śniegiem). */
	public int iceCoreTopY;
	/** Całkowitoliczbowa wysokość Y dolnej granicy lodu (lub spodu podwodnego kila). */
	public int iceBottomY;
	/** Poziom lustra wody jeziora w tej kolumnie (lub {@link SiaGlacierConfig#UNSET_LAKE}). */
	public int lakeWaterY;
	/** Podniesiony przez zaporę lodowcową poziom lustra wody (lub {@link SiaGlacierConfig#UNSET_LAKE}). */
	public int impoundedWaterY;
	/** Liczba cienkich warstw śniegu (0..7) do ułożenia na {@link #iceTopY} + 1. */
	public int snowCapLayers;
	/** Ciągły współczynnik pokrywy śnieżnej powierzchni lodowca (0 = nagi lód, 1 = pełna czapa śnieżna). */
	public float snowCover;
	/** Odległość od klifu cielenia w blokach (dla kolumn proglacjalnych). */
	public float proglacialDist;
	/** Faza przepływu wykorzystywana do rysowania warstw (strat) niebieskiego i zbitego lodu. */
	public float flowPhase;
	/** Wstępnie wyliczone parametry 3D profilu ściany klifu cielenia (bez alokacji). */
	public float cliffFrontSigned;
	public float cliffUndercutDepth;
	public float cliffUndercutArchH;
	public float cliffOverhangReach;
	public float cliffWallFade;
	public float cliffWarp;
	public float cliffDamSafety;
	/** Lokalny wskaźnik kształtu linii cielenia: {@code +1} = wysunięte żebro seraka, {@code -1} = wklęsła zatoka cielenia. */
	public float cliffRibFactor;
	/** Wysokość bazowa Y styku ściany nasunięcia z powierzchnią niższego lodowca (lub {@link Integer#MIN_VALUE}). */
	public int cliffRefBaseY;
	/** Intensywność ściany/grubości lodu (0..100) przekazywana do kafelka {@link NanoRegion}. */
	public byte wallIntensity;
	/** Bufor roboczy do bezalokacyjnego próbkowania wielokątnych płyt kry z {@link IceFloePhase}. */
	final FloePlateSample floeScratch = new FloePlateSample();
	/** Bufory robocze współdzielonego rzeźbienia szczelin i kanionów bez alokacji. */
	float crevasseCutScratch;
	float crevasseLipFadeScratch;
	boolean crevasseHitWallScratch;
	int crevasseWallBaseYScratch;
	/** Bufory robocze cech kolizyjnych i ostańców z {@link SiaColumnSurfaceFeatures} bez alokacji. */
	float collTopYFloat;
	boolean collThrustCliff;
	boolean collThrustPrecipice;
	boolean collThrustFlute;
	boolean collThrustCrack;
	boolean collThrustOverhang;
	int collThrustOverhangBotY;
	int collThrustRefBaseY;
	float collThrustShoulderSnowFade;
	float collOstaniecSnowFactor;
	float collPlateauTopMask;
	int collPillarWallIntensity;
	/** Wysokość Y powierzchni przed wycięciem szczeliny oraz znormalizowany ułamek głębokości wcięcia [0..1]. */
	public float crevassePreTopYFloat;
	public float crevasseCutRatio;

	/** Zeruje wszystkie pola przed ponowną ewaluacją kolejnej kolumny. */
	public void reset() {
		hasIce = false;
		isSheerCliff = false;
		isCliffOverhang = false;
		isThrustCliff = false;
		isCliffBench = false;
		isFluteRecess = false;
		isCrevasse = false;
		isBergschrund = false;
		isIcefall = false;
		isMeltChannel = false;
		isMoraineStreak = false;
		isFirnField = false;
		hasSnowSurface = false;
		hasSnowLayer = false;
		isSnoutEdge = false;
		isTerminalMoraine = false;
		isOutwashGravel = false;
		isOverLake = false;
		isImpoundedLake = false;
		isProglacialZone = false;
		isBrashApron = false;
		isIceberg = false;
		isGrowler = false;
		isDirtyIceberg = false;
		isSubmergedShelf = false;
		seedFloeIce = false;
		rawThickness = 0.0f;
		renderThickness = 0.0f;
		bedInterp = 0.0f;
		zoneValue = 0.0f;
		strainValue = 0.0f;
		moraineValue = 0.0f;
		ogiveWave = 0.0f;
		terminalMoraineHeight = 0.0f;
		topYFloat = 0.0f;
		iceTopY = 0;
		iceCoreTopYFloat = 0.0f;
		iceCoreTopY = 0;
		iceBottomY = 0;
		lakeWaterY = SiaGlacierConfig.UNSET_LAKE;
		impoundedWaterY = SiaGlacierConfig.UNSET_LAKE;
		snowCapLayers = 0;
		snowCover = 0.0f;
		proglacialDist = SiaGlacierConfig.UNSET_PROGLACIAL;
		crevassePreTopYFloat = 0.0f;
		crevasseCutRatio = 0.0f;
		flowPhase = 0.0f;
		cliffFrontSigned = 0.0f;
		cliffUndercutDepth = 0.0f;
		cliffUndercutArchH = 0.0f;
		cliffOverhangReach = 0.0f;
		cliffWallFade = 0.0f;
		cliffWarp = 0.0f;
		cliffDamSafety = 1.0f;
		cliffRibFactor = 0.0f;
		cliffRefBaseY = Integer.MIN_VALUE;
		wallIntensity = 0;
		crevasseCutScratch = 0.0f;
		crevasseLipFadeScratch = 1.0f;
		crevasseHitWallScratch = false;
		crevasseWallBaseYScratch = 0;
	}
}
