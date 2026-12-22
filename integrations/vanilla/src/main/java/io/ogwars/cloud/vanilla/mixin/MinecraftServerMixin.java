package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Holds OgCloud's hooks and times every tick, a paused empty server's too, for heartbeats. */
@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin implements OgCloudServer {
    @Unique
    private volatile @Nullable VanillaHooks ogcloud$hooks;

    @Override
    public void ogcloud$hooks(VanillaHooks hooks) {
        this.ogcloud$hooks = hooks;
    }

    @Override
    public @Nullable VanillaHooks ogcloud$hooks() {
        return ogcloud$hooks;
    }

    @Inject(method = "tickServer", at = @At("HEAD"))
    private void ogcloud$tickStarted(BooleanSupplier haveTime, CallbackInfo tick) {
        VanillaHooks hooks = ogcloud$hooks;
        if (hooks != null) hooks.tickStarted();
    }

    @Inject(method = "tickServer", at = @At("RETURN"))
    private void ogcloud$tickEnded(BooleanSupplier haveTime, CallbackInfo tick) {
        VanillaHooks hooks = ogcloud$hooks;
        if (hooks != null) hooks.tickEnded();
    }
}
