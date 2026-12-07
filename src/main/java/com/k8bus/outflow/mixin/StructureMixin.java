package com.k8bus.outflow.mixin;

import com.k8bus.outflow.worldgen.structure.LakeStructureGuard;
import com.k8bus.outflow.worldgen.structure.StructureGuardContext;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Mixin dla klasy {@link Structure}, chroniący struktury przed generowaniem się
 * na terenach zalanych przez jeziora oraz spychający je z lodowców moda Outflow na pobliski suchy teren.
 */
@Mixin(Structure.class)
public class StructureMixin {
	/**
	 * Opakowuje metodę {@code generate} w celu aktywowania kontekstu ochrony przed jeziorami
	 * na czas generacji struktury oraz odrzucenia gotowego {@link StructureStart}, jeśli okazał się zalany.
	 *
	 * @return wygenerowany {@link StructureStart} lub {@code null}, jeśli struktura jest zalana
	 */
	@WrapMethod(method = "generate")
	private StructureStart outflow$preventFloodedStructures(
			Holder<Structure> holder,
			ResourceKey<Level> dimension,
			HolderGetter.Provider registryAccess,
			ChunkGenerator chunkGenerator,
			BiomeSource biomeSource,
			Climate.Sampler climateSampler,
			RandomState randomState,
			StructureTemplateManager templateManager,
			long seed,
			ChunkPos chunkPos,
			LevelHeightAccessor heightAccessor,
			Predicate<Holder<Biome>> validBiome,
			Operation<StructureStart> original
	) {
		Structure self = (Structure) (Object) this;
		// Jeśli struktura lub wymiar nie podlegają ochronie, wykonaj oryginalną generację bez narzutu
		if (!LakeStructureGuard.shouldProtectStructure(self, chunkGenerator, dimension)) {
			return original.call(
					holder, dimension, registryAccess, chunkGenerator, biomeSource, climateSampler,
					randomState, templateManager, seed, chunkPos, heightAccessor, validBiome
			);
		}
		// Otwarcie aktywnego kontekstu ochrony (wykorzystywanego również podczas układania elementów jigsaw)
		RegistryAccess ra = registryAccess instanceof RegistryAccess access ? access : null;
		StructureGuardContext.ActiveContext prev = LakeStructureGuard.pushContext(
				self, ra, heightAccessor, chunkGenerator, randomState, seed, chunkPos.x(), chunkPos.z()
		);
		try {
			StructureStart start = original.call(
					holder, dimension, registryAccess, chunkGenerator, biomeSource, climateSampler,
					randomState, templateManager, seed, chunkPos, heightAccessor, validBiome
			);
			// Końcowa walidacja: odrzuć wygenerowaną strukturę, jeśli jej obszar koliduje z jeziorem
			if (start != null && !start.getPieces().isEmpty() && LakeStructureGuard.isStructureStartFlooded(self, start)) {
				return null;
			}
			return start;
		} finally {
			// Zawsze przywróć poprzedni kontekst, niezależnie od wyniku lub wyjątków
			LakeStructureGuard.popContext(prev);
		}
	}

	/**
	 * Wstrzyknięcie po zakończeniu {@code findValidGenerationPoint}, które na wczesnym etapie:
	 * <ul>
	 *   <li>spycha punkt startowy z lodowca na najbliższy suchy, płaski teren o poprawnym biomie,</li>
	 *   <li>odrzuca punkt startowy, jeśli leży w jeziorze/rzece lub brak bezpiecznego miejsca poza lodowcem.</li>
	 * </ul>
	 *
	 * @param context kontekst generacji struktury
	 * @param cir     obiekt wyniku zwracanego przez oryginalną metodę
	 */
	@Inject(method = "findValidGenerationPoint", at = @At("RETURN"), cancellable = true)
	private void outflow$rejectFloodedStartPoint(
			Structure.GenerationContext context,
			CallbackInfoReturnable<Optional<Structure.GenerationStub>> cir
	) {
		if (LakeStructureGuard.isRelocating()) {
			return;
		}
		Optional<Structure.GenerationStub> result = cir.getReturnValue();
		if (result == null || result.isEmpty()) {
			return;
		}
		Structure self = (Structure) (Object) this;
		Optional<Structure.GenerationStub> resolved = LakeStructureGuard.validateOrRelocateGenerationStub(
				self, context, result.get()
		);
		if (resolved != null) {
			cir.setReturnValue(resolved);
		}
	}
}
