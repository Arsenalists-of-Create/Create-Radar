package com.happysg.radar.gametest;

import com.happysg.radar.CreateRadar;
import com.happysg.radar.block.radar.bearing.RadarBearingBlockEntity;
import com.happysg.radar.registry.ModBlocks;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.content.contraptions.ControlledContraptionEntity;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.UUID;

/** A copied radar must be in the same state as its original: with its array turning, or in single blocks. */
@GameTestHolder(CreateRadar.MODID)
@PrefixGameTestTemplate(false)
public final class PastedRadarBearingGameTests {
    private static final String TEMPLATE = "extrakineticstest.swivelbearing";
    private static final int ARRAY_BLOCKS = 3;

    private PastedRadarBearingGameTests() {
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 300)
    public static void copyOfAssembledRadarHasItsOwnArray(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = build(helper, 0, true);
        BlockPos copy = original.above(10);
        helper.startSequence().thenIdle(20)
                .thenExecute(() -> {
                    requireAssembled(level, original);
                    paste(level, original, copy);
                })
                .thenIdle(130)
                .thenExecute(() -> {
                    requireAssembled(level, original);
                    requireAssembled(level, copy);
                    require(radar(level, copy).getDishCount() == radar(level, original).getDishCount(), "Dishes got lost");
                    require(!radar(level, copy).getEmitterId().equals(radar(level, original).getEmitterId()),
                            "Copy and original count as the same radar");
                    float before = radar(level, copy).getAngle();
                    helper.runAfterDelay(5, () -> {
                        require(radar(level, copy).getAngle() != before, "The copy does not turn");
                        radar(level, copy).disassemble();
                        requireBlocks(level, copy);
                        requireAssembled(level, original);
                    });
                })
                .thenIdle(10)
                .thenSucceed();
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 300)
    public static void copyOfAssembledRadarWithoutPowerHasItsArray(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = build(helper, 1, false);
        BlockPos copy = original.above(10);
        helper.startSequence().thenIdle(5)
                .thenExecute(() -> radar(level, original).assemble())
                .thenIdle(5)
                .thenExecute(() -> paste(level, original, copy))
                .thenIdle(130)
                .thenExecute(() -> {
                    requireAssembled(level, original);
                    requireAssembled(level, copy);
                })
                .thenSucceed();
    }

    /** Copy tools can also place the block normally first. Create then takes it for a moved one. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 300)
    public static void copyPlacedWithUpdatesHasItsArray(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = build(helper, 8, true);
        BlockPos copy = original.above(10);
        helper.startSequence().thenIdle(20)
                .thenExecute(() -> {
                    for (int i = -1; i <= 0; i++) {
                        BlockPos from = original.above(i);
                        CompoundTag tag = level.getBlockEntity(from).saveWithoutMetadata(level.registryAccess());
                        level.setBlockAndUpdate(copy.above(i), level.getBlockState(from));
                        level.getBlockEntity(copy.above(i)).loadWithComponents(tag, level.registryAccess());
                    }
                })
                .thenIdle(130)
                .thenExecute(() -> {
                    requireAssembled(level, original);
                    requireAssembled(level, copy);
                })
                .thenSucceed();
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 300)
    public static void copyOfDisassembledRadarStaysDisassembled(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = build(helper, 2, true);
        BlockPos copy = original.above(10);
        helper.startSequence().thenIdle(20)
                .thenExecute(() -> radar(level, original).disassemble())
                .thenIdle(5)
                .thenExecute(() -> {
                    requireBlocks(level, original);
                    paste(level, original, copy);
                    for (int i = 1; i <= ARRAY_BLOCKS; i++) {
                        level.setBlockAndUpdate(copy.above(i), level.getBlockState(original.above(i)));
                    }
                })
                .thenIdle(130)
                .thenExecute(() -> {
                    requireBlocks(level, original);
                    requireBlocks(level, copy);
                    radar(level, copy).assemble();
                    requireAssembled(level, copy);
                })
                .thenSucceed();
    }

    /** The original is gone and the build is pasted back to the same place, for example with undo. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 300)
    public static void radarPastedBackToItsPlaceHasItsArray(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = build(helper, 3, true);
        CompoundTag[] tag = new CompoundTag[1];
        helper.startSequence().thenIdle(20)
                .thenExecute(() -> {
                    tag[0] = radar(level, original).saveWithoutMetadata(level.registryAccess());
                    BlockState state = level.getBlockState(original);
                    for (int i = 0; i <= ARRAY_BLOCKS; i++) {
                        level.setBlock(original.above(i), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                    }
                    for (int i = 1; i <= ARRAY_BLOCKS; i++) {
                        level.setBlock(original.above(i), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                    }
                    write(level, original, state, tag[0]);
                })
                .thenIdle(130)
                .thenExecute(() -> requireAssembled(level, original))
                .thenSucceed();
    }

    /** Some copy tools can also paste entities. The array must not exist twice then. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 300)
    public static void copyWithPastedEntityHasOneArray(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = build(helper, 4, true);
        BlockPos early = original.above(6);
        BlockPos late = original.above(12);
        CompoundTag entity = new CompoundTag();
        helper.startSequence().thenIdle(20)
                .thenExecute(() -> {
                    require(arrays(level, original).getFirst().save(entity), "Could not save the array");
                    paste(level, original, early);
                    paste(level, original, late);
                    pasteEntity(level, entity, early.above());
                })
                .thenIdle(30)
                .thenExecute(() -> pasteEntity(level, entity, late.above()))
                .thenIdle(30)
                .thenExecute(() -> {
                    requireAssembled(level, original);
                    requireAssembled(level, early);
                    requireAssembled(level, late);
                })
                .thenSucceed();
    }

    /** Create puts the array back as blocks before it moves the radar, so it must not appear a second time. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 300)
    public static void radarMovedByContraptionDoesNotDuplicateItsArray(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = build(helper, 5, false);
        BlockPos target = original.above(10);
        helper.startSequence().thenIdle(5)
                .thenExecute(() -> {
                    radar(level, original).assemble();
                    CompoundTag tag = radar(level, original).saveWithFullMetadata(level.registryAccess());
                    BlockState state = level.getBlockState(original);
                    level.removeBlock(original, true);
                    level.setBlock(target, state, Block.UPDATE_MOVE_BY_PISTON | Block.UPDATE_ALL);
                    level.getBlockEntity(target).loadWithComponents(tag, level.registryAccess());
                })
                .thenIdle(130)
                .thenExecute(() -> {
                    require(level.getBlockState(original.above()).is(ModBlocks.RADAR_RECEIVER_BLOCK.get()),
                            "The array did not turn back into blocks");
                    require(arrays(level, target).isEmpty() && !radar(level, target).isRunning(), "The array was duplicated");
                })
                .thenSucceed();
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 300)
    public static void radarMovedBySableKeepsItsArray(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = build(helper, 6, false);
        BlockPos base = original.below();
        level.setBlockAndUpdate(base, Blocks.IRON_BLOCK.defaultBlockState());
        ServerSubLevel[] moved = new ServerSubLevel[1];
        UUID[] emitter = new UUID[1];
        helper.startSequence().thenIdle(5)
                .thenExecute(() -> {
                    radar(level, original).assemble();
                    emitter[0] = radar(level, original).getEmitterId();
                    moved[0] = SubLevelAssemblyHelper.assembleBlocks(level, original, List.of(base, original),
                            new BoundingBox3i(base, original));
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    BlockPos target = moved[0].getPlot().getCenterBlock();
                    for (int i = 0; i <= ARRAY_BLOCKS; i++) {
                        require(level.getBlockState(original.above(i)).isAir(), "Blocks were left at the old position");
                    }
                    requireAssembled(level, target);
                    require(emitter[0].equals(radar(level, target).getEmitterId()), "The radar counts as a different one");
                    SubLevelContainer.getContainer(level).removeSubLevel(moved[0], SubLevelRemovalReason.REMOVED);
                })
                .thenSucceed();
    }

    /** Copies made before the array was saved cannot be completed, but must be usable. */
    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 300)
    public static void copyFromOlderVersionIsNotStuck(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos original = build(helper, 7, true);
        BlockPos copy = original.above(10);
        helper.startSequence().thenIdle(20)
                .thenExecute(() -> {
                    CompoundTag tag = radar(level, original).saveWithoutMetadata(level.registryAccess());
                    tag.remove("Array");
                    tag.remove("SavedPos");
                    write(level, copy, level.getBlockState(original), tag);
                })
                .thenIdle(130)
                .thenExecute(() -> {
                    require(!radar(level, copy).saveWithoutMetadata(level.registryAccess()).getBoolean("Running"),
                            "The copy claims to run without an array");
                    for (int i = 1; i <= ARRAY_BLOCKS; i++) level.setBlockAndUpdate(copy.above(i), arrayBlock(i));
                    radar(level, copy).assemble();
                    requireAssembled(level, copy);
                })
                .thenSucceed();
    }

    // The player leaves and comes back, without any copying

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 1200)
    public static void disassembledRadarStaysDisassembledAfterReload(GameTestHelper helper) {
        reload(helper, 0, false, false);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 1200)
    public static void disassembledRadarPoweredFromNextChunkStaysDisassembledAfterReload(GameTestHelper helper) {
        reload(helper, 1, false, true);
    }

    @GameTest(templateNamespace = "simulated", template = TEMPLATE, timeoutTicks = 1200)
    public static void assembledRadarStaysAssembledAfterReload(GameTestHelper helper) {
        reload(helper, 2, true, false);
    }

    private static void reload(GameTestHelper helper, int slot, boolean assembled, boolean powerFromNextChunk) {
        ServerLevel level = helper.getLevel();
        ChunkPos chunk = new ChunkPos(helper.absolutePos(BlockPos.ZERO).offset(-3000, 0, slot * 160));
        ChunkPos next = new ChunkPos(chunk.x + 1, chunk.z);
        BlockPos pos = new BlockPos(chunk.getMaxBlockX(), 100, chunk.getMinBlockZ() + 8);
        force(level, true, chunk, next);
        helper.startSequence().thenIdle(20)
                .thenExecute(() -> {
                    build(level, pos, !powerFromNextChunk);
                    if (powerFromNextChunk) {
                        level.setBlockAndUpdate(pos.below(), AllBlocks.GEARBOX.getDefaultState()
                                .setValue(BlockStateProperties.AXIS, Direction.Axis.Z));
                        level.setBlockAndUpdate(pos.below().east(), motor().setValue(BlockStateProperties.FACING, Direction.WEST));
                    }
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    requireAssembled(level, pos);
                    if (!assembled) {
                        radar(level, pos).disassemble();
                        requireBlocks(level, pos);
                    }
                })
                .thenIdle(10)
                .thenExecute(() -> force(level, false, chunk, next))
                .thenWaitUntil(() -> require(!level.hasChunk(chunk.x, chunk.z) && !level.hasChunk(next.x, next.z),
                        "The chunks did not unload"))
                .thenIdle(20)
                // The part with the radar comes back first.
                .thenExecute(() -> force(level, true, chunk))
                .thenIdle(powerFromNextChunk ? 40 : 0)
                .thenExecute(() -> force(level, true, next))
                .thenIdle(150)
                .thenExecute(() -> {
                    require(radar(level, pos).getSpeed() != 0, "The radar has no rotation");
                    if (assembled) {
                        requireAssembled(level, pos);
                    } else {
                        requireBlocks(level, pos);
                    }
                    force(level, false, chunk, next);
                })
                .thenSucceed();
    }

    private static void force(ServerLevel level, boolean forced, ChunkPos... chunks) {
        for (ChunkPos chunk : chunks) level.setChunkForced(chunk.x, chunk.z, forced);
    }

    private static BlockPos build(GameTestHelper helper, int slot, boolean powered) {
        // Next to each other, the arrays of the different tests would mix.
        return build(helper.getLevel(), helper.absolutePos(new BlockPos(1, 90 + slot * 20, 1)), powered);
    }

    private static BlockPos build(ServerLevel level, BlockPos pos, boolean powered) {
        for (int i = 1; i <= ARRAY_BLOCKS; i++) level.setBlockAndUpdate(pos.above(i), arrayBlock(i));
        level.setBlockAndUpdate(pos, ModBlocks.RADAR_BEARING_BLOCK.getDefaultState());
        if (powered) level.setBlockAndUpdate(pos.below(), motor());
        return pos;
    }

    private static BlockState motor() {
        return AllBlocks.CREATIVE_MOTOR.getDefaultState().setValue(BlockStateProperties.FACING, Direction.UP);
    }

    private static BlockState arrayBlock(int height) {
        return height == 1 ? ModBlocks.RADAR_RECEIVER_BLOCK.getDefaultState() : ModBlocks.RADAR_DISH_BLOCK.getDefaultState();
    }

    /** Pastes what is in the world, so not the array of an assembled radar. */
    private static void paste(ServerLevel level, BlockPos from, BlockPos to) {
        CompoundTag tag = radar(level, from).saveWithoutMetadata(level.registryAccess());
        BlockState below = level.getBlockState(from.below());
        if (level.getBlockEntity(from.below()) != null) {
            write(level, to.below(), below, level.getBlockEntity(from.below()).saveWithoutMetadata(level.registryAccess()));
        }
        write(level, to, level.getBlockState(from), tag);
    }

    /** Written straight into the chunk like Axiom does, without the block's placement logic. */
    private static void write(ServerLevel level, BlockPos pos, BlockState state, CompoundTag tag) {
        var chunk = level.getChunkAt(pos);
        chunk.getSection(chunk.getSectionIndex(pos.getY())).setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, state);
        chunk.addAndRegisterBlockEntity(((EntityBlock) state.getBlock()).newBlockEntity(pos, state));
        level.getBlockEntity(pos).loadWithComponents(tag, level.registryAccess());
    }

    private static void pasteEntity(ServerLevel level, CompoundTag tag, BlockPos pos) {
        Entity entity = EntityType.loadEntityRecursive(tag.copy(), level, e -> {
            e.setUUID(UUID.randomUUID());
            e.setPos(pos.getX(), pos.getY(), pos.getZ());
            return e;
        });
        level.addFreshEntity(entity);
    }

    private static RadarBearingBlockEntity radar(ServerLevel level, BlockPos pos) {
        if (level.getBlockEntity(pos) instanceof RadarBearingBlockEntity radar) return radar;
        throw new GameTestAssertException("No radar bearing at " + pos);
    }

    private static List<ControlledContraptionEntity> arrays(ServerLevel level, BlockPos radar) {
        return level.getEntitiesOfClass(ControlledContraptionEntity.class, new AABB(radar.above()).inflate(0.4), Entity::isAlive)
                .stream().filter(e -> e.blockPosition().equals(radar.above())).toList();
    }

    private static void requireAssembled(ServerLevel level, BlockPos pos) {
        require(radar(level, pos).isRunning(), "Radar " + pos + " is not assembled");
        List<ControlledContraptionEntity> arrays = arrays(level, pos);
        require(arrays.size() == 1, "Radar " + pos + " has " + arrays.size() + " arrays");
        require(arrays.getFirst() == radar(level, pos).getMovedContraption(), "The array belongs to another radar");
        int blocks = arrays.getFirst().getContraption().getBlocks().size();
        require(blocks == ARRAY_BLOCKS, "The array has " + blocks + " blocks");
        require(level.getBlockState(pos.above()).isAir(), "There are still blocks on radar " + pos);
    }

    private static void requireBlocks(ServerLevel level, BlockPos pos) {
        require(!radar(level, pos).isRunning() && arrays(level, pos).isEmpty(), "Radar " + pos + " assembled itself");
        for (int i = 1; i <= ARRAY_BLOCKS; i++) {
            require(level.getBlockState(pos.above(i)).is(arrayBlock(i).getBlock()), "Block missing above radar " + pos);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(message);
    }
}
