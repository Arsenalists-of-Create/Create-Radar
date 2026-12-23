package com.happysg.radar.block.backup;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Radar Links stored by a backup drive. All positions are relative to the drive and
 * belong to the direction the drive was facing when they were saved.
 */
public record LinkSnapshot(Direction facing, List<Link> links, List<Monitor> monitors, List<BlockPos> controllers) {
    /** The furthest a region can reach. Anything beyond that in saved data is damaged. */
    private static final int MAX_DISTANCE = BackupRegion.MAX_OFFSET + BackupRegion.MAX_SIZE;
    private static final int MAX_MONITOR_SIZE = 16;

    private static final int VERSION = 1;
    /** Upper bound for data read from schematics, which players can edit. */
    private static final int MAX_ENTRIES = 4096;

    public enum Kind { RADAR, MONITOR }

    public record Link(Kind kind, BlockPos link, Direction linkFacing, BlockPos endpoint, BlockPos controller) {}

    /** A monitor multiblock, stored by its controller block. */
    public record Monitor(BlockPos pos, int size) {}

    /** How a pasted build is oriented compared to the saved one. Mirrors first, then rotates, like vanilla. */
    public record Orientation(Mirror mirror, Rotation rotation) {
        public BlockPos apply(BlockPos pos) {
            BlockPos mirrored = switch (mirror) {
                case LEFT_RIGHT -> new BlockPos(pos.getX(), pos.getY(), -pos.getZ());
                case FRONT_BACK -> new BlockPos(-pos.getX(), pos.getY(), pos.getZ());
                case NONE -> pos;
            };
            return mirrored.rotate(rotation);
        }

        public Direction apply(Direction direction) {
            return rotation.rotate(mirror.mirror(direction));
        }

        public boolean mirrored() {
            return mirror != Mirror.NONE;
        }
    }

    public LinkSnapshot {
        links = List.copyOf(links);
        monitors = List.copyOf(monitors);
        controllers = List.copyOf(controllers);
    }

    private static boolean inRange(BlockPos relative) {
        return Math.abs(relative.getX()) <= MAX_DISTANCE
                && Math.abs(relative.getY()) <= MAX_DISTANCE
                && Math.abs(relative.getZ()) <= MAX_DISTANCE;
    }

    public boolean isEmpty() {
        return links.isEmpty() && monitors.isEmpty() && controllers.isEmpty();
    }

    /**
     * The two orientations that turn the saved drive direction into the current one:
     * a plain rotation, and a mirrored variant.
     */
    public List<Orientation> orientationsFor(Direction currentFacing) {
        return List.of(orientation(Mirror.NONE, currentFacing), orientation(Mirror.LEFT_RIGHT, currentFacing));
    }

    private Orientation orientation(Mirror mirror, Direction currentFacing) {
        Direction mirrored = mirror.mirror(facing);
        for (Rotation rotation : Rotation.values()) {
            if (rotation.rotate(mirrored) == currentFacing) {
                return new Orientation(mirror, rotation);
            }
        }
        return new Orientation(mirror, Rotation.NONE);
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("Version", VERSION);
        tag.putString("Facing", facing.getSerializedName());

        ListTag linkTags = new ListTag();
        for (Link link : links) {
            CompoundTag entry = new CompoundTag();
            entry.putString("Kind", link.kind().name());
            entry.put("Link", NbtUtils.writeBlockPos(link.link()));
            entry.putString("LinkFacing", link.linkFacing().getSerializedName());
            entry.put("Endpoint", NbtUtils.writeBlockPos(link.endpoint()));
            entry.put("Controller", NbtUtils.writeBlockPos(link.controller()));
            linkTags.add(entry);
        }
        tag.put("Links", linkTags);

        ListTag monitorTags = new ListTag();
        for (Monitor monitor : monitors) {
            CompoundTag entry = new CompoundTag();
            entry.put("Pos", NbtUtils.writeBlockPos(monitor.pos()));
            entry.putInt("Size", monitor.size());
            monitorTags.add(entry);
        }
        tag.put("Monitors", monitorTags);

        ListTag controllerTags = new ListTag();
        for (BlockPos controller : controllers) {
            CompoundTag entry = new CompoundTag();
            entry.put("Pos", NbtUtils.writeBlockPos(controller));
            controllerTags.add(entry);
        }
        tag.put("Controllers", controllerTags);
        return tag;
    }

    /** Returns null for unknown versions. Damaged or out-of-range entries are dropped. */
    @Nullable
    public static LinkSnapshot load(CompoundTag tag) {
        Direction facing = Direction.byName(tag.getString("Facing"));
        if (tag.getInt("Version") != VERSION || facing == null || facing.getAxis().isVertical()) {
            return null;
        }

        List<Link> links = new ArrayList<>();
        for (CompoundTag entry : entries(tag, "Links")) {
            Kind kind = readKind(entry.getString("Kind"));
            BlockPos link = readPos(entry, "Link");
            Direction linkFacing = Direction.byName(entry.getString("LinkFacing"));
            BlockPos endpoint = readPos(entry, "Endpoint");
            BlockPos controller = readPos(entry, "Controller");
            if (kind != null && link != null && linkFacing != null && endpoint != null && controller != null) {
                links.add(new Link(kind, link, linkFacing, endpoint, controller));
            }
        }

        List<Monitor> monitors = new ArrayList<>();
        for (CompoundTag entry : entries(tag, "Monitors")) {
            BlockPos pos = readPos(entry, "Pos");
            int size = entry.getInt("Size");
            if (pos != null && size >= 1 && size <= MAX_MONITOR_SIZE) {
                monitors.add(new Monitor(pos, size));
            }
        }

        List<BlockPos> controllers = new ArrayList<>();
        for (CompoundTag entry : entries(tag, "Controllers")) {
            BlockPos pos = readPos(entry, "Pos");
            if (pos != null) {
                controllers.add(pos);
            }
        }
        return new LinkSnapshot(facing, links, monitors, controllers);
    }

    private static List<CompoundTag> entries(CompoundTag tag, String key) {
        ListTag list = tag.getList(key, Tag.TAG_COMPOUND);
        List<CompoundTag> entries = new ArrayList<>();
        for (int i = 0; i < Math.min(list.size(), MAX_ENTRIES); i++) {
            entries.add(list.getCompound(i));
        }
        return entries;
    }

    @Nullable
    private static BlockPos readPos(CompoundTag tag, String key) {
        return NbtUtils.readBlockPos(tag, key).filter(LinkSnapshot::inRange).orElse(null);
    }

    @Nullable
    private static Kind readKind(String name) {
        for (Kind kind : Kind.values()) {
            if (kind.name().equals(name)) {
                return kind;
            }
        }
        return null;
    }
}
