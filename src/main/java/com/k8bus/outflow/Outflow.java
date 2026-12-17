package com.k8bus.outflow;

import com.k8bus.outflow.compat.OutflowOverworldTracker;
import com.k8bus.outflow.config.MegaPresetDetector;
import com.k8bus.outflow.config.OutflowConfig;
import com.k8bus.outflow.worldgen.feature.CliffFaceFeature;
import com.k8bus.outflow.worldgen.feature.IceFloeFeature;
import com.k8bus.outflow.worldgen.feature.OutflowBiomeModifier;
import com.k8bus.outflow.worldgen.lake.AlpineTarnFeature;
import com.k8bus.outflow.worldgen.region.OutflowRegionCommand;
import com.k8bus.outflow.worldgen.region.OutflowRegions;
import com.mojang.serialization.MapCodec;
import java.util.Set;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.world.BiomeModifier;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Główny punkt wejścia moda Outflow po stronie wspólnej (serwer i klient) w NeoForge.
 * Odpowiada za wczytanie konfiguracji, rejestrację bloków, punktów zainteresowania (POI),
 * cech generacji terenu, modyfikatorów biomów, nasłuchiwaczy datapacków oraz komend.
 */
@Mod(Outflow.MOD_ID)
public class Outflow {
	/** Identyfikator moda używany jako przestrzeń nazw wszystkich jego zasobów. */
	public static final String MOD_ID = "outflow";
	/** Logger moda Outflow. */
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	/** Rejestr bloków moda Outflow. */
	public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(MOD_ID);
	/** Rejestr punktów zainteresowania (POI) moda Outflow. */
	public static final DeferredRegister<PoiType> POI_TYPES = DeferredRegister.create(Registries.POINT_OF_INTEREST_TYPE, MOD_ID);
	/** Rejestr typów cech generacji terenu moda Outflow. */
	public static final DeferredRegister<MapCodec<? extends Feature>> FEATURE_TYPES = DeferredRegister.create(Registries.FEATURE_TYPE, MOD_ID);
	/** Rejestr serializatorów modyfikatorów biomów NeoForge dla moda Outflow. */
	public static final DeferredRegister<MapCodec<? extends BiomeModifier>> BIOME_MODIFIER_SERIALIZERS =
			DeferredRegister.create(NeoForgeRegistries.Keys.BIOME_MODIFIER_SERIALIZERS, MOD_ID);

	/** Zastępowalny, bezkolizyjny blok znacznika służący do oznaczania stawów wysokogórskich (POI). */
	public static final DeferredBlock<Block> TARN_MARKER_BLOCK = BLOCKS.registerBlock(
			"tarn_marker",
			props -> new Block(props.replaceable().noCollision().noOcclusion())
	);

	/** Bezpośrednie odwołanie do bloku znacznika po rejestracji (zachowane dla zgodności wywołań w worldgen). */
	public static Block TARN_MARKER;

	/** Punkt zainteresowania (POI) dla stawów wysokogórskich. */
	public static final DeferredHolder<PoiType, PoiType> ALPINE_TARN_POI = POI_TYPES.register(
			"alpine_tarn",
			() -> new PoiType(Set.copyOf(TARN_MARKER_BLOCK.get().getStateDefinition().getPossibleStates()), 0, 1)
	);

	/** Instancja cechy generującej jeziora wysokogórskie (alpejskie stawy). */
	public static final Feature ALPINE_TARN_FEATURE = AlpineTarnFeature.INSTANCE;
	/** Klucz skonfigurowanej cechy jeziora wysokogórskiego. */
	public static final ResourceKey<Feature> ALPINE_TARN_CONFIGURED = ResourceKey.create(Registries.FEATURE, id("alpine_tarn_lake"));
	/** Klucz umieszczanej cechy jeziora wysokogórskiego w biomach. */
	public static final ResourceKey<PlacedFeature> ALPINE_TARN_PLACED = ResourceKey.create(Registries.PLACED_FEATURE, id("alpine_tarn_lake"));
	/** Rejestracja kodeka cechy jeziora wysokogórskiego. */
	public static final DeferredHolder<MapCodec<? extends Feature>, MapCodec<AlpineTarnFeature>> ALPINE_TARN_TYPE =
			FEATURE_TYPES.register("alpine_tarn_lake", () -> AlpineTarnFeature.CODEC);

	/** Instancja cechy generującej strome ściany skalne i klify. */
	public static final Feature CLIFF_FACE_FEATURE = CliffFaceFeature.INSTANCE;
	/** Klucz skonfigurowanej cechy ścian skalnych. */
	public static final ResourceKey<Feature> CLIFF_FACE_CONFIGURED = ResourceKey.create(Registries.FEATURE, id("cliff_face"));
	/** Klucz umieszczanej cechy ścian skalnych w biomach. */
	public static final ResourceKey<PlacedFeature> CLIFF_FACE_PLACED = ResourceKey.create(Registries.PLACED_FEATURE, id("cliff_face"));
	/** Rejestracja kodeka cechy ścian skalnych. */
	public static final DeferredHolder<MapCodec<? extends Feature>, MapCodec<CliffFaceFeature>> CLIFF_FACE_TYPE =
			FEATURE_TYPES.register("cliff_face", () -> CliffFaceFeature.CODEC);

	/** Instancja cechy generującej kry lodowe na powierzchni wody. */
	public static final Feature ICE_FLOE_FEATURE = IceFloeFeature.INSTANCE;
	/** Klucz skonfigurowanej cechy kier lodowych. */
	public static final ResourceKey<Feature> ICE_FLOE_CONFIGURED = ResourceKey.create(Registries.FEATURE, id("ice_floe"));
	/** Klucz umieszczanej cechy kier lodowych w biomach. */
	public static final ResourceKey<PlacedFeature> ICE_FLOE_PLACED = ResourceKey.create(Registries.PLACED_FEATURE, id("ice_floe"));
	/** Rejestracja kodeka cechy kier lodowych. */
	public static final DeferredHolder<MapCodec<? extends Feature>, MapCodec<IceFloeFeature>> ICE_FLOE_TYPE =
			FEATURE_TYPES.register("ice_floe", () -> IceFloeFeature.CODEC);

	/** Rejestracja serializatora modyfikatora biomów Outflow. */
	public static final DeferredHolder<MapCodec<? extends BiomeModifier>, MapCodec<OutflowBiomeModifier>> OUTFLOW_BIOME_MODIFIER =
			BIOME_MODIFIER_SERIALIZERS.register("outflow_worldgen", () -> OutflowBiomeModifier.CODEC);

	/**
	 * Inicjalizuje mod podczas uruchamiania NeoForge: wczytuje pliki konfiguracyjne z {@code config/outflow/},
	 * rejestruje bloki, POI, typy cech, modyfikator biomów, detekcję datapacków oraz komendy.
	 */
	public Outflow(IEventBus modEventBus, ModContainer modContainer) {
		LOGGER.info("Initializing Outflow / Zenith Phase (NeoForge)...");
		OutflowConfig.load();

		BLOCKS.register(modEventBus);
		POI_TYPES.register(modEventBus);
		FEATURE_TYPES.register(modEventBus);
		BIOME_MODIFIER_SERIALIZERS.register(modEventBus);

		modEventBus.addListener(this::onCommonSetup);

		NeoForge.EVENT_BUS.addListener(this::onServerStarting);
		NeoForge.EVENT_BUS.addListener(this::onDatapackSync);
		NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
		OutflowOverworldTracker.register();

		LOGGER.info("[Outflow] Registered Zenith features.");
	}

	private void onCommonSetup(FMLCommonSetupEvent event) {
		TARN_MARKER = TARN_MARKER_BLOCK.get();
	}

	private void onServerStarting(ServerStartingEvent event) {
		TARN_MARKER = TARN_MARKER_BLOCK.get();
		MegaPresetDetector.updateActiveDatapacks(event.getServer().getPackRepository().getSelectedIds());
	}

	private void onDatapackSync(OnDatapackSyncEvent event) {
		if (event.getPlayer() == null) {
			MegaPresetDetector.updateActiveDatapacks(event.getPlayerList().getServer().getPackRepository().getSelectedIds());
			OutflowRegions.clearAllCaches();
		}
	}

	private void onRegisterCommands(RegisterCommandsEvent event) {
		OutflowRegionCommand.register(event.getDispatcher());
	}

	/**
	 * Tworzy identyfikator zasobu w przestrzeni nazw moda Outflow.
	 *
	 * @param path ścieżka zasobu wewnątrz przestrzeni nazw {@link #MOD_ID}
	 * @return pełny identyfikator zasobu
	 */
	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}
}
