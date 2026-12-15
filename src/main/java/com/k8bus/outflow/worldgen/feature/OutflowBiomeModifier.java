package com.k8bus.outflow.worldgen.feature;

import com.k8bus.outflow.Outflow;
import com.k8bus.outflow.config.OutflowConfig;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.neoforged.neoforge.common.Tags;
import net.neoforged.neoforge.common.world.BiomeModifier;
import net.neoforged.neoforge.common.world.ModifiableBiomeInfo;

/**
 * Modyfikator biomów NeoForge dla moda Outflow:
 * <ul>
 *   <li>dodaje cechy {@code alpine_tarn_lake}, {@code cliff_face} i {@code ice_floe} do biomów Overworldu,</li>
 *   <li>opcjonalnie usuwa waniliowe źródła wody ({@code minecraft:spring_water}) z biomów górskich,
 *       gdy {@code removeMountainWaterSprings} jest włączone w konfiguracji.</li>
 * </ul>
 */
public record OutflowBiomeModifier(
		Holder<PlacedFeature> alpineTarn,
		Holder<PlacedFeature> cliffFace,
		Holder<PlacedFeature> iceFloe
) implements BiomeModifier {
	private static final ResourceKey<PlacedFeature> SPRING_WATER = ResourceKey.create(
			Registries.PLACED_FEATURE,
			Identifier.fromNamespaceAndPath("minecraft", "spring_water")
	);

	/** Kodek serializacji modyfikatora biomów rejestrowany w NeoForge. */
	public static final MapCodec<OutflowBiomeModifier> CODEC = RecordCodecBuilder.mapCodec(instance ->
			instance.group(
					PlacedFeature.CODEC.fieldOf("alpine_tarn").forGetter(OutflowBiomeModifier::alpineTarn),
					PlacedFeature.CODEC.fieldOf("cliff_face").forGetter(OutflowBiomeModifier::cliffFace),
					PlacedFeature.CODEC.fieldOf("ice_floe").forGetter(OutflowBiomeModifier::iceFloe)
			).apply(instance, OutflowBiomeModifier::new)
	);

	@Override
	public void modify(
			RegistryAccess registries,
			Holder<Biome> biome,
			Phase phase,
			ModifiableBiomeInfo.BiomeInfo.Builder builder
	) {
		if (phase == Phase.ADD) {
			if (biome.is(BiomeTags.IS_OVERWORLD) || biome.is(Tags.Biomes.IS_OVERWORLD)) {
				builder.getGenerationSettings().addFeature(GenerationStep.Decoration.LOCAL_MODIFICATIONS, alpineTarn);
				builder.getGenerationSettings().addFeature(GenerationStep.Decoration.LOCAL_MODIFICATIONS, cliffFace);
				builder.getGenerationSettings().addFeature(GenerationStep.Decoration.TOP_LAYER_MODIFICATION, iceFloe);
			}
		} else if (phase == Phase.REMOVE) {
			if (OutflowConfig.main().removeMountainWaterSprings
					&& (biome.is(BiomeTags.IS_MOUNTAIN) || biome.is(Tags.Biomes.IS_MOUNTAIN))) {
				builder.getGenerationSettings()
						.getFeatures(GenerationStep.Decoration.FLUID_SPRINGS)
						.removeIf(holder -> holder.is(SPRING_WATER));
			}
		}
	}

	@Override
	public MapCodec<? extends BiomeModifier> codec() {
		return Outflow.OUTFLOW_BIOME_MODIFIER.get();
	}
}
