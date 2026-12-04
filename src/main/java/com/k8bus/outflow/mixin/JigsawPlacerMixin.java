package com.k8bus.outflow.mixin;

import com.k8bus.outflow.worldgen.structure.LakeStructureGuard;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Mixin dla klasy rozmieszczającej elementy struktur jigsaw ({@code JigsawPlacement$Placer}).
 * Zapobiega dokładaniu pojedynczych fragmentów struktur w miejscach zalanych przez jeziora moda Outflow.
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer")
public class JigsawPlacerMixin {
	/**
	 * Opakowuje test kolizji brył podczas dokładania elementów potomnych struktury jigsaw.
	 * Jeśli kandydat koliduje już z istniejącą geometrią lub jego granice znajdują się
	 * w zalanej strefie jeziora, zwraca {@code true}, wymuszając odrzucenie tego elementu.
	 *
	 * @param freeShape      bryła dostępnej (wolnej) przestrzeni
	 * @param candidateShape bryła kandydującego elementu struktury
	 * @param op             operacja logiczna wykonywana na bryłach
	 * @param original       oryginalne wywołanie {@code Shapes.joinIsNotEmpty}
	 * @return {@code true}, jeśli element należy odrzucić (kolizja lub zalanie); w przeciwnym razie {@code false}
	 */
	@WrapOperation(
			method = "tryPlacingChildren",
			at = @At(
					value = "INVOKE",
					target = "Lnet/minecraft/world/phys/shapes/Shapes;joinIsNotEmpty(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/BooleanOp;)Z"
			)
	)
	private boolean outflow$rejectFloodedJigsawPiece(
			VoxelShape freeShape,
			VoxelShape candidateShape,
			BooleanOp op,
			Operation<Boolean> original
	) {
		// Jeśli oryginalny test kolizji już odrzuca element, nie ma potrzeby dalszej weryfikacji
		if (original.call(freeShape, candidateShape, op)) {
			return true;
		}
		// Dodatkowe sprawdzenie, czy obszar kandydującego elementu nie jest zalany przez jezioro
		if (!candidateShape.isEmpty()) {
			AABB bounds = candidateShape.bounds();
			if (LakeStructureGuard.isActiveJigsawPieceFlooded(bounds)) {
				return true;
			}
		}
		return false;
	}
}
