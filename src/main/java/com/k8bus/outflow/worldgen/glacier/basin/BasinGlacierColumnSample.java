package com.k8bus.outflow.worldgen.glacier.basin;

import com.k8bus.outflow.worldgen.feature.icefloe.FloePlateSample;

/**
 * Reużywalny kontener na wynik ewaluacji Nano pojedynczej kolumny {@code (wx, wz)}.
 * Jedna instancja jest resetowana i używana wielokrotnie w pętli po chunku (zero alokacji per kolumna).
 */
public final class BasinGlacierColumnSample {
	/** Czy w tej kolumnie ma stanąć lód (lodowiec, góra lodowa, growler lub toros). */
	public boolean hasIce;
	/** Czy kolumna leży na obszarze otwartego jeziora proglacjalnego przed klifem cielenia. */
	public boolean isLagoon;
	/** Czy w kolumnie znajduje się cielona góra lodowa. */
	public boolean isIceberg;
	/** Czy w kolumnie znajduje się mniejszy dryfujący odłam lodu (growler / bergy-bit). */
	public boolean isGrowler;
	/** Czy przy płytkim brzegu ma wystawać pojedynczy ciemny głaz polodowcowy. */
	public boolean isShoreBoulder;
	/** Czy pod powierzchnią wody jest podwodna półka z niebieskiego lodu wokół góry lodowej. */
	public boolean isSubmergedShelf;
	/** Czy kolumna leży w pasie śryżu / gruzu lodowego (brash ice) u podnóża klifu. */
	public boolean isBrashApron;
	/** Czy kolumna trafia w poprzeczną szczelinę lodowcową (lub gołą płytę lodu w ICE_SHOVE_PLAINS). */
	public boolean isCrevasse;
	/** Czy na powierzchni lodu biegnie ciemna smuga gruzu morenowego (bocznego lub środkowego). */
	public boolean isMoraineStreak;
	/** Czy kolumna należy do pionowej ściany czołowej klifu cielenia (lub krawędzi brzegowej torosu). */
	public boolean isSheerFace;
	/** Czy kolumna leży we wgłębieniu pionowego żłobienia klifu (albo w spoinie między krami torosów). */
	public boolean isFluteRecess;
	/** Czy kolumna leży na lądowym brzegu (poza konturem wody) w trybie torosów. */
	public boolean isShoreLip;
	/** Czy góra lodowa / growler zawiera wtopiony materiał morenowy (tuf/żwir). */
	public boolean isDirtyIceberg;
	/** Górna wysokość Y lodu w kolumnie (całe bloki). */
	public int iceTopY;
	/** Dolna wysokość Y lodu w kolumnie (kil podwodny lub spód lodowca). */
	public int iceBottomY;
	/** Liczba dodatkowych warstw śniegu (0..7) na szczycie kolumny do wygładzania krzywizny dachu. */
	public int snowCapLayers;
	/** Wysokość podcięcia nawisu (obecnie zarezerwowane / 0 dla torosów). */
	public int overhangUndercutHeight;
	/** Odległość od ściany czołowej klifu (dodatnia za klifem, ujemna przed klifem na jeziorze). */
	public float faceDist;
	/** Współrzędna kolumny wzdłuż osi spływu (używana m.in. do ukosowania warstw lodu). */
	public float flowProj;
	/** Znormalizowana intensywność/grubość lodu w skali 0..100. */
	public byte wallIntensity;
	/** Zinterpolowana wysokość podłoża z siatki basenu lub doliny (do wykrywania wyrw jaskiniowych). */
	public float terrainInterpH;
	/** Maksymalna i minimalna wysokość podłoża na 4 narożnikach bieżącej komórki siatki. */
	public float terrainMaxCornerH;
	public float terrainMinCornerH;
	/** Liczba narożników komórki (0..4) należących do basenu jeziora. */
	public byte basinCorners;
	/** Bufory robocze współdzielone między wywołaniami (zero alokacji w pętli). */
	final FloePlateSample plateScratch = new FloePlateSample();
	final float[] normScratch = new float[2];

	/** Zeruje wszystkie pola przed oceną kolejnej kolumny. */
	public void reset() {
		hasIce = false;
		isLagoon = false;
		isIceberg = false;
		isGrowler = false;
		isShoreBoulder = false;
		isSubmergedShelf = false;
		isBrashApron = false;
		isCrevasse = false;
		isMoraineStreak = false;
		isSheerFace = false;
		isFluteRecess = false;
		isShoreLip = false;
		isDirtyIceberg = false;
		iceTopY = Short.MIN_VALUE;
		iceBottomY = Short.MIN_VALUE;
		snowCapLayers = 0;
		overhangUndercutHeight = 0;
		faceDist = 0.0f;
		flowProj = 0.0f;
		wallIntensity = 0;
		terrainInterpH = 0.0f;
		terrainMaxCornerH = 0.0f;
		terrainMinCornerH = 0.0f;
		basinCorners = 0;
	}
}
