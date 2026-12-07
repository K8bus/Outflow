package com.k8bus.outflow.mixin;

import com.k8bus.outflow.worldgen.structure.LakeStructureGuard;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.datafixers.DataFixer;
import net.minecraft.core.HolderGetter;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.storage.ChunkScanAccess;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mixin dla klasy {@link StructureCheck}, przekazujący klucz sprawdzanego wymiaru
 * do {@link LakeStructureGuard} na czas weryfikacji możliwości utworzenia struktury.
 */
@Mixin(StructureCheck.class)
public class StructureCheckMixin {
	/** Klucz wymiaru przechwycony z konstruktora {@link StructureCheck} (pole usunięte w MC 26.4). */
	@Unique
	private ResourceKey<Level> outflow$dimension;

	/**
	 * Przechwytuje klucz wymiaru z parametrów konstruktora {@link StructureCheck}.
	 */
	@Inject(method = "<init>", at = @At("TAIL"))
	private void outflow$captureDimension(
			ChunkScanAccess storageAccess,
			HolderGetter.Provider registryAccess,
			StructureTemplateManager structureTemplateManager,
			ResourceKey<Level> dimension,
			ChunkGenerator chunkGenerator,
			RandomState randomState,
			LevelHeightAccessor heightAccessor,
			BiomeSource biomeSource,
			long seed,
			DataFixer fixerUpper,
			CallbackInfo ci
	) {
		this.outflow$dimension = dimension;
	}

	/**
	 * Opakowuje metodę {@code canCreateStructure}, tymczasowo rejestrując bieżący wymiar
	 * na stosie {@link LakeStructureGuard} i gwarantując jego przywrócenie po zakończeniu wywołania.
	 *
	 * @param pos       współrzędne sprawdzanego chunka
	 * @param structure struktura podlegająca weryfikacji
	 * @param original  oryginalna implementacja {@code canCreateStructure}
	 * @return wynik oryginalnego sprawdzenia możliwości utworzenia struktury
	 */
	@WrapMethod(method = "canCreateStructure")
	private boolean outflow$bindCheckDimension(
			ChunkPos pos,
			Structure structure,
			Operation<Boolean> original
	) {
		ResourceKey<Level> prev = LakeStructureGuard.pushCheckDimension(this.outflow$dimension);
		try {
			return original.call(pos, structure);
		} finally {
			LakeStructureGuard.popCheckDimension(prev);
		}
	}
}
