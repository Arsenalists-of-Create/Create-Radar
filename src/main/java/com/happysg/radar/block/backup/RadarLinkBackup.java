package com.happysg.radar.block.backup;

import com.happysg.radar.api.radar.NetworkRadarSource;
import com.happysg.radar.block.arad.aradnetworks.ARADData;
import com.happysg.radar.block.backup.LinkSnapshot.Kind;
import com.happysg.radar.block.backup.LinkSnapshot.Link;
import com.happysg.radar.block.backup.LinkSnapshot.Monitor;
import com.happysg.radar.block.backup.LinkSnapshot.Orientation;
import com.happysg.radar.block.behavior.networks.NetworkData;
import com.happysg.radar.block.controller.networkcontroller.NetworkFiltererBlockEntity;
import com.happysg.radar.block.datalink.DataLinkBlock;
import com.happysg.radar.block.datalink.DataLinkBlockEntity;
import com.happysg.radar.block.monitor.MonitorBlockEntity;
import com.happysg.radar.block.monitor.MonitorMultiBlockHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Collects the Radar Links around a backup drive and recreates them around a pasted copy of it. */
public final class RadarLinkBackup {
    private RadarLinkBackup() {
    }

    /**
     * @param outOfRange  links whose radar, monitor or controller is outside the region
     * @param unsupported weapon and radar warning receiver links, which are not backed up yet
     * @param complete    false if part of the region is not loaded, so links there could not be seen
     */
    public record SaveResult(LinkSnapshot snapshot, int outOfRange, int unsupported, boolean complete) {}

    /**
     * @param missing links with a missing or different block
     * @param inUse   links whose blocks already belong to another network
     */
    public record LoadResult(int restored, int alreadyLinked, int missing, int inUse) {}

    private enum Outcome { RESTORED, ALREADY_LINKED, MISSING, IN_USE }

    public static SaveResult save(ServerLevel level, BlockPos drive, Direction driveFacing, BackupRegion region) {
        NetworkData data = NetworkData.get(level);
        ARADData arad = ARADData.get(level);
        ResourceKey<Level> dim = level.dimension();

        List<Link> links = new ArrayList<>();
        List<Monitor> monitors = new ArrayList<>();
        List<BlockPos> controllers = new ArrayList<>();
        int outOfRange = 0;
        int unsupported = 0;

        List<BlockEntity> found = new ArrayList<>();
        boolean complete = collectBlockEntities(level, drive, region, found);
        for (BlockEntity be : found) {
            BlockPos pos = be.getBlockPos();

            if (be instanceof NetworkFiltererBlockEntity) {
                controllers.add(pos.subtract(drive));
            } else if (be instanceof MonitorBlockEntity monitor) {
                if (monitor.isController()) {
                    monitors.add(new Monitor(pos.subtract(drive), monitor.getSize()));
                }
            } else if (be instanceof DataLinkBlockEntity link) {
                BlockPos controller = data.getFiltererForDataLink(dim, pos);
                BlockPos endpoint = data.peekEndpointForDataLink(dim, pos);
                NetworkData.Group group = controller == null ? null : data.getGroup(dim, controller);
                Kind kind = group == null || endpoint == null ? null : kindOf(group, endpoint);

                if (kind == null) {
                    if (group != null || arad.getRwrForDataLink(dim, pos) != null
                            || link.getWeaponEndpointType() != DataLinkBlockEntity.WeaponEndpointType.NONE) {
                        unsupported++;
                    }
                } else if (!region.contains(controller.subtract(drive))
                        || !region.contains(endpoint.subtract(drive))) {
                    outOfRange++;
                } else {
                    links.add(new Link(kind, pos.subtract(drive), be.getBlockState().getValue(DataLinkBlock.FACING),
                            endpoint.subtract(drive), controller.subtract(drive)));
                }
            }
        }

        return new SaveResult(new LinkSnapshot(driveFacing, links, monitors, controllers), outOfRange, unsupported, complete);
    }

    private static Kind kindOf(NetworkData.Group group, BlockPos endpoint) {
        if (group.radarEndpoints.contains(endpoint)) return Kind.RADAR;
        if (group.monitorEndpoints.contains(endpoint)) return Kind.MONITOR;
        return null;
    }

    /** Safe to call repeatedly, and on the original build. */
    public static LoadResult load(ServerLevel level, BlockPos drive, Direction driveFacing, LinkSnapshot snapshot) {
        Orientation orientation = bestOrientation(level, drive, driveFacing, snapshot);

        for (BlockPos relative : snapshot.controllers()) {
            if (blockEntity(level, drive.offset(orientation.apply(relative)))
                    instanceof NetworkFiltererBlockEntity controller) {
                controller.forgetCopiedPosition();
            }
        }
        for (Monitor monitor : snapshot.monitors()) {
            repairMonitor(level, drive.offset(orientation.apply(monitor.pos())), monitor.size(), orientation);
        }

        int[] counts = new int[Outcome.values().length];
        Set<BlockPos> changedControllers = new LinkedHashSet<>();
        for (Link link : snapshot.links()) {
            BlockPos controller = drive.offset(orientation.apply(link.controller()));
            Outcome outcome = restore(level, link, orientation,
                    drive.offset(orientation.apply(link.link())),
                    drive.offset(orientation.apply(link.endpoint())), controller);
            counts[outcome.ordinal()]++;
            if (outcome == Outcome.RESTORED) {
                changedControllers.add(controller);
            }
        }

        for (BlockPos pos : changedControllers) {
            if (blockEntity(level, pos) instanceof NetworkFiltererBlockEntity controller) {
                controller.applyFiltersToNetwork();
            }
        }

        return new LoadResult(counts[Outcome.RESTORED.ordinal()], counts[Outcome.ALREADY_LINKED.ordinal()],
                counts[Outcome.MISSING.ordinal()], counts[Outcome.IN_USE.ordinal()]);
    }

    /**
     * Tools such as Axiom rotate blocks but not the positions stored in them. The drive's own direction
     * gives the rotation; whether the build was also mirrored shows in which variant fits the real blocks.
     */
    private static Orientation bestOrientation(ServerLevel level, BlockPos drive, Direction driveFacing,
                                               LinkSnapshot snapshot) {
        Orientation best = null;
        int bestScore = -1;
        for (Orientation candidate : snapshot.orientationsFor(driveFacing)) {
            int score = 0;
            for (Link link : snapshot.links()) {
                if (isLink(level, drive.offset(candidate.apply(link.link())), candidate.apply(link.linkFacing()))) {
                    score++;
                }
                if (isEndpoint(link.kind(), blockEntity(level, drive.offset(candidate.apply(link.endpoint()))))) {
                    score++;
                }
            }
            for (BlockPos controller : snapshot.controllers()) {
                if (blockEntity(level, drive.offset(candidate.apply(controller)))
                        instanceof NetworkFiltererBlockEntity) {
                    score++;
                }
            }
            // The plain rotation comes first and wins ties.
            if (score > bestScore) {
                best = candidate;
                bestScore = score;
            }
        }
        return best;
    }

    private static Outcome restore(ServerLevel level, Link link, Orientation orientation,
                                   BlockPos linkPos, BlockPos savedEndpoint, BlockPos controllerPos) {
        BlockEntity endpointBe = blockEntity(level, savedEndpoint);
        if (!isLink(level, linkPos, orientation.apply(link.linkFacing()))
                || !isEndpoint(link.kind(), endpointBe)
                || !(blockEntity(level, controllerPos) instanceof NetworkFiltererBlockEntity)
                || !(blockEntity(level, linkPos) instanceof DataLinkBlockEntity linkBe)) {
            return Outcome.MISSING;
        }

        BlockPos endpoint = endpointBe instanceof MonitorBlockEntity monitor
                ? monitor.getControllerPos().immutable()
                : savedEndpoint;
        // A monitor that could not be repaired still points at the original build.
        if (!isEndpoint(link.kind(), blockEntity(level, endpoint)) || !isAttachedTo(level, linkBe, endpoint)) {
            return Outcome.MISSING;
        }

        NetworkData data = NetworkData.get(level);
        ARADData arad = ARADData.get(level);
        ResourceKey<Level> dim = level.dimension();

        BlockPos currentController = data.getFiltererForDataLink(dim, linkPos);
        if (controllerPos.equals(currentController) && endpoint.equals(data.peekEndpointForDataLink(dim, linkPos))) {
            return Outcome.ALREADY_LINKED;
        }
        if (currentController != null || arad.getRwrForDataLink(dim, linkPos) != null) {
            return Outcome.IN_USE;
        }

        NetworkData.Group group = data.getOrCreateGroup(dim, controllerPos);
        // Same steps as DataLinkBlockItem when a player places the link.
        switch (link.kind()) {
            case RADAR -> {
                if (!data.canAttachRadar(group, endpoint)) return Outcome.IN_USE;
                data.attachRadar(level, group, endpoint);
            }
            case MONITOR -> {
                if (arad.isMonitorDatalinked(dim, endpoint) || !data.canAttachMonitor(group, endpoint)) {
                    return Outcome.IN_USE;
                }
                if (arad.getEndpointOrigin(dim, endpoint) == ARADData.LinkOrigin.CONTACT) {
                    arad.removeContactEndpoint(level, endpoint);
                }
                data.attachMonitor(level, group, endpoint);
            }
        }
        data.addDataLinkToGroup(group, linkPos, endpoint);
        // Also replaces the absolute positions copied from the original build.
        linkBe.target(endpoint);
        linkBe.setFiltererPosition(controllerPos);
        return Outcome.RESTORED;
    }

    /** The link must sit on its radar, or on any block of its monitor. */
    private static boolean isAttachedTo(ServerLevel level, DataLinkBlockEntity link, BlockPos endpoint) {
        BlockEntity source = blockEntity(level, link.getSourcePosition());
        if (source instanceof MonitorBlockEntity monitor) {
            return monitor.getControllerPos().equals(endpoint);
        }
        return source instanceof NetworkRadarSource radar && endpoint.equals(radar.getRadarPosition());
    }

    /**
     * Copied monitors still name the original monitor as their controller. Changing that through
     * setControllerPos would move the original's network to the copy, so the old value is dropped first.
     */
    private static void repairMonitor(ServerLevel level, BlockPos savedPos, int size, Orientation orientation) {
        if (!(blockEntity(level, savedPos) instanceof MonitorBlockEntity saved)) {
            return;
        }
        Direction facing = saved.getBlockState().getValue(HorizontalDirectionalBlock.FACING);
        // The controller is always the same corner as seen from the front, so mirroring moves it to the other side.
        BlockPos controller = orientation.mirrored()
                ? savedPos.relative(facing.getCounterClockWise(), size - 1)
                : savedPos;

        List<MonitorBlockEntity> parts = new ArrayList<>();
        boolean stale = false;
        for (int up = 0; up < size; up++) {
            for (int side = 0; side < size; side++) {
                BlockPos pos = controller.above(up).relative(facing.getClockWise(), side);
                if (!(blockEntity(level, pos) instanceof MonitorBlockEntity part)
                        || part.getBlockState().getValue(HorizontalDirectionalBlock.FACING) != facing) {
                    return;
                }
                parts.add(part);
                stale |= !MonitorMultiBlockHelper.belongsToController(level, part);
            }
        }
        if (!stale) {
            return;
        }
        for (MonitorBlockEntity part : parts) {
            part.forgetCopiedController(controller, size);
        }
        MonitorMultiBlockHelper.restoreAfterSableMove(level, controller, size);
    }

    private static boolean isLink(ServerLevel level, BlockPos pos, Direction facing) {
        if (!level.isLoaded(pos)) return false;
        BlockState state = level.getBlockState(pos);
        return state.getBlock() instanceof DataLinkBlock
                && state.getValue(DataLinkBlock.FACING) == facing
                && state.getValue(DataLinkBlock.LINK_STYLE) == DataLinkBlock.LinkStyle.RADAR;
    }

    private static boolean isEndpoint(Kind kind, BlockEntity be) {
        return switch (kind) {
            case RADAR -> be instanceof NetworkRadarSource;
            case MONITOR -> be instanceof MonitorBlockEntity;
        };
    }

    private static BlockEntity blockEntity(ServerLevel level, BlockPos pos) {
        return level.isLoaded(pos) ? level.getBlockEntity(pos) : null;
    }

    /** Returns false if part of the region is not loaded. */
    private static boolean collectBlockEntities(ServerLevel level, BlockPos drive, BackupRegion region,
                                                List<BlockEntity> found) {
        ChunkPos first = new ChunkPos(drive.offset(region.offset()));
        ChunkPos last = new ChunkPos(drive.offset(region.lastBlock()));
        boolean complete = true;
        for (int x = first.x; x <= last.x; x++) {
            for (int z = first.z; z <= last.z; z++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) {
                    complete = false;
                    continue;
                }
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (!be.isRemoved() && region.contains(be.getBlockPos().subtract(drive))) {
                        found.add(be);
                    }
                }
            }
        }
        return complete;
    }
}
