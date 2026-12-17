package com.k8bus.outflow.mixin.compat.dh;

import com.k8bus.outflow.compat.dh.DhOutflowSurfaceBridge;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiDistantGeneratorMode;
import com.seibel.distanthorizons.api.objects.data.IDhApiFullDataSource;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.DhChunkGenerator;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.DhRoughSurfaceGenerator;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IServerLevelWrapper;
import java.util.function.Consumer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Integracja z szybkim generatorem powierzchni LOD Distant Horizons ({@link DhRoughSurfaceGenerator}):
 * po wyliczeniu bazowego terenu przez DH nakłada deterministyczne jeziora, lodowce, rzeki,
 * kry lodowe oraz klify Outflow przed przekazaniem źródła danych do zapisu i renderingu.
 */
@Mixin(value = DhRoughSurfaceGenerator.class, remap = false)
public abstract class DhRoughSurfaceGeneratorMixin {
	@Shadow
	@Final
	private IServerLevelWrapper serverLevelWrapper;

	@Shadow
	@Final
	private IBlockStateWrapper waterBlock;

	@Shadow
	@Final
	private IBlockStateWrapper iceBlock;

	@Shadow
	@Final
	private IBlockStateWrapper snowBlock;

	@Unique
	private DhChunkGenerator outflow$dhChunkGenerator;

	@Inject(method = "<init>", at = @At("TAIL"))
	private void outflow$captureDhChunkGenerator(
			IServerLevelWrapper serverLevelWrapper,
			DhChunkGenerator dhChunkGenerator,
			CallbackInfo ci
	) {
		this.outflow$dhChunkGenerator = dhChunkGenerator;
	}

	@Inject(
			method = "generateSurface",
			at = @At(
					value = "INVOKE",
					target = "Ljava/util/function/Consumer;accept(Ljava/lang/Object;)V"
			)
	)
	private void outflow$applyRoughSurfaceFeatures(
			int chunkX,
			int chunkZ,
			int posX,
			int posZ,
			byte detailLevel,
			IDhApiFullDataSource dataSource,
			EDhApiDistantGeneratorMode generatorMode,
			Consumer<IDhApiFullDataSource> resultConsumer,
			CallbackInfo ci
	) {
		DhOutflowSurfaceBridge.applyOutflowToRoughSurface(
				this.outflow$dhChunkGenerator,
				this.serverLevelWrapper,
				this.waterBlock,
				this.iceBlock,
				this.snowBlock,
				chunkX,
				chunkZ,
				detailLevel,
				dataSource,
				generatorMode
		);
	}
}
