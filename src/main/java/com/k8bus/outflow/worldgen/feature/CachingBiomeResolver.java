package com.k8bus.outflow.worldgen.feature;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Lekki buforujący adapter do odczytu biomów z {@link BiomeSource} dla pojedynczego wątku roboczego.
 * Zastępuje metodę {@code BiomeSource#createCachingResolver(RandomState)} niedostępną w MC 26.1 i 1.21.1.
 */
public final class CachingBiomeResolver {
	private static final int CACHE_SIZE = 4096;
	private static final int CACHE_MASK = CACHE_SIZE - 1;

	private final BiomeSource biomeSource;
	private final Climate.Sampler sampler;
	private final int[] xs = new int[CACHE_SIZE];
	private final int[] ys = new int[CACHE_SIZE];
	private final int[] zs = new int[CACHE_SIZE];
	@SuppressWarnings("unchecked")
	private final Holder<Biome>[] values = new Holder[CACHE_SIZE];

	private CachingBiomeResolver(BiomeSource biomeSource, Climate.Sampler sampler) {
		this.biomeSource = biomeSource;
		this.sampler = sampler;
	}

	/**
	 * Tworzy nowy buforujący próbnik biomów powiązany z podanym {@link BiomeSource} oraz {@link RandomState}.
	 */
	public static CachingBiomeResolver create(BiomeSource biomeSource, RandomState randomState) {
		return new CachingBiomeResolver(biomeSource, FastHeightSampler.threadLocalBiomeSampler(randomState));
	}

	/**
	 * Zwraca biom w zadanym punkcie siatki ćwiartek bloków {@code (quartX, quartY, quartZ)},
	 * korzystając z bezpośredniej pamięci podręcznej 1-do-1 bez alokacji obiektów.
	 */
	public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ) {
		int h = (quartX * 73856093) ^ (quartY * 19349663) ^ (quartZ * 83492791);
		int slot = (h ^ (h >>> 16)) & CACHE_MASK;
		Holder<Biome> cached = values[slot];
		if (cached != null && xs[slot] == quartX && ys[slot] == quartY && zs[slot] == quartZ) {
			return cached;
		}
		Holder<Biome> resolved = biomeSource.getNoiseBiome(quartX, quartY, quartZ, sampler);
		xs[slot] = quartX;
		ys[slot] = quartY;
		zs[slot] = quartZ;
		values[slot] = resolved;
		return resolved;
	}
}
