package com.k8bus.outflow.worldgen.glacier.sia;

/**
 * Stałe konfiguracyjne, rozmiary siatki, parametry fizyczne i progi filtracji
 * dla solvera lodowców alpejskich w przybliżeniu płytkiego lodu (Shallow Ice Approximation — SIA).
 */
public final class SiaGlacierConfig {
	/** Przesunięcie bitowe rozmiaru pojedynczej komórki siatki SIA ({@code 1 << 3 = 8x8} bloków). */
	public static final int CELL_SHIFT = 3;
	/** Długość boku jednej komórki siatki SIA w blokach (8 bloków). */
	public static final int CELL_SIZE = 1 << CELL_SHIFT;
	/** Maska bitowa do wyznaczania pozycji lokalnej (0..7) wewnątrz komórki SIA. */
	static final int CELL_MASK = CELL_SIZE - 1;
	/** Odwrotność rozmiaru komórki SIA używana przy interpolacji dwuliniowej i obliczaniu nachyleń. */
	static final float INV_CELL_SIZE = 1.0f / CELL_SIZE;

	/** Szerokość marginesu (halo) w komórkach dla Vanilla (512 bloków) zapewniająca bezszwowość między Macro. */
	static final int VANILLA_HALO_CELLS = 64;
	/** Szerokość marginesu (halo) w komórkach dla Lithosphere (576 bloków) dla rozległych sieci dolinnych. */
	static final int LITHOSPHERE_HALO_CELLS = 72;
	/** Liczba lat symulacji bilansu masy SIA dla profilu Vanilla. */
	static final int VANILLA_YEARS = 28;
	/** Liczba lat symulacji bilansu masy SIA dla profilu Lithosphere. */
	static final int LITHOSPHERE_YEARS = 38;
	/** Liczba podkroków lepkiego pełzania lodu przypadających na jeden rok bilansu masy. */
	static final int SIA_SUBSTEPS = 2;
	/** Liczba przebiegów zasklepiania wąskich przerw na zbiegu łączących się dopływów dolinnych. */
	static final int CONFLUENCE_BRIDGE_PASSES = 2;
	/** Liczba czystych przebiegów relaksacji lepkiej ({@code M_i = 0}) wygładzających górną powierzchnię lodu. */
	static final int RELAXATION_ITERATIONS = 10;
	/** Liczba kroków adwekcji materiału skalnego w dół lodowca (tworzenie moren bocznych i środkowych). */
	static final int DEBRIS_ADVECTION_STEPS = 18;
	/** Mały promień TPI (24 bloki) do wykrywania ciasnych kotłów lodowcowych i żlebów. */
	static final int TPI_SMALL_RADIUS = 3;
	/** Średni promień przekrojowy (48 bloków) do wykrywania przełęczy i dolin bocznych. */
	static final int TROUGH_MID_RADIUS = 6;
	/** Duży promień TPI dla Vanilla (56 bloków) do wykrywania szerokich niecek firnowych. */
	static final int TPI_LARGE_RADIUS_VANILLA = 7;
	/** Duży promień TPI dla Lithosphere (80 bloków) do wykrywania rozległych pól firnowych. */
	static final int TPI_LARGE_RADIUS_LITHO = 10;
	/** Szeroki promień przekrojowy dla Vanilla (72 bloki) wykrywający główne zbiegi dolin. */
	static final int TROUGH_WIDE_VANILLA = 9;
	/** Szeroki promień przekrojowy dla Lithosphere (88 bloków) wykrywający główne zbiegi dolin. */
	static final int TROUGH_WIDE_LITHO = 11;
	/** Promień rozmycia wpływu chłodnych szczytów dla Vanilla (56 bloków). */
	static final int CLIMATE_BLUR_VANILLA = 7;
	/** Promień rozmycia wpływu chłodnych szczytów dla Lithosphere (72 bloki). */
	static final int CLIMATE_BLUR_LITHO = 9;
	/** Współczynnik lepkości SIA regulujący płynność pełzania i łączenie się jęzorów w dolinach. */
	static final float SIA_VISCOSITY_K = 0.0062f;
	/** Maksymalny ułamek grubości lodu mogący odpłynąć z komórki w jednym kroku (warunek stabilności CFL). */
	static final float CFL_MAX_OUT_FRAC = 0.30f;
	/** Waga sąsiadów przekątnych w 9-punktowym izotropowym schemacie dyfuzji. */
	static final float DIAG_WEIGHT = 0.5f;
	/** Minimalna grubość lodu w komórce (poniżej tej wartości śladowy lód jest zerowany po symulacji). */
	static final float MIN_CELL_ICE = 0.85f;
	/** Minimalna liczba komórek spójnego lodowca w Vanilla, by nie został odrzucony jako łatka śniegu. */
	static final int MIN_GLACIER_CELLS_VANILLA = 30;
	/** Minimalna liczba komórek spójnego lodowca w Lithosphere. */
	static final int MIN_GLACIER_CELLS_LITHO = 46;
	/** Minimalna liczba komórek spójnego fragmentu lodu pozostawiana po odcięciu cienkich obrzeży na jeziorze. */
	static final int POST_CALVING_MIN_CELLS = 10;
	/** Minimalna rozpiętość pozioma (w blokach) prawdziwego lodowca w Vanilla. */
	static final float MIN_GLACIER_SPAN_VANILLA = 48.0f;
	/** Minimalna rozpiętość pozioma (w blokach) prawdziwego lodowca w Lithosphere. */
	static final float MIN_GLACIER_SPAN_LITHO = 64.0f;
	/** Minimalna maksymalna miąższość lodu (w blokach) wymagana do zachowania lodowca w Vanilla. */
	static final float MIN_GLACIER_PEAK_ICE_VANILLA = 5.5f;
	/** Minimalna maksymalna miąższość lodu (w blokach) wymagana do zachowania lodowca w Lithosphere. */
	static final float MIN_GLACIER_PEAK_ICE_LITHO = 7.0f;
	/** Minimalna sumaryczna objętość komórek lodu w Vanilla. */
	static final float MIN_GLACIER_VOLUME_VANILLA = 95.0f;
	/** Minimalna sumaryczna objętość komórek lodu w Lithosphere. */
	static final float MIN_GLACIER_VOLUME_LITHO = 175.0f;
	/** Minimalna deniwelacja powierzchni lodowca względem najniższego podłoża w Vanilla. */
	static final float MIN_GLACIER_RELIEF_VANILLA = 14.0f;
	/** Minimalna deniwelacja powierzchni lodowca względem najniższego podłoża w Lithosphere. */
	static final float MIN_GLACIER_RELIEF_LITHO = 18.0f;
	/** Minimalny spadek wysokości podłoża wzdłuż lodowca w Vanilla. */
	static final float MIN_GLACIER_BED_DROP_VANILLA = 8.0f;
	/** Minimalny spadek wysokości podłoża wzdłuż lodowca w Lithosphere. */
	static final float MIN_GLACIER_BED_DROP_LITHO = 12.0f;
	/** Minimalna liczba wysoko położonych komórek zasilających powyżej ELA w Vanilla. */
	static final int MIN_SOURCE_CELLS_VANILLA = 4;
	/** Minimalna liczba wysoko położonych komórek zasilających powyżej ELA w Lithosphere. */
	static final int MIN_SOURCE_CELLS_LITHO = 6;
	/** Maksymalny zasięg strefy proglacjalnej w komórkach SIA (22 komórki = 176 bloków gór lodowych i kry). */
	static final int PROGLACIAL_MAX_CELLS = 22;
	/** Maksymalny zasięg strefy proglacjalnej wyrażony w blokach (176 bloków). */
	static final int PROGLACIAL_MAX_BLOCKS = PROGLACIAL_MAX_CELLS * CELL_SIZE;
	/** Margines siatki proglacjalnej w komórkach (24 bloki) do bezszwowego odczytu środków płyt Woronoja. */
	static final int PROGLACIAL_PAD_CELLS = 3;
	/** Maksymalny margines wygaszania (w blokach) wokół struktur powierzchniowych (mieści się w sąsiedztwie 3x3 chunków). */
	public static final int STRUCTURE_MARGIN_BLOCKS = 16;
	/** Wartość wartownicza oznaczająca brak jeziora w danej komórce siatki. */
	public static final short UNSET_LAKE = Short.MIN_VALUE;
	/** Wartość wartownicza oznaczająca brak strefy proglacjalnej w danej komórce siatki. */
	static final short UNSET_PROGLACIAL = 1000;
	/** Minimalna miąższość lodowca (w blokach), aby mógł działać jako szczelna zapora piętrząca wodę w niecce. */
	static final float GLACIER_DAM_MIN_THICKNESS = 4.5f;
	/** Minimalny zapas wysokości (w blokach) krawędzi lodowca ponad spiętrzonym lustrem wody. */
	static final float GLACIER_IMPOUND_EDGE_CLEARANCE = 3.0f;
	/** Maksymalne podniesienie poziomu wody przez zaporę lodowcową w profilu Vanilla. */
	static final int MAX_GLACIAL_RAISE_VANILLA = 22;
	/** Maksymalne podniesienie poziomu wody przez zaporę lodowcową w profilu Lithosphere. */
	static final int MAX_GLACIAL_RAISE_LITHO = 32;
	/** Minimalna liczba komórek SIA (8x8) dla nowo utworzonego jeziora zaporowego w dolinie przegrodzonej lodowcem. */
	static final int MIN_NEW_IMPOUND_CELLS = 6;
	/** Czy generować pionowe klify nasunięcia na zderzeniach dwóch lodowców. */
	static final boolean ENABLE_GLACIER_COLLISIONS = true;
	/** Czy generować szerokie, meandrujące kaniony lodowcowe na polach lodowca. */
	static final boolean ENABLE_GLACIAL_CANYONS = false;
	/** Minimalny współczynnik pokrywy śnieżnej, od którego nad rdzeniem lodowym budowana jest osobna warstwa śniegu. */
	static final float SNOW_LAYER_MIN_COVER = 0.18f;
	/** Próg pełnej grubości czapy śnieżnej (2-3 bloki SNOW_BLOCK + pełne warstwy 1..7). */
	static final float SNOW_LAYER_FULL_COVER = 0.45f;

	/** Przesunięcia X dla 4 sąsiadów kardynalnych (E, W, S, N). */
	static final int[] DX4 = {1, -1, 0, 0};
	/** Przesunięcia Z dla 4 sąsiadów kardynalnych (E, W, S, N). */
	static final int[] DZ4 = {0, 0, 1, -1};
	/** Przesunięcia X dla 8 sąsiadów (4 kardynalne + 4 przekątne). */
	static final int[] DX8 = {1, -1, 0, 0, 1, 1, -1, -1};
	/** Przesunięcia Z dla 8 sąsiadów (4 kardynalne + 4 przekątne). */
	static final int[] DZ8 = {0, 0, 1, -1, 1, -1, 1, -1};
	/** Odległości euklidesowe (w jednostkach komórek) do każdego z 8 sąsiadów. */
	static final float[] DIST8 = {1.0f, 1.0f, 1.0f, 1.0f, 1.4142135f, 1.4142135f, 1.4142135f, 1.4142135f};

	private SiaGlacierConfig() {
	}
}
