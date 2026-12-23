package com.happysg.radar.gametest;

import com.happysg.radar.CreateRadar;
import com.happysg.radar.block.arad.aradnetworks.ARADData;
import com.happysg.radar.block.behavior.networks.NetworkData;
import com.happysg.radar.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Set;

/**
 * Copy tools paste block entities with all their data, including the position they were copied from.
 * A copy must not take over the network of its original, but a block that really moved must keep it.
 */
@GameTestHolder(CreateRadar.MODID)
@PrefixGameTestTemplate(false)
public final class PastedNetworkGameTests {
    private static final String TEMPLATE = "extrakineticstest.swivelbearing";
    /** Longer than every relocation interval plus the time to load a chunk. */
    private static final int SETTLE_TICKS = 160;

    private enum Device {
        CONTROLLER, PLANE_RADAR, RADAR_BEARING, WARNING_RECEIVER, JAMMER;

        BlockState state() {
            return switch (this) {
                case CONTROLLER -> ModBlocks.NETWORK_FILTERER_BLOCK.getDefaultState();
                case PLANE_RADAR -> ModBlocks.STATIONARY_RADAR.getDefaultState();
                case RADAR_BEARING -> ModBlocks.RADAR_BEARING_BLOCK.getDefaultState();
                case WARNING_RECEIVER -> ModBlocks.RWR_BLOCK.getDefaultState();
                case JAMMER -> ModBlocks.DIRECTIONAL_JAMMER.getDefaultState();
            };
        }

        void link(ServerLevel level, BlockPos pos) {
            NetworkData radar = NetworkData.get(level);
            ARADData arad = ARADData.get(level);
            BlockPos partner = pos.above(4);
            switch (this) {
                case CONTROLLER -> {
                    NetworkData.Group group = radar.getOrCreateGroup(level.dimension(), pos);
                    radar.attachRadar(level, group, partner);
                    // Networks drop radars that have no Radar Link.
                    radar.addDataLinkToGroup(group, partner.above(), partner);
                }
                case PLANE_RADAR, RADAR_BEARING ->
                        radar.attachRadar(level, radar.getOrCreateGroup(level.dimension(), partner), pos);
                case WARNING_RECEIVER ->
                        arad.attachJammer(level, arad.getOrCreateGroup(level.dimension(), pos), partner);
                case JAMMER -> arad.attachJammer(level, arad.getOrCreateGroup(level.dimension(), partner), pos);
            }
        }

        /** Whether the block at pos is part of the network that was linked at original. */
        boolean isLinked(ServerLevel level, BlockPos pos, BlockPos original) {
            BlockPos partner = original.above(4);
            NetworkData.Group radar = NetworkData.get(level)
                    .getGroup(level.dimension(), this == CONTROLLER ? pos : partner);
            ARADData.Group arad = ARADData.get(level)
                    .getGroup(level.dimension(), this == WARNING_RECEIVER ? pos : partner);
            return switch (this) {
                case CONTROLLER -> radar != null && radar.radarEndpoints.equals(Set.of(partner));
                case PLANE_RADAR, RADAR_BEARING -> radar != null && radar.radarEndpoints.contains(pos);
                case WARNING_RECEIVER -> arad != null && arad.jammerEndpoints.contains(partner);
                case JAMMER -> arad != null && arad.jammerEndpoints.contains(pos);
            };
        }
    }

    private PastedNetworkGameTests() {
    }

    // Copy of an original in an unloaded chunk

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 800)
    public static void pastedControllerLeavesUnloadedOriginalAlone(GameTestHelper helper) {
        farAway(helper, Device.CONTROLLER, true);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 800)
    public static void pastedPlaneRadarLeavesUnloadedOriginalAlone(GameTestHelper helper) {
        farAway(helper, Device.PLANE_RADAR, true);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 800)
    public static void pastedRadarBearingLeavesUnloadedOriginalAlone(GameTestHelper helper) {
        farAway(helper, Device.RADAR_BEARING, true);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 800)
    public static void pastedWarningReceiverLeavesUnloadedOriginalAlone(GameTestHelper helper) {
        farAway(helper, Device.WARNING_RECEIVER, true);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 800)
    public static void pastedJammerLeavesUnloadedOriginalAlone(GameTestHelper helper) {
        farAway(helper, Device.JAMMER, true);
    }

    // Real move, for example by a contraption, away from a chunk that is unloaded by now

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 800)
    public static void movedControllerKeepsNetworkWhenOldChunkIsUnloaded(GameTestHelper helper) {
        farAway(helper, Device.CONTROLLER, false);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 800)
    public static void movedPlaneRadarKeepsNetworkWhenOldChunkIsUnloaded(GameTestHelper helper) {
        farAway(helper, Device.PLANE_RADAR, false);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 800)
    public static void movedRadarBearingKeepsNetworkWhenOldChunkIsUnloaded(GameTestHelper helper) {
        farAway(helper, Device.RADAR_BEARING, false);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 800)
    public static void movedWarningReceiverKeepsNetworkWhenOldChunkIsUnloaded(GameTestHelper helper) {
        farAway(helper, Device.WARNING_RECEIVER, false);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 800)
    public static void movedJammerKeepsNetworkWhenOldChunkIsUnloaded(GameTestHelper helper) {
        farAway(helper, Device.JAMMER, false);
    }

    // Copy next to its original

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 400)
    public static void pastedControllerNextToOriginalGetsItsOwnNetwork(GameTestHelper helper) {
        nearby(helper, Device.CONTROLLER, 0);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 400)
    public static void pastedJammerNextToOriginalLeavesItAlone(GameTestHelper helper) {
        nearby(helper, Device.JAMMER, 20);
    }

    private static void farAway(GameTestHelper helper, Device device, boolean originalStays) {
        ServerLevel level = helper.getLevel();
        BlockPos copy = helper.absolutePos(new BlockPos(1, 40, 1));
        BlockPos original = copy.offset(4000, 0, (device.ordinal() * 2 + (originalStays ? 1 : 0)) * 160);

        level.getChunk(original);
        if (originalStays) {
            level.setBlock(original, device.state(), Block.UPDATE_CLIENTS);
        }
        placePartner(level, device, original);
        device.link(level, original);

        helper.startSequence()
                .thenWaitUntil(() -> require(!level.hasChunkAt(original), "The original's chunk did not unload"))
                .thenExecute(() -> paste(level, device, original, copy))
                .thenIdle(SETTLE_TICKS)
                .thenExecute(() -> {
                    require(device.isLinked(level, original, original) == originalStays, originalStays
                            ? "The original lost its network to the copy"
                            : "The network stayed at the old position");
                    require(device.isLinked(level, copy, original) == !originalStays, originalStays
                            ? "The copy joined the network of its original"
                            : "The moved block lost its network");
                    if (originalStays) requireActive(level, device, copy);
                })
                .thenSucceed();
    }

    private static void nearby(GameTestHelper helper, Device device, int height) {
        ServerLevel level = helper.getLevel();
        BlockPos original = helper.absolutePos(new BlockPos(1, 60 + height, 1));
        BlockPos copy = original.east(3);
        level.setBlockAndUpdate(original, device.state());
        placePartner(level, device, original);
        device.link(level, original);

        helper.startSequence()
                .thenIdle(5)
                .thenExecute(() -> paste(level, device, original, copy))
                .thenIdle(SETTLE_TICKS)
                .thenExecute(() -> {
                    require(device.isLinked(level, original, original), "The original lost its network to the copy");
                    require(!device.isLinked(level, copy, original), "The copy joined the network of its original");
                    requireActive(level, device, copy);
                })
                .thenSucceed();
    }

    /** Networks drop radars that are gone, so a controller needs a real one. */
    private static void placePartner(ServerLevel level, Device device, BlockPos original) {
        if (device == Device.CONTROLLER) {
            level.setBlock(original.above(4), Device.PLANE_RADAR.state(), Block.UPDATE_CLIENTS);
        }
    }

    private static void paste(ServerLevel level, Device device, BlockPos original, BlockPos copy) {
        level.setBlock(copy, device.state(), Block.UPDATE_CLIENTS);
        var be = level.getBlockEntity(copy);
        CompoundTag tag = be.saveWithoutMetadata(level.registryAccess());
        tag.putLong("LastKnownPos", original.asLong());
        be.loadWithComponents(tag, level.registryAccess());
    }

    /** A controller only works once it has a network of its own. */
    private static void requireActive(ServerLevel level, Device device, BlockPos pos) {
        require(device != Device.CONTROLLER || NetworkData.get(level).getGroup(level.dimension(), pos) != null,
                "The pasted controller stays inactive");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(message);
    }
}
