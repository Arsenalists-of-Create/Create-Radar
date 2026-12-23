package com.happysg.radar.block.backup;

import com.simibubi.create.api.schematic.nbt.PartialSafeNBT;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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
    private static final String REGION_KEY = "Region";
    private static final String REGION_FACING_KEY = "RegionFacing";

    @Nullable
    private LinkSnapshot snapshot;
    private BackupRegion region = BackupRegion.DEFAULT;
    /** The drive's direction when the region was set. Copy tools turn the block, but not the region. */
    private Direction regionFacing;

    public BackupDriveBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
        regionFacing = facing();
    }

    @Nullable
    public LinkSnapshot getSnapshot() {
        return snapshot;
    }

    public void setSnapshot(@Nullable LinkSnapshot snapshot) {
        this.snapshot = snapshot;
        changed();
    }

    private Direction facing() {
        return getBlockState().getValue(BackupDriveBlock.FACING);
    }

    /** The area to save, as seen from the direction the drive has now. */
    public BackupRegion getRegion() {
        return region.rotated(regionFacing, facing());
    }

    public void setRegion(BackupRegion region) {
        if (region.equals(getRegion())) return;
        this.region = region;
        regionFacing = facing();
        changed();
    }

    private void changed() {
        setChanged();
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    private void writeContents(CompoundTag tag) {
        tag.put(REGION_KEY, region.save());
        tag.putString(REGION_FACING_KEY, regionFacing.getSerializedName());
        if (snapshot != null) {
            tag.put(SNAPSHOT_KEY, snapshot.save());
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        writeContents(tag);
    }

    /** Used when Create prints a schematic. */
    @Override
    public void writeSafe(CompoundTag tag, HolderLookup.Provider registries) {
        writeContents(tag);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        snapshot = tag.contains(SNAPSHOT_KEY, Tag.TAG_COMPOUND)
                ? LinkSnapshot.load(tag.getCompound(SNAPSHOT_KEY))
                : null;
        region = BackupRegion.load(tag.getCompound(REGION_KEY));
        Direction savedFacing = Direction.byName(tag.getString(REGION_FACING_KEY));
        regionFacing = savedFacing == null || savedFacing.getAxis().isVertical() ? facing() : savedFacing;
    }

    /** Create saves schematics from the client's world, so the client needs the full snapshot. */
    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = super.getUpdateTag(registries);
        writeContents(tag);
        return tag;
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
