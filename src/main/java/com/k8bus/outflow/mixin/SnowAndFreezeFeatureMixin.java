package com.k8bus.outflow.mixin;

import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.region.NanoRegion;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.k8bus.outflow.worldgen.region.RegionPos;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.feature.SnowAndFreezeFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Mixin dla waniliowej cechy {@link SnowAndFreezeFeature} ({@code minecraft:freeze_top_layer}).
 * Zapobiega zamarzaniu 1–2-blokowych pasków wody wzdłuż granic chunków w lagunach proglacjalnych
 * ({@code COLD_OCEAN}) oraz jeziorach {@code OCEAN} / {@code LUKEWARM_OCEAN}, gdy {@code BiomeManager}
 * podczas etapu {@code TOP_LAYER_MODIFICATION} odczytuje 2 bloki za granicą chunka jeszcze nieudekorowany
 * zimny biom górski sąsiada.
 */
@Mixin(SnowAndFreezeFeature.class)
public class SnowAndFreezeFeatureMixin {
	/**
	 * Zatrzymuje zamarzanie lustra wody wywołane wyłącznie rozmyciem biomu przez granicę chunka,
	 * jeśli bieżąca kolumna kwartowa w samym chunku należy do jeziora lub laguny o niezamarzającym biomie wodnym.
	 */
	@WrapOperation(
			method = "place",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/level/biome/Biome;shouldFreeze(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Z)Z"
			)
	)
	private boolean outflow$preventChunkBorderLeakFreeze(
			Biome biome,
			LevelReader level,
			BlockPos belowPos,
			boolean mustBeAtEdge,
			Operation<Boolean> original
	) {
		if (!original.call(biome, level, belowPos, mustBeAtEdge)) {
			return false;
		}
		if (OutflowConfig.glaciers().glacierWorldEnabled) {
			return true;
		}
		if (level instanceof WorldGenLevel genLevel && Level.OVERWORLD.equals(genLevel.getLevel().dimension())) {
			int wx = belowPos.getX();
			int wy = belowPos.getY();
			int wz = belowPos.getZ();
			ChunkAccess chunk = genLevel.getChunk(wx >> 4, wz >> 4);
			Holder<Biome> quartBiome = chunk.getNoiseBiome((wx & 15) >> 2, wy >> 2, (wz & 15) >> 2);
			if (genLevel.getLevel() instanceof ServerLevel serverLevel) {
				RegionPos.RegionContext ctx = RegionPos.RegionContext.of(
						genLevel.registryAccess(),
						genLevel,
						serverLevel.getChunkSource().getGenerator(),
						serverLevel.getChunkSource().randomState(),
						genLevel.getSeed()
				);
				NanoRegion nano = OutflowRegions.getNanoForChunk(ctx, wx >> 4, wz >> 4);
				if (!nano.isEmpty()) {
					if (nano.hasFlag(wx, wz, NanoRegion.FLAG_GLACIER) && wy < nano.iceBottomYAt(wx, wz)) {
						return false;
					}
					if ((quartBiome.is(Biomes.COLD_OCEAN) || quartBiome.is(Biomes.OCEAN) || quartBiome.is(Biomes.LUKEWARM_OCEAN))
							&& nano.hasFlag(wx, wz, NanoRegion.FLAG_LAKE)) {
						return false;
					}
				}
			}
			if (quartBiome.is(Biomes.COLD_OCEAN) || quartBiome.is(Biomes.OCEAN) || quartBiome.is(Biomes.LUKEWARM_OCEAN)) {
				if (wy > genLevel.getSeaLevel() + 2) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Chroni wielowarstwowy śnieg ({@code LAYERS > 1}) wygenerowany przez {@code SiaSnowPostSmoother}
	 * przed nadpisaniem do pojedynczej warstwy ({@code Blocks.SNOW.defaultBlockState()}), gdy
	 * {@code minecraft:freeze_top_layer} uruchomi się po {@code outflow:ice_floe} w etapie
	 * {@code TOP_LAYER_MODIFICATION} (np. w biomach z modów lub przy przetasowaniu kolejności cech).
	 */
	@WrapOperation(
			method = "place",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/level/biome/Biome;shouldSnow(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)Z"
			)
	)
	private boolean outflow$preserveMultiLayerSnow(
			Biome biome,
			LevelReader level,
			BlockPos snowPos,
			Operation<Boolean> original
	) {
		BlockState existing = level.getBlockState(snowPos);
		if (existing.is(Blocks.SNOW) && existing.getValue(SnowLayerBlock.LAYERS) > 1) {
			return false;
		}
		if (existing.isAir() && level.getBlockState(snowPos.below()).is(Blocks.SNOW_BLOCK)) {
			return false;
		}
		return original.call(biome, level, snowPos);
	}
}
