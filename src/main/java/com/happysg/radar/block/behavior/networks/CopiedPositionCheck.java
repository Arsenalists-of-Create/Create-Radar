package com.happysg.radar.block.behavior.networks;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Tells a block that was moved from one that was copied. Both remember a position other than their own,
 * but only a moved block may take over the network saved for that position.
 *
 * <p>If the old position is not loaded, its chunk is loaded in the background to look at it. It is loaded
 * without ticking and released again by itself.
 */
public final class CopiedPositionCheck {
    public enum Result {
        /** The old position no longer holds such a block. */
        MOVED,
        /** The original is still there, or its position could not be loaded in time. */
        COPIED,
        /** Not known yet, ask again later. */
        WAITING
    }

    private static final int TIMEOUT_TICKS = 600;
    private static final TicketType<Unit> TICKET =
            TicketType.create("create_radar_copied_position", (a, b) -> 0, 100);

    private long waitingSince = -1;

    /** Call from a tick, not while a chunk is loading. */
    public Result check(ServerLevel level, BlockPos oldPos, Class<? extends BlockEntity> type) {
        ChunkPos chunk = new ChunkPos(oldPos);
        if (level.getChunkSource().getChunkNow(chunk.x, chunk.z) != null) {
            waitingSince = -1;
            return type.isInstance(level.getBlockEntity(oldPos)) ? Result.COPIED : Result.MOVED;
        }

        long now = level.getGameTime();
        if (waitingSince < 0) {
            waitingSince = now;
        } else if (now - waitingSince > TIMEOUT_TICKS) {
            // For example a Sable sub-level that no longer exists. Keeping the network is the safe choice.
            waitingSince = -1;
            return Result.COPIED;
        }
        level.getChunkSource().addRegionTicket(TICKET, chunk, 0, Unit.INSTANCE);
        return Result.WAITING;
    }
}
