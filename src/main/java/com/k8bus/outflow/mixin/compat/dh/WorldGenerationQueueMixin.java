package com.k8bus.outflow.mixin.compat.dh;

import com.k8bus.outflow.compat.dh.DhOutflowSurfaceBridge;
import com.seibel.distanthorizons.api.interfaces.override.worldGenerator.IDhApiWorldGenerator;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.generation.queues.WorldGenerationQueue;
import com.seibel.distanthorizons.core.generation.tasks.DataSourceRetrievalTask;
import com.seibel.distanthorizons.core.level.IDhServerLevel;
import java.util.concurrent.CompletableFuture;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Integracja z kolejką generowania Distant Horizons ({@link WorldGenerationQueue}):
 * przechwytuje wyniki zewnętrznych generatorów {@link IDhApiWorldGenerator} (takich jak
 * Distant Horizons SeedGen) i nakłada na nie jeziora, lodowce, rzeki, kry oraz klify Outflow.
 */
@Mixin(value = WorldGenerationQueue.class, remap = false)
public abstract class WorldGenerationQueueMixin {
	@Shadow
	@Final
	private IDhApiWorldGenerator generator;

	@Shadow
	@Final
	private IDhServerLevel level;

	@Inject(method = "startGenerationEvent", at = @At("RETURN"), cancellable = true)
	private void outflow$applyToExternalGeneratorResult(
			DataSourceRetrievalTask task,
			CallbackInfoReturnable<CompletableFuture<FullDataSourceV2>> cir
	) {
		CompletableFuture<FullDataSourceV2> future = cir.getReturnValue();
		if (future == null) {
			return;
		}
		cir.setReturnValue(future.thenApply(dataSource ->
				DhOutflowSurfaceBridge.applyOutflowToExternalDataSource(this.generator, this.level, dataSource)
		));
	}
}
