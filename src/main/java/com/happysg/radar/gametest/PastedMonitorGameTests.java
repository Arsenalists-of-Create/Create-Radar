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
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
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

    /** Copy tools can also place the blocks normally, which already forms a screen before the data is copied. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void monitorPastedWithUpdatesBecomesItsOwnScreen(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = buildLinkedScreen(helper, 7, 2);
        BlockPos allAtOnce = original.above(6);
        BlockPos oneByOne = original.above(12);
        helper.startSequence().thenIdle(5)
                .thenExecute(() -> {
                    for (boolean together : new boolean[]{true, false}) {
                        BlockPos copy = together ? allAtOnce : oneByOne;
                        for (int pass = 0; pass < (together ? 2 : 1); pass++) {
                            for (BlockPos from : BlockPos.betweenClosed(original, original.above().east())) {
                                BlockPos to = copy.offset(from.subtract(original));
                                if (pass == 0) level.setBlockAndUpdate(to, level.getBlockState(from));
                                if (pass == 1 || !together) {
                                    level.getBlockEntity(to).loadWithComponents(level.getBlockEntity(from)
                                            .saveWithoutMetadata(level.registryAccess()), level.registryAccess());
                                }
                            }
                        }
                    }
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    requireScreen(level, allAtOnce, 2);
                    requireScreen(level, oneByOne, 2);
                    requireLinkedScreen(level, original, 2);
                })
                .thenSucceed();
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void screenBrokenByEarlierVersionRepairsItself(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos main = buildLinkedScreen(helper, 8, 2);
        BlockPos corner = main.above().east();
        helper.startSequence().thenIdle(5)
                .thenExecute(() -> {
                    ((MonitorBlockEntity) level.getBlockEntity(corner)).setControllerPos(corner, 1);
                    // Straight into the chunk, because placing the block would form the screen again.
                    var chunk = level.getChunkAt(corner);
                    chunk.getSection(chunk.getSectionIndex(corner.getY())).setBlockState(corner.getX() & 15, corner.getY() & 15,
                            corner.getZ() & 15, level.getBlockState(corner).setValue(MonitorBlock.SHAPE, MonitorBlock.Shape.SINGLE));
                    // That also moved the network's screen, which is not what happened to the broken ones.
                    NetworkData.get(level).retargetEndpoint(level.dimension(), corner, main);
                })
                .thenIdle(20)
                .thenExecute(() -> requireLinkedScreen(level, main, 2))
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

    /** Every piece must get its own part of the frame, whichever block completes the screen. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void handPlacedMonitorGetsAWholeFrame(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos base = helper.absolutePos(new BlockPos(1, 90 + 5 * 24, 1));
        List<BlockPos> mains = new ArrayList<>();
        for (int last = 0; last < 4; last++) {
            BlockPos main = base.above(last * 4);
            mains.add(main);
            level.setBlockAndUpdate(main.south(), Blocks.STONE.defaultBlockState());
            for (int i = 1; i <= 4; i++) {
                int piece = (last + i) % 4;
                BlockPos pos = main.above(piece / 2).east(piece % 2);
                level.setBlockAndUpdate(pos.south(), Blocks.STONE.defaultBlockState());
                Player player = helper.makeMockPlayer(GameType.CREATIVE);
                player.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() - 3);
                player.setYRot(0);
                ItemStack stack = ModBlocks.MONITOR.asStack();
                player.setItemInHand(InteractionHand.MAIN_HAND, stack);
                stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                        new BlockHitResult(Vec3.atCenterOf(pos), Direction.NORTH, pos.south(), false)));
            }
        }
        helper.startSequence()
                .thenExecute(() -> mains.forEach(main -> requireScreen(level, main, 2)))
                .thenIdle(50)
                .thenExecute(() -> mains.forEach(main -> requireScreen(level, main, 2)))
                .thenSucceed();
    }

    /** Whatever left a piece with the wrong part of the frame, it must not stay like that. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void wrongFramePieceRepairsItself(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos main = buildLinkedScreen(helper, 6, 3);
        BlockPos corner = main.above(2).east(2);
        helper.startSequence().thenIdle(20)
                .thenExecute(() -> {
                    require(level.getBlockEntity(corner).getBlockState() == level.getBlockState(corner),
                            "The block entity remembers an outdated shape");
                    for (BlockPos pos : new BlockPos[]{main, main.above().east(), corner}) {
                        var chunk = level.getChunkAt(pos);
                        chunk.getSection(chunk.getSectionIndex(pos.getY())).setBlockState(pos.getX() & 15, pos.getY() & 15,
                                pos.getZ() & 15, level.getBlockState(pos).setValue(MonitorBlock.SHAPE, MonitorBlock.Shape.SINGLE));
                    }
                })
                .thenIdle(15)
                .thenExecute(() -> requireLinkedScreen(level, main, 3))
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
                String shape = level.getBlockState(pos).getValue(MonitorBlock.SHAPE).getSerializedName();
                String expected = shapeOf(up, side, size);
                require(shape.equals(expected), "Piece " + up + "/" + side + " of " + size + " is " + shape + ", expected " + expected);
            }
        }
    }

    private static String shapeOf(int up, int side, int size) {
        if (size == 1) return "single";
        String row = up == 0 ? "lower" : up == size - 1 ? "upper" : "middle";
        String column = side == 0 ? "right" : side == size - 1 ? "left" : "center";
        return row.equals("middle") && column.equals("center") ? "center" : row + "_" + column;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(message);
    }
}
