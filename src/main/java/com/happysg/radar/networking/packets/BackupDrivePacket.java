package com.happysg.radar.networking.packets;

import com.happysg.radar.CreateRadar;
import com.happysg.radar.block.backup.BackupDriveBlock;
import com.happysg.radar.block.backup.BackupDriveBlockEntity;
import com.happysg.radar.block.backup.BackupRegion;
import com.happysg.radar.compat.vs2.SableUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Sent by the backup drive's menu. The region is always included, so saving uses what the player sees. */
public record BackupDrivePacket(BlockPos pos, Action action, BackupRegion region) implements CustomPacketPayload {
    public enum Action { SET_REGION, SAVE, LOAD, CLEAR }

    private static final double MAX_DISTANCE_SQR = 10 * 10;

    public static final Type<BackupDrivePacket> TYPE = new Type<>(CreateRadar.asResource("backup_drive"));
    public static final StreamCodec<FriendlyByteBuf, BackupDrivePacket> STREAM_CODEC =
            StreamCodec.ofMember(BackupDrivePacket::write, BackupDrivePacket::read);

    private void write(FriendlyByteBuf buffer) {
        buffer.writeBlockPos(pos);
        buffer.writeEnum(action);
        region.write(buffer);
    }

    private static BackupDrivePacket read(FriendlyByteBuf buffer) {
        return new BackupDrivePacket(buffer.readBlockPos(), buffer.readEnum(Action.class), BackupRegion.read(buffer));
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void send(BlockPos pos, Action action, BackupRegion region) {
        PacketDistributor.sendToServer(new BackupDrivePacket(pos, action, region));
    }

    public static void handle(BackupDrivePacket packet, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) packet.apply(player.serverLevel(), player);
        });
    }

    public void apply(ServerLevel level, Player player) {
        if (!player.mayBuild() || !level.hasChunkAt(pos)
                || !(level.getBlockEntity(pos) instanceof BackupDriveBlockEntity drive)
                || player.distanceToSqr(SableUtils.getWorldVec(drive)) > MAX_DISTANCE_SQR) {
            return;
        }

        boolean empty = drive.getSnapshot() == null;
        switch (action) {
            case SET_REGION -> {
                if (empty) drive.setRegion(region);
            }
            case SAVE -> {
                if (empty) {
                    drive.setRegion(region);
                    BackupDriveBlock.save(level, drive, player);
                }
            }
            case LOAD -> BackupDriveBlock.load(level, drive, player);
            case CLEAR -> BackupDriveBlock.clear(drive, player);
        }
    }
}
