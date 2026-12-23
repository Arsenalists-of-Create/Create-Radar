package com.happysg.radar.networking;

import com.happysg.radar.block.monitor.MonitorSelectionPacket;
import com.happysg.radar.networking.packets.*;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import static com.happysg.radar.CreateRadar.MODID;

@EventBusSubscriber(modid = MODID, bus = EventBusSubscriber.Bus.MOD)
public final class NetworkHandler {
    private NetworkHandler() {}

    @SubscribeEvent
    public static void registerPayloads(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("1");

        registrar.playToServer(
                SaveListsPacket.TYPE,
                SaveListsPacket.STREAM_CODEC,
                SaveListsPacket::handle
        );

        registrar.playToServer(
                BoolListPacket.TYPE,
                BoolListPacket.STREAM_CODEC,
                BoolListPacket::handle
        );

        registrar.playToServer(
                RaycastPacket.TYPE,
                RaycastPacket.STREAM_CODEC,
                RaycastPacket::handle
        );

        registrar.playToServer(
                FirePacket.TYPE,
                FirePacket.STREAM_CODEC,
                FirePacket::handle
        );

        registrar.playToServer(
                MonitorSelectionPacket.TYPE,
                MonitorSelectionPacket.STREAM_CODEC,
                MonitorSelectionPacket::handle
        );
        registrar.playToServer(
                SetControllerMovementLimitsPacket.TYPE,
                SetControllerMovementLimitsPacket.STREAM_CODEC,
                SetControllerMovementLimitsPacket::handle
        );
        registrar.playToServer(
                BackupDrivePacket.TYPE,
                BackupDrivePacket.STREAM_CODEC,
                BackupDrivePacket::handle
        );
        registrar.playToServer(
                ControllerCollisionSnapshotRequestPacket.TYPE,
                ControllerCollisionSnapshotRequestPacket.STREAM_CODEC,
                ControllerCollisionSnapshotRequestPacket::handle
        );
        registrar.playToClient(
                ControllerCollisionSnapshotPacket.TYPE,
                ControllerCollisionSnapshotPacket.STREAM_CODEC,
                ControllerCollisionSnapshotPacket::handle
        );
        registrar.playToClient(
                OpenControllerLimitsScreenPacket.TYPE,
                OpenControllerLimitsScreenPacket.STREAM_CODEC,
                OpenControllerLimitsScreenPacket::handle
        );
        registrar.playToServer(
                IDRecordPacket.TYPE,
                IDRecordPacket.STREAM_CODEC,
                IDRecordPacket::handle
        );

        registrar.playToServer(
                IDRecordRequestPacket.TYPE,
                IDRecordRequestPacket.STREAM_CODEC,
                IDRecordRequestPacket::handle
        );

        registrar.playToClient(
                IDRecordSyncPacket.TYPE,
                IDRecordSyncPacket.STREAM_CODEC,
                IDRecordSyncPacket::handle
        );

        registrar.playToServer(
                SableSilhouetteRequestPacket.TYPE,
                SableSilhouetteRequestPacket.STREAM_CODEC,
                SableSilhouetteRequestPacket::handle
        );

        registrar.playToClient(
                SableSilhouetteSyncPacket.TYPE,
                SableSilhouetteSyncPacket.STREAM_CODEC,
                SableSilhouetteSyncPacket::handle
        );

        registrar.playToClient(
                RwrLockSoundPacket.TYPE,
                RwrLockSoundPacket.STREAM_CODEC,
                RwrLockSoundPacket::handle
        );

        registrar.playToClient(
                RwrEngagedSoundPacket.TYPE,
                RwrEngagedSoundPacket.STREAM_CODEC,
                RwrEngagedSoundPacket::handle
        );

        registrar.playToServer(
                InspectorRequestPacket.TYPE,
                InspectorRequestPacket.STREAM_CODEC,
                InspectorRequestPacket::handle
        );
        registrar.playToClient(
                InspectorSnapshotPacket.TYPE,
                InspectorSnapshotPacket.STREAM_CODEC,
                InspectorSnapshotPacket::handle
        );
        registrar.playToClient(
                InspectorStatePacket.TYPE,
                InspectorStatePacket.STREAM_CODEC,
                InspectorStatePacket::handle
        );
        registrar.playToClient(
                ClientDiagnosticRequestPacket.TYPE,
                ClientDiagnosticRequestPacket.STREAM_CODEC,
                ClientDiagnosticRequestPacket::handle
        );
        registrar.playToServer(
                ClientDiagnosticResponsePacket.TYPE,
                ClientDiagnosticResponsePacket.STREAM_CODEC,
                ClientDiagnosticResponsePacket::handle
        );
        registrar.playToClient(
                ConflictTraceStatePacket.TYPE,
                ConflictTraceStatePacket.STREAM_CODEC,
                ConflictTraceStatePacket::handle
        );
    }

    public static void sendToServer(CustomPacketPayload payload) {
        PacketDistributor.sendToServer(payload);
    }

    public static void sendToPlayer(ServerPlayer player, CustomPacketPayload payload) {
        PacketDistributor.sendToPlayer(player, payload);
    }

    public static void sendToClients(CustomPacketPayload payload) {
        PacketDistributor.sendToAllPlayers(payload);
    }
}
