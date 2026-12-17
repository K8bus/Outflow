package com.k8bus.outflow;

import com.k8bus.outflow.compat.OutflowOverworldTracker;
import com.k8bus.outflow.config.MegaPresetDetector;
import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.feature.CliffFaceFeature;
import com.k8bus.outflow.worldgen.feature.IceFloeFeature;
import com.k8bus.outflow.worldgen.lake.AlpineTarnFeature;
import com.k8bus.outflow.worldgen.region.OutflowRegionCommand;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import java.util.Set;
import java.util.function.Predicate;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
import net.fabricmc.fabric.api.biome.v1.BiomeSelectionContext;
import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
import net.fabricmc.fabric.api.biome.v1.ModificationPhase;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBiomeTags;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Główny punkt wejścia moda Outflow po stronie wspólnej (serwer i klient).
 * Odpowiada za wczytanie konfiguracji, rejestrację bloków, punktów zainteresowania (POI),
 * cech generacji terenu, modyfikacji biomów, nasłuchiwaczy datapacków oraz komend.
 */
public class Outflow implements ModInitializer {
	/** Identyfikator moda używany jako przestrzeń nazw wszystkich jego zasobów. */
	public static final String MOD_ID = "outflow";
	/** Logger moda Outflow. */
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	/** Zastępowalny, bezkolizyjny blok znacznika służący do oznaczania stawów wysokogórskich (POI). */
	public static Block TARN_MARKER;

	/** Instancja cechy generującej jeziora wysokogórskie (alpejskie stawy). */
	public static final Feature<NoneFeatureConfiguration> ALPINE_TARN_FEATURE = AlpineTarnFeature.INSTANCE;
	/** Klucz skonfigurowanej cechy jeziora wysokogórskiego. */
	public static final ResourceKey<ConfiguredFeature<?, ?>> ALPINE_TARN_CONFIGURED = ResourceKey.create(Registries.CONFIGURED_FEATURE, id("alpine_tarn_lake"));
	/** Klucz umieszczanej cechy jeziora wysokogórskiego w biomach. */
	public static final ResourceKey<PlacedFeature> ALPINE_TARN_PLACED = ResourceKey.create(Registries.PLACED_FEATURE, id("alpine_tarn_lake"));

	/** Instancja cechy generującej strome ściany skalne i klify. */
	public static final Feature<NoneFeatureConfiguration> CLIFF_FACE_FEATURE = CliffFaceFeature.INSTANCE;
	/** Klucz skonfigurowanej cechy ścian skalnych. */
	public static final ResourceKey<ConfiguredFeature<?, ?>> CLIFF_FACE_CONFIGURED = ResourceKey.create(Registries.CONFIGURED_FEATURE, id("cliff_face"));
	/** Klucz umieszczanej cechy ścian skalnych w biomach. */
	public static final ResourceKey<PlacedFeature> CLIFF_FACE_PLACED = ResourceKey.create(Registries.PLACED_FEATURE, id("cliff_face"));

	/** Instancja cechy generującej kry lodowe na powierzchni wody. */
	public static final Feature<NoneFeatureConfiguration> ICE_FLOE_FEATURE = IceFloeFeature.INSTANCE;
	/** Klucz skonfigurowanej cechy kier lodowych. */
	public static final ResourceKey<ConfiguredFeature<?, ?>> ICE_FLOE_CONFIGURED = ResourceKey.create(Registries.CONFIGURED_FEATURE, id("ice_floe"));
	/** Klucz umieszczanej cechy kier lodowych w biomach. */
	public static final ResourceKey<PlacedFeature> ICE_FLOE_PLACED = ResourceKey.create(Registries.PLACED_FEATURE, id("ice_floe"));

	/**
	 * Inicjalizuje mod podczas uruchamiania gry: wczytuje pliki konfiguracyjne z {@code config/outflow/},
	 * rejestruje bloki, POI, typy cech, modyfikacje biomów Overworldu, detekcję datapacków oraz komendy.
	 */
	@Override
	public void onInitialize() {
		LOGGER.info("Initializing Outflow / Zenith Phase...");
		OutflowConfig.load();

		// Rejestracja bloku znacznika stawów górskich oraz powiązanego punktu zainteresowania (POI)
		ResourceKey<Block> markerKey = ResourceKey.create(Registries.BLOCK, id("tarn_marker"));
		TARN_MARKER = new Block(BlockBehaviour.Properties.of().replaceable().noCollission().noOcclusion());
		Registry.register(BuiltInRegistries.BLOCK, markerKey, TARN_MARKER);
		PoiTypes.register(
				BuiltInRegistries.POINT_OF_INTEREST_TYPE,
				ResourceKey.create(Registries.POINT_OF_INTEREST_TYPE, id("alpine_tarn")),
				Set.copyOf(TARN_MARKER.getStateDefinition().getPossibleStates()),
				0,
				1
		);

		// Rejestracja niestandardowych cech generacji terenu
		Registry.register(BuiltInRegistries.FEATURE, id("alpine_tarn_lake"), ALPINE_TARN_FEATURE);
		Registry.register(BuiltInRegistries.FEATURE, id("cliff_face"), CLIFF_FACE_FEATURE);
		Registry.register(BuiltInRegistries.FEATURE, id("ice_floe"), ICE_FLOE_FEATURE);

		// Dodanie cech moda do wszystkich biomów Overworldu (w tym dodawanych przez Lithostitched/TerraBlender, np. Nature's Spirit)
		Predicate<BiomeSelectionContext> overworldBiomes = BiomeSelectors.foundInOverworld()
				.or(BiomeSelectors.tag(BiomeTags.IS_OVERWORLD))
				.or(BiomeSelectors.tag(ConventionalBiomeTags.IS_OVERWORLD));
		BiomeModifications.addFeature(overworldBiomes, GenerationStep.Decoration.LOCAL_MODIFICATIONS, ALPINE_TARN_PLACED);
		BiomeModifications.addFeature(overworldBiomes, GenerationStep.Decoration.LOCAL_MODIFICATIONS, CLIFF_FACE_PLACED);
		BiomeModifications.addFeature(overworldBiomes, GenerationStep.Decoration.TOP_LAYER_MODIFICATION, ICE_FLOE_PLACED);

		// Usunięcie waniliowych źródeł wody w biomach górskich, aby nie zakłócały hydrologii moda
		if (OutflowConfig.main().removeMountainWaterSprings) {
			BiomeModifications.create(id("remove_springs"))
					.add(ModificationPhase.REPLACEMENTS, BiomeSelectors.tag(BiomeTags.IS_MOUNTAIN), context -> {
						ResourceKey<PlacedFeature> springWater = ResourceKey.create(
								Registries.PLACED_FEATURE,
								ResourceLocation.fromNamespaceAndPath("minecraft", "spring_water")
						);
						context.getGenerationSettings().removeFeature(GenerationStep.Decoration.FLUID_SPRINGS, springWater);
					});
		}

		// Rejestracja aktywnych datapacków serwera na potrzeby automatycznego wykrywania presetu MEGA
		// (m.in. Tectonic, Lithosphere, Terratonic, JJ Thunder To The Max)
		ServerLifecycleEvents.SERVER_STARTING.register(server -> {
			MegaPresetDetector.updateActiveDatapacks(server.getPackRepository().getSelectedIds());
		});
		ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, resourceManager, success) -> {
			if (success) {
				MegaPresetDetector.updateActiveDatapacks(server.getPackRepository().getSelectedIds());
				OutflowRegions.clearAllCaches();
			}
		});

		// Rejestracja śledzenia aktywnego Overworldu na potrzeby opcjonalnych mostków LOD
		OutflowOverworldTracker.register();

		// Rejestracja komendy do obsługi i podglądu regionów oraz konfiguracji Outflow
		OutflowRegionCommand.register();

		LOGGER.info("[Outflow] Registered Zenith features.");
	}

	/**
	 * Tworzy identyfikator zasobu w przestrzeni nazw moda Outflow.
	 *
	 * @param path ścieżka zasobu wewnątrz przestrzeni nazw {@link #MOD_ID}
	 * @return pełny identyfikator zasobu
	 */
	public static ResourceLocation id(String path) {
		return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
	}
}
