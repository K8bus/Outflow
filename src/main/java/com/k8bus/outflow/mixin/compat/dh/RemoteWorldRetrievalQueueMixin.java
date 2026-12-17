package com.k8bus.outflow.mixin.compat.dh;

import com.k8bus.outflow.compat.dh.DhOutflowSurfaceBridge;
import com.seibel.distanthorizons.core.generation.queues.RemoteWorldRetrievalQueue;
import com.seibel.distanthorizons.core.generation.tasks.DataSourceRetrievalResult;
import com.seibel.distanthorizons.core.level.DhClientLevel;
import java.util.concurrent.CompletableFuture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Przechwytuje wyniki {@link RemoteWorldRetrievalQueue#submitRetrievalTask(long, byte)},
 * co obejmuje także wstrzyknięcia po stronie klienta (np. {@code ClientRetrievalMixin} z DH SeedGen).
 */
@Mixin(value = RemoteWorldRetrievalQueue.class, remap = false)
public abstract class RemoteWorldRetrievalQueueMixin {
	@Inject(method = "submitRetrievalTask", at = @At("RETURN"), cancellable = true)
	private void outflow$afterSubmitRetrievalTask(
			long sectionPos,
			byte dataDetail,
			CallbackInfoReturnable<CompletableFuture<DataSourceRetrievalResult>> cir
	) {
		CompletableFuture<DataSourceRetrievalResult> future = cir.getReturnValue();
		if (future == null) {
			return;
		}
		DhClientLevel clientLevel = ((AbstractFullDataNetworkRequestQueueAccessor) this).outflow$getLevel();
		cir.setReturnValue(future.thenApply(result ->
				DhOutflowSurfaceBridge.applyOutflowToClientRetrievalResult(clientLevel, result)
		));
	}
}
