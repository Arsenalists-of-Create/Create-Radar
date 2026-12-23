package com.happysg.radar.block.backup;

import com.happysg.radar.CreateRadar;
import com.happysg.radar.registry.ModBlockEntityTypes;
import com.mojang.serialization.MapCodec;
import com.simibubi.create.foundation.block.IBE;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * Stores the Radar Links around it, so they can be restored after the build was copied.
 * Its direction reveals how a copy was rotated.
 */
public class BackupDriveBlock extends HorizontalDirectionalBlock implements IBE<BackupDriveBlockEntity> {
    public static final MapCodec<BackupDriveBlock> CODEC = simpleCodec(BackupDriveBlock::new);

    private static final String MESSAGE = CreateRadar.MODID + ".backup_drive.";

    public BackupDriveBlock(Properties properties) {
        super(properties);
        registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected MapCodec<? extends HorizontalDirectionalBlock> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return state.setValue(FACING, mirror.mirror(state.getValue(FACING)));
    }

    /** Right-click saves, or loads if something is stored. Sneak-right-click opens the menu. */
    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
                                               BlockHitResult hit) {
        if (!player.mayBuild()) {
            return InteractionResult.PASS;
        }
        if (player.isSecondaryUseActive()) {
            if (level.isClientSide) {
                Client.openScreen(level, pos);
            }
            return InteractionResult.sidedSuccess(level.isClientSide);
        }
        if (!(level instanceof ServerLevel serverLevel)) {
            return InteractionResult.SUCCESS;
        }
        if (!(level.getBlockEntity(pos) instanceof BackupDriveBlockEntity drive)) {
            return InteractionResult.PASS;
        }

        if (drive.getSnapshot() == null) {
            save(serverLevel, drive, player);
        } else {
            load(serverLevel, drive, player);
        }
        return InteractionResult.CONSUME;
    }

    public static void save(ServerLevel level, BackupDriveBlockEntity drive, Player player) {
        RadarLinkBackup.SaveResult result = RadarLinkBackup.save(level, drive.getBlockPos(),
                drive.getBlockState().getValue(FACING), drive.getRegion());
        if (result.snapshot().isEmpty()) {
            player.displayClientMessage(Component.translatable(MESSAGE + "nothing_found")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        drive.setSnapshot(result.snapshot());

        MutableComponent message = Component.translatable(MESSAGE + "saved", result.snapshot().links().size());
        append(message, "out_of_range", result.outOfRange());
        append(message, "unsupported", result.unsupported());
        if (!result.complete()) {
            message.append(", ").append(Component.translatable(MESSAGE + "not_loaded").withStyle(ChatFormatting.GOLD));
        }
        player.displayClientMessage(message, true);
    }

    public static void load(ServerLevel level, BackupDriveBlockEntity drive, Player player) {
        LinkSnapshot stored = drive.getSnapshot();
        if (stored == null) return;
        RadarLinkBackup.LoadResult result = RadarLinkBackup.load(level, drive.getBlockPos(),
                drive.getBlockState().getValue(FACING), stored);
        MutableComponent message = Component.translatable(MESSAGE + "loaded", result.restored());
        append(message, "already_linked", result.alreadyLinked());
        append(message, "missing", result.missing());
        append(message, "in_use", result.inUse());
        player.displayClientMessage(message, true);
    }

    public static void clear(BackupDriveBlockEntity drive, Player player) {
        drive.setSnapshot(null);
        player.displayClientMessage(Component.translatable(MESSAGE + "cleared"), true);
    }

    private static void append(MutableComponent message, String key, int count) {
        if (count > 0) {
            message.append(", ").append(Component.translatable(MESSAGE + key, count));
        }
    }

    @Override
    public Class<BackupDriveBlockEntity> getBlockEntityClass() {
        return BackupDriveBlockEntity.class;
    }

    @Override
    public BlockEntityType<? extends BackupDriveBlockEntity> getBlockEntityType() {
        return ModBlockEntityTypes.BACKUP_DRIVE.get();
    }

    @OnlyIn(Dist.CLIENT)
    private static final class Client {
        static void openScreen(Level level, BlockPos pos) {
            if (level.getBlockEntity(pos) instanceof BackupDriveBlockEntity drive) {
                Minecraft.getInstance().setScreen(new BackupDriveScreen(drive));
            }
        }
    }
}
