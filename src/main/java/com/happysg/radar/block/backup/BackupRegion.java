package com.happysg.radar.block.backup;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.AABB;

/**
 * The area a backup drive saves.
 *
 * @param offset the corner with the lowest coordinates, relative to the drive
 * @param size   number of blocks along each axis
 */
public record BackupRegion(BlockPos offset, Vec3i size) {
    public static final int MIN_SIZE = 1;
    public static final int MAX_SIZE = 128;
    public static final int MAX_OFFSET = 128;
    /** 16 blocks in every direction. */
    public static final BackupRegion DEFAULT = new BackupRegion(new BlockPos(-16, -16, -16), new Vec3i(33, 33, 33));

    /** Values come from players and schematics, so they are limited here. */
    public BackupRegion {
        offset = new BlockPos(clampOffset(offset.getX()), clampOffset(offset.getY()), clampOffset(offset.getZ()));
        size = new Vec3i(clampSize(size.getX()), clampSize(size.getY()), clampSize(size.getZ()));
    }

    private static int clampOffset(int value) {
        return Mth.clamp(value, -MAX_OFFSET, MAX_OFFSET);
    }

    private static int clampSize(int value) {
        return Mth.clamp(value, MIN_SIZE, MAX_SIZE);
    }

    public boolean contains(BlockPos relative) {
        return inside(relative.getX(), offset.getX(), size.getX())
                && inside(relative.getY(), offset.getY(), size.getY())
                && inside(relative.getZ(), offset.getZ(), size.getZ());
    }

    private static boolean inside(int value, int start, int length) {
        return value >= start && value < start + length;
    }

    /** The corner with the highest coordinates that still belongs to the region. */
    public BlockPos lastBlock() {
        return offset.offset(size.getX() - 1, size.getY() - 1, size.getZ() - 1);
    }

    /** The same size with the drive in the middle. */
    public BackupRegion centered() {
        return new BackupRegion(new BlockPos(-(size.getX() / 2), -(size.getY() / 2), -(size.getZ() / 2)), size);
    }

    /** Turns the region along with a drive that was pasted in another direction. */
    public BackupRegion rotated(Direction from, Direction to) {
        for (Rotation rotation : Rotation.values()) {
            if (rotation != Rotation.NONE && rotation.rotate(from) == to) {
                BlockPos a = offset.rotate(rotation);
                BlockPos b = lastBlock().rotate(rotation);
                boolean swapped = rotation != Rotation.CLOCKWISE_180;
                return new BackupRegion(BlockPos.min(a, b), swapped
                        ? new Vec3i(size.getZ(), size.getY(), size.getX()) : size);
            }
        }
        return this;
    }

    public AABB around(BlockPos drive) {
        return AABB.encapsulatingFullBlocks(drive.offset(offset), drive.offset(lastBlock()));
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putIntArray("Offset", new int[]{offset.getX(), offset.getY(), offset.getZ()});
        tag.putIntArray("Size", new int[]{size.getX(), size.getY(), size.getZ()});
        return tag;
    }

    public static BackupRegion load(CompoundTag tag) {
        int[] offset = tag.getIntArray("Offset");
        int[] size = tag.getIntArray("Size");
        if (offset.length != 3 || size.length != 3) return DEFAULT;
        return new BackupRegion(new BlockPos(offset[0], offset[1], offset[2]), new Vec3i(size[0], size[1], size[2]));
    }

    public void write(FriendlyByteBuf buffer) {
        for (Vec3i values : new Vec3i[]{offset, size}) {
            buffer.writeVarInt(values.getX()).writeVarInt(values.getY()).writeVarInt(values.getZ());
        }
    }

    public static BackupRegion read(FriendlyByteBuf buffer) {
        return new BackupRegion(new BlockPos(buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt()),
                new Vec3i(buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt()));
    }
}
