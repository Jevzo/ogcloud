package io.ogwars.cloud.vanilla.mixin;

import io.ogwars.cloud.vanilla.OgCloudServer;
import io.ogwars.cloud.vanilla.VanillaHooks;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.FilteredText;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Clicks on NPCs, which are no entities of the world, so vanilla drops them, clicks with the portal wand, teleports, what
 * somebody may not write into a book, and what hidden players write.
 */
@Mixin(ServerGamePacketListenerImpl.class)
abstract class ServerGamePacketListenerImplMixin {
    @Shadow
    public ServerPlayer player;

    // Each runs once vanilla has moved the packet to the server thread.
    @Inject(method = "handleInteract", at = @At(value = "INVOKE", target = ENSURE_ON_SERVER_THREAD, shift = At.Shift.AFTER))
    private void ogcloud$npcInteract(ServerboundInteractPacket packet, CallbackInfo interact) {
        // A right click comes once for each hand; the main hand's counts.
        if (packet.hand() == InteractionHand.MAIN_HAND) npcClicked(packet.entityId(), true);
    }

    @Inject(method = "handleAttack", at = @At(value = "INVOKE", target = ENSURE_ON_SERVER_THREAD, shift = At.Shift.AFTER))
    private void ogcloud$npcAttack(ServerboundAttackPacket packet, CallbackInfo attack) {
        npcClicked(packet.entityId(), false);
    }

    // Once the click is acknowledged, since a client takes back what it guessed only then.
    @Inject(method = "handleUseItemOn", at = @At(value = "INVOKE", target = ACK_BLOCK_CHANGES, shift = At.Shift.AFTER), cancellable = true)
    private void ogcloud$useOn(ServerboundUseItemOnPacket packet, CallbackInfo use) {
        VanillaHooks hooks = hooks();
        if (hooks != null && hooks.used(player, packet.hand())) use.cancel();
    }

    // By then the player looks where the packet says.
    @Inject(method = "handleUseItem", at = @At(value = "INVOKE", target = USE_ITEM), cancellable = true)
    private void ogcloud$use(ServerboundUseItemPacket packet, CallbackInfo use) {
        VanillaHooks hooks = hooks();
        if (hooks != null && hooks.used(player, packet.hand())) use.cancel();
    }

    @Inject(method = "handlePlayerAction", at = @At(value = "INVOKE", target = BREAK_BLOCK), cancellable = true)
    private void ogcloud$strike(ServerboundPlayerActionPacket packet, CallbackInfo action) {
        VanillaHooks hooks = hooks();
        if (hooks == null || packet.getAction() != ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK) return;
        if (hooks.struck(player)) {
            ackBlockChangesUpTo(packet.getSequence());
            action.cancel();
        }
    }

    @Inject(method = "handlePunch", at = @At(value = "INVOKE", target = ENSURE_ON_SERVER_THREAD, shift = At.Shift.AFTER))
    private void ogcloud$swing(ServerboundPunchPacket packet, CallbackInfo punch) {
        VanillaHooks hooks = hooks();
        if (hooks != null) hooks.swung(player);
    }

    @Inject(method = "teleport(Lnet/minecraft/world/entity/PositionMoveRotation;Ljava/util/Set;)V", at = @At("TAIL"))
    private void ogcloud$teleported(PositionMoveRotation destination, Set<Relative> relatives, CallbackInfo teleport) {
        VanillaHooks hooks = hooks();
        if (hooks != null) hooks.teleported(player);
    }

    @Inject(method = "updateBookContents", at = @At("HEAD"), cancellable = true)
    private void ogcloud$wroteBook(List<FilteredText> pages, int slot, CallbackInfo write) {
        ogcloud$wrote(pages.stream(), slot, write);
    }

    @Inject(method = "signBook", at = @At("HEAD"), cancellable = true)
    private void ogcloud$signedBook(FilteredText title, List<FilteredText> pages, int slot, CallbackInfo write) {
        ogcloud$wrote(Stream.concat(Stream.of(title), pages.stream()), slot, write);
    }

    private void ogcloud$wrote(Stream<FilteredText> parts, int slot, CallbackInfo write) {
        // Minecraft takes nothing from a client that holds no book to write in.
        if (!player.getInventory().getItem(slot).has(DataComponents.WRITABLE_BOOK_CONTENT)) return;
        VanillaHooks hooks = hooks();
        if (hooks == null || hooks.mayWrite(player, parts.map(FilteredText::raw).toList())) return;
        // The client shows what was typed already.
        player.containerMenu.sendAllDataToRemote();
        write.cancel();
    }

    /** A client knows nobody by whose name it could show the line, so it gets the words alone, as Paper has it. */
    @Inject(method = "sendPlayerChatMessage", at = @At("HEAD"), cancellable = true)
    private void ogcloud$chat(PlayerChatMessage message, ChatType.Bound chatType, CallbackInfo chat) {
        ServerPlayer sender = player.level().getServer().getPlayerList().getPlayer(message.link().sender());
        if (sender == null || OgCloudServer.sees(player, sender)) return;
        sendDisguisedChatMessage(message.decoratedContent(), chatType);
        chat.cancel();
    }

    private void npcClicked(int entityId, boolean rightClick) {
        VanillaHooks hooks = hooks();
        if (hooks != null) hooks.npcClicked(player, entityId, rightClick);
    }

    private @Nullable VanillaHooks hooks() {
        return ((OgCloudServer) player.level().getServer()).ogcloud$hooks();
    }

    @Shadow
    public abstract void ackBlockChangesUpTo(int sequence);

    @Shadow
    public abstract void sendDisguisedChatMessage(Component message, ChatType.Bound chatType);

    private static final String ENSURE_ON_SERVER_THREAD =
        "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V";
    private static final String ACK_BLOCK_CHANGES =
        "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;ackBlockChangesUpTo(I)V";
    private static final String USE_ITEM =
        "Lnet/minecraft/server/level/ServerPlayerGameMode;useItem(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;";
    private static final String BREAK_BLOCK =
        "Lnet/minecraft/server/level/ServerPlayerGameMode;handleBlockBreakAction(Lnet/minecraft/core/BlockPos;Lnet/minecraft/network/protocol/game/ServerboundPlayerActionPacket$Action;Lnet/minecraft/core/Direction;II)V";
}
