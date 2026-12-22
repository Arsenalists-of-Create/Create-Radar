package com.happysg.radar.block.backup;

import com.simibubi.create.api.schematic.nbt.PartialSafeNBT;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;

public class BackupDriveBlockEntity extends BlockEntity implements PartialSafeNBT {
    private static final String SNAPSHOT_KEY = "RadarLinks";

    @Nullable
    private LinkSnapshot snapshot;

    public BackupDriveBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    @Nullable
    public LinkSnapshot getSnapshot() {
        return snapshot;
    }

    public void setSnapshot(@Nullable LinkSnapshot snapshot) {
        this.snapshot = snapshot;
        setChanged();
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    private void writeSnapshot(CompoundTag tag) {
        if (snapshot != null) {
            tag.put(SNAPSHOT_KEY, snapshot.save());
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        writeSnapshot(tag);
    }

    /** Used when Create prints a schematic. */
    @Override
    public void writeSafe(CompoundTag tag, HolderLookup.Provider registries) {
        writeSnapshot(tag);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        snapshot = tag.contains(SNAPSHOT_KEY, Tag.TAG_COMPOUND)
                ? LinkSnapshot.load(tag.getCompound(SNAPSHOT_KEY))
                : null;
    }

    /** Create saves schematics from the client's world, so the client needs the full snapshot. */
    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = super.getUpdateTag(registries);
        writeSnapshot(tag);
        return tag;
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
