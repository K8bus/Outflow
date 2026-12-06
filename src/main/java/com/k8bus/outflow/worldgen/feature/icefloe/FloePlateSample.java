package com.k8bus.outflow.worldgen.feature.icefloe;

/**
 * Wielokrotnie używana struktura wynikowa dla {@link IceFloeVoronoiSampler#sampleFloePlate},
 * eliminująca alokacje pamięci w pętli.
 */
public final class FloePlateSample {
	/** Współrzędna {@code X} środka wyznaczonej komórki kry w przestrzeni świata. */
	public double cellCenterX;
	/** Współrzędna {@code Z} środka wyznaczonej komórki kry w przestrzeni świata. */
	public double cellCenterZ;
	/** Znormalizowana odległość do najbliższej granicy wielokąta ({@code 0} na szwie, {@code ~0.5+} w środku). */
	public double edgeDist;
	/** Znormalizowana odległość do głównej granicy makro-płyty ({@code 0} na głównym pęknięciu, większa wewnątrz). */
	public double macroEdgeDist;
	/** Deterministyczny skrót (hash) identyfikujący komórkę kry. */
	public long cellHash;
	/** Klasa rozmiaru kry: {@code 0} = drobny odłamek w skupisku, {@code 1} = średnia płyta, {@code 2} = wielka kra. */
	public int sizeClass;
	// Bufory robocze bez alokacji do obliczania symetralnych w sąsiedztwie 3x3 Woronoja
	/** Współrzędne {@code X} punktów generatorów 9 komórek sąsiedztwa 3x3. */
	final double[] pxScratch = new double[9];
	/** Współrzędne {@code Z} punktów generatorów 9 komórek sąsiedztwa 3x3. */
	final double[] pzScratch = new double[9];
	/** Kwadraty odległości od badanego punktu do każdego z 9 generatorów sąsiedztwa 3x3. */
	final double[] d2Scratch = new double[9];
}
