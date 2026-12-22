package com.happysg.radar.gametest;

import com.happysg.radar.CreateRadar;
import com.happysg.radar.block.behavior.networks.NetworkData;
import com.happysg.radar.block.controller.networkcontroller.NetworkFiltererBlock;
import com.happysg.radar.block.monitor.MonitorBlock;
import com.happysg.radar.block.monitor.MonitorBlockEntity;
import com.happysg.radar.registry.ModBlocks;
import dev.ryanhcode.sable.api.SubLevelAssemblyHelper;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3i;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Copied screens still name the original's main block. They must become screens of their own. */
@GameTestHolder(CreateRadar.MODID)
@PrefixGameTestTemplate(false)
public final class PastedMonitorGameTests {
    private static final String TEMPLATE = "extrakineticstest.swivelbearing";

    private PastedMonitorGameTests() {
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void breakingPastedMonitorLeavesOriginalAlone(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = buildLinkedScreen(helper, 0, 2);
        BlockPos copy = original.above(6);
        helper.startSequence().thenIdle(5)
                .thenExecute(() -> {
                    // In the same tick, before the copy had a chance to repair itself.
                    pasteScreen(level, original, copy, 2, Rotation.NONE);
                    level.setBlockAndUpdate(copy, Blocks.AIR.defaultBlockState());
                    requireLinkedScreen(level, original, 2);
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    requireLinkedScreen(level, original, 2);
                    for (BlockPos pos : new BlockPos[]{copy.east(), copy.above(), copy.above().east()}) {
                        requireScreen(level, pos, 1);
                    }
                })
                .thenSucceed();
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void extendingPastedMonitorLeavesOriginalAlone(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = buildLinkedScreen(helper, 1, 2);
        BlockPos copy = original.above(6);
        helper.startSequence().thenIdle(5)
                .thenExecute(() -> pasteScreen(level, original, copy, 2, Rotation.NONE))
                .thenIdle(10)
                .thenExecute(() -> {
                    BlockState monitor = level.getBlockState(copy).setValue(MonitorBlock.SHAPE, MonitorBlock.Shape.SINGLE);
                    for (int up = 0; up < 3; up++) {
                        for (int side = 0; side < 3; side++) {
                            if (up == 2 || side == 2) level.setBlockAndUpdate(copy.above(up).east(side), monitor);
                        }
                    }
                    requireLinkedScreen(level, original, 2);
                    requireScreen(level, copy, 3);
                })
                .thenSucceed();
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void pastedMonitorBecomesItsOwnScreen(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = buildLinkedScreen(helper, 2, 3);
        BlockPos copy = original.above(6);
        BlockPos rotated = original.above(12);
        helper.startSequence().thenIdle(5)
                .thenExecute(() -> {
                    pasteScreen(level, original, copy, 3, Rotation.NONE);
                    pasteScreen(level, original, rotated, 3, Rotation.CLOCKWISE_90);
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    requireScreen(level, copy, 3);
                    requireScreen(level, rotated, 3);
                    requireLinkedScreen(level, original, 3);
                })
                .thenSucceed();
    }

    /** Axiom can stack copies next to each other. They all name the same original. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void neighbouringPastedMonitorsStaySeparate(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = buildLinkedScreen(helper, 3, 2);
        BlockPos copy = original.above(6);
        helper.startSequence().thenIdle(5)
                .thenExecute(() -> {
                    for (int i = 0; i < 3; i++) {
                        pasteScreen(level, original, copy.east(2 * i), 2, Rotation.NONE);
                    }
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    for (int i = 0; i < 3; i++) {
                        requireScreen(level, copy.east(2 * i), 2);
                    }
                    requireLinkedScreen(level, original, 2);
                })
                .thenSucceed();
    }

    /** Counterpart to the copies: Sable really moves the blocks, so the network has to follow them. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void screenMovedBySableKeepsItsNetwork(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos main = buildLinkedScreen(helper, 4, 2);
        BlockPos controller = controllerOf(main);
        List<BlockPos> blocks = new ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(main.below(), controller.below().east())) {
            level.setBlockAndUpdate(pos, Blocks.IRON_BLOCK.defaultBlockState());
            blocks.add(pos.immutable());
        }
        level.setBlockAndUpdate(controller, ModBlocks.NETWORK_FILTERER_BLOCK.getDefaultState()
                .setValue(NetworkFiltererBlock.FACING, Direction.UP));
        blocks.add(controller);
        for (BlockPos pos : BlockPos.betweenClosed(main, main.above().east())) blocks.add(pos.immutable());
        ServerSubLevel[] moved = new ServerSubLevel[1];

        helper.startSequence().thenIdle(10)
                .thenExecute(() -> {
                    requireLinkedScreen(level, main, 2);
                    moved[0] = SubLevelAssemblyHelper.assembleBlocks(level, main, blocks,
                            new BoundingBox3i(main.below(), controller.above().east()));
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    require(!level.getBlockState(main).is(ModBlocks.MONITOR.get()), "Sable did not move the screen");
                    requireLinkedScreen(level, moved[0].getPlot().getCenterBlock(), 2);
                    require(NetworkData.get(level).getGroup(level.dimension(), controller) == null,
                            "The network stayed at the old position");
                    // It would fall onto neighbouring tests.
                    SubLevelContainer.getContainer(level).removeSubLevel(moved[0], SubLevelRemovalReason.REMOVED);
                })
                .thenSucceed();
    }

    /** Facing north, the main block is at the bottom west and the screen continues to the east. */
    private static BlockPos buildLinkedScreen(GameTestHelper helper, int slot, int size) {
        ServerLevel level = helper.getLevel();
        BlockPos main = helper.absolutePos(new BlockPos(1, 90 + slot * 24, 1));
        BlockState state = ModBlocks.MONITOR.getDefaultState().setValue(MonitorBlock.FACING, Direction.NORTH);
        for (int up = 0; up < size; up++) {
            for (int side = 0; side < size; side++) {
                level.setBlockAndUpdate(main.above(up).east(side), state);
            }
        }
        requireScreen(level, main, size);
        NetworkData data = NetworkData.get(level);
        data.attachMonitor(level, data.getOrCreateGroup(level.dimension(), controllerOf(main)), main);
        return main;
    }

    private static BlockPos controllerOf(BlockPos main) {
        return main.south(8);
    }

    private static void pasteScreen(ServerLevel level, BlockPos from, BlockPos to, int size, Rotation rotation) {
        Map<BlockPos, BlockState> states = new LinkedHashMap<>();
        Map<BlockPos, CompoundTag> tags = new LinkedHashMap<>();
        for (int up = 0; up < size; up++) {
            for (int side = 0; side < size; side++) {
                BlockPos source = from.above(up).east(side);
                BlockPos target = to.offset(source.subtract(from).rotate(rotation));
                BlockState state = level.getBlockState(source);
                states.put(target, state.setValue(MonitorBlock.FACING, rotation.rotate(state.getValue(MonitorBlock.FACING))));
                tags.put(target, level.getBlockEntity(source).saveWithoutMetadata(level.registryAccess()));
            }
        }
        // Written straight into the chunk, so the monitor's placement logic does not run.
        states.forEach((pos, state) -> {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            var chunk = level.getChunkAt(pos);
            chunk.getSection(chunk.getSectionIndex(pos.getY()))
                    .setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, state);
            chunk.addAndRegisterBlockEntity(((MonitorBlock) state.getBlock()).newBlockEntity(pos, state));
        });
        tags.forEach((pos, tag) -> level.getBlockEntity(pos).loadWithComponents(tag, level.registryAccess()));
    }

    private static void requireLinkedScreen(ServerLevel level, BlockPos main, int size) {
        requireScreen(level, main, size);
        NetworkData.Group group = NetworkData.get(level).getGroup(level.dimension(), controllerOf(main));
        require(group != null && group.monitorEndpoints.equals(Set.of(main)),
                "The original's network names " + (group == null ? null : group.monitorEndpoints) + ", expected " + main);
    }

    private static void requireScreen(ServerLevel level, BlockPos main, int size) {
        Direction right = level.getBlockState(main).getValue(MonitorBlock.FACING).getClockWise();
        for (int up = 0; up < size; up++) {
            for (int side = 0; side < size; side++) {
                BlockPos pos = main.above(up).relative(right, side);
                require(level.getBlockEntity(pos) instanceof MonitorBlockEntity part
                                && main.equals(part.getControllerPos()) && part.getSize() == size,
                        "Block " + pos + " is not part of the " + size + "x" + size + " screen at " + main);
            }
        }
        MonitorBlock.Shape expected = size == 1 ? MonitorBlock.Shape.SINGLE : MonitorBlock.Shape.LOWER_RIGHT;
        require(level.getBlockState(main).getValue(MonitorBlock.SHAPE) == expected, "Wrong shape at " + main);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(message);
    }
}
