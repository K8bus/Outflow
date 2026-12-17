package com.k8bus.outflow.mixin.compat.dh;

import com.k8bus.outflow.compat.dh.DhOutflowSurfaceBridge;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.common.wrappers.chunk.ChunkWrapper;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.ChunkGenEvent;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.DhChunkGenerator;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.mimicObject.DhLitWorldGenRegion;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.params.GlobalWorldGenParams;
import com.seibel.distanthorizons.core.util.gridList.ArrayGridList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Integracja z chunkowym generatorem Distant Horizons ({@link DhChunkGenerator}):
 * gdy DH zatrzymuje generowanie przed etapem {@code FEATURES} (tryb {@code SURFACE} / {@code TERRAIN}),
 * nakłada jeziora, lodowce, rzeki, klify i kry lodowe Outflow przed zbudowaniem map wysokości LOD.
 */
@Mixin(value = DhChunkGenerator.class, remap = false)
public abstract class DhChunkGeneratorMixin {
	@Shadow
	@Final
	public GlobalWorldGenParams globalParams;

	@Inject(
			method = "generateDirect",
			at = @At(
					value = "INVOKE",
					target = "Lcom/seibel/distanthorizons/common/wrappers/worldGeneration/step/StepSurface;generateGroup(Lcom/seibel/distanthorizons/common/wrappers/worldGeneration/params/ThreadWorldGenParams;Lcom/seibel/distanthorizons/common/wrappers/worldGeneration/mimicObject/DhLitWorldGenRegion;Lcom/seibel/distanthorizons/core/util/gridList/ArrayGridList;)V",
					shift = At.Shift.AFTER
			)
	)
	private void outflow$applySurfaceFeaturesBeforeEarlyReturn(
			ChunkGenEvent genEvent,
			ArrayGridList<ChunkWrapper> chunkWrappers,
			DhLitWorldGenRegion region,
			CallbackInfo ci
	) {
		EDhApiWorldGenerationStep step = genEvent.targetGenerationStep;
		if (step == EDhApiWorldGenerationStep.NOISE
				|| step == EDhApiWorldGenerationStep.SURFACE
				|| step == EDhApiWorldGenerationStep.CARVERS
				|| step == EDhApiWorldGenerationStep.LIQUID_CARVERS
				|| step == EDhApiWorldGenerationStep.TERRAIN) {
			DhOutflowSurfaceBridge.applyOutflowToSurfaceChunks(this.globalParams, region, chunkWrappers);
		}
	}
}
