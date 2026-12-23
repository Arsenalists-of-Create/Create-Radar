package com.happysg.radar.block.arad.jammer;

import com.happysg.radar.api.arad.ARADTargetDesignationEvent;
import com.happysg.radar.api.arad.ARADTargeting;
import com.happysg.radar.api.arad.RollingRpmTracker;
import com.happysg.radar.api.radar.rwr.RadarRwrEmitter;
import com.happysg.radar.api.radar.rwr.RadarRwrTypes;
import com.happysg.radar.block.arad.aradnetworks.ARADData;
import com.happysg.radar.block.behavior.networks.CopiedPositionCheck;
import com.happysg.radar.block.arad.rwr.ExternalRwrEmitterRegistry;
import com.happysg.radar.config.RadarConfig;
import com.happysg.radar.compat.vs2.PhysicsHandler;
import com.happysg.radar.registry.ModParticles;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Objects;
import java.util.UUID;

public class JammerBlockEntity extends KineticBlockEntity {
    private static final float DEFAULT_YAW = 270.0f;
    private static final float DEFAULT_PITCH = 0.0f;
    private static final float ANGLE_EPSILON = 1.0e-4f;
    private static final double DIRECTION_EPSILON_SQR = 1.0e-12D;
    static final float TURRET_PIVOT_OFFSET = 1.0f;
    static final float TURRET_MODEL_PIVOT_Y = 9.0f / 16.0f;

    public int range = 128;
    public boolean enabled = true;

    private static final float CHARGING_RPM_EPSILON = 1.0e-4f;

    private int chargeTicks;
    private long dischargeEndGameTick;

    public record SelectedEmitterInfo(
            String sourceId,
            @Nullable UUID emitterId,
            BlockPos radarPos,
            Vec3 position,
            ResourceLocation radarTypeId,
            float rollingRpm,
            float rollingRate
    ) {
        public SelectedEmitterInfo {
            Objects.requireNonNull(sourceId, "sourceId");
            radarPos = Objects.requireNonNull(radarPos, "radarPos").immutable();
            Objects.requireNonNull(position, "position");
            Objects.requireNonNull(radarTypeId, "radarTypeId");
        }
    }

    record AimAngles(float yaw, float pitch) {
    }

    private float yaw;
    private float previousYaw;
    private float targetYaw;
    private float pitch;
    private float previousPitch;
    private float targetPitch;
    private float restYaw;
    private float restPitch;
    private BlockPos lastKnownPos;
    private final CopiedPositionCheck copiedPositionCheck = new CopiedPositionCheck();
    private boolean aradLinked;
    private @Nullable String selectedEmitterSource;
    private @Nullable BlockPos selectingMonitorPos;
    private @Nullable ARADTargetDesignationEvent.Target selectedTarget;
    private @Nullable Vec3 selectedEmitterPosition;
    private ResourceLocation selectedRadarTypeId = RadarRwrTypes.GROUND;;
    private float selectedRollingRpm;
    private float selectedRollingRate;
    private DirectionalJammingService.Profile jammingProfile =
            DirectionalJammingService.Profile.INACTIVE;

    public JammerBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
        Direction mountFacing = state.hasProperty(JammerBlock.FACING)
                ? state.getValue(JammerBlock.FACING) : Direction.UP;
        yaw = defaultYaw(mountFacing, null);
        previousYaw = yaw;
        targetYaw = yaw;
        restYaw = yaw;
        pitch = DEFAULT_PITCH;
        previousPitch = pitch;
        targetPitch = pitch;
        restPitch = pitch;
        lastKnownPos = pos.immutable();
    }

    @Override
    public void tick() {
        super.tick();
        previousYaw = yaw;
        previousPitch = pitch;

        if (level instanceof ServerLevel serverLevel) {
            tickAradLink(serverLevel);
            tickDischargeCycle(serverLevel);
        }

        float maximumStep = degreesPerTick(getSpeed());
        if (maximumStep > 0.0f) {
            float nextYaw = moveTowardWrapped(yaw, targetYaw, maximumStep);
            float nextPitch = moveToward(pitch, targetPitch, maximumStep);
            if (Math.abs(Mth.wrapDegrees(nextYaw - yaw)) > ANGLE_EPSILON
                    || Math.abs(nextPitch - pitch) > ANGLE_EPSILON) {
                yaw = nextYaw;
                pitch = nextPitch;
                if (level != null && !level.isClientSide) {
                    setChanged();
                }
            }
        }

        if (level instanceof ServerLevel serverLevel) {
            updateJammingContribution(serverLevel);
        }
    }

    private void tickAradLink(ServerLevel serverLevel) {
        long gameTime = serverLevel.getGameTime();
        if (gameTime % RollingRpmTracker.SAMPLE_INTERVAL_TICKS == 0) {
            refreshAradLinkState();
        }
        refreshSelectedEmitterInfo(serverLevel);
        if (gameTime % 40 != 0 || lastKnownPos.equals(worldPosition)) {
            return;
        }

        ARADData aradData = ARADData.get(serverLevel);
        if (!aradData.isJammerLinked(serverLevel.dimension(), worldPosition)) {
            if (!aradData.isJammerLinked(serverLevel.dimension(), lastKnownPos)) {
                return;
            }

            CopiedPositionCheck.Result origin = copiedPositionCheck.check(serverLevel, lastKnownPos, JammerBlockEntity.class);
            if (origin == CopiedPositionCheck.Result.WAITING) {
                return;
            }
            if (origin == CopiedPositionCheck.Result.MOVED
                    && !aradData.updateJammerPosition(serverLevel.dimension(), lastKnownPos, worldPosition)) {
                return;
            }
        }

        lastKnownPos = worldPosition.immutable();
        setChanged();
    }

    private void tickDischargeCycle(ServerLevel serverLevel) {
        long now = serverLevel.getGameTime();
        boolean hasRotation = Math.abs(getSpeed()) > CHARGING_RPM_EPSILON && !isOverStressed();
        boolean redstonePowered = serverLevel.hasNeighborSignal(worldPosition);

        if (dischargeEndGameTick > 0L) {
            if (now >= dischargeEndGameTick || !redstonePowered || !hasRotation || !enabled) {
                dischargeEndGameTick = 0L;
                chargeTicks = 0;

                setChanged();
                notifyUpdate();
            }

            return;
        }

        if (!enabled || !hasRotation) {
            return;
        }

        int requiredChargeTicks = RadarConfig.server().directionalJammerRechargeSeconds.get() * 20;

        if (chargeTicks < requiredChargeTicks) {
            chargeTicks++;

            if (chargeTicks % 20 == 0) {
                setChanged();
            }

            if (chargeTicks == requiredChargeTicks) {
                setChanged();
                notifyUpdate();
            }
        }

        boolean hasSelectedTarget = selectedEmitterSource != null && selectedEmitterPosition != null;

        if (chargeTicks >= requiredChargeTicks && redstonePowered && hasSelectedTarget) {
            dischargeEndGameTick = now + RadarConfig.server().directionalJammerDischargeSeconds.get() * 20L;
            chargeTicks = 0;

            setChanged();
            notifyUpdate();
        }
    }

    public boolean isDischarging() {
        if (!(level instanceof ServerLevel serverLevel)) {
            return false;
        }

        return enabled
                && dischargeEndGameTick > serverLevel.getGameTime()
                && serverLevel.hasNeighborSignal(worldPosition)
                && Math.abs(getSpeed()) > CHARGING_RPM_EPSILON
                && !isOverStressed();
    }

    public void refreshAradLinkState() {
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }
        boolean linked = ARADData.get(serverLevel)
                .isJammerLinked(serverLevel.dimension(), worldPosition);
        if (aradLinked == linked) {
            return;
        }
        aradLinked = linked;
        if (!linked) {
            clearAradSelectionInternal();
        }
        setChanged();
        notifyUpdate();
    }

    void receiveAradSelection(BlockPos monitorPos, @Nullable String sourceId, @Nullable ARADTargetDesignationEvent.Target target, ResourceLocation radarTypeId) {
        if (sourceId == null || sourceId.isBlank() || target == null) {
            return;
        }

        aradLinked = true;
        selectingMonitorPos = monitorPos.immutable();
        selectedEmitterSource = sourceId;
        selectedTarget = target;
        selectedEmitterPosition = target.noisyWorldPosition();
        selectedRadarTypeId = radarTypeId == null ? RadarRwrTypes.GROUND : radarTypeId;
        selectedRollingRpm = 0.0f;
        selectedRollingRate = 0.0f;

        if (level instanceof ServerLevel serverLevel) {
            refreshSelectedEmitterInfo(serverLevel);
        }

        setChanged();
        notifyUpdate();
    }

    void clearAradSelection(BlockPos monitorPos) {
        if (selectingMonitorPos != null && !selectingMonitorPos.equals(monitorPos)) {
            return;
        }
        if (selectedEmitterSource == null) {
            return;
        }
        clearAradSelectionInternal();
        setChanged();
        notifyUpdate();
    }

    private void clearAradSelectionInternal() {
        clearAradSelectionData();
        targetYaw = restYaw;
        targetPitch = restPitch;
        if (level instanceof ServerLevel serverLevel) {
            DirectionalJammingService.remove(serverLevel, worldPosition);
            jammingProfile = DirectionalJammingService.Profile.INACTIVE;
        }
    }

    private void clearAradSelectionData() {
        selectingMonitorPos = null;
        selectedEmitterSource = null;
        selectedTarget = null;
        selectedEmitterPosition = null;
        selectedRadarTypeId = RadarRwrTypes.GROUND;
        selectedRollingRpm = 0.0f;
        selectedRollingRate = 0.0f;
    }

    private void refreshSelectedEmitterInfo(ServerLevel serverLevel) {
        if (selectedEmitterSource == null || selectedTarget == null) {
            return;
        }

        var emitter = ARADTargeting.resolveRwrEmitter(serverLevel, selectedEmitterSource).orElse(null);

        Vec3 position;
        ResourceLocation radarTypeId;
        RollingRpmTracker.Snapshot telemetry;

        if (emitter != null) {
            telemetry = ARADTargeting.resolveRpmTelemetry(serverLevel, selectedEmitterSource);
            position = ARADTargeting.resolveTargetPosition(serverLevel, selectedTarget).orElse(selectedTarget.noisyWorldPosition());
            radarTypeId = emitter.getRwrEmitterTypeId();
        } else {
            ExternalRwrEmitterRegistry.EmitterState external = ExternalRwrEmitterRegistry.resolveSelectable(serverLevel, selectedEmitterSource).orElse(null);

            if (external == null || external.selectionMetadata() == null) {
                return;
            }

            position = external.position();
            radarTypeId = external.radarTypeId();

            telemetry = new RollingRpmTracker.Snapshot(external.selectionMetadata().rollingRpm(), external.selectionMetadata().rollingRate());
        }

        AimAngles aim = aimAnglesForWorldPosition(position);

        boolean changed = selectedEmitterPosition == null
                || selectedEmitterPosition.distanceToSqr(position) > 1.0e-8
                || !Objects.equals(selectedRadarTypeId, radarTypeId)
                || Math.abs(selectedRollingRpm - telemetry.rollingRpm()) > ANGLE_EPSILON
                || Math.abs(selectedRollingRate - telemetry.rollingRate()) > ANGLE_EPSILON
                || (aim != null && (Math.abs(Mth.wrapDegrees(aim.yaw() - targetYaw)) > ANGLE_EPSILON
                || Math.abs(aim.pitch() - targetPitch) > ANGLE_EPSILON));

        selectedEmitterPosition = position;
        selectedRadarTypeId = radarTypeId;
        selectedRollingRpm = telemetry.rollingRpm();
        selectedRollingRate = telemetry.rollingRate();

        if (aim != null) {
            targetYaw = aim.yaw();
            targetPitch = aim.pitch();
        }

        if (changed) {
            setChanged();
            notifyUpdate();
        }
    }

    public boolean isAradLinked() {
        return aradLinked;
    }

    public @Nullable String getSelectedEmitterSource() {
        return selectedEmitterSource;
    }

    public @Nullable Vec3 getSelectedEmitterPosition() {
        return selectedEmitterPosition;
    }

    public float getSelectedRollingRpm() {
        return selectedRollingRpm;
    }

    /** Absolute change in rolling RPM, in RPM per second. */
    public float getSelectedRollingRate() {
        return selectedRollingRate;
    }

    public DirectionalJammingService.Profile getJammingProfile() {
        return jammingProfile;
    }

    public @Nullable SelectedEmitterInfo getSelectedEmitterInfo() {
        if (selectedEmitterSource == null || selectedTarget == null
                || selectedEmitterPosition == null) {
            return null;
        }
        return new SelectedEmitterInfo(
                selectedEmitterSource,
                selectedTarget.emitterId(),
                selectedTarget.radarPos(),
                selectedEmitterPosition,
                selectedRadarTypeId,
                selectedRollingRpm,
                selectedRollingRate
        );
    }

    void initializePlacedAim(Direction mountFacing,
                             Direction placerHorizontalFacing) {
        float placedYaw = defaultYaw(mountFacing, placerHorizontalFacing);
        restYaw = placedYaw;
        restPitch = DEFAULT_PITCH;
        yaw = placedYaw;
        previousYaw = placedYaw;
        targetYaw = placedYaw;
        pitch = DEFAULT_PITCH;
        previousPitch = DEFAULT_PITCH;
        targetPitch = DEFAULT_PITCH;
        setChanged();
        notifyUpdate();
    }

    /** Sets the absolute yaw target in the jammer's local frame. */
    public void setYaw(float yawDegrees) {
        float wrapped = wrap360(yawDegrees);
        if (Math.abs(Mth.wrapDegrees(wrapped - targetYaw)) <= ANGLE_EPSILON) {
            return;
        }
        targetYaw = wrapped;
        setChanged();
        notifyUpdate();
    }

    /** Sets the local-frame pitch target; positive values aim upward. */
    public void setPitch(float pitchDegrees) {
        float clamped = clampPitch(pitchDegrees);
        if (Math.abs(clamped - targetPitch) <= ANGLE_EPSILON) {
            return;
        }
        targetPitch = clamped;
        setChanged();
        notifyUpdate();
    }

    public float getYaw() {
        return yaw;
    }

    public float getPitch() {
        return pitch;
    }

    public float getTargetYaw() {
        return targetYaw;
    }

    public float getTargetPitch() {
        return targetPitch;
    }

    public float getInterpolatedYaw(float partialTick) {
        return wrap360(previousYaw
                + Mth.wrapDegrees(yaw - previousYaw) * partialTick);
    }

    public float getInterpolatedPitch(float partialTick) {
        return Mth.lerp(partialTick, previousPitch, pitch);
    }

    public Direction getMountFacing() {
        BlockState state = getBlockState();
        return state.hasProperty(JammerBlock.FACING)
                ? state.getValue(JammerBlock.FACING) : Direction.UP;
    }

    public Direction getInputShaftDirection() {
        return getMountFacing().getOpposite();
    }

    Vec3 getTurretPivotLocal() {
        Direction mountFacing = getMountFacing();
        return worldPosition.getCenter().add(
                mountFacing.getStepX() * TURRET_PIVOT_OFFSET,
                mountFacing.getStepY() * TURRET_PIVOT_OFFSET,
                mountFacing.getStepZ() * TURRET_PIVOT_OFFSET
        );
    }

    private @Nullable AimAngles aimAnglesForWorldPosition(Vec3 worldTarget) {
        if (!finite(worldTarget)) {
            return null;
        }
        Vec3 localTarget = PhysicsHandler.getShipVec(worldTarget, this);
        return aimAngles(localTarget.subtract(getTurretPivotLocal()), targetYaw);
    }

    private void updateJammingContribution(ServerLevel serverLevel) {
        RadarRwrEmitter emitter = selectedEmitterSource == null ? null : ARADTargeting.resolveRwrEmitter(serverLevel, selectedEmitterSource).orElse(null);
        ExternalRwrEmitterRegistry.EmitterState externalEmitter = selectedEmitterSource == null || emitter != null ? null : ExternalRwrEmitterRegistry.resolveSelectable(serverLevel, selectedEmitterSource).orElse(null);

        if (!isDischarging() || selectedEmitterSource == null || selectedEmitterPosition == null || (emitter == null && externalEmitter == null)) {
            DirectionalJammingService.remove(serverLevel, worldPosition);
            jammingProfile = DirectionalJammingService.Profile.INACTIVE;
            return;
        }

        Vec3 targetWorldPosition;

        if (emitter != null) {
            targetWorldPosition = PhysicsHandler.getWorldVec(serverLevel, emitter.getRwrEmitterPosition().getCenter());
        } else {
            targetWorldPosition = externalEmitter.position();
        }

        Vec3 localTarget = PhysicsHandler.getShipVec(targetWorldPosition, this);
        Vec3 localDirection = localTarget.subtract(getTurretPivotLocal());

        if (!finite(localDirection) || localDirection.lengthSqr() <= DIRECTION_EPSILON_SQR) {
            DirectionalJammingService.remove(serverLevel, worldPosition);
            jammingProfile = DirectionalJammingService.Profile.INACTIVE;
            return;
        }

        org.joml.Vector3f forward = JammerOrientation.forward(yaw, pitch);

        Vec3 normalized = localDirection.normalize();
        double dot = Mth.clamp(normalized.x * forward.x() + normalized.y * forward.y() + normalized.z * forward.z(), -1.0D, 1.0D);
        float alignmentDegrees = (float) Math.toDegrees(Math.acos(dot));
        Direction mountFacing = getMountFacing();

        Vec3 localOffset = new Vec3(mountFacing.getStepX() * TURRET_PIVOT_OFFSET, mountFacing.getStepY() * TURRET_PIVOT_OFFSET, mountFacing.getStepZ() * TURRET_PIVOT_OFFSET);
        Vec3 jammerWorldPosition = PhysicsHandler.getWorldVec(this).add(PhysicsHandler.getWorldVecDirectionTransform(localOffset, this));

        jammingProfile = DirectionalJammingService.heartbeat(
                serverLevel,
                worldPosition,
                selectedEmitterSource,
                jammerWorldPosition,
                targetWorldPosition,
                Math.abs(getSpeed()),
                alignmentDegrees
        );

        if (jammingProfile.active()) {
            emitTransmissionWaves(serverLevel, jammerWorldPosition);
        }
    }

    private void emitTransmissionWaves(ServerLevel serverLevel, Vec3 emissionOrigin) {
        long time = serverLevel.getGameTime();
        if ((time + worldPosition.asLong()) % 6L != 0L) {
            return;
        }

        Quaternionf rotation = JammerOrientation.rotation(getMountFacing(), yaw, pitch);
        Vector3f muzzleOffset = new Vector3f(-5.0f / 16.0f, 4.0f / 16.0f, -24.0f / 16.0f);

        rotation.transform(muzzleOffset);
        Vec3 muzzleWorldOffset = PhysicsHandler.getWorldVecDirectionTransform(new Vec3(muzzleOffset.x(), muzzleOffset.y(), muzzleOffset.z()), this);

        Vec3 tip = emissionOrigin.add(muzzleWorldOffset);
        Vector3f localForward = new Vector3f(0, 0, -1);
        rotation.transform(localForward);

        Vec3 worldForward = PhysicsHandler.getWorldVecDirectionTransform(new Vec3(localForward.x(), localForward.y(), localForward.z()), this);
        if (!finite(worldForward) || worldForward.lengthSqr() <= DIRECTION_EPSILON_SQR) {
            return;
        }

        worldForward = worldForward.normalize();
        Vec3 velocity = worldForward.scale(0.4D);
        serverLevel.sendParticles(
                ModParticles.JAMMER_WAVE.get(), tip.x, tip.y, tip.z,
                0,
                velocity.x, velocity.y, velocity.z,
                1.0D
        );
    }

    public boolean affects(BlockPos radarPos) {
        if (!isDischarging()) return false;
        return radarPos.closerThan(worldPosition, range);
    }

    @Override
    protected void read(CompoundTag compound, HolderLookup.Provider registries,
                        boolean clientPacket) {
        super.read(compound, registries, clientPacket);
        chargeTicks = Mth.clamp(compound.getInt("JammerChargeTicks"), 0, 12000);
        dischargeEndGameTick = Math.max(0L, compound.getLong("JammerDischargeEndGameTick"));

        if (compound.contains("Yaw", Tag.TAG_FLOAT)) {
            yaw = wrap360(compound.getFloat("Yaw"));
        }

        targetYaw = compound.contains("TargetYaw", Tag.TAG_FLOAT) ? wrap360(compound.getFloat("TargetYaw")) : yaw;
        if (compound.contains("Pitch", Tag.TAG_FLOAT)) {
            pitch = clampPitch(compound.getFloat("Pitch"));
        }

        targetPitch = compound.contains("TargetPitch", Tag.TAG_FLOAT) ? clampPitch(compound.getFloat("TargetPitch")) : pitch;
        restYaw = compound.contains("RestYaw", Tag.TAG_FLOAT) ? wrap360(compound.getFloat("RestYaw")) : targetYaw;
        restPitch = compound.contains("RestPitch", Tag.TAG_FLOAT) ? clampPitch(compound.getFloat("RestPitch")) : targetPitch;
        previousYaw = yaw;
        previousPitch = pitch;
        lastKnownPos = compound.contains("LastKnownPos", Tag.TAG_LONG) ? BlockPos.of(compound.getLong("LastKnownPos")) : worldPosition.immutable();
        aradLinked = compound.getBoolean("AradLinked");
        readSelectedEmitter(compound);
    }

    @Override
    protected void write(CompoundTag compound, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(compound, registries, clientPacket);
        compound.putInt("JammerChargeTicks", chargeTicks);
        compound.putLong("JammerDischargeEndGameTick", dischargeEndGameTick);
        compound.putFloat("Yaw", wrap360(yaw));
        compound.putFloat("TargetYaw", wrap360(targetYaw));
        compound.putFloat("Pitch", clampPitch(pitch));
        compound.putFloat("TargetPitch", clampPitch(targetPitch));
        compound.putFloat("RestYaw", wrap360(restYaw));
        compound.putFloat("RestPitch", clampPitch(restPitch));
        compound.putLong("LastKnownPos", lastKnownPos.asLong());
        compound.putBoolean("AradLinked", aradLinked);
        writeSelectedEmitter(compound);
    }

    private void writeSelectedEmitter(CompoundTag compound) {
        if (selectedEmitterSource == null || selectedTarget == null) {
            return;
        }
        compound.putString("SelectedEmitterSource", selectedEmitterSource);
        if (selectingMonitorPos != null) {
            compound.put("SelectingMonitorPos", NbtUtils.writeBlockPos(selectingMonitorPos));
        }
        compound.put("SelectedRadarPos", NbtUtils.writeBlockPos(selectedTarget.radarPos()));
        if (selectedTarget.emitterId() != null) {
            compound.putUUID("SelectedEmitterId", selectedTarget.emitterId());
        }
        compound.putDouble("SelectedRangeRatio", selectedTarget.rangeRatio());
        putVec3(compound, "SelectedNoisyPosition", selectedTarget.noisyWorldPosition());
        if (selectedTarget.targetSublevelId() != null && selectedTarget.targetLocalPosition() != null) {
            compound.putUUID("SelectedTargetSublevelId", selectedTarget.targetSublevelId());
            putVec3(compound, "SelectedTargetLocalPosition", selectedTarget.targetLocalPosition());
        }
        if (selectedEmitterPosition != null) {
            putVec3(compound, "SelectedEmitterPosition", selectedEmitterPosition);
        }
        compound.putString("SelectedRadarTypeId", selectedRadarTypeId.toString());
        compound.putFloat("SelectedRollingRpm", selectedRollingRpm);
        compound.putFloat("SelectedRollingRate", selectedRollingRate);
    }

    private void readSelectedEmitter(CompoundTag compound) {
        clearAradSelectionData();
        if (!compound.contains("SelectedEmitterSource", Tag.TAG_STRING)
                || !compound.contains("SelectedRadarPos", Tag.TAG_COMPOUND)
                || !hasVec3(compound, "SelectedNoisyPosition")) {
            return;
        }

        selectedEmitterSource = compound.getString("SelectedEmitterSource");
        selectingMonitorPos = NbtUtils.readBlockPos(compound, "SelectingMonitorPos").orElse(null);
        BlockPos radarPos = NbtUtils.readBlockPos(compound, "SelectedRadarPos").orElse(null);
        Vec3 noisyPosition = getVec3(compound, "SelectedNoisyPosition");
        if (selectedEmitterSource.isBlank() || radarPos == null || noisyPosition == null) {
            clearAradSelectionInternal();
            return;
        }

        UUID emitterId = compound.hasUUID("SelectedEmitterId") ? compound.getUUID("SelectedEmitterId") : null;
        UUID sublevelId = compound.hasUUID("SelectedTargetSublevelId") ? compound.getUUID("SelectedTargetSublevelId") : null;
        Vec3 localPosition = getVec3(compound, "SelectedTargetLocalPosition");
        if ((sublevelId == null) != (localPosition == null)) {
            sublevelId = null;
            localPosition = null;
        }
        selectedTarget = new ARADTargetDesignationEvent.Target(
                radarPos,
                emitterId,
                compound.getDouble("SelectedRangeRatio"),
                noisyPosition,
                sublevelId,
                localPosition
        );
        selectedEmitterPosition = getVec3(compound, "SelectedEmitterPosition");
        if (selectedEmitterPosition == null) {
            selectedEmitterPosition = noisyPosition;
        }

        selectedRadarTypeId = RadarRwrTypes.GROUND;

        if (compound.contains("SelectedRadarTypeId", Tag.TAG_STRING)) {
            ResourceLocation parsed = ResourceLocation.tryParse(compound.getString("SelectedRadarTypeId"));

            if (parsed != null) {
                selectedRadarTypeId = parsed;
            }
        } else if (compound.contains("SelectedRadarType", Tag.TAG_STRING)) {
            selectedRadarTypeId = switch (compound.getString("SelectedRadarType")) {
                case "SKY" -> RadarRwrTypes.SKY;
                case "AIRBORNE" -> RadarRwrTypes.AIRBORNE;
                case "GROUND" -> RadarRwrTypes.GROUND;
                default -> RadarRwrTypes.GROUND;
            };
        }
        selectedRollingRpm = compound.getFloat("SelectedRollingRpm");
        selectedRollingRate = compound.getFloat("SelectedRollingRate");
    }

    private static void putVec3(CompoundTag parent, String key, Vec3 value) {
        CompoundTag vector = new CompoundTag();
        vector.putDouble("X", value.x);
        vector.putDouble("Y", value.y);
        vector.putDouble("Z", value.z);
        parent.put(key, vector);
    }

    private static @Nullable Vec3 getVec3(CompoundTag parent, String key) {
        if (!hasVec3(parent, key)) {
            return null;
        }
        CompoundTag vector = parent.getCompound(key);
        Vec3 value = new Vec3(vector.getDouble("X"),
                vector.getDouble("Y"), vector.getDouble("Z"));
        return Double.isFinite(value.x) && Double.isFinite(value.y)
                && Double.isFinite(value.z) ? value : null;
    }

    private static boolean hasVec3(CompoundTag parent, String key) {
        return parent.contains(key, Tag.TAG_COMPOUND);
    }

    static float defaultYaw(Direction mountFacing,
                            Direction placerHorizontalFacing) {
        Direction aimDirection = mountFacing.getAxis().isHorizontal()
                ? mountFacing
                : placerHorizontalFacing == null
                ? Direction.NORTH : placerHorizontalFacing.getOpposite();
        return yawForDirection(aimDirection);
    }

    static float yawForDirection(Direction direction) {
        return switch (direction) {
            case EAST -> 0.0f;
            case SOUTH -> 90.0f;
            case WEST -> 180.0f;
            case NORTH -> 270.0f;
            case UP, DOWN -> DEFAULT_YAW;
        };
    }

    static @Nullable AimAngles aimAngles(Vec3 direction, float fallbackYaw) {
        if (!finite(direction) || direction.lengthSqr() <= DIRECTION_EPSILON_SQR) {
            return null;
        }
        double horizontalSqr = direction.x * direction.x
                + direction.z * direction.z;
        float yaw = horizontalSqr <= DIRECTION_EPSILON_SQR
                ? wrap360(fallbackYaw)
                : wrap360((float) Math.toDegrees(Math.atan2(direction.z,
                direction.x)));
        float pitch = clampPitch((float) Math.toDegrees(Math.atan2(
                direction.y, Math.sqrt(horizontalSqr))));
        return new AimAngles(yaw, pitch);
    }

    private static boolean finite(Vec3 value) {
        return value != null
                && Double.isFinite(value.x)
                && Double.isFinite(value.y)
                && Double.isFinite(value.z);
    }

    static float degreesPerTick(float rpm) {
        return Math.abs(convertToAngular(rpm));
    }

    static float moveTowardWrapped(float current, float target,
                                   float maximumStep) {
        if (maximumStep <= 0.0f) {
            return wrap360(current);
        }
        float delta = Mth.wrapDegrees(target - current);
        if (Math.abs(delta) <= maximumStep) {
            return wrap360(target);
        }
        return wrap360(current + Math.copySign(maximumStep, delta));
    }

    static float moveToward(float current, float target, float maximumStep) {
        if (maximumStep <= 0.0f) {
            return current;
        }
        float delta = target - current;
        if (Math.abs(delta) <= maximumStep) {
            return target;
        }
        return current + Math.copySign(maximumStep, delta);
    }

    static float wrap360(float degrees) {
        float wrapped = degrees % 360.0f;
        return wrapped < 0.0f ? wrapped + 360.0f : wrapped;
    }

    static float clampPitch(float degrees) {
        return Mth.clamp(degrees, -90.0f, 90.0f);
    }
}
