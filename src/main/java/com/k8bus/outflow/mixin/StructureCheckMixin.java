package com.k8bus.outflow.mixin;

import com.k8bus.outflow.worldgen.structure.LakeStructureGuard;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Mixin dla klasy {@link StructureCheck}, przekazujący klucz sprawdzanego wymiaru
 * do {@link LakeStructureGuard} na czas weryfikacji możliwości utworzenia struktury.
 */
@Mixin(StructureCheck.class)
public class StructureCheckMixin {
	/** Klucz wymiaru powiązanego z tą instancją {@link StructureCheck}. */
	@Shadow
	@Final
	private ResourceKey<Level> dimension;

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
		ResourceKey<Level> prev = LakeStructureGuard.pushCheckDimension(this.dimension);
		try {
			return original.call(pos, structure);
		} finally {
			LakeStructureGuard.popCheckDimension(prev);
		}
	}
}
