package com.k8bus.outflow.mixin;

import net.minecraft.world.level.levelgen.SurfaceRules;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Akcesor udostępniający prywatne pole {@code context} z klasy {@code SurfaceRules.LazyXZCondition}.
 * Umożliwia innym mixinom (m.in. {@link SteepSlopeMixin}) odczyt kontekstu reguł powierzchniowych.
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.SurfaceRules$LazyXZCondition")
public interface LazyXZConditionAccessor {
	/**
	 * Zwraca kontekst reguł materiałów powierzchniowych powiązany z tym warunkiem.
	 *
	 * @return obiekt {@link SurfaceRules.Context}
	 */
	@Accessor("context")
	SurfaceRules.Context Outflow$getContext();
}
