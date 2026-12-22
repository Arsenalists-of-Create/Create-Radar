package com.happysg.radar.block.monitor;

import com.happysg.radar.api.monitor.*;
import com.happysg.radar.api.radar.*;
import com.happysg.radar.api.radar.rwr.RadarRwrTypes;
import com.happysg.radar.api.tracking.RadarContact;
import com.happysg.radar.api.tracking.RadarSource;
import com.happysg.radar.api.network.RadarNetworkApi;
import com.happysg.radar.block.behavior.networks.INetworkNode;
import com.happysg.radar.block.behavior.networks.NetworkData;
import com.happysg.radar.block.behavior.networks.SafeZone;
import com.happysg.radar.block.behavior.networks.config.DetectionConfig;
import com.happysg.radar.block.behavior.networks.config.IdentificationConfig;
import com.happysg.radar.block.behavior.networks.config.TargetingConfig;
import com.happysg.radar.block.arad.aradnetworks.ARADData;
import com.happysg.radar.block.arad.jammer.DirectionalJammingService;
import com.happysg.radar.block.arad.rwr.RadarType;
import com.happysg.radar.block.arad.rwr.RadarWarningReceiverBlockEntity;
import com.happysg.radar.block.arad.rwr.ExternalRwrEmitterRegistry;
import com.happysg.radar.block.arad.rwr.RwrRadarContact;
import com.happysg.radar.block.controller.id.IDManager;
import com.happysg.radar.block.controller.networkcontroller.NetworkFiltererBlockEntity;
import com.happysg.radar.block.radar.behavior.IRadar;
import com.happysg.radar.block.radar.skyradar.SkyRadarBlockEntity;
import com.happysg.radar.block.radar.track.RadarContactTrackAdapter;
import com.happysg.radar.block.radar.track.RadarTrack;
import com.happysg.radar.block.radar.track.RadarTrackUtil;
import com.happysg.radar.block.radar.track.TrackCategory;
import com.happysg.radar.compat.Mods;
import com.happysg.radar.compat.sable.SableAssemblyRegistry;
import com.happysg.radar.compat.sable.SableIdRecordAccess;
import com.happysg.radar.compat.sable.SableSilhouetteServerCache;
import com.happysg.radar.compat.vs2.PhysicsHandler;
import com.happysg.radar.block.behavior.networks.config.AutoTargetingHelper;
import com.happysg.radar.compat.vs2.SableUtils;
import com.happysg.radar.config.RadarConfig;
import com.mojang.logging.LogUtils;
import com.simibubi.create.api.equipment.goggles.IHaveHoveringInformation;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

public class MonitorBlockEntity extends SmartBlockEntity implements IHaveHoveringInformation, INetworkNode, MonitorSnapshotProvider, MonitorContactProvider, MonitorDetectionSettingsProvider, MonitorStateProvider {

    protected BlockPos controller;
    protected int radius = 1;

    /** Client must rely on this field (synced). Server also keeps it as cache. */
    protected @Nullable BlockPos radarPos;

    protected @Nullable IRadar radar;
    protected final Map<BlockPos, IRadar> radarCache = new HashMap<>();
    protected List<RadarDisplayInfo> radarInfos = List.of();
    protected List<RwrDisplayInfo> rwrInfos = List.of();
    private final Map<String, Integer> rwrLockHoldTicks = new HashMap<>();
    private final Map<String, RwrBearingNoiseState> rwrBearingNoise = new HashMap<>();
    protected String hoveredEntity;
    public String selectedEntity;
    private @Nullable String hoveredRwrSource;
    private @Nullable String selectedRwrSource;
    private @Nullable BlockPos selectedRwrRadarPos;
    private @Nullable BlockPos selectedRwrPos;
    public RadarTrack activetrack;
    boolean reset = false;
    protected BlockPos mountBlock;
    private boolean aradLinked = false;
    private boolean ponderRwrVisualOverride = false;
    private boolean ponderRwrVisualActive = false;
    private boolean ponderRwrIconEnlarged = false;
    private @Nullable PonderJammingVisual.Tier ponderJammingTier;
    private long ponderJammingStartTick;
    private boolean ponderRadarVisualActive = false;

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Client renders from this list (synced via packet). */
    protected Collection<RadarTrack> cachedTracks = new ArrayList<>();

    @Nullable
    private Collection<RadarTrack> lastSerializedTracksSource;
    @Nullable
    private CompoundTag lastSerializedTracksTag;
    private long lastSerializedTracksGameTime = Long.MIN_VALUE;

    /** Keep as field because renderer uses it (coloring). */
    protected DetectionConfig filter = DetectionConfig.DEFAULT;
    private DetectionConfig lastSerializedFilter;
    private CompoundTag lastSerializedFilterTag;
    private BlockPos lastKnownPos = BlockPos.ZERO;
    private int foreignScreenTicks;
    private static final int FRAME_CHECK_INTERVAL = 10;
    private int frameCheckTicks = 3;
    public final List<SafeZone> safeZones = new ArrayList<>();
    private boolean safeZoneSyncPending = false;

    private boolean splitContactSuppressed = false;
    public boolean isSplitContactSuppressed() {
        return splitContactSuppressed;
    }

    public void setSplitContactSuppressed(boolean suppressed) {
        if (splitContactSuppressed == suppressed) return;

        splitContactSuppressed = suppressed;
        setChanged();
        sendData();
    }

    @Override
    public List<MonitorContactSnapshot> getMonitorContacts() {
        Collection<RadarTrack> tracks = getTracks();

        if (tracks == null || tracks.isEmpty()) {
            return List.of();
        }

        return tracks.stream().map(track -> new MonitorContactSnapshot(track.id(), track.position(), true, "create_radar")).toList();
    }

    @Override
    public RadarDetectionSettings getMonitorDetectionSettings() { return getDisplayDataOwner().filter.toApiSettings(); }

    @Override
    public BlockPos getMonitorControllerPos() { return getControllerPos(); }

    @Override
    public int getMonitorSize() { return getSize(); }

    @Override
    public boolean isMonitorController() { return isController(); }

    public MonitorBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    public record RadarDisplayInfo(
            BlockPos pos,
            Vec3 center,
            float range,
            boolean running,
            RadarDisplayProfile displayProfile,
            float globalAngle,
            float angularSpeed,
            long angleSnapshotTime,
            float fovDegrees,
            @Nullable Direction direction,
            @Nullable String ownedLockedTargetId,
            @Nullable Vec3 ownedLockedTargetPos,
            MonitorRadarData data,
            MonitorExtensionState extensionState,
            float localAngleDegrees,
            @Nullable UUID sourceSublevelId
    ) {
        public RadarDisplayInfo {
            if (displayProfile == null) {
                displayProfile = RadarDisplayProfiles.GENERIC;
            }

            if (data == null) {
                data = MonitorRadarData.empty();
            }

            if (extensionState == null) {
                extensionState = MonitorExtensionState.empty();
            }
        }

        // Compatibility constructor for existing display callers.
        public RadarDisplayInfo(
                BlockPos pos,
                Vec3 center,
                float range,
                boolean running,
                RadarDisplayProfile displayProfile,
                float globalAngle,
                float angularSpeed,
                long angleSnapshotTime,
                float fovDegrees,
                @Nullable Direction direction,
                @Nullable String ownedLockedTargetId,
                @Nullable Vec3 ownedLockedTargetPos,
                MonitorRadarData data,
                MonitorExtensionState extensionState
        ) {
            this(
                    pos,
                    center,
                    range,
                    running,
                    displayProfile,
                    globalAngle,
                    angularSpeed,
                    angleSnapshotTime,
                    fovDegrees,
                    direction,
                    ownedLockedTargetId,
                    ownedLockedTargetPos,
                    data,
                    extensionState,
                    Float.NaN,
                    null
            );
        }

        public MonitorRadarSnapshot toApiSnapshot() {
            return new MonitorRadarSnapshot(
                    pos,
                    center,
                    range,
                    running,
                    displayProfile,
                    globalAngle,
                    angularSpeed,
                    angleSnapshotTime,
                    fovDegrees,
                    direction,
                    ownedLockedTargetId,
                    ownedLockedTargetPos,
                    data,
                    extensionState,
                    localAngleDegrees,
                    sourceSublevelId
            );
        }
    }

    public record RwrDisplayInfo(
            String sourceId,
            ResourceLocation radarTypeId,
            float bearingDegrees,
            float radiusOffset,
            boolean withinRadarRange,
            boolean exactLocked,
            boolean primaryThreat,
            boolean engaged,
            boolean friendly
    ) {}

    private record PendingRwrDisplayInfo(
            String sourceId,
            ResourceLocation radarTypeId,
            float trueBearingDegrees,
            float displayBearingDegrees,
            int ring,
            boolean withinRadarRange,
            boolean exactLocked,
            boolean primaryThreat,
            boolean engaged,
            boolean friendly
    ) {}

    private static final class RwrBearingNoiseState {
        private float currentOffset;
        private float targetOffset;
        private long lastUpdateTick;
        private long nextRetargetTick;
        private int retargetCounter;
    }

    private static final int RWR_LOCK_HOLD_TICKS = 20;
    private static final int RWR_ENGAGEMENT_FLASH_TICKS = 10;
    private static final float RWR_STACK_RADIUS_STEP = 0.028f;
    private static final int RWR_BEARING_RETARGET_TICKS = 100;
    private static final float RWR_BEARING_EASE_DEGREES_PER_TICK = 0.04f;
    private static final float RWR_EXACT_LOCK_BEARING_ERROR_DEGREES = 5.0f;
    private static final float RWR_OUTER_BEARING_ERROR_DEGREES = 25.0f;
    private static final float RWR_MIDDLE_WEAK_BEARING_ERROR_DEGREES = 12.0f;
    private static final float RWR_MIDDLE_STRONG_BEARING_ERROR_DEGREES = 6.0f;

    public static boolean shouldRenderRwrContact(RwrDisplayInfo contact, long gameTime) {
        return !contact.engaged() || (gameTime / RWR_ENGAGEMENT_FLASH_TICKS & 1L) == 0L;
    }

    @Override
    public void initialize() {
        super.initialize();
        updateCacheServerOrClient();
    }

    @Override
    public void addBehaviours(List<BlockEntityBehaviour> behaviours) {}

    // -------------------------------------------------
    // Tick / sync
    // -------------------------------------------------

    @Override
    public void tick() {
        super.tick();

        if (level == null)
            return;

        if (ponderRadarVisualActive) {
            return;
        }

        if (ponderJammingTier != null) {
            refreshPonderJammingVisual();
            return;
        }

//        if(activetrack != null){
//            setSelectedTargetServer(activetrack);
//        }

        // Sable restores the screens it moved at the end of the tick, so give it one tick.
        if (!namesForeignScreen()) {
            foreignScreenTicks = 0;
        } else if (++foreignScreenTicks > 1) {
            MonitorMultiBlockHelper.repairCopy((ServerLevel) level, this);
        }

        if (--frameCheckTicks <= 0 && !isVirtual()) {
            frameCheckTicks = FRAME_CHECK_INTERVAL;
            MonitorMultiBlockHelper.repairFrame(level, this);
        }

        if (!level.isClientSide && level instanceof ServerLevel sl && isController()) {
            int monitorSyncInterval = getMonitorSyncIntervalTicks(sl);
            if (level.getGameTime() % monitorSyncInterval == 0) {
                syncFromNetwork(sl);
                refreshAradLinkState();
                syncFromArad(sl);
                updateCacheServerOrClient();
                if (isController()) {
                    ARADTargetDesignationHandler.validateSelection(sl, this);

                    if (safeZoneSyncPending) {
                        pushSafeZonesToFilterer(sl);
                    }
                }

                // keep controller's displayed selection consistent with network
                MonitorBlockEntity controllerBe = getController();
                if (controllerBe != null) {
                    controllerBe.activetrack = controllerBe.resolveActiveTrack();
                }

                sendData();
            }
        }

        if (level instanceof ServerLevel serverLevel && isController() && serverLevel.getGameTime() % 40 == 0) {
            ARADTargetDesignationHandler.replayMissingJammerSelections(serverLevel, this);
        }

        if (!level.isClientSide && level.getGameTime() % 40 == 0) {
            if (level instanceof ServerLevel serverLevel) {

                // nothing to do if we didnt move
                if (lastKnownPos.equals(worldPosition))
                    return;

                ResourceKey<Level> dim = serverLevel.dimension();
                NetworkData data = NetworkData.get(serverLevel);
                ARADData aradData = ARADData.get(serverLevel);
                if (aradData.isMonitorLinked(dim, worldPosition)) {
                    lastKnownPos = worldPosition;
                    setChanged();
                    return;
                }
                if (aradData.updateMonitorPosition(dim, lastKnownPos, worldPosition)) {
                    lastKnownPos = worldPosition;
                    setChanged();
                    return;
                }
                if (data.isEndpointLinked(dim, worldPosition)) {
                    lastKnownPos = worldPosition;
                    setChanged();
                    return;
                }

                boolean updated = data.updateMonitorPosition(
                        dim,
                        lastKnownPos,
                        worldPosition
                );

                // only commit the new position if the network accepted it
                if (updated) {
                    lastKnownPos = worldPosition;
                    setChanged();
                }
            }
        }


    }

    public void onDataLinkRemoved() {
        if (level instanceof ServerLevel serverLevel) {
            ARADTargetDesignationHandler.clear(serverLevel, this);
        }
        // clear any cached network state
        this.activetrack = null;
        this.radarPos = null;
        this.radar = null;
        this.radarCache.clear();
        this.radarInfos = List.of();
        this.rwrInfos = List.of();

        // Clear all old display contacts and selection state.
        this.cachedTracks = List.of();
        this.activetrack = null;
        this.selectedEntity = null;
        this.hoveredEntity = null;

        this.selectedRwrSource = null;
        this.hoveredRwrSource = null;
        this.selectedRwrRadarPos = null;
        this.selectedRwrPos = null;

        this.rwrLockHoldTicks.clear();
        this.rwrBearingNoise.clear();

        this.controller = null;
        this.aradLinked = false;


        //LOGGER.debug("Reset " + controller +" " +radar + radarPos);
        // force client + server refresh
        setChanged();
        if (level != null) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
        }
    }
    public void onNetworkDisconnected(){
        onDataLinkRemoved();
    }

    public void refreshAradLinkState() {
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }
        boolean linked = ARADData.get(serverLevel).isMonitorLinked(serverLevel.dimension(), getControllerPos());
        if (aradLinked == linked) {
            return;
        }
        if (!linked) {
            ARADTargetDesignationHandler.clear(serverLevel, this);
        }
        aradLinked = linked;
        setChanged();
        sendData();
    }

    private void syncFromArad(ServerLevel sl) {
        if (!aradLinked) {
            rwrInfos = List.of();
            rwrLockHoldTicks.clear();
            rwrBearingNoise.clear();
            return;
        }

        BlockPos rwrPos = ARADData.get(sl).getRwrForMonitor(sl.dimension(), getControllerPos());
        if (rwrPos == null || !(sl.getBlockEntity(rwrPos) instanceof RadarWarningReceiverBlockEntity rwr)) {
            rwrInfos = List.of();
            rwrLockHoldTicks.clear();
            rwrBearingNoise.clear();
            return;
        }

        List<PendingRwrDisplayInfo> pendingInfos = new ArrayList<>();
        List<RwrRadarContact> contacts = rwr.getRadarContacts(sl);
        String primaryThreatSource = primaryThreatSource(contacts);
        Set<String> liveSources = new HashSet<>();
        long gameTime = sl.getGameTime();
        for (RwrRadarContact contact : contacts) {
            liveSources.add(contact.sourceId());
            boolean exactLocked = stabilizeRwrLock(contact);
            int ring = rwrRing(contact.withinRadarRange(), exactLocked);
            float displayBearingDegrees = fuzzedRwrBearing(contact, exactLocked, gameTime);
            pendingInfos.add(new PendingRwrDisplayInfo(
                    contact.sourceId(),
                    contact.radarTypeId(),
                    contact.bearingDegrees(),
                    displayBearingDegrees,
                    ring,
                    contact.withinRadarRange(),
                    exactLocked,
                    Objects.equals(contact.sourceId(), primaryThreatSource),
                    contact.engaged(),
                    contact.friendly()
            ));
        }
        rwrLockHoldTicks.keySet().removeIf(source -> !liveSources.contains(source));
        rwrBearingNoise.keySet().removeIf(source -> !liveSources.contains(source));
        rwrInfos = spreadOverlappingRwrInfos(pendingInfos);
    }

    private float fuzzedRwrBearing(RwrRadarContact contact, boolean exactLocked, long gameTime) {
        String sourceId = contact.sourceId();
        if (sourceId == null || sourceId.isBlank()) {
            return contact.bearingDegrees();
        }

        float maxError = rwrBearingMaxError(contact, exactLocked);
        RwrBearingNoiseState state = rwrBearingNoise.computeIfAbsent(sourceId, ignored -> {
            RwrBearingNoiseState newState = new RwrBearingNoiseState();
            newState.lastUpdateTick = gameTime;
            newState.nextRetargetTick = gameTime;
            newState.targetOffset = deterministicRwrTargetOffset(sourceId, newState.retargetCounter++, maxError);
            newState.currentOffset = newState.targetOffset;
            return newState;
        });

        state.currentOffset = clamp(state.currentOffset, -maxError, maxError);
        state.targetOffset = clamp(state.targetOffset, -maxError, maxError);

        if (gameTime >= state.nextRetargetTick) {
            state.targetOffset = deterministicRwrTargetOffset(sourceId, state.retargetCounter++, maxError);
            state.nextRetargetTick = gameTime + RWR_BEARING_RETARGET_TICKS;
        }

        long elapsedTicks = Math.max(0L, gameTime - state.lastUpdateTick);
        state.lastUpdateTick = gameTime;
        float maxStep = RWR_BEARING_EASE_DEGREES_PER_TICK * elapsedTicks;
        state.currentOffset = approach(state.currentOffset, state.targetOffset, maxStep);
        state.currentOffset = clamp(state.currentOffset, -maxError, maxError);

        return wrapDegrees360(contact.bearingDegrees() + state.currentOffset);
    }

    private static float rwrBearingMaxError(RwrRadarContact contact, boolean exactLocked) {
        if (exactLocked) {
            return RWR_EXACT_LOCK_BEARING_ERROR_DEGREES;
        }
        if (!contact.withinRadarRange()) {
            return RWR_OUTER_BEARING_ERROR_DEGREES;
        }
        float signal = clamp(contact.signalStrength(), 1.0f, 14.0f);
        float signalScale = (signal - 1.0f) / 13.0f;
        return clamp(
                RWR_MIDDLE_WEAK_BEARING_ERROR_DEGREES
                        - signalScale * (RWR_MIDDLE_WEAK_BEARING_ERROR_DEGREES - RWR_MIDDLE_STRONG_BEARING_ERROR_DEGREES),
                RWR_MIDDLE_STRONG_BEARING_ERROR_DEGREES,
                RWR_MIDDLE_WEAK_BEARING_ERROR_DEGREES
        );
    }

    private static float deterministicRwrTargetOffset(String sourceId, int retargetCounter, float maxError) {
        if (maxError <= 0.0f) {
            return 0.0f;
        }
        long seed = 0x9E3779B97F4A7C15L;
        seed ^= sourceId.hashCode();
        seed = Long.rotateLeft(seed, 27) * 0x94D049BB133111EBL;
        seed ^= retargetCounter * 0xBF58476D1CE4E5B9L;
        Random random = new Random(seed);
        return (random.nextFloat() * 2.0f - 1.0f) * maxError;
    }

    private static float approach(float current, float target, float maxStep) {
        if (current < target) {
            return Math.min(target, current + maxStep);
        }
        if (current > target) {
            return Math.max(target, current - maxStep);
        }
        return current;
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static @Nullable String primaryThreatSource(List<RwrRadarContact> contacts) {
        String primarySource = null;
        float strongestSignal = Float.NEGATIVE_INFINITY;

        for (RwrRadarContact contact : contacts) {
            if (!contact.withinRadarRange()) {
                continue;
            }
            if (contact.friendly() && !contact.exactLocked()) {
                continue;
            }
            if (primarySource == null || contact.signalStrength() > strongestSignal) {
                primarySource = contact.sourceId();
                strongestSignal = contact.signalStrength();
            }
        }

        return primarySource;
    }

    private boolean stabilizeRwrLock(RwrRadarContact contact) {
        String sourceId = contact.sourceId();
        if (sourceId == null || sourceId.isBlank()) {
            return contact.exactLocked();
        }

        if (contact.exactLocked()) {
            rwrLockHoldTicks.put(sourceId, RWR_LOCK_HOLD_TICKS);
            return true;
        }

        if (level instanceof ServerLevel serverLevel
                && ExternalRwrEmitterRegistry.isActiveSource(serverLevel, sourceId)) {
            rwrLockHoldTicks.remove(sourceId);
            return false;
        }

        int holdTicks = rwrLockHoldTicks.getOrDefault(sourceId, 0);
        if (holdTicks <= 0) {
            rwrLockHoldTicks.remove(sourceId);
            return false;
        }

        holdTicks = Math.max(0, holdTicks - 5);
        if (holdTicks == 0) {
            rwrLockHoldTicks.remove(sourceId);
            return false;
        }

        rwrLockHoldTicks.put(sourceId, holdTicks);
        return true;
    }

    private static List<RwrDisplayInfo> spreadOverlappingRwrInfos(List<PendingRwrDisplayInfo> pendingInfos) {
        Map<String, Integer> groupSizes = new HashMap<>();
        Map<String, Integer> groupIndexes = new HashMap<>();

        for (PendingRwrDisplayInfo info : pendingInfos) {
            groupSizes.merge(rwrStackKey(info), 1, Integer::sum);
        }

        List<RwrDisplayInfo> infos = new ArrayList<>();
        for (PendingRwrDisplayInfo info : pendingInfos) {
            String key = rwrStackKey(info);
            int count = groupSizes.getOrDefault(key, 1);
            int index = groupIndexes.merge(key, 1, Integer::sum) - 1;
            float radiusOffset = count <= 1 ? 0.0f : (index - (count - 1) * 0.5f) * RWR_STACK_RADIUS_STEP;
            infos.add(new RwrDisplayInfo(
                    info.sourceId(),
                    info.radarTypeId(),
                    info.displayBearingDegrees(),
                    radiusOffset,
                    info.withinRadarRange(),
                    info.exactLocked(),
                    info.primaryThreat(),
                    info.engaged(),
                    info.friendly()
            ));
        }
        return List.copyOf(infos);
    }

    private static String rwrStackKey(PendingRwrDisplayInfo info) {
        return info.ring() + ":" + Math.round(wrapDegrees360(info.trueBearingDegrees()) * 100.0f);
    }

    private static int rwrRing(boolean withinRadarRange, boolean exactLocked) {
        if (exactLocked) {
            return 0;
        }
        return withinRadarRange ? 1 : 2;
    }

    private static float wrapDegrees360(float angle) {
        angle %= 360.0f;
        if (angle < 0.0f) {
            angle += 360.0f;
        }
        return angle;
    }

    public void refreshAfterSableMove() {
        if (!(level instanceof ServerLevel sl) || !isController()) {
            return;
        }

        radar = null;
        radarCache.clear();
        lastSerializedTracksSource = null;
        lastSerializedTracksTag = null;
        lastSerializedTracksGameTime = Long.MIN_VALUE;

        radarPos = null;
        radarInfos = List.of();
        rwrInfos = List.of();

        syncFromNetwork(sl);
        refreshAradLinkState();
        syncFromArad(sl);
        updateCacheServerOrClient();

        activetrack = resolveActiveTrack();

        setChanged();
        sendData();
    }

    private void syncFromNetwork(ServerLevel sl) {
        NetworkData.Group g = getNetworkGroup(sl);
        if (g == null) {
            return;
        }


        List<RadarDisplayInfo> newRadarInfos = buildRadarInfos(sl, g);
        BlockPos netRadar = newRadarInfos.isEmpty() ? null : newRadarInfos.get(0).pos();
        if (!Objects.equals(netRadar, radarPos)) radar = null;
        radarPos = netRadar;
        radarInfos = newRadarInfos;

        filter = DetectionConfig.fromTag(g.detectionTag);
        selectedEntity = g.selectedTargetId;
    }

    private List<RadarDisplayInfo> buildRadarInfos(ServerLevel sl, NetworkData.Group g) {
        List<RadarDisplayInfo> infos = new ArrayList<>();
        Map<BlockPos, RadarDisplayInfo> previousInfos = new HashMap<>();

        for (RadarDisplayInfo info : radarInfos) {
            previousInfos.put(info.pos(), info);
        }

        OwnedLock ownedLock = findOwnedLock(sl, g);

        for (NetworkData.RadarEndpoint endpoint : g.getRadarEndpoints()) {

            BlockEntity be = sl.getBlockEntity(endpoint.pos());

            if (!(be instanceof NetworkRadarSource networkRadar) || !(be instanceof RadarDisplaySource displayRadar)) {

                RadarDisplayInfo previousInfo = previousInfos.get(endpoint.pos());

                if (previousInfo != null && !sl.hasChunkAt(endpoint.pos())) {
                    infos.add(previousInfo);
                }

                continue;
            }

            BlockPos radarPosition = networkRadar.getRadarPosition();

            if (radarPosition == null) {
                radarPosition = endpoint.pos();
            }

            MonitorExtensionState extensionState;

            if (be instanceof MonitorExtensionStateProvider provider) {
                extensionState = provider.getMonitorExtensionState();

                if (extensionState == null) {
                    extensionState = MonitorExtensionState.empty();
                }
            } else {
                MonitorRadarData monitorData = be instanceof MonitorRadarDataProvider provider ? provider.getMonitorRadarData() : MonitorRadarData.empty();

                if (monitorData == null) {
                    monitorData = MonitorRadarData.empty();
                }

                extensionState = new MonitorExtensionState(getSize(), getSize(), false, monitorData);
            }

            MonitorRadarData monitorData = extensionState.data();

            var sourceFrame = Mods.SABLE.isLoaded() ? SableUtils.getShipManagingPos(sl, radarPosition) : null;
            UUID sourceSublevelId = sourceFrame == null ? null : sourceFrame.getUniqueId();

            infos.add(new RadarDisplayInfo(
                    endpoint.pos(),
                    PhysicsHandler.getWorldVec(sl, radarPosition),
                    networkRadar.getRange(),
                    networkRadar.isRunning(),
                    displayRadar.getRadarDisplayProfile(),
                    displayRadar.getDisplayAngleDegrees(),
                    displayRadar.getDisplayAngularSpeedDegreesPerTick(),
                    sl.getGameTime(),
                    displayRadar.getDisplayFovDegrees(),
                    displayRadar.getDisplayDirection(),
                    ownedLock != null && ownedLock.radarPos().equals(endpoint.pos())
                            ? ownedLock.targetId()
                            : null,
                    ownedLock != null && ownedLock.radarPos().equals(endpoint.pos())
                            ? ownedLock.targetPos()
                            : null,
                    monitorData,
                    extensionState,
                    displayRadar.getDisplayLocalAngleDegrees(),
                    sourceSublevelId
            ));
        }

        return List.copyOf(infos);
    }

    private @Nullable OwnedLock findOwnedLock(ServerLevel sl, NetworkData.Group g) {
        String selectedId = g.selectedTargetId;

        if (selectedId == null || selectedId.isBlank()) {
            return null;
        }

        BlockPos closestRadarPos = null;
        Vec3 closestTrackPosition = null;
        double closestDistance = Double.MAX_VALUE;

        for (NetworkData.RadarEndpoint endpoint : g.getRadarEndpoints()) {
            BlockEntity be = sl.getBlockEntity(endpoint.pos());

            if (!(be instanceof RadarSource radar) || !radar.isRunning() || !(be instanceof RadarDisplaySource displayRadar)) {
                continue;
            }

            if (!displayRadar.getRadarDisplayProfile().lockCapable()) {
                continue;
            }

            RadarContact contact = findContact(radar, selectedId);

            if (contact == null || contact.getPosition() == null) {
                continue;
            }

            BlockPos sourcePos = endpoint.pos();

            if (be instanceof NetworkRadarSource networkRadar) {
                BlockPos canonicalPos = networkRadar.getRadarPosition();

                if (canonicalPos != null) {
                    sourcePos = canonicalPos;
                }
            }

            Vec3 radarPos = PhysicsHandler.getWorldVec(sl, sourcePos);

            double distance = radarPos.distanceToSqr(contact.getPosition());

            if (distance < closestDistance) {
                closestDistance = distance;
                closestRadarPos = endpoint.pos();
                closestTrackPosition = contact.getPosition();
            }
        }

        if (closestRadarPos == null || closestTrackPosition == null) {
            return null;
        }

        return new OwnedLock(closestRadarPos, selectedId, closestTrackPosition);
    }

    private List<RadarSource> getRunningRadarSources() {
        if (level == null) {
            return List.of();
        }

        List<RadarSource> sources = new ArrayList<>();

        for (RadarDisplayInfo info : radarInfos) {
            BlockEntity be = level.getBlockEntity(info.pos());

            if (be instanceof RadarSource source
                    && source.isRunning()) {
                sources.add(source);
            }
        }

        return List.copyOf(sources);
    }

    private static @Nullable RadarContact findContact(RadarSource source, String selectedId) {
        Collection<? extends RadarContact> contacts = source.getContacts();

        if (contacts == null) {
            return null;
        }

        for (RadarContact contact : contacts) {
            if (contact == null) {
                continue;
            }

            String id = contact.getId();

            if (selectedId.equals(id)) {
                return contact;
            }
        }

        return null;
    }

    private record OwnedLock(BlockPos radarPos, String targetId, Vec3 targetPos) {}

    public void setSelectedTargetServer(@Nullable RadarTrack track) {
        if (level == null || level.isClientSide) {
            return;
        }
        if (!(level instanceof ServerLevel sl))
            return;
        MonitorBlockEntity controllerBe = getController();
        if (controllerBe == null)
            return;
        if (track != null && !track.isSynthetic() && track.trackCategory() == TrackCategory.SABLE && "Sable:ship".equals(track.entityType())) {
            boolean available = false;

            try {
                UUID shipId = UUID.fromString(track.id());
                available = !SableAssemblyRegistry.get(sl).loadedMembers(sl, shipId).isEmpty();
            } catch (IllegalArgumentException ignored) {}

            if (!available) {
                track = null;
                this.activetrack = null;
                this.selectedEntity = null;
                reset = true;
            } else {
                reset = false;
            }
        }

        //LOGGER.debug("MONITOR setSelectedTargetServer: track={}, controllerPos={}", track == null ? "null" : track.getId(), controllerBe.getBlockPos());

        NetworkData.Group g = controllerBe.getNetworkGroup(sl);
        if (g == null)
            return;

        if (track == null) {
            controllerBe.selectedEntity = null;
            controllerBe.activetrack = null;
        } else {
            controllerBe.selectedEntity = track.getId();
            controllerBe.activetrack = track;
        }



        // Forward selection to the filterer BE at the group's filterer position
        BlockPos filterpos = g.key.filtererPos();
        //LOGGER.debug("MONITOR forwarding to filterer: filterPos={}, groupKey={}", filterpos, g.key);

        if (level.getBlockEntity(filterpos) instanceof NetworkFiltererBlockEntity filtererBe) {
            filtererBe.receiveSelectedTargetFromMonitor(track, safeZones);
        } else {
            NetworkData data = NetworkData.get(sl);
            data.setSelectedTargetId(g, track == null ? null : track.getId());
            g.selectedWasAuto = false;
        }

        controllerBe.sendData();
    }


    // -------------------------------------------------
    // Network helpers (server only)
    // -------------------------------------------------

    @Nullable
    private NetworkData.Group getNetworkGroup(ServerLevel sl) {
        NetworkData data = NetworkData.get(sl);

        BlockPos endpointPos = getControllerPos();
        BlockPos filtererPos = data.getFiltererForEndpoint(sl.dimension(), endpointPos);
        if (filtererPos == null)
            return null;

        NetworkData.Group g = data.getGroup(sl.dimension(), filtererPos);
        if (g == null)
            return null;

        if (g.monitorEndpoints.isEmpty()) return null;
        if (!g.monitorEndpoints.contains(endpointPos)) return null;

        return g;
    }


    // -------------------------------------------------
    // Cache / radar resolve
    // -------------------------------------------------

    @Nullable
    private RadarTrack resolveActiveTrack() {
        if (selectedEntity == null)
            return null;

        for (RadarTrack track : getTracks()) {
            if (selectedEntity.equals(track.getId()) || selectedEntity.equals(track.id())) {
                return track;
            }
        }
        return null;
    }

    /** Updates cachedTracks. Server uses real radar tracks; client uses packet-populated cachedTracks. */
    public void updateCacheServerOrClient() {
        if (level == null) return;

        // Client: DO NOT rebuild cachedTracks; it should come from packets.
        if (level.isClientSide) {
            // If radarPos got cleared, clean up selection state.
            if (radarInfos.isEmpty()) {
                cachedTracks = List.of();
                activetrack = null;
                selectedEntity = null;
            }
            return;
        }

        Collection<? extends RadarContact> contacts =
                RadarNetworkApi.getContacts(
                        (ServerLevel) level, getControllerPos());

        List<RadarTrack> displayTracks = new ArrayList<>(contacts.size());
        ServerLevel serverLevel = Mods.SABLE.isLoaded() && level instanceof ServerLevel sl ? sl : null;
        String networkSecret = serverLevel == null ? null : monitorNetworkSecret(serverLevel);
        Set<UUID> labeledGroups = new HashSet<>();

        for (RadarContact contact : contacts) {
            RadarTrack track = RadarContactTrackAdapter.toTrack(contact, level.getGameTime());

            if (track == null) {
                continue;
            }

            if (serverLevel != null) {
                if (track.trackCategory() == TrackCategory.SABLE) {
                    if (!track.isSynthetic()) {
                        track.setFriendly(isFriendlySublevel(serverLevel, track, networkSecret));

                        try {
                            UUID shipId = UUID.fromString(track.getId());
                            IDManager.IDRecord identification = SableIdRecordAccess.resolveEffectiveIdentification(serverLevel, shipId);
                            UUID groupId = SableAssemblyRegistry.get(serverLevel).groupOf(shipId);

                            String name = identification == null ? "" : identification.name();
                            track.setDisplayName(name != null && !name.isBlank() && labeledGroups.add(groupId) ? name : "");
                        } catch (IllegalArgumentException ignored) {
                            track.setDisplayName("");
                        }

                        SableSilhouetteServerCache.attachMetadata(serverLevel, track);
                    }
                } else {
                    track.setFriendly(false);
                    track.clearSilhouette();
                }

                DirectionalJammingService.applyFriendlyInterference(track, serverLevel.getGameTime());
            }

            displayTracks.add(track);
        }

        cachedTracks = List.copyOf(displayTracks);
        if (serverLevel != null && selectedEntity != null) {
            try {
                UUID oldId = UUID.fromString(selectedEntity);
                String canonicalId = SableAssemblyRegistry.get(serverLevel).groupOf(oldId).toString();

                if (!canonicalId.equals(selectedEntity) && displayTracks.stream().anyMatch(track -> canonicalId.equals(track.id()))) {

                    String previousId = selectedEntity;
                    selectedEntity = canonicalId;

                    NetworkData.Group group = getNetworkGroup(serverLevel);

                    if (group != null && previousId.equals(group.selectedTargetId)) {
                        NetworkData.get(serverLevel).setSelectedTargetId(group, canonicalId);
                    }
                }
            } catch (IllegalArgumentException ignored) {}
        }

        if (!level.isClientSide) {
            activetrack = resolveActiveTrack();
        }
    }
    public boolean isLinked() {
        if (ponderJammingTier != null) {
            return true;
        }
        if (ponderRwrVisualOverride) {
            return ponderRwrVisualActive;
        }
        return aradLinked || !radarInfos.isEmpty() || getRadarCenterPos() != null;
    }

    public boolean isAradLinked() {
        if (ponderJammingTier != null) {
            return false;
        }
        return ponderRwrVisualOverride ? ponderRwrVisualActive : aradLinked;
    }

    public boolean isPonderJammingVisual() {
        return ponderJammingTier != null;
    }

    public void showPonderGuidanceJamming() {
        activatePonderJammingVisual(PonderJammingVisual.Tier.GUIDANCE);
    }

    public void showPonderDirectionalJamming() {
        activatePonderJammingVisual(PonderJammingVisual.Tier.DIRECTIONAL);
    }

    public void showPonderSevereJamming() {
        activatePonderJammingVisual(PonderJammingVisual.Tier.SEVERE);
    }

    public void endPonderJammingVisual() {
        ponderJammingTier = null;
        radarInfos = List.of();
        cachedTracks = List.of();
        radarPos = null;
    }

    private void activatePonderJammingVisual(PonderJammingVisual.Tier tier) {
        ponderJammingTier = Objects.requireNonNull(tier, "tier");
        ponderJammingStartTick = level == null ? 0L : level.getGameTime();
        ponderRwrVisualOverride = false;
        ponderRwrVisualActive = false;
        ponderRwrIconEnlarged = false;
        rwrInfos = List.of();
        controller = worldPosition;
        radarPos = worldPosition;
        refreshPonderJammingVisual();
    }

    private void refreshPonderJammingVisual() {
        if (ponderJammingTier == null) {
            return;
        }
        long now = level == null ? ponderJammingStartTick : level.getGameTime();
        Vec3 center = Vec3.atCenterOf(worldPosition);

        radarInfos = List.of(new RadarDisplayInfo(
                worldPosition, center, 64.0F, true,
                new RadarDisplayProfile(
                        RadarDisplayProfiles.GROUND.typeId(), RadarSweepStyle.ROTATING,
                        false, false),
                0.0F, 6.0F, now, 360.0F,
                null, null, null,
                MonitorRadarData.empty(),
                MonitorExtensionState.empty()
        ));

        boolean fakeHullEnabled = Mods.SABLE.isLoaded()
                && RadarConfig.server() != null
                && RadarConfig.server().directionalJammingGenerateFakeHulls.get();
        cachedTracks = PonderJammingVisual.createFrame(
                ponderJammingTier, center, now,
                Math.max(0L, now - ponderJammingStartTick),
                fakeHullEnabled).tracks();
    }

    public boolean isPonderRwrVisual() {
        return ponderRwrVisualOverride;
    }

    public boolean shouldRenderPonderRwrRings() {
        return !ponderRwrIconEnlarged;
    }

    public void beginPonderRadarVisual() {
        ponderRadarVisualActive = true;
        ponderJammingTier = null;
        ponderRwrVisualOverride = false;
        ponderRwrVisualActive = false;
        rwrInfos = List.of();

        controller = worldPosition;
        radius = 3;

        Vec3 center = Vec3.atCenterOf(worldPosition);
        long now = level == null ? 0L : level.getGameTime();

        radarPos = worldPosition;

        radarInfos = List.of(new RadarDisplayInfo(
                worldPosition,
                center,
                128.0f,
                true,
                RadarDisplayProfiles.GROUND,
                0.0f,
                4.0f,
                now,
                360.0f,
                null,
                null,
                null,
                MonitorRadarData.empty(),
                MonitorExtensionState.empty()
        ));

        cachedTracks = List.of(
                new RadarTrack("ponder_player", center.add(32, 0, 18), Vec3.ZERO, now, TrackCategory.PLAYER, "minecraft:player", 1.8f),
                new RadarTrack("ponder_hostile", center.add(-20, 0, -35), Vec3.ZERO, now, TrackCategory.HOSTILE, "minecraft:zombie", 1.9f)
        );
    }

    public void beginPonderRwrVisual() {
        activatePonderRwrVisual();
        ponderRwrIconEnlarged = false;
        rwrInfos = List.of();
    }

    public void endPonderRwrVisual() {
        ponderRwrVisualOverride = true;
        ponderRwrVisualActive = false;
        ponderRwrIconEnlarged = false;
        rwrInfos = List.of();
    }

    public void showPonderGroundRadarIcon() {
        showPonderRwrIcon(RadarRwrTypes.GROUND, false, false, false);
    }

    public void showPonderAirborneRadarIcon() {
        showPonderRwrIcon(RadarRwrTypes.AIRBORNE, false, false, false);
    }

    public void showPonderSkyRadarIcon() {
        showPonderRwrIcon(RadarRwrTypes.SKY, false, false, false);
    }

    public void showPonderFriendlySkyRadarIcon() {
        showPonderRwrIcon(RadarRwrTypes.SKY, true, false, false);
    }

    public void showPonderHighThreatSkyRadarIcon() {
        showPonderRwrIcon(RadarRwrTypes.SKY, false, true, false);
    }

    public void showPonderLockingSkyRadarIcon() {
        showPonderRwrIcon(RadarRwrTypes.SKY, false, false, true);
    }

    public void showPonderCenterRingContacts() {
        activatePonderRwrVisual();
        ponderRwrIconEnlarged = false;
        rwrInfos = List.of(
                new RwrDisplayInfo(
                        "ponder_center_contact",
                        RadarRwrTypes.GROUND,
                        90.0f,
                        0.0f,
                        true,
                        false,
                        false,
                        false,
                        false
                ),
                new RwrDisplayInfo(
                        "ponder_center_high_threat",
                        RadarRwrTypes.GROUND,
                        270.0f,
                        0.0f,
                        true,
                        false,
                        true,
                        false,
                        false
                )
        );
    }

    public void showPonderFriendlyOuterRingContact() {
        activatePonderRwrVisual();
        ponderRwrIconEnlarged = false;
        rwrInfos = List.of(new RwrDisplayInfo(
                "ponder_outer_friendly",
                RadarRwrTypes.SKY,
                0.0f,
                0.0f,
                false,
                false,
                false,
                false,
                true
        ));
    }

    public void showPonderInnerRingHighThreatContact() {
        activatePonderRwrVisual();
        ponderRwrIconEnlarged = false;
        rwrInfos = List.of(new RwrDisplayInfo(
                "ponder_inner_high_threat",
                RadarRwrTypes.GROUND,
                180.0f,
                0.0f,
                true,
                true,
                true,
                false,
                false
        ));
    }

    private void showPonderRwrIcon(
            ResourceLocation radarTypeId,
            boolean friendly,
            boolean primaryThreat,
            boolean exactLocked
    ) {
        activatePonderRwrVisual();
        ponderRwrIconEnlarged = true;
        boolean withinRadarRange = primaryThreat || exactLocked;
        float ringRadius = exactLocked
                ? AradMonitorGeometry.INNER_RING_RADIUS
                : withinRadarRange
                ? AradMonitorGeometry.MIDDLE_RING_RADIUS
                : AradMonitorGeometry.OUTER_RING_RADIUS;
        rwrInfos = List.of(new RwrDisplayInfo(
                "ponder_rwr_icon",
                radarTypeId,
                0.0f,
                -ringRadius,
                withinRadarRange,
                exactLocked,
                primaryThreat,
                false,
                friendly
        ));
    }

    private void activatePonderRwrVisual() {
        ponderJammingTier = null;
        radarInfos = List.of();
        cachedTracks = List.of();
        radarPos = null;
        ponderRwrVisualOverride = true;
        ponderRwrVisualActive = true;
        controller = worldPosition;
    }

    public float getRwrContactScaleMultiplier() {
        if (ponderRwrIconEnlarged) {
            return 4.5f;
        }
        return ponderRwrVisualOverride ? 1.25f : 1.0f;
    }

    public List<RwrDisplayInfo> getRwrInfos() {
        MonitorBlockEntity owner = getDisplayDataOwner();
        return owner == this ? rwrInfos : owner.getRwrInfos();
    }

    private String monitorNetworkSecret(ServerLevel level) {
        NetworkData.Group group = getNetworkGroup(level);
        if (group == null) {
            return "";
        }
        return normalizeSecret(IdentificationConfig.fromTag(group.identificationTag).label());
    }

    private static boolean isFriendlySublevel(ServerLevel level, RadarTrack track, String networkSecret) {
        if (networkSecret == null || networkSecret.isBlank() || track.trackCategory() != TrackCategory.SABLE) {
            return false;
        }

        try {
            UUID shipId = UUID.fromString(track.getId());
            IDManager.IDRecord record = SableIdRecordAccess.resolveEffectiveIdentification(level, shipId);

            if (record == null) {
                return false;
            }

            String secret = normalizeSecret(record.secretID());
            return !secret.isBlank() && networkSecret.equals(secret);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static String normalizeSecret(String secret) {
        return secret == null ? "" : secret.trim().toLowerCase(Locale.ROOT);
    }

    @Nullable
    private RadarTrack resolveActiveTrackFromCache() {
        if (selectedEntity == null) return null;
        for (RadarTrack t : cachedTracks) {
            if (t == null) continue;
            if (selectedEntity.equals(t.getId()) || selectedEntity.equals(t.id()))
                return t;
        }
        return null;
    }

    public Optional<IRadar> getRadar() {
        if (level == null) return Optional.empty();
        if (!isLinked()) return Optional.empty();

        // Client: can't read SavedData, so use synced radarPos
        if (level.isClientSide) {
            if (radarPos == null) return Optional.empty();

            if (radar instanceof BlockEntity be && be.getBlockPos().equals(radarPos)) {
                return Optional.of(radar);
            }

            radar = null;
            if (level.getBlockEntity(radarPos) instanceof IRadar r) radar = r;
            return Optional.ofNullable(radar);
        }

        // Server: radarPos will be set from network (or legacy) already
        if (radarPos == null) {
            radar = null;
            return Optional.empty();
        }

        if (radar instanceof BlockEntity be && be.getBlockPos().equals(radarPos)) {
            return Optional.of(radar);
        }

        radar = null;
        if (level.getBlockEntity(radarPos) instanceof IRadar r) {
            radar = r;
        }
        return Optional.ofNullable(radar);
    }

    public List<IRadar> getRadars() {
        if (level == null) return List.of();
        List<IRadar> radars = new ArrayList<>();
        for (RadarDisplayInfo info : radarInfos) {
            IRadar radar = resolveRadar(info.pos());
            if (radar != null) radars.add(radar);
        }
        return List.copyOf(radars);
    }

    private List<IRadar> getRunningRadars() {
        List<IRadar> radars = new ArrayList<>();
        for (IRadar radar : getRadars()) {
            if (radar.isRunning()) radars.add(radar);
        }
        return radars;
    }

    private @Nullable IRadar resolveRadar(BlockPos pos) {
        if (level == null || pos == null) return null;

        IRadar cached = radarCache.get(pos);
        if (cached instanceof BlockEntity be && be.getBlockPos().equals(pos)) {
            return cached;
        }

        if (level.getBlockEntity(pos) instanceof IRadar radar) {
            radarCache.put(pos, radar);
            return radar;
        }

        radarCache.remove(pos);
        return null;
    }

    public List<RadarDisplayInfo> getRadarInfos() {
        MonitorBlockEntity owner = getDisplayDataOwner();
        return owner == this ? radarInfos : owner.getRadarInfos();
    }

    @Override
    public List<MonitorRadarSnapshot> getRadarSnapshots() {
        List<RadarDisplayInfo> infos = getRadarInfos();

        if (infos.isEmpty()) {
            return List.of();
        }

        return infos.stream().map(RadarDisplayInfo::toApiSnapshot).toList();
    }

    public List<RadarDisplayInfo> getRunningRadarInfos() {
        MonitorBlockEntity owner = getDisplayDataOwner();

        if (owner != this) {
            return owner.getRunningRadarInfos();
        }

        if (radarInfos.isEmpty()) return List.of();
        List<RadarDisplayInfo> running = new ArrayList<>();
        for (RadarDisplayInfo info : radarInfos) {
            if (shouldDisplayRadarInfo(info)) running.add(info);
        }
        return List.copyOf(running);
    }

    @Override
    public List<MonitorRadarSnapshot> getRunningRadarSnapshots() {
        List<RadarDisplayInfo> running = getRunningRadarInfos();

        if (running.isEmpty()) {
            return List.of();
        }

        return running.stream().map(RadarDisplayInfo::toApiSnapshot).toList();
    }

    private boolean shouldDisplayRadarInfo(RadarDisplayInfo info) {
        if (info.running()) {
            return true;
        }

        if (!info.displayProfile().typeId().equals(RadarDisplayProfiles.SKY.typeId())) {
            return false;
        }

        IRadar radar = resolveRadar(info.pos());
        return radar instanceof SkyRadarBlockEntity skyRadar && skyRadar.isAssembled();
    }

    // Basics

    public BlockPos getControllerPos() {

        if (controller == null || namesForeignScreen()) return worldPosition;
        return controller;
    }


    public int getSize() {
        return namesForeignScreen() ? 1 : radius;
    }

    /**
     * Copy tools also copy the position of the original's main block. Using it would change the original's
     * screen and network, so a copy counts as a single monitor until it is repaired. The client keeps
     * showing what the server sent.
     */
    private boolean namesForeignScreen() {
        return controller != null && level instanceof ServerLevel
                && getBlockState().hasProperty(MonitorBlock.FACING)
                && !MonitorMultiBlockHelper.contains(controller, getBlockState().getValue(MonitorBlock.FACING), radius, worldPosition);
    }

    /** Whether this block was copied from the same screen, and does not belong to a screen here yet. */
    boolean isCopyOfSameScreen(MonitorBlockEntity other) {
        return namesForeignScreen() && other.namesForeignScreen()
                && controller.equals(other.controller) && radius == other.radius;
    }

    /** Size of the screen this block was copied from. */
    int getCopiedSize() {
        return radius;
    }

    public void setControllerPos(BlockPos newController, int size) {
        if (level instanceof ServerLevel sl) {
            BlockPos oldController = getControllerPos();

            if (!oldController.equals(newController)) {
                NetworkData.get(sl).retargetEndpoint(sl.dimension(), oldController, newController);
                ARADData.get(sl).updateMonitorPosition(sl.dimension(), oldController, newController);
            }
        }

        this.controller = newController;
        this.radius = size;
        setChanged();
        sendData();
    }


    public boolean isController() {
        return worldPosition.equals(getControllerPos());
    }


    public MonitorBlockEntity getController() {
        if (isController()) return this;
        if (level != null && level.getBlockEntity(controller) instanceof MonitorBlockEntity controllerBe)
            return controllerBe;
        return this;
    }

    private MonitorBlockEntity getDisplayDataOwner() {
        if (isController() || level == null) {
            return this;
        }

        BlockPos controllerPos = getControllerPos();

        if (!level.hasChunkAt(controllerPos)) {
            return this;
        }

        if (level.getBlockEntity(controllerPos) instanceof MonitorBlockEntity owner && owner.isController()) {
            return owner;
        }

        return this;
    }

    @Override
    protected AABB createRenderBoundingBox() {
        return super.createRenderBoundingBox().inflate(10);
    }

    public Collection<RadarTrack> getTracks() {
        MonitorBlockEntity owner = getDisplayDataOwner();
        return owner == this ? cachedTracks : owner.getTracks();
    }

    public float getRange() {
        float range = 0f;
        for (RadarDisplayInfo info : radarInfos) {
            range = Math.max(range, info.range());
        }
        return range;
    }

    @Nullable
    public Vec3 getRadarCenterPos() {
        if (radarPos == null || level == null) return null;
        return PhysicsHandler.getWorldVec(level, radarPos);
    }


    // Targeting


    public Vec3 getTargetPos(TargetingConfig targetingConfig) {
        AtomicReference<Vec3> targetPos = new AtomicReference<>();

        if (selectedEntity != null) {
            targetPos.set(AutoTargetingHelper.resolveSelectedTargetPos(selectedEntity, getController().getTracks()));
        }

        if (targetPos.get() == null)
            selectedEntity = null;
        else if (AutoTargetingHelper.isInSafeZone(targetPos.get(), safeZones, level))
            return null;

        return targetPos.get();
    }

    // Safe zones


    public boolean isInSafeZone(Vec3 pos) {
        return AutoTargetingHelper.isInSafeZone(pos, safeZones, level);
    }

    public void addSafeZone(BlockPos startPos, BlockPos endPos) {
        MonitorBlockEntity owner = getController();
        owner.safeZones.add(SafeZone.between(level, startPos, endPos));
        owner.syncSafeZones();
    }

    public void showSafeZone() {
        if (level == null || !level.isClientSide) {
            return;
        }

        Client.showSafeZone(getController());
    }

    @OnlyIn(Dist.CLIENT)
    private static final class Client {
        static void showSafeZone(MonitorBlockEntity be) {
            if (be.level == null) {
                return;
            }
            for (SafeZone safeZone : be.safeZones) {
                AABB worldBounds = safeZone.worldBounds(be.level);
                if (worldBounds == null) {
                    continue;
                }
                net.createmod.catnip.outliner.Outliner.getInstance().showAABB(safeZone, worldBounds)
                        .colored(0x383b42)
                        .withFaceTextures(com.simibubi.create.AllSpecialTextures.CHECKERED, com.simibubi.create.AllSpecialTextures.HIGHLIGHT_CHECKERED)
                        .lineWidth(1 / 16f);
            }
        }
    }

    public boolean tryRemoveAABB(BlockPos pos) {
        if (level == null) {
            return false;
        }

        MonitorBlockEntity owner = getController();
        SubLevelAccess clickedSubLevel = Mods.SABLE.isLoaded() ? SableUtils.getShipManagingPos(level, pos) : null;
        Vec3 worldPosition = clickedSubLevel == null ? Vec3.atCenterOf(pos) : SableUtils.getWorldVec(level, pos);
        boolean removed = owner.safeZones.removeIf(safeZone -> safeZone.contains(level, worldPosition));

        if (removed) {
            owner.syncSafeZones();
        }

        return removed;
    }

    public void clearSafeZones() {
        MonitorBlockEntity owner = getController();
        if (owner.safeZones.isEmpty()) {
            return;
        }
        owner.safeZones.clear();
        owner.syncSafeZones();
    }

    private void syncSafeZones() {
        safeZoneSyncPending = true;
        setChanged();
        sendData();

        if (level instanceof ServerLevel serverLevel) {
            pushSafeZonesToFilterer(serverLevel);
        }
    }

    private void pushSafeZonesToFilterer(ServerLevel serverLevel) {
        if (!isController()) {
            return;
        }

        NetworkData.Group group = getNetworkGroup(serverLevel);
        if (group == null) {
            return;
        }

        BlockPos filtererPos = group.key.filtererPos();
        if (serverLevel.getBlockEntity(filtererPos) instanceof NetworkFiltererBlockEntity filterer) {
            filterer.updateSafeZones(safeZones);
            safeZoneSyncPending = false;
        }
    }

    // -------------------------------------------------
    // NBT sync

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(tag, registries, clientPacket);

        if (tag.contains("Controller")) {
            controller = NbtUtils.readBlockPos(tag, "Controller").orElse(null);
        }

        // if the packet explicitly says "no radar", i clear the cached radarPos
        if (clientPacket && tag.contains("HasRadarPos", Tag.TAG_BYTE) && !tag.getBoolean("HasRadarPos")) {
            radarPos = null;
            radar = null;
            radarCache.clear();
            radarInfos = List.of();
        } else if (tag.contains("radarPos")) {
            radarPos = NbtUtils.readBlockPos(tag, "radarPos").orElse(null);
        }

        if (clientPacket && tag.contains("Radars", Tag.TAG_LIST)) {
            radarInfos = readRadarInfos(tag.getList("Radars", Tag.TAG_COMPOUND));
            radarPos = radarInfos.isEmpty() ? null : radarInfos.get(0).pos();
            radar = null;
            radarCache.clear();
        }

        if (clientPacket && tag.contains("RwrContacts", Tag.TAG_LIST)) {
            rwrInfos = readRwrInfos(tag.getList("RwrContacts", Tag.TAG_COMPOUND));
        }

        selectedRwrSource = tag.contains("SelectedRwrSource", Tag.TAG_STRING)
                ? tag.getString("SelectedRwrSource")
                : null;
        if (!clientPacket) {
            selectedRwrRadarPos = NbtUtils.readBlockPos(tag, "SelectedRwrRadarPos").orElse(null);
            selectedRwrPos = NbtUtils.readBlockPos(tag, "SelectedRwrPos").orElse(null);
        }

        selectedEntity = clientPacket && tag.contains("SelectedEntity", Tag.TAG_STRING) ? tag.getString("SelectedEntity") : null;
        aradLinked = tag.getBoolean("AradLinked");
        hoveredEntity = clientPacket && tag.contains("HoveredEntity", Tag.TAG_STRING) ? tag.getString("HoveredEntity") : null;

        filter = tag.contains("Filter", Tag.TAG_COMPOUND)
                ? DetectionConfig.fromTag(tag.getCompound("Filter"))
                : DetectionConfig.DEFAULT;

        radius = tag.contains("Size", Tag.TAG_INT) ? tag.getInt("Size") : 1;
        splitContactSuppressed = tag.getBoolean("SplitContactSuppressed");

        if (clientPacket && tag.contains("tracks", Tag.TAG_COMPOUND)) {
            cachedTracks = RadarTrackUtil.deserializeListNBT(tag.getCompound("tracks"));
        }

        readSafeZones(tag);
    }

    private int getMonitorSyncIntervalTicks(ServerLevel level) {
        int interval = 5;

        NetworkData.Group group = getNetworkGroup(level);

        if (group == null) {
            return interval;
        }

        for (NetworkData.RadarEndpoint endpoint : group.getRadarEndpoints()) {
            BlockEntity be = level.getBlockEntity(endpoint.pos());

            if (!(be instanceof MonitorSyncIntervalProvider provider)) {
                continue;
            }

            interval = Math.min(interval, Math.max(1, provider.getMonitorSyncIntervalTicks()));
        }

        return interval;
    }


    private void readSafeZones(CompoundTag tag) {
        safeZones.clear(); // IMPORTANT: avoid duplicates on every packet
        ListTag safeZonesTag = tag.getList("SafeZones", Tag.TAG_COMPOUND);

        for (int i = 0; i < safeZonesTag.size(); i++) {
            CompoundTag safeZoneTag = safeZonesTag.getCompound(i);
            safeZones.add(SafeZone.load(level, safeZoneTag));
        }
    }

    // assumes serialized NBT isnt modified after being attached to a packet
    private CompoundTag getCachedNetworkTracksTag() {
        long gameTime = level == null ? Long.MIN_VALUE : level.getGameTime();

        if (lastSerializedTracksTag == null || lastSerializedTracksSource != cachedTracks || lastSerializedTracksGameTime != gameTime) {

            lastSerializedTracksTag = RadarTrackUtil.serializeNBTList(cachedTracks);
            lastSerializedTracksSource = cachedTracks;
            lastSerializedTracksGameTime = gameTime;
        }

        return lastSerializedTracksTag;
    }

    private CompoundTag getCachedFilterTag() {
        if (lastSerializedFilterTag == null || !filter.equals(lastSerializedFilter)) {
            lastSerializedFilterTag = filter.toTag();
            lastSerializedFilter = new DetectionConfig(
                    filter.player(),
                    filter.sable(),
                    filter.contraption(),
                    filter.mob(),
                    filter.projectile(),
                    filter.animal(),
                    filter.item(),
                    List.copyOf(filter.blacklistPlayers()),
                    List.copyOf(filter.whitelistPlayers()),
                    List.copyOf(filter.blacklistSable()),
                    List.copyOf(filter.whitelistSable())
            );
        }

        return lastSerializedFilterTag.copy();
    }

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(tag, registries,clientPacket);

        if (controller != null) tag.put("Controller", NbtUtils.writeBlockPos(controller));
        if (clientPacket) {
            if (selectedEntity != null) tag.putString("SelectedEntity", selectedEntity);
            if (hoveredEntity != null) tag.putString("HoveredEntity", hoveredEntity);
        }
        if (selectedRwrSource != null) tag.putString("SelectedRwrSource", selectedRwrSource);
        tag.putBoolean("AradLinked", aradLinked);
        tag.putInt("Size", radius);
        tag.putBoolean("SplitContactSuppressed", splitContactSuppressed);

        if (clientPacket) {
            tag.putBoolean("HasRadarPos", radarPos != null);

            if (radarPos != null) tag.put("radarPos", NbtUtils.writeBlockPos(radarPos));

            tag.put("Radars", writeRadarInfos());
            tag.put("RwrContacts", writeRwrInfos());
            tag.put("Filter", getCachedFilterTag());
            tag.put("tracks", getCachedNetworkTracksTag());
        } else {
            if (selectedRwrRadarPos != null) {
                tag.put("SelectedRwrRadarPos", NbtUtils.writeBlockPos(selectedRwrRadarPos));
            }
            if (selectedRwrPos != null) {
                tag.put("SelectedRwrPos", NbtUtils.writeBlockPos(selectedRwrPos));
            }
            if (level instanceof ServerLevel slevel) {
                if (getNetworkGroup(slevel) == null) {
                    if (radarPos != null) tag.put("radarPos", NbtUtils.writeBlockPos(radarPos));
                    tag.put("Filter", getCachedFilterTag());
                }
            }
        }

        tag.put("SafeZones", saveSafeZones());
    }

    private ListTag writeRadarInfos() {
        ListTag list = new ListTag();
        for (RadarDisplayInfo info : radarInfos) {
            CompoundTag tag = new CompoundTag();
            tag.put("Pos", NbtUtils.writeBlockPos(info.pos()));
            tag.putDouble("CenterX", info.center().x);
            tag.putDouble("CenterY", info.center().y);
            tag.putDouble("CenterZ", info.center().z);
            tag.putFloat("Range", info.range());
            tag.putBoolean("Running", info.running());
            RadarDisplayProfile profile = info.displayProfile();
            tag.putString("RadarTypeId", profile.typeId().toString());
            tag.putString("RadarSweepStyle", profile.sweepStyle().name());
            tag.putBoolean("RadarLockCapable", profile.lockCapable());
            tag.putBoolean("RadarRenderRelative", profile.renderRelativeToMonitor());
            tag.putFloat("GlobalAngle", info.globalAngle());
            tag.putFloat("AngularSpeed", info.angularSpeed());
            tag.putLong("AngleSnapshotTime", info.angleSnapshotTime());
            tag.putFloat("FovDegrees", info.fovDegrees());
            tag.putFloat("LocalAngleDegrees", info.localAngleDegrees());
            if (info.sourceSublevelId() != null) {
                tag.putUUID("SourceSublevelId", info.sourceSublevelId());
            }
            if (info.direction() != null) tag.putString("Direction", info.direction().getName());
            if (info.ownedLockedTargetId() != null && info.ownedLockedTargetPos() != null) {
                tag.putString("OwnedLockedTargetId", info.ownedLockedTargetId());
                tag.putDouble("OwnedTargetX", info.ownedLockedTargetPos().x);
                tag.putDouble("OwnedTargetY", info.ownedLockedTargetPos().y);
                tag.putDouble("OwnedTargetZ", info.ownedLockedTargetPos().z);
            }

            CompoundTag monitorDataTag = new CompoundTag();

            for (Map.Entry<ResourceLocation, CompoundTag> entry : info.data().entries().entrySet()) {
                monitorDataTag.put(entry.getKey().toString(), entry.getValue());
            }

            if (!monitorDataTag.isEmpty()) {
                tag.put("MonitorData", monitorDataTag);
            }

            MonitorExtensionState extensionState = info.extensionState();

            tag.putInt("MonitorWidth", extensionState.monitorWidth());
            tag.putInt("MonitorHeight", extensionState.monitorHeight());
            tag.putBoolean("Synthetic", extensionState.synthetic());

            list.add(tag);
        }
        return list;
    }

    private static RadarDisplayProfile readRadarDisplayProfile(
            CompoundTag tag
    ) {
        if (tag.contains("RadarTypeId", Tag.TAG_STRING)) {
            ResourceLocation typeId = ResourceLocation.tryParse(tag.getString("RadarTypeId"));

            if (typeId == null) {
                typeId = RadarDisplayProfiles.GENERIC.typeId();
            }

            RadarSweepStyle sweepStyle = RadarSweepStyle.NONE;

            if (tag.contains("RadarSweepStyle", Tag.TAG_STRING)) {
                try {
                    sweepStyle = RadarSweepStyle.valueOf(tag.getString("RadarSweepStyle"));
                } catch (IllegalArgumentException ignored) {}
            }

            return new RadarDisplayProfile(typeId, sweepStyle, tag.getBoolean("RadarLockCapable"), tag.getBoolean("RadarRenderRelative"));
        }

        // Old monitor packet/save compatibility.
        String legacyType = tag.getString("Type");

        RadarDisplayProfile base = switch (legacyType) {
            case "spinning" -> RadarDisplayProfiles.GROUND;
            case "sky" -> RadarDisplayProfiles.SKY;
            case "nonspinning" -> RadarDisplayProfiles.AIRBORNE;
            case "sonar" -> RadarDisplayProfiles.SONAR;
            default -> RadarDisplayProfiles.GENERIC;
        };

        boolean renderRelative = !tag.contains("RenderRelative", Tag.TAG_BYTE) || tag.getBoolean("RenderRelative");
        return new RadarDisplayProfile(base.typeId(), base.sweepStyle(), base.lockCapable(), renderRelative);
    }

    private List<RadarDisplayInfo> readRadarInfos(ListTag list) {
        List<RadarDisplayInfo> infos = new ArrayList<>();

        for (int i = 0; i < list.size(); i++) {
            CompoundTag tag = list.getCompound(i);
            BlockPos pos = NbtUtils.readBlockPos(tag, "Pos").orElse(null);
            if (pos == null) continue;
            net.minecraft.core.Direction direction = null;

            if (tag.contains("Direction", Tag.TAG_STRING)) {
                direction = net.minecraft.core.Direction.byName(tag.getString("Direction"));
            }

            RadarDisplayProfile profile = readRadarDisplayProfile(tag);
            MonitorRadarData monitorData = MonitorRadarData.empty();

            if (tag.contains("MonitorData", Tag.TAG_COMPOUND)) {
                CompoundTag monitorDataTag = tag.getCompound("MonitorData");
                Map<ResourceLocation, CompoundTag> entries = new LinkedHashMap<>();

                for (String key : monitorDataTag.getAllKeys()) {
                    ResourceLocation id = ResourceLocation.tryParse(key);

                    if (id == null || !monitorDataTag.contains(key, Tag.TAG_COMPOUND)) {
                        continue;
                    }

                    entries.put(id, monitorDataTag.getCompound(key));
                }

                monitorData = new MonitorRadarData(entries);
            }

            int monitorWidth = tag.contains("MonitorWidth", Tag.TAG_INT) ? tag.getInt("MonitorWidth") : 1;
            int monitorHeight = tag.contains("MonitorHeight", Tag.TAG_INT) ? tag.getInt("MonitorHeight") : 1;

            boolean synthetic = tag.contains("Synthetic", Tag.TAG_BYTE) && tag.getBoolean("Synthetic");
            MonitorExtensionState extensionState = new MonitorExtensionState(monitorWidth, monitorHeight, synthetic, monitorData);

            infos.add(new RadarDisplayInfo(
                    pos,
                    new Vec3(tag.getDouble("CenterX"), tag.getDouble("CenterY"), tag.getDouble("CenterZ")),
                    tag.getFloat("Range"),
                    tag.getBoolean("Running"),
                    profile,
                    tag.getFloat("GlobalAngle"),
                    tag.getFloat("AngularSpeed"),
                    tag.getLong("AngleSnapshotTime"),
                    tag.contains("FovDegrees", Tag.TAG_FLOAT) ? tag.getFloat("FovDegrees") : 360.0F,
                    direction,
                    tag.contains("OwnedLockedTargetId", Tag.TAG_STRING) ? tag.getString("OwnedLockedTargetId") : null,
                    tag.contains("OwnedTargetX", Tag.TAG_DOUBLE) ? new Vec3(
                            tag.getDouble("OwnedTargetX"),
                            tag.getDouble("OwnedTargetY"),
                            tag.getDouble("OwnedTargetZ")
                    ) : null,
                    monitorData,
                    extensionState,
                    tag.contains("LocalAngleDegrees", Tag.TAG_FLOAT) ? tag.getFloat("LocalAngleDegrees") : Float.NaN,
                    tag.hasUUID("SourceSublevelId") ? tag.getUUID("SourceSublevelId") : null
            ));
        }
        return List.copyOf(infos);
    }

    private ListTag writeRwrInfos() {
        ListTag list = new ListTag();

        for (RwrDisplayInfo info : rwrInfos) {
            CompoundTag tag = new CompoundTag();
            tag.putString("SourceId", info.sourceId() == null ? "" : info.sourceId());
            tag.putString("RadarTypeId", info.radarTypeId() == null ? RadarRwrTypes.GROUND.toString() : info.radarTypeId().toString());
            tag.putFloat("BearingDegrees", info.bearingDegrees());
            tag.putFloat("RadiusOffset", info.radiusOffset());
            tag.putBoolean("WithinRadarRange", info.withinRadarRange());
            tag.putBoolean("ExactLocked", info.exactLocked());
            tag.putBoolean("PrimaryThreat", info.primaryThreat());
            tag.putBoolean("Engaged", info.engaged());
            tag.putBoolean("Friendly", info.friendly());
            list.add(tag);
        }

        return list;
    }

    private List<RwrDisplayInfo> readRwrInfos(ListTag list) {
        List<RwrDisplayInfo> infos = new ArrayList<>();

        for (int i = 0; i < list.size(); i++) {
            CompoundTag tag = list.getCompound(i);
            ResourceLocation radarTypeId = RadarRwrTypes.GROUND;
            String rawTypeId = tag.getString("RadarTypeId");

            if (!rawTypeId.isBlank()) {
                ResourceLocation parsed = ResourceLocation.tryParse(rawTypeId);

                if (parsed != null) {
                    radarTypeId = parsed;
                }
            } else {
                // Legacy enum migration
                String legacyType = tag.getString("RadarType");

                if (!legacyType.isBlank()) {
                    try {
                        RadarType oldType = RadarType.valueOf(legacyType);

                        radarTypeId = switch (oldType) {
                            case SKY -> RadarRwrTypes.SKY;
                            case AIRBORNE -> RadarRwrTypes.AIRBORNE;
                            case GROUND -> RadarRwrTypes.GROUND;
                        };
                    } catch (IllegalArgumentException ignored) {
                        radarTypeId = RadarRwrTypes.GROUND;
                    }
                }
            }

            infos.add(new RwrDisplayInfo(
                    tag.getString("SourceId"),
                    radarTypeId,
                    tag.getFloat("BearingDegrees"),
                    tag.getFloat("RadiusOffset"),
                    tag.getBoolean("WithinRadarRange"),
                    tag.getBoolean("ExactLocked"),
                    tag.getBoolean("PrimaryThreat"),
                    tag.getBoolean("Engaged"),
                    tag.getBoolean("Friendly")
            ));
        }

        return List.copyOf(infos);
    }


    public SubLevelAccess getShip(){
        return SableUtils.getShipManagingPos(level, worldPosition);
    }



    private @NotNull ListTag saveSafeZones() {
        ListTag safeZonesTag = new ListTag();
        for (SafeZone safeZone : safeZones) {
            safeZonesTag.add(safeZone.save());
        }
        return safeZonesTag;
    }

    public String getHoveredEntity() { return hoveredEntity; }
    public String getSelectedEntity() { return selectedEntity; }

    public @Nullable String getHoveredRwrSource() {
        return hoveredRwrSource;
    }

    public void setHoveredRwrSource(@Nullable String sourceId) {
        hoveredRwrSource = sourceId;
    }

    public @Nullable String getSelectedRwrSource() {
        return selectedRwrSource;
    }

    @Nullable BlockPos getSelectedRwrRadarPos() {
        return selectedRwrRadarPos;
    }

    @Nullable BlockPos getSelectedRwrPos() {
        return selectedRwrPos;
    }

    void setRwrSelectionState(String sourceId, BlockPos radarPos, BlockPos rwrPos) {
        selectedRwrSource = sourceId;
        selectedRwrRadarPos = radarPos.immutable();
        selectedRwrPos = rwrPos.immutable();
    }

    void clearRwrSelectionState() {
        selectedRwrSource = null;
        selectedRwrRadarPos = null;
        selectedRwrPos = null;
    }
}
