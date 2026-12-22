package com.happysg.radar.block.radar.bearing;

import com.happysg.radar.CreateRadar;
import com.happysg.radar.api.arad.ARADTargeting;
import com.happysg.radar.api.physics.RadarPhysics;
import com.happysg.radar.api.radar.RadarDetectionConfigurable;
import com.happysg.radar.api.radar.RadarDetectionSettings;
import com.happysg.radar.block.arad.aradnetworks.RadarContactRegistry;
import com.happysg.radar.block.behavior.networks.CopiedPositionCheck;
import com.happysg.radar.block.behavior.networks.NetworkData;
import com.happysg.radar.block.behavior.networks.config.DetectionConfig;
import com.happysg.radar.block.radar.behavior.IRadar;
import com.happysg.radar.block.radar.behavior.RadarScanningBlockBehavior;
import com.happysg.radar.block.arad.rwr.RadarType;
import com.happysg.radar.block.arad.rwr.RwrContactEvaluation;
import com.happysg.radar.block.arad.rwr.RwrTargetReference;
import com.happysg.radar.block.radar.track.RadarTrack;
import com.happysg.radar.compat.Mods;
import com.happysg.radar.compat.vs2.PhysicsHandler;
import com.happysg.radar.compat.vs2.SableUtils;
import com.happysg.radar.config.RadarConfig;
import com.simibubi.create.AllSoundEvents;
import com.simibubi.create.content.contraptions.AssemblyException;
import com.simibubi.create.content.contraptions.ControlledContraptionEntity;
import com.simibubi.create.content.contraptions.bearing.MechanicalBearingBlockEntity;
import com.simibubi.create.api.stress.BlockStressValues;
import com.simibubi.create.foundation.advancement.AllAdvancements;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import com.simibubi.create.foundation.utility.ServerSpeedProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class RadarBearingBlockEntity extends MechanicalBearingBlockEntity implements IRadar, RadarDetectionConfigurable {
    private BlockPos lastKnownPos;
    private final CopiedPositionCheck copiedPositionCheck = new CopiedPositionCheck();
    private int dishCount;
    private boolean creative;
    private Direction receiverFacing = Direction.NORTH;
    private RadarScanningBlockBehavior scanningBehavior;
    private Collection<RadarTrack> networkFilteredTracks = List.of();
    private long lastFilterTick = -1;
    private UUID emitterId = UUID.randomUUID();


    public RadarBearingBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
        lastKnownPos = pos.immutable();
    }

    @Override
    public void initialize() {
        super.initialize();

        if (level != null && !level.isClientSide) {
            assembleNextTick = true;
        }
    }

    @Override
    public void addBehaviours(List<BlockEntityBehaviour> behaviours) {
        super.addBehaviours(behaviours);
        movementMode.setValue(MovementMode.MOVE_NEVER_PLACE.ordinal());
        scanningBehavior = new RadarScanningBlockBehavior(this, RadarType.GROUND);
        behaviours.add(scanningBehavior);
    }

    @Override
    public void applyRadarDetectionSettings(RadarDetectionSettings settings) {
        if (scanningBehavior != null) {
            scanningBehavior.applyDetectionSettings(settings);
        }
    }

    @Override
    public float getDisplayLocalAngleDegrees() {
        Vec3 facing = new Vec3(receiverFacing.getStepX(), receiverFacing.getStepY(), receiverFacing.getStepZ());
        float receiverAngle = (float) Math.toDegrees(Math.atan2(facing.x, facing.z));
        return (receiverAngle + angle + 540.0f) % 360.0f;
    }

    @Override
    public BlockPos getWorldPos() {
        return getBlockPos();
    }
    @Override
    public void tick() {
        super.tick();

        if (level instanceof ServerLevel serverLevel) {
            ARADTargeting.heartbeatNativeRadar(serverLevel, this);
        }

        if (running) {
            scanningBehavior.setRange(getRange());
            scanningBehavior.setAngle(getLocalScanAngle());
        }

        // Server-only: recompute at scan cadence (lazyTickRate = 5)
        if (!level.isClientSide) {
            long gt = level.getGameTime();
            if (gt % 5 == 0 && gt != lastFilterTick) {
                lastFilterTick = gt;
                recomputeNetworkFilteredTracks();
            }
        }
        if (!level.isClientSide && level.getGameTime() % 40 == 0) {
            if (level instanceof ServerLevel serverLevel) {

                // nothing to do if we didnt move
                if (lastKnownPos.equals(worldPosition))
                    return;

                ResourceKey<Level> dim = serverLevel.dimension();
                NetworkData data = NetworkData.get(serverLevel);
                if (data.isEndpointLinked(dim, worldPosition)) {
                    lastKnownPos = worldPosition;
                    setChanged();
                    return;
                }

                if (!data.isEndpointLinked(dim, lastKnownPos))
                    return;

                CopiedPositionCheck.Result origin = copiedPositionCheck.check(serverLevel, lastKnownPos, RadarBearingBlockEntity.class);
                if (origin == CopiedPositionCheck.Result.WAITING)
                    return;
                if (origin == CopiedPositionCheck.Result.COPIED) {
                    lastKnownPos = worldPosition;
                    setChanged();
                    return;
                }

                boolean updated = data.updateRadarPosition(serverLevel, lastKnownPos, worldPosition);

                // only commit the new position if the network accepted it
                if (updated) {
                    lastKnownPos = worldPosition;
                    setChanged();
                }
            }
        }
    }


    private float getLocalScanAngle() {
        Vec3 receiverVector = new Vec3(receiverFacing.getStepX(), receiverFacing.getStepY(), receiverFacing.getStepZ());
        float receiverAngle = (float) Math.toDegrees(Math.atan2(receiverVector.x, receiverVector.z));
        return ((receiverAngle + angle + 360) + 180) % 360;
    }

    @Override
    public float getGlobalAngle() {
        return RadarPhysics.worldAzimuth(this, getLocalScanAngle());
    }

    public float getAngularSpeed() {
        boolean gearBearingSpeed = !RadarConfig.isServerConfigLoaded()
                || RadarConfig.server().gearRadarBearingSpeed.get();
        if (!gearBearingSpeed)
            return super.getAngularSpeed();

        float speed = convertToAngular(getSpeed());
        if (getSpeed() == 0)
            speed = 0;
        if (level.isClientSide) {
            speed *= ServerSpeedProvider.get();
            speed += clientAngleDiff / 3f;
        }

        return speed / (4f + getDishCount() / 10);
    }

    @Override
    public float getSweepAngularSpeedDegreesPerTick() {
        return getAngularSpeed();
    }

    @Override
    public float getInputRpm() {
        return getSpeed();
    }

    @Override
    public void assemble() {
        if (!(level.getBlockState(getBlockPos()).getBlock() instanceof RadarBearingBlock))
            return;

        RadarContraption contraption = createContraption();
        if (contraption == null)
            return;

        if (isWindmill())
            award(AllAdvancements.WINDMILL);
        if (contraption.getSailBlocks() >= 16 * 8)
            award(AllAdvancements.WINDMILL_MAXED);

        updateGeneratedRotation();
        updateContraptionData();
        notifyUpdate();
    }

    @Override
    public void disassemble() {
        super.disassemble();
        running = false;
        scanningBehavior.setRunning(false);
        updateContraptionData();
    }

    @Override
    public float calculateStressApplied() {
        float impact = (float) BlockStressValues.getImpact(getStressConfigKey()) + getDishCount();
        this.lastStressApplied = impact;
        return impact;
    }

    private RadarContraption createContraption() {
        RadarContraption contraption = new RadarContraption();
        try {
            if (!contraption.assemble(level, getBlockPos()))
                return null;
            lastException = null;
        } catch (AssemblyException e) {
            lastException = e;
            sendData();
            return null;
        }

        contraption.removeBlocksFromWorld(level, BlockPos.ZERO);
        movedContraption = ControlledContraptionEntity.create(level, this, contraption);
        BlockPos anchor = getBlockPosition().above();
        movedContraption.setCustomName(Component.literal("Radar Array"));
        movedContraption.setPos(anchor.getX(), anchor.getY(), anchor.getZ());
        movedContraption.setRotationAxis(Direction.Axis.Y);
        level.addFreshEntity(movedContraption);

        AllSoundEvents.CONTRAPTION_ASSEMBLE.playOnServer(level, getBlockPos());


        running = true;
        angle = 0;
        return contraption;
    }

    private void updateContraptionData() {
        dishCount = getContraption().map(RadarContraption::getDishCount).orElse(0);
        receiverFacing = getContraption().map(RadarContraption::getReceiverFacing).orElse(Direction.NORTH);
        creative = getContraption().map(RadarContraption::isCreative).orElse(false);
        scanningBehavior.setRange(getRange());
        scanningBehavior.setScanPos(PhysicsHandler.getWorldVec(this));
        scanningBehavior.setRunning(running);
        scanningBehavior.setAngle(getLocalScanAngle());
        notifyUpdate();
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        super.addToGoggleTooltip(tooltip, isPlayerSneaking);
        tooltip.add(Component.translatable(CreateRadar.MODID + ".radar.dish_count", dishCount));
        tooltip.add(Component.translatable(CreateRadar.MODID + ".radar.range", getRange()));
        return true;
    }

    @Override
    protected void read(CompoundTag compound, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(compound, registries, clientPacket);
        lastKnownPos = compound.contains("LastKnownPos") ? BlockPos.of(compound.getLong("LastKnownPos")) : worldPosition;
        if (compound.hasUUID("EmitterId")) {
            emitterId = compound.getUUID("EmitterId");
        }
        dishCount = compound.getInt("dishCount");
        creative = compound.getBoolean("creative");
        if (compound.contains("receiverFacing"))
            receiverFacing = Direction.from3DDataValue(compound.getInt("receiverFacing"));
    }

    @Override
    public void write(CompoundTag compound,HolderLookup.Provider registries, boolean clientPacket) {
        super.write(compound,registries, clientPacket);
        compound.putLong("LastKnownPos", lastKnownPos.asLong());
        compound.putUUID("EmitterId", emitterId);
        compound.putInt("dishCount", dishCount);
        compound.putBoolean("creative", creative);
        if (receiverFacing != null)
            compound.putInt("receiverFacing", receiverFacing.get3DDataValue());
    }

    public int getDishCount() {
        return dishCount;
    }

    public Optional<RadarContraption> getContraption() {
        return Optional.ofNullable(movedContraption)
                .map(ControlledContraptionEntity::getContraption)
                .filter(c -> c instanceof RadarContraption)
                .map(c -> (RadarContraption) c);
    }

    public float getAngle() {
        return angle;
    }

    public Direction getReceiverFacing() {
        return receiverFacing;
    }

    public float getRange() {
        if (creative)
            return RadarConfig.server().maxRadarRange.get();
        return Math.min(RadarConfig.server().radarBaseRange.get() + dishCount * RadarConfig.server().dishRangeIncrease.get(),
                RadarConfig.server().maxRadarRange.get());
    }

    public Collection<RadarTrack> getTracks() {
        return scanningBehavior.getRadarTracks();
    }

    @Override
    public boolean isRunning() {
        return running && movedContraption != null;
    }

    @Nullable
    private NetworkData.Group getNetworkGroup() {
        if (level == null || level.isClientSide) return null;
        if (!(level instanceof ServerLevel sl)) return null;

        NetworkData data = NetworkData.get(sl);
        BlockPos filtererPos = data.getFiltererForEndpoint(sl.dimension(), worldPosition);
        if (filtererPos == null) return null;

        return data.getGroup(sl.dimension(), filtererPos);
    }

    private DetectionConfig getDetectionFilterFromNetworkOrDefault() {
        NetworkData.Group g = getNetworkGroup();
        if (g == null) return DetectionConfig.DEFAULT;
        return DetectionConfig.fromTag(g.detectionTag);
    }

    private void recomputeNetworkFilteredTracks() {
        if (level == null || level.isClientSide) return;

        // Not networked? Expose raw tracks.
        if (getNetworkGroup() == null) {
            networkFilteredTracks = scanningBehavior.getRadarTracks();
            return;
        }

        DetectionConfig det = getDetectionFilterFromNetworkOrDefault();

        // TODO: add IdentificationConfig filter when implemented
        networkFilteredTracks = scanningBehavior.getRadarTracks().stream()
                .filter(det::test)
                .toList();
    }
    @Override
    public String getRadarType(){
        return "spinning";
    }

    @Override
    public UUID getEmitterId() {
        return emitterId;
    }

    @Override
    public RadarType getRadarTypeEnum() {
        return RadarType.GROUND;
    }

    @Override
    public RwrContactEvaluation evaluateRwrContact(ServerLevel level, RwrTargetReference receiver, RwrTargetReference target) {
        boolean emitting = isRunning();
        if (!emitting || scanningBehavior == null) {
            return RwrContactEvaluation.notEmitting();
        }

        boolean detectable = scanningBehavior.canDetectRwrReceiver(receiver, level);
        boolean lockCapable = scanningBehavior.canLockRwrTarget(target, level, detectable && receiver.equals(target));
        // Exact locks are explicit RWR runtime state; monitor/network selection is intentionally ignored here.
        boolean locked = RadarContactRegistry.isExactLockedOn(level, getEmitterId(), target);
        float signalStrength = detectable ? scanningBehavior.signalStrengthForVisibleRwrReceiver(receiver, level) : 0.0F;
        return new RwrContactEvaluation(emitting, detectable, lockCapable, locked, signalStrength);
    }

    @Override
    public boolean renderRelativeToMonitor(){
        if(!Mods.SABLE.isLoaded()) return false;
        return (SableUtils.isBlockInShipyard(level,getBlockPos()));
    }
    @Override
    public Direction getradarDirection() {
        return this.receiverFacing;
    }

}
