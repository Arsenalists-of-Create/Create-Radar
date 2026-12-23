package com.happysg.radar.gametest;

import com.happysg.radar.CreateRadar;
import com.happysg.radar.block.backup.BackupDriveBlock;
import com.happysg.radar.block.backup.BackupDriveBlockEntity;
import com.happysg.radar.block.backup.BackupRegion;
import com.happysg.radar.block.backup.LinkSnapshot;
import com.happysg.radar.block.backup.RadarLinkBackup;
import com.happysg.radar.block.behavior.networks.NetworkData;
import com.happysg.radar.block.controller.networkcontroller.NetworkFiltererBlock;
import com.happysg.radar.block.datalink.DataLinkBlockEntity;
import com.happysg.radar.block.monitor.MonitorBlock;
import com.happysg.radar.block.monitor.MonitorBlockEntity;
import com.happysg.radar.networking.packets.BackupDrivePacket;
import com.happysg.radar.registry.ModBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Copies a small radar network the way Axiom does and restores its links with a backup drive.
 * Every test builds at its own height, so neighbouring tests stay out of each other's region.
 */
@GameTestHolder(CreateRadar.MODID)
@PrefixGameTestTemplate(false)
public final class BackupDriveGameTests {
    private static final String TEMPLATE = "extrakineticstest.swivelbearing";

    // Positions relative to the drive. The layout has no symmetry, so wrong orientations cannot fit.
    private static final BlockPos CONTROLLER = new BlockPos(2, 0, 0);
    private static final BlockPos RADAR = new BlockPos(0, 0, 3);
    private static final BlockPos RADAR_LINK = RADAR.above();
    private static final BlockPos MONITOR = new BlockPos(4, 0, 3);
    private static final BlockPos MONITOR_LINK = MONITOR.above().east().south();
    private static final BlockPos COPY_OFFSET = new BlockPos(0, 12, 0);

    private BackupDriveGameTests() {
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void backupDriveRestoresPastedNetwork(GameTestHelper helper) {
        runCopy(helper, 0, Mirror.NONE, Rotation.NONE);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void backupDriveRestoresRotated90(GameTestHelper helper) {
        runCopy(helper, 1, Mirror.NONE, Rotation.CLOCKWISE_90);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void backupDriveRestoresRotated180(GameTestHelper helper) {
        runCopy(helper, 2, Mirror.NONE, Rotation.CLOCKWISE_180);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void backupDriveRestoresRotated270(GameTestHelper helper) {
        runCopy(helper, 3, Mirror.NONE, Rotation.COUNTERCLOCKWISE_90);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void backupDriveRestoresMirroredLeftRight(GameTestHelper helper) {
        runCopy(helper, 4, Mirror.LEFT_RIGHT, Rotation.NONE);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void backupDriveRestoresMirroredFrontBack(GameTestHelper helper) {
        runCopy(helper, 5, Mirror.FRONT_BACK, Rotation.NONE);
    }

    private static void runCopy(GameTestHelper helper, int slot, Mirror mirror, Rotation rotation) {
        ServerLevel level = helper.getLevel();
        BlockPos original = buildNetwork(helper, slot);
        BlockPos copy = original.offset(COPY_OFFSET);
        var orientation = new LinkSnapshot.Orientation(mirror, rotation);

        helper.startSequence()
                .thenIdle(5)
                .thenExecute(() -> {
                    saveDrive(level, original);
                    paste(level, original, copy, orientation, be -> be.saveWithoutMetadata(level.registryAccess()));
                })
                // Long enough for the periodic repair of Data Links and controllers to run.
                .thenIdle(45)
                .thenExecute(() -> {
                    requireNoNetwork(level, copy.offset(orientation.apply(CONTROLLER)));
                    requireOriginalIntact(level, original);
                    requireResult(loadDrive(level, copy), 2, 0, 0, 0);
                })
                .thenIdle(45)
                .thenExecute(() -> {
                    requireLinked(level, copy, orientation);
                    requireOriginalIntact(level, original);
                    requireResult(loadDrive(level, copy), 0, 2, 0, 0);
                    requireResult(loadDrive(level, original), 0, 2, 0, 0);
                    requireLinked(level, copy, orientation);
                    requireOriginalIntact(level, original);
                })
                .thenSucceed();
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void backupDriveKeepsLinksWithMissingBlocksForLater(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = buildNetwork(helper, 6);
        BlockPos copy = original.offset(COPY_OFFSET);
        var orientation = new LinkSnapshot.Orientation(Mirror.NONE, Rotation.NONE);
        BlockState[] radar = new BlockState[1];

        helper.startSequence()
                .thenIdle(5)
                .thenExecute(() -> {
                    saveDrive(level, original);
                    radar[0] = level.getBlockState(original.offset(RADAR));
                    paste(level, original, copy, orientation, be -> be.saveWithoutMetadata(level.registryAccess()));
                    level.setBlock(copy.offset(RADAR), Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    requireResult(loadDrive(level, copy), 1, 0, 1, 0);
                    level.setBlock(copy.offset(RADAR), radar[0], Block.UPDATE_CLIENTS);
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    requireResult(loadDrive(level, copy), 1, 1, 0, 0);
                    requireLinked(level, copy, orientation);
                    requireOriginalIntact(level, original);
                })
                .thenSucceed();
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void backupDriveLeavesOtherNetworksAlone(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = buildNetwork(helper, 7);
        BlockPos copy = original.offset(COPY_OFFSET);
        BlockPos otherController = copy.offset(-4, 0, 0);
        var orientation = new LinkSnapshot.Orientation(Mirror.NONE, Rotation.NONE);

        helper.startSequence()
                .thenIdle(5)
                .thenExecute(() -> {
                    saveDrive(level, original);
                    paste(level, original, copy, orientation, be -> be.saveWithoutMetadata(level.registryAccess()));
                    level.setBlockAndUpdate(otherController, ModBlocks.NETWORK_FILTERER_BLOCK.getDefaultState()
                            .setValue(NetworkFiltererBlock.FACING, Direction.UP));
                    // A screen that is linked by hand must not point at the original any more.
                    for (BlockPos pos : BlockPos.betweenClosed(copy.offset(MONITOR), copy.offset(MONITOR).above().east())) {
                        monitorAt(level, pos).forgetCopiedController(copy.offset(MONITOR), 2);
                    }
                    NetworkData data = NetworkData.get(level);
                    data.attachMonitor(level, data.getOrCreateGroup(level.dimension(), otherController),
                            copy.offset(MONITOR));
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    requireResult(loadDrive(level, copy), 1, 0, 0, 1);
                    require(otherController.equals(NetworkData.get(level)
                                    .getFiltererForEndpoint(level.dimension(), copy.offset(MONITOR))),
                            "Load took a monitor from another network");
                    requireOriginalIntact(level, original);
                })
                .thenSucceed();
    }

    /** Create saves schematics from the client's copy of the block and prints them through writeSafe. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void backupDriveSurvivesClientSideSchematic(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var registries = level.registryAccess();
        BlockPos original = buildNetwork(helper, 8);
        BlockPos copy = original.offset(COPY_OFFSET);
        var orientation = new LinkSnapshot.Orientation(Mirror.NONE, Rotation.CLOCKWISE_90);

        helper.startSequence()
                .thenIdle(5)
                .thenExecute(() -> {
                    saveDrive(level, original);
                    paste(level, original, copy, orientation, be -> {
                        if (!(be instanceof BackupDriveBlockEntity drive)) {
                            return be.saveWithoutMetadata(registries);
                        }
                        var client = new BackupDriveBlockEntity(drive.getType(), drive.getBlockPos(), drive.getBlockState());
                        client.handleUpdateTag(drive.getUpdateTag(registries), registries);
                        var printer = new BackupDriveBlockEntity(drive.getType(), drive.getBlockPos(), drive.getBlockState());
                        printer.loadWithComponents(client.saveWithFullMetadata(registries), registries);
                        CompoundTag printed = new CompoundTag();
                        printer.writeSafe(printed, registries);
                        return printed;
                    });
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    requireResult(loadDrive(level, copy), 2, 0, 0, 0);
                    requireLinked(level, copy, orientation);
                })
                .thenSucceed();
    }

    /** Only links that lie in the area completely are saved, and a rotated copy keeps its area. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void backupDriveSavesOnlyItsArea(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = buildNetwork(helper, 9);
        BlockPos copy = original.offset(COPY_OFFSET);
        var drive = (BackupDriveBlockEntity) level.getBlockEntity(original);

        // Controller, radar and its link, but not the monitor.
        BackupRegion radarOnly = new BackupRegion(BlockPos.ZERO, new Vec3i(3, 2, 4));
        var result = RadarLinkBackup.save(level, original, Direction.EAST, radarOnly);
        require(result.snapshot().links().size() == 1 && result.outOfRange() == 0 && result.snapshot().monitors().isEmpty(),
                "Unexpected links for the radar's area: " + result);
        // Same without the controller.
        result = RadarLinkBackup.save(level, original, Direction.EAST,
                new BackupRegion(BlockPos.ZERO, new Vec3i(2, 2, 4)));
        require(result.snapshot().links().isEmpty() && result.outOfRange() == 1, "Unexpected links without controller: " + result);
        // One block short of the monitor's link.
        result = RadarLinkBackup.save(level, original, Direction.EAST,
                new BackupRegion(BlockPos.ZERO, new Vec3i(6, 2, 4)));
        require(result.snapshot().links().size() == 1, "The area is one block too large: " + result);

        BackupRegion area = new BackupRegion(new BlockPos(-1, 0, 2), new Vec3i(4, 5, 6));
        drive.setRegion(area);
        for (Rotation rotation : Rotation.values()) {
            level.setBlock(copy, level.getBlockState(original).rotate(rotation), Block.UPDATE_CLIENTS);
            var pasted = (BackupDriveBlockEntity) level.getBlockEntity(copy);
            pasted.loadWithComponents(drive.saveWithoutMetadata(level.registryAccess()), level.registryAccess());
            var turn = new LinkSnapshot.Orientation(Mirror.NONE, rotation);
            for (BlockPos pos : BlockPos.betweenClosed(-3, -1, -3, 8, 6, 9)) {
                require(area.contains(pos) == pasted.getRegion().contains(turn.apply(pos)),
                        rotation + " moved the area to " + pasted.getRegion());
            }
        }
        helper.succeed();
    }

    /** What the menu does, including requests a player should not be able to make. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 200)
    public static void backupDriveMenuActions(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos pos = buildNetwork(helper, 10);
        var drive = (BackupDriveBlockEntity) level.getBlockEntity(pos);
        Player player = helper.makeMockPlayer(GameType.CREATIVE);
        player.getAbilities().mayBuild = true;
        player.setPos(Vec3.atCenterOf(pos.west(2)));
        BackupRegion small = new BackupRegion(new BlockPos(40, 0, 0), new Vec3i(2, 2, 2));

        send(level, player, pos, BackupDrivePacket.Action.SET_REGION, small);
        require(drive.getRegion().equals(small), "The area was not changed");
        send(level, player, pos, BackupDrivePacket.Action.SAVE, small);
        require(drive.getSnapshot() == null, "An empty area was saved");
        send(level, player, pos, BackupDrivePacket.Action.SAVE, BackupRegion.DEFAULT);
        require(drive.getSnapshot() != null && drive.getSnapshot().links().size() == 2, "Save did not work");
        require(drive.getRegion().equals(BackupRegion.DEFAULT), "Save ignored the area of the menu");
        send(level, player, pos, BackupDrivePacket.Action.SET_REGION, small);
        require(drive.getRegion().equals(BackupRegion.DEFAULT), "The area of a full drive was changed");

        player.setPos(Vec3.atCenterOf(pos.west(40)));
        send(level, player, pos, BackupDrivePacket.Action.CLEAR, small);
        require(drive.getSnapshot() != null, "The drive was cleared from far away");
        player.setPos(Vec3.atCenterOf(pos.west(2)));
        player.getAbilities().mayBuild = false;
        send(level, player, pos, BackupDrivePacket.Action.CLEAR, small);
        require(drive.getSnapshot() != null, "The drive was cleared without permission to build");
        player.getAbilities().mayBuild = true;
        send(level, player, pos, BackupDrivePacket.Action.CLEAR, small);
        require(drive.getSnapshot() == null, "The drive was not cleared");

        BackupRegion huge = new BackupRegion(new BlockPos(-9999, 0, 9999), new Vec3i(9999, 0, -5));
        require(huge.equals(new BackupRegion(new BlockPos(-128, 0, 128), new Vec3i(128, 1, 1))), "Limits do not work: " + huge);
        helper.succeed();
    }

    private static void send(ServerLevel level, Player player, BlockPos pos, BackupDrivePacket.Action action, BackupRegion region) {
        new BackupDrivePacket(pos, action, region).apply(level, player);
    }


    // Fixture

    private static BlockPos buildNetwork(GameTestHelper helper, int slot) {
        ServerLevel level = helper.getLevel();
        BlockPos drive = helper.absolutePos(new BlockPos(1, 30 + slot * 34, 1));
        level.setBlockAndUpdate(drive, ModBlocks.BACKUP_DRIVE.getDefaultState()
                .setValue(BackupDriveBlock.FACING, Direction.EAST));
        level.setBlockAndUpdate(drive.offset(CONTROLLER), ModBlocks.NETWORK_FILTERER_BLOCK.getDefaultState()
                .setValue(NetworkFiltererBlock.FACING, Direction.UP));
        level.setBlockAndUpdate(drive.offset(RADAR), ModBlocks.STATIONARY_RADAR.getDefaultState());

        // Facing north, the controller corner is at the west end and the others follow to the east.
        BlockState monitor = ModBlocks.MONITOR.getDefaultState()
                .setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH);
        for (int up = 0; up < 2; up++) {
            for (int side = 0; side < 2; side++) {
                level.setBlockAndUpdate(drive.offset(MONITOR).above(up).east(side), monitor);
            }
        }
        require(drive.offset(MONITOR).equals(monitorAt(level, drive.offset(MONITOR).above().east()).getControllerPos()),
                "Fixture monitor did not form a 2x2 screen");

        linkByHand(helper, drive.offset(CONTROLLER), drive.offset(RADAR), Direction.UP);
        linkByHand(helper, drive.offset(CONTROLLER), drive.offset(MONITOR).above().east(), Direction.SOUTH);
        requireLinked(level, drive, new LinkSnapshot.Orientation(Mirror.NONE, Rotation.NONE));
        return drive;
    }

    private static void linkByHand(GameTestHelper helper, BlockPos controller, BlockPos target, Direction side) {
        Player player = helper.makeMockPlayer(GameType.CREATIVE);
        player.setPos(Vec3.atCenterOf(target.relative(side, 4)));
        ItemStack stack = ModBlocks.RADAR_LINK.asStack();
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        for (BlockPos clicked : new BlockPos[]{controller, target}) {
            Direction face = clicked == controller ? Direction.UP : side;
            stack.useOn(new UseOnContext(helper.getLevel(), player, InteractionHand.MAIN_HAND, stack,
                    new BlockHitResult(Vec3.atCenterOf(clicked), face, clicked, false)));
        }
    }

    private interface Copier {
        CompoundTag copy(BlockEntity be);
    }

    /** Rotates the blocks, but hands over their data unchanged, positions included. */
    private static void paste(ServerLevel level, BlockPos from, BlockPos to, LinkSnapshot.Orientation orientation,
                              Copier copier) {
        Map<BlockPos, BlockState> states = new LinkedHashMap<>();
        Map<BlockPos, CompoundTag> tags = new LinkedHashMap<>();
        for (BlockPos pos : BlockPos.betweenClosed(from.offset(-1, 0, -1), from.offset(6, 3, 5))) {
            BlockState state = level.getBlockState(pos);
            if (state.isAir()) continue;
            BlockPos target = to.offset(orientation.apply(pos.subtract(from)));
            states.put(target, state.mirror(orientation.mirror()).rotate(orientation.rotation()));
            BlockEntity be = level.getBlockEntity(pos);
            if (be != null) tags.put(target, copier.copy(be));
        }
        states.forEach((pos, state) -> level.setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE));
        tags.forEach((pos, tag) -> level.getBlockEntity(pos).loadWithComponents(tag, level.registryAccess()));
    }

    private static void saveDrive(ServerLevel level, BlockPos pos) {
        var result = RadarLinkBackup.save(level, pos, level.getBlockState(pos).getValue(BackupDriveBlock.FACING),
                BackupRegion.DEFAULT);
        require(result.snapshot().links().size() == 2 && result.outOfRange() == 0 && result.unsupported() == 0,
                "Unexpected save result: " + result);
        ((BackupDriveBlockEntity) level.getBlockEntity(pos)).setSnapshot(result.snapshot());
    }

    private static RadarLinkBackup.LoadResult loadDrive(ServerLevel level, BlockPos pos) {
        LinkSnapshot snapshot = ((BackupDriveBlockEntity) level.getBlockEntity(pos)).getSnapshot();
        require(snapshot != null, "Drive lost its data");
        return RadarLinkBackup.load(level, pos, level.getBlockState(pos).getValue(BackupDriveBlock.FACING), snapshot);
    }

    // Checks

    private static void requireResult(RadarLinkBackup.LoadResult actual, int restored, int already, int missing, int inUse) {
        var expected = new RadarLinkBackup.LoadResult(restored, already, missing, inUse);
        require(expected.equals(actual), "Expected " + expected + " but got " + actual);
    }

    private static void requireNoNetwork(ServerLevel level, BlockPos controller) {
        NetworkData.Group group = NetworkData.get(level).getGroup(level.dimension(), controller);
        require(group == null || group.dataLinks.isEmpty(), "Pasted network was linked before Load");
    }

    private static void requireOriginalIntact(ServerLevel level, BlockPos drive) {
        requireLinked(level, drive, new LinkSnapshot.Orientation(Mirror.NONE, Rotation.NONE));
    }

    private static void requireLinked(ServerLevel level, BlockPos drive, LinkSnapshot.Orientation orientation) {
        UnaryOperator<BlockPos> at = pos -> drive.offset(orientation.apply(pos));
        BlockPos controller = at.apply(CONTROLLER);
        BlockPos radar = at.apply(RADAR);
        // Mirroring swaps the screen's corners, so its controller is the other bottom block.
        BlockPos monitor = at.apply(orientation.mirrored() ? MONITOR.east() : MONITOR);
        BlockPos radarLink = at.apply(RADAR_LINK);
        BlockPos monitorLink = at.apply(MONITOR_LINK);

        NetworkData.Group group = NetworkData.get(level).getGroup(level.dimension(), controller);
        require(group != null, "No network at " + controller);
        require(group.radarEndpoints.equals(Set.of(radar)), "Wrong radars: " + group.radarEndpoints + ", expected " + radar);
        require(group.monitorEndpoints.equals(Set.of(monitor)),
                "Wrong monitors: " + group.monitorEndpoints + ", expected " + monitor);
        require(group.dataLinks.equals(Set.of(radarLink, monitorLink)), "Wrong links: " + group.dataLinks);
        requireTarget(level, radarLink, radar);
        requireTarget(level, monitorLink, monitor);
        for (int up = 0; up < 2; up++) {
            for (int side = 0; side < 2; side++) {
                MonitorBlockEntity part = monitorAt(level, at.apply(MONITOR.above(up).east(side)));
                require(monitor.equals(part.getControllerPos()) && part.getSize() == 2,
                        "Monitor part names " + part.getControllerPos() + ", expected " + monitor);
            }
        }
        require(level.getBlockState(monitor).getValue(MonitorBlock.SHAPE) == MonitorBlock.Shape.LOWER_RIGHT,
                "Screen has the wrong shape");
    }

    private static void requireTarget(ServerLevel level, BlockPos link, BlockPos target) {
        require(level.getBlockEntity(link) instanceof DataLinkBlockEntity be && target.equals(be.getTargetPosition()),
                "Data Link at " + link + " does not point at " + target);
    }

    private static MonitorBlockEntity monitorAt(ServerLevel level, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof MonitorBlockEntity monitor) return monitor;
        throw new GameTestAssertException("No monitor at " + pos);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(message);
    }
}
