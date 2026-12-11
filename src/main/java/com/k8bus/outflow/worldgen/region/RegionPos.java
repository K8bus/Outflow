package com.k8bus.outflow.worldgen.region;

import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Silnie typowane współrzędne oraz współdzielony, niemutowalny kontekst dla 4-poziomowej
 * hierarchii regionów Outflow (Peta -> Mega -> Macro -> Nano).
 */
public final class RegionPos {
	/** Klasa narzędziowa — brak możliwości tworzenia instancji. */
	private RegionPos() {
	}

	/**
	 * Współrzędne regionu poziomu 0 ({@link PetaRegion}).
	 *
	 * @param x współrzędna X regionu Peta
	 * @param z współrzędna Z regionu Peta
	 */
	public record PetaPos(int x, int z) {
		/** Przelicza współrzędne bloku świata na odpowiadający mu region Peta. */
		public static PetaPos fromBlock(int blockX, int blockZ, RegionProfile profile) {
			return new PetaPos(profile.blockToPeta(blockX), profile.blockToPeta(blockZ));
		}

		/** Zwraca nadrzędny region Peta zawierający podany region Mega. */
		public static PetaPos fromMega(MegaPos mega, RegionProfile profile) {
			return new PetaPos(profile.megaToPeta(mega.x), profile.megaToPeta(mega.z));
		}

		/** Zwraca minimalną współrzędną X w blokach należącą do tego regionu Peta. */
		public int minBlockX(RegionProfile profile) {
			return profile.petaMinBlock(x);
		}

		/** Zwraca minimalną współrzędną Z w blokach należącą do tego regionu Peta. */
		public int minBlockZ(RegionProfile profile) {
			return profile.petaMinBlock(z);
		}
	}

	/**
	 * Współrzędne regionu poziomu 1 ({@link MegaRegion}).
	 *
	 * @param x współrzędna X regionu Mega
	 * @param z współrzędna Z regionu Mega
	 */
	public record MegaPos(int x, int z) {
		/** Przelicza współrzędne bloku świata na odpowiadający mu region Mega. */
		public static MegaPos fromBlock(int blockX, int blockZ, RegionProfile profile) {
			return new MegaPos(profile.blockToMega(blockX), profile.blockToMega(blockZ));
		}

		/** Zwraca nadrzędny region Mega zawierający podany region Macro. */
		public static MegaPos fromMacro(MacroPos macro, RegionProfile profile) {
			return new MegaPos(profile.macroToMega(macro.x), profile.macroToMega(macro.z));
		}

		/** Zwraca minimalną współrzędną X w blokach należącą do tego regionu Mega. */
		public int minBlockX(RegionProfile profile) {
			return profile.megaMinBlock(x);
		}

		/** Zwraca minimalną współrzędną Z w blokach należącą do tego regionu Mega. */
		public int minBlockZ(RegionProfile profile) {
			return profile.megaMinBlock(z);
		}
	}

	/**
	 * Współrzędne regionu poziomu 2 ({@link MacroRegion}).
	 *
	 * @param x współrzędna X regionu Macro
	 * @param z współrzędna Z regionu Macro
	 */
	public record MacroPos(int x, int z) {
		/** Przelicza współrzędne bloku świata na odpowiadający mu region Macro. */
		public static MacroPos fromBlock(int blockX, int blockZ, RegionProfile profile) {
			return new MacroPos(profile.blockToMacro(blockX), profile.blockToMacro(blockZ));
		}

		/** Zwraca nadrzędny region Macro zawierający podany kafelek Nano. */
		public static MacroPos fromNano(NanoPos nano, RegionProfile profile) {
			return new MacroPos(profile.nanoToMacro(nano.x), profile.nanoToMacro(nano.z));
		}

		/** Zwraca minimalną współrzędną X w blokach należącą do tego regionu Macro. */
		public int minBlockX(RegionProfile profile) {
			return profile.macroMinBlock(x);
		}

		/** Zwraca minimalną współrzędną Z w blokach należącą do tego regionu Macro. */
		public int minBlockZ(RegionProfile profile) {
			return profile.macroMinBlock(z);
		}
	}

	/**
	 * Współrzędne kafelka poziomu 3 ({@link NanoRegion}).
	 *
	 * @param x współrzędna X kafelka Nano
	 * @param z współrzędna Z kafelka Nano
	 */
	public record NanoPos(int x, int z) {
		/** Przelicza współrzędne bloku świata na odpowiadający mu kafelek Nano. */
		public static NanoPos fromBlock(int blockX, int blockZ, RegionProfile profile) {
			return new NanoPos(profile.blockToNano(blockX), profile.blockToNano(blockZ));
		}

		/** Zwraca minimalną współrzędną X w blokach należącą do tego kafelka Nano. */
		public int minBlockX(RegionProfile profile) {
			return profile.nanoMinBlock(x);
		}

		/** Zwraca minimalną współrzędną Z w blokach należącą do tego kafelka Nano. */
		public int minBlockZ(RegionProfile profile) {
			return profile.nanoMinBlock(z);
		}
	}

	/**
	 * Lekki, przekazywany na czas pojedynczego zapytania kontekst generowania świata (Peta -> Mega -> Macro -> Nano),
	 * pozwalający uniknąć przetrzymywania referencji do obiektu świata w statycznych pamięciach podręcznych.
	 *
	 * @param registryAccess dostęp do rejestrów świata (m.in. biomy i funkcje gęstości)
	 * @param heightAccessor zakres wysokości wymiaru
	 * @param chunkGenerator aktywny generator chunków
	 * @param randomState    stan losowości i samplerów szumu generatora
	 * @param worldSeed      ziarno (seed) świata
	 * @param profile        rozwiązany profil skali regionów ({@link RegionProfile})
	 */
	public record RegionContext(
			HolderGetter.Provider registryAccess,
			LevelHeightAccessor heightAccessor,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			long worldSeed,
			RegionProfile profile
	) {
		/**
		 * Tworzy kontekst zapytania, automatycznie rozpoznając właściwy {@link RegionProfile} dla danego świata.
		 */
		public static RegionContext of(
				HolderGetter.Provider registryAccess,
				LevelHeightAccessor heightAccessor,
				ChunkGenerator chunkGenerator,
				RandomState randomState,
				long worldSeed
		) {
			return new RegionContext(
					registryAccess,
					heightAccessor,
					chunkGenerator,
					randomState,
					worldSeed,
					RegionProfile.resolve(registryAccess, worldSeed)
			);
		}
	}
}
