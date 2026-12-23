package com.happysg.radar.block.backup;

import com.happysg.radar.CreateRadar;
import com.happysg.radar.api.radar.NetworkRadarSource;
import com.happysg.radar.block.controller.networkcontroller.NetworkFiltererBlockEntity;
import com.happysg.radar.block.datalink.DataLinkBlockEntity;
import com.happysg.radar.block.monitor.MonitorBlockEntity;
import com.simibubi.create.AllSpecialTextures;
import net.createmod.catnip.outliner.Outliner;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** Shows the area of one backup drive in the world, and the radar blocks in it. */
@EventBusSubscriber(modid = CreateRadar.MODID, value = Dist.CLIENT)
public final class BackupDrivePreview {
    private static final int REGION_COLOR = 0x6886C5;
    private static final int BLOCK_COLOR = 0x7FDB8A;
    private static final int SEARCH_INTERVAL = 10;

    @Nullable
    private static BackupDriveBlockEntity shown;
    private static BackupRegion region = BackupRegion.DEFAULT;
    private static List<AABB> blocks = List.of();
    private static int ticks;

    private BackupDrivePreview() {
    }

    public static boolean isShown(BackupDriveBlockEntity drive) {
        return shown != null && shown.getBlockPos().equals(drive.getBlockPos());
    }

    public static void toggle(BackupDriveBlockEntity drive, BackupRegion region) {
        shown = isShown(drive) ? null : drive;
        update(region);
    }

    /** Lets the menu show a change before the server has confirmed it. */
    static void update(BackupRegion region) {
        BackupDrivePreview.region = region;
        ticks = 0;
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (shown == null) return;
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null || shown.getLevel() != level
                || !(level.getBlockEntity(shown.getBlockPos()) instanceof BackupDriveBlockEntity drive)) {
            shown = null;
            blocks = List.of();
            return;
        }

        shown = drive;
        if (!(minecraft.screen instanceof BackupDriveScreen)) {
            region = drive.getRegion();
        }
        if (ticks++ % SEARCH_INTERVAL == 0) {
            blocks = findBlocks(level, drive.getBlockPos(), region);
        }

        Outliner outliner = Outliner.getInstance();
        outliner.chaseAABB("create_radar_backup_drive", region.around(drive.getBlockPos()))
                .colored(REGION_COLOR)
                .lineWidth(1 / 16f)
                .withFaceTexture(AllSpecialTextures.CHECKERED);
        for (AABB block : blocks) {
            outliner.chaseAABB(block, block).colored(BLOCK_COLOR).lineWidth(1 / 32f);
        }
    }

    private static List<AABB> findBlocks(ClientLevel level, BlockPos drive, BackupRegion region) {
        List<AABB> found = new ArrayList<>();
        ChunkPos first = new ChunkPos(drive.offset(region.offset()));
        ChunkPos last = new ChunkPos(drive.offset(region.lastBlock()));
        for (int x = first.x; x <= last.x; x++) {
            for (int z = first.z; z <= last.z; z++) {
                if (!level.hasChunk(x, z)) continue;
                for (BlockEntity be : level.getChunk(x, z).getBlockEntities().values()) {
                    if (isSaved(be) && region.contains(be.getBlockPos().subtract(drive))) {
                        found.add(new AABB(be.getBlockPos()));
                    }
                }
            }
        }
        return found;
    }

    private static boolean isSaved(BlockEntity be) {
        return be instanceof DataLinkBlockEntity || be instanceof NetworkFiltererBlockEntity
                || be instanceof MonitorBlockEntity || be instanceof NetworkRadarSource;
    }
}
