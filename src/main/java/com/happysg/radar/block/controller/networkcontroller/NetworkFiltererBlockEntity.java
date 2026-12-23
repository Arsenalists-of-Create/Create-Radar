package com.happysg.radar.block.controller.networkcontroller;

import com.happysg.radar.api.controller.RadarAimController;
import com.happysg.radar.api.radar.RadarDetectionConfigurable;
import com.happysg.radar.api.radar.RadarDetectionSettings;
import com.happysg.radar.api.radar.rwr.RadarRwrEmitter;
import com.happysg.radar.api.radar.rwr.RadarRwrEvaluation;
import com.happysg.radar.api.radar.rwr.RadarRwrTarget;
import com.happysg.radar.api.tracking.RadarContact;
import com.happysg.radar.api.tracking.RadarSource;
import com.happysg.radar.api.network.RadarNetworkApi;
import com.happysg.radar.block.arad.aradnetworks.RadarContactRegistry;
import com.happysg.radar.block.arad.jammer.DirectionalJammingService;
import com.happysg.radar.block.behavior.networks.CopiedPositionCheck;
import com.happysg.radar.block.behavior.networks.NetworkData;
import com.happysg.radar.block.behavior.networks.SafeZone;
import com.happysg.radar.block.behavior.networks.WeaponFiringControl;
import com.happysg.radar.block.behavior.networks.WeaponNetworkRuntime;
import com.happysg.radar.block.behavior.networks.config.AutoTargetingHelper;
import com.happysg.radar.block.behavior.networks.config.DetectionConfig;
import com.happysg.radar.block.behavior.networks.config.IdentificationConfig;
import com.happysg.radar.block.behavior.networks.config.TargetingConfig;
import com.happysg.radar.block.controller.pitch.AutoPitchControllerBlockEntity;
import com.happysg.radar.block.controller.yaw.AutoYawControllerBlockEntity;
import com.happysg.radar.block.radar.track.RadarContactTrackAdapter;
import com.happysg.radar.block.radar.track.RadarTrack;
import com.happysg.radar.block.arad.rwr.RwrContactEvaluation;
import com.happysg.radar.block.arad.rwr.RwrTargetReference;
import com.happysg.radar.block.radar.track.RadarTrackUtil;
import com.happysg.radar.compat.Mods;
import com.happysg.radar.compat.cbc.CannonUtil;
import com.happysg.radar.compat.create.CreateSchematicLinkPersistence;
import com.happysg.radar.compat.sable.SableAssemblyRegistry;
import com.happysg.radar.compat.sable.SableDataLinkRelocation;
import com.happysg.radar.compat.sable.SableLinkPersistence;
import com.happysg.radar.compat.sable.SableNetworkFiltererAccess;
import com.happysg.radar.compat.vs2.PhysicsHandler;
import com.happysg.radar.config.RadarConfig;
import com.happysg.radar.item.binos.Binoculars;
import com.happysg.radar.block.radar.behavior.IRadar;
import com.happysg.radar.block.radar.track.TrackCategory;
import com.simibubi.create.api.contraption.transformable.TransformableBlockEntity;
import com.simibubi.create.api.schematic.nbt.PartialSafeNBT;
import com.simibubi.create.content.contraptions.StructureTransform;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import net.neoforged.neoforge.items.ItemStackHandler;
import org.slf4j.Logger;
import rbasamoyai.createbigcannons.cannon_control.contraption.AbstractMountedCannonContraption;

import javax.annotation.Nullable;
import java.util.*;

public class NetworkFiltererBlockEntity extends BlockEntity implements PartialSafeNBT, TransformableBlockEntity {
    public record ChaffSuppression(String targetId, long untilTick) {}
    private static final String NBT_INVENTORY = "Inventory";
    private static final String NBT_SLOT_NBT  = "SlotNbt";
    private static final String NBT_SAFE_ZONES = "SafeZones";
    private static final Logger LOGGER = LogUtils.getLogger();
    private long nextRadarCallbackWarningTick = Long.MIN_VALUE;

    // Legacy keys (for backwards compatibility with old saves)
    private static final String LEGACY_INV = "inv";
    private static final String LEGACY_SLOT_TAGS = "slotTags";
    private static final int SLOT_DETECTION = 0;
    private static final int SLOT_IDENT     = 1;
    private static final int SLOT_TARGETING = 2;

    private boolean selectedWasAuto = false;

    @Nullable
    private String autoUnloadedTargetId = null;

    @Nullable
    private String autoUnengageableTargetId = null;
    private long autoUnengageableSinceTick = Long.MIN_VALUE;

    private long autoUnloadedSinceTick = Long.MIN_VALUE;

    @Nullable
    private String autoInvalidTargetId = null;
    private long autoInvalidSinceTick = Long.MIN_VALUE;

    @Nullable
    private String autoVisibleTargetId = null;

    private long autoVisibleSinceTick = Long.MIN_VALUE;

    @Nullable
    private String autoTimedOutTargetId = null;

    private long autoTimedOutUntilTick = Long.MIN_VALUE;

    private long suppressAutoUntilTick = 0L;
    private static final int MANUAL_CLEAR_COOLDOWN_TICKS = 20;

    private @Nullable String chaffSuppressedTargetId;
    private long chaffSuppressedUntilTick;
    private @Nullable String chaffAutoIgnoredTargetId;

    private long vsLoadedCacheUntilTick = -1;
    private final Map<UUID, Boolean> vsLoadedCache = new HashMap<>();

    private  TargetingConfig targeting = TargetingConfig.DEFAULT;
    private List<SafeZone> safeZones = new ArrayList<>();
    private BlockPos lastKnownPos = BlockPos.ZERO;
    /** Moving tools may place the new block a moment before they remove the old one. */
    private static final int COPY_CONFIRM_TICKS = 40;
    private final CopiedPositionCheck copiedPositionCheck = new CopiedPositionCheck();
    private int copiedTicks;
    private List<RadarTrack> cachedTracks = List.of();
    @Nullable
    private String autoLimitRejectedTargetId;
    private long autoLimitRejectedUntilTick = Long.MIN_VALUE;
    private DetectionConfig detectionCache = DetectionConfig.DEFAULT;
    private long lastContactRefreshTick = Long.MIN_VALUE;
    public @Nullable RadarTrack activeTrackCache;
    private long compassTrackValidationTick = Long.MIN_VALUE;
    private @Nullable String compassTrackValidationId;
    private @Nullable RadarTrack compassTrackValidationResult;
    @Nullable
    private CompoundTag pendingCreateSchematicSnapshot;

    private List<AutoPitchControllerBlockEntity> endpointCache = List.of();
    private long endpointCacheUntilTick = -1;
    private long endpointCacheSignature = Long.MIN_VALUE;


    private @Nullable String lastPushedTrackId = null;
    private @Nullable TrackCategory lastPushedTrackCategory = null;
    private int lastPushedCfgHash = 0;
    private long lastPushedSafeZonesHash = 0;
    private long lastPushedJammingToken = Long.MIN_VALUE;
    private boolean endpointRepushRequired = true;

    public void onWeaponTopologyChanged() {
        endpointCache = List.of();
        endpointCacheUntilTick = -1;
        endpointCacheSignature = Long.MIN_VALUE;
        endpointRepushRequired = true;
        setChanged();
    }

    public static void tick(Level level, BlockPos pos, BlockState state, NetworkFiltererBlockEntity be) {
        if (!(level instanceof ServerLevel sl)) return;
        if (level.isClientSide) return;

        NetworkData data = NetworkData.get(sl);

        if (!be.lastKnownPos.equals(pos)) {
            if (!be.relocateNetworkIfNeeded(sl)) {
                if (data.getGroup(sl.dimension(), be.lastKnownPos) != null && !be.isConfirmedCopy(sl)) {
                    return;
                }

                be.lastKnownPos = pos.immutable();
                be.setChanged();
            }
        }

        NetworkData.Group group = data.getOrCreateGroup(sl.dimension(), pos);
        if (sl.getGameTime() % 5 == 0 && data.reconcileContactLinks(sl, group)) {
            be.onWeaponTopologyChanged();
            be.applyFiltersToNetwork();
        }

        String selectedId = data.getSelectedTargetId(group);
        boolean chaffEnded = be.updateChaffState(sl.getGameTime(), selectedId);

        if (Mods.SABLE.isLoaded() && selectedId != null && !be.isChaffSuppressed(selectedId)) {
            Optional<UUID> selectedShipId = parseUuid(selectedId);

            if (selectedShipId.isPresent() && SableNetworkFiltererAccess.isShipLoaded(sl, selectedShipId.get())) {
                if (sl.getGameTime() % 10 == 0) {
                    RadarContactRegistry.markLocked(sl, selectedShipId.get(), 10);
                }

                if (sl.getGameTime() % 5 == 0) {
                    be.markExactLocksForSelectedShip(sl, group, selectedShipId.get());
                }
            }
        }

        if (!chaffEnded && sl.getGameTime() % 5 != 0) return;
        be.headlessTick(sl);
    }

    private boolean isVsShipStillLoaded(ServerLevel sl, @Nullable RadarTrack track) {
        if (!Mods.SABLE.isLoaded()) return true;
        if (track == null) return true;

        if (track.isSynthetic()) return true;
        if (track.trackCategory() != TrackCategory.SABLE) return true;

        String id = track.getId();
        if (id == null) return false;

        UUID shipId;
        try {
            shipId = UUID.fromString(id);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
        long now = sl.getGameTime();

        if (now > vsLoadedCacheUntilTick) {
            vsLoadedCache.clear();
            vsLoadedCacheUntilTick = now + 10;
        }

        Boolean cached = vsLoadedCache.get(shipId);
        if (cached != null) return cached;

        boolean loaded = SableNetworkFiltererAccess.isShipLoaded(sl, shipId);
        vsLoadedCache.put(shipId, loaded);
        return loaded;
    }

    private boolean isSelectedTrackStale(ServerLevel sl, RadarTrack track) {
        if (track.isSynthetic()) return false;
        if (!isVsShipStillLoaded(sl, track)) return true;

        if (!isEntityBackedCategory(track.trackCategory())) return false;

        UUID entityId;
        try {
            entityId = UUID.fromString(track.getId());
        } catch (IllegalArgumentException ignored) {
            return false;
        }

        Entity entity = sl.getEntity(entityId);
        return entity == null || !entity.isAlive();
    }

    private static boolean isEntityBackedCategory(TrackCategory category) {
        return switch (category) {
            case PLAYER, HOSTILE, MOB, ANIMAL, PROJECTILE, MISSILE, ITEM, CONTRAPTION -> true;
            default -> false;
        };
    }

    private boolean isConfirmedCopy(ServerLevel level) {
        if (copiedPositionCheck.check(level, lastKnownPos, NetworkFiltererBlockEntity.class) != CopiedPositionCheck.Result.COPIED) {
            copiedTicks = 0;
            return false;
        }
        return ++copiedTicks >= COPY_CONFIRM_TICKS;
    }

    private boolean relocateNetworkIfNeeded(ServerLevel level) {
        if (lastKnownPos == null || lastKnownPos.equals(worldPosition)) {
            return false;
        }

        // In an unloaded chunk the original may still be there. The tick finds out.
        if (!level.isLoaded(lastKnownPos) || level.getBlockEntity(lastKnownPos) instanceof NetworkFiltererBlockEntity) {
            return false;
        }

        NetworkData data = NetworkData.get(level);

        if (data.getGroup(level.dimension(), lastKnownPos) == null) {
            return false;
        }

        if (!data.updateFiltererPosition(level, lastKnownPos, worldPosition)) {
            return false;
        }

        lastKnownPos = worldPosition.immutable();
        endpointCacheUntilTick = -1;
        endpointRepushRequired = true;
        setChanged();

        return true;
    }

    private void headlessTick(ServerLevel sl) {
        NetworkData data = NetworkData.get(sl);
        NetworkData.Group group = data.getGroup(sl.dimension(), worldPosition);
        if (group == null) return;

        selectedWasAuto = group.selectedWasAuto;
        targeting = readTargetingFromSlot();


        // resolve radar
        List<RadarSource> radars = getRunningRadarSources(sl, group);
        refreshContactCache(sl, group, radars);

        if (radars.isEmpty()) {
            cachedTracks = List.of();
            activeTrackCache = null;

            if (group.selectedTargetId != null) {
                selectedWasAuto = false;
                applySelectedTarget(
                        sl,
                        data,
                        group,
                        null,
                        false
                );
            }

            return;
        }

        // resolve current selected track from group.selectedTargetId
        RadarTrack selected = resolveSelectedTrack(group.selectedTargetId);
        if (isChaffSuppressed(group.selectedTargetId)) {
            activeTrackCache = null;
            return;
        }

        if (selected != null && selectedWasAuto && selected.isFriendly()) {
            List<RadarTrack> alternatives = cachedTracks.stream()
                    .filter(track -> track != null
                            && !track.isFriendly()
                            && !Objects.equals(track.getId(), selected.getId()))
                    .toList();

            RadarTrack replacement = targeting.autoTarget() ? pickAutoTarget_PerCannon(sl, alternatives, safeZones) : null;
            applySelectedTarget(sl, data, group, replacement, replacement != null);
            return;
        }

        if (selected != null && isSelectedTrackStale(sl, selected)) {
            if (targeting.autoTarget()) {
                dropOrReselectAuto(sl, data, group);
            } else {
                applySelectedTarget(sl, data, group, null, false);
            }
            return;
        }

        // If a selected track disappeared, immediately try the next valid candidate while auto-targeting is enabled.
        if (group.selectedTargetId != null && selected == null) {
            if (targeting.autoTarget()) {
                dropOrReselectAuto(sl, data, group);
            } else {
                applySelectedTarget(sl, data, group, null, false);
            }
            return;
        }

        if (selected != null && selected.position() != null && AutoTargetingHelper.isInSafeZone(selected.position(), safeZones, sl)) {
            if (selectedWasAuto && targeting.autoTarget()) {
                dropOrReselectAuto(sl, data, group);
            } else {
                applySelectedTarget(sl, data, group, null, false);
            }

            return;
        }

        if (selected != null) {
            TargetingConfig cfg = targeting != null ? targeting : TargetingConfig.DEFAULT;

            if (selectedWasAuto && !cfg.test(selected.trackCategory())) {
                if (cfg.autoTarget()) {
                    dropOrReselectAuto(sl, data, group);
                } else {
                    applySelectedTarget(sl, data, group, null, false);
                }
                return;
            }

            if (selectedWasAuto && !cfg.autoTarget()) {
                selectedWasAuto = false;
                applySelectedTarget(sl, data, group, null, false);
                return;
            }

            if (selectedWasAuto && cfg.autoTarget() && AutoTargetingHelper.exceedsUnderwaterDepthLimit(sl, selected)) {
                dropOrReselectAuto(sl, data, group);
                return;
            }

            if (selectedWasAuto && cfg.autoTarget()) {
                List<AutoTargetWeapon> endpoints = getAutoTargetWeapons(sl);

                boolean checkVisibility = RadarConfig.server().autoTargetDropInvalidTargets.get();
                boolean cycleVisibleTargets = RadarConfig.server().autoTargetCycleVisibleTargets.get();
                boolean checkLos = cfg.lineOfSight() && (checkVisibility || cycleVisibleTargets);

                boolean hasLoadedWeapon = false;
                boolean hasVisibleWeapon = !checkLos;

                for (AutoTargetWeapon endpoint : endpoints) {
                    if (!hasResolvableAutoShot(sl, endpoint)) {
                        continue;
                    }

                    hasLoadedWeapon = true;

                    if (checkLos && !hasVisibleWeapon) {
                        boolean sableShip = selected.trackCategory() == TrackCategory.SABLE && "Sable:ship".equals(selected.entityType());
                        if (sableShip || (endpoint.control() != null && endpoint.control().hasLineOfSightTo(selected, true))) {
                            hasVisibleWeapon = true;
                        }
                    }

                    if (!checkLos || hasVisibleWeapon) {
                        break;
                    }
                }

                int unloadDelay = RadarConfig.server().autoTargetUnloadedDropDelaySeconds.get();
                if (unloadDelay >= 0 && !endpoints.isEmpty() && !hasLoadedWeapon) {
                    long now = sl.getGameTime();
                    String selectedId = selected.getId();

                    if (!Objects.equals(autoUnloadedTargetId, selectedId)) {
                        autoUnloadedTargetId = selectedId;
                        autoUnloadedSinceTick = now;
                    }

                    if (now - autoUnloadedSinceTick >= unloadDelay * 20L) {
                        applySelectedTarget(sl, data, group, null, false);
                        return;
                    }
                } else {
                    autoUnloadedTargetId = null;
                    autoUnloadedSinceTick = Long.MIN_VALUE;
                }

                if (checkVisibility && hasLoadedWeapon && sl.getGameTime() % 20L == 0L) {
                    List<AutoTargetWeapon> availableWeapons = new ArrayList<>();

                    for (AutoTargetWeapon endpoint : endpoints) {
                        if (hasResolvableAutoShot(sl, endpoint)) {
                            availableWeapons.add(endpoint);
                        }
                    }

                    if (!availableWeapons.isEmpty()) {
                        boolean canEngage = anyCannonCanEngage(sl, availableWeapons, selected, cfg.lineOfSight(), new IdentityHashMap<>());

                        if (canEngage) {
                            autoUnengageableTargetId = null;
                            autoUnengageableSinceTick = Long.MIN_VALUE;

                        } else {
                            long now = sl.getGameTime();
                            String selectedId = selected.getId();

                            if (!Objects.equals(autoUnengageableTargetId, selectedId)) {
                                autoUnengageableTargetId = selectedId;
                                autoUnengageableSinceTick = now;
                            }

                            long dropDelayTicks = RadarConfig.server().autoTargetDropDelaySeconds.get() * 20L;
                            if (now - autoUnengageableSinceTick >= dropDelayTicks) {

                                autoLimitRejectedTargetId = selectedId;
                                autoLimitRejectedUntilTick = now + 40L;

                                List<RadarTrack> alternatives = cachedTracks.stream()
                                        .filter(track -> track != null && !Objects.equals(track.getId(), selectedId))
                                        .toList();

                                RadarTrack replacement = pickAutoTarget_PerCannon(sl, alternatives, safeZones);

                                applySelectedTarget(sl, data, group, replacement, replacement != null);
                                return;
                            }
                        }
                    }

                } else if (!checkVisibility || !hasLoadedWeapon) {
                    autoUnengageableTargetId = null;
                    autoUnengageableSinceTick = Long.MIN_VALUE;
                }

                Vec3 selectedPos = selected.position();
                boolean invalidTarget = checkVisibility
                        && (selectedPos == null || AutoTargetingHelper.isInSafeZone(selectedPos, safeZones, sl) || (cfg.lineOfSight()
                        && hasLoadedWeapon
                        && !hasVisibleWeapon)
                );

                if (invalidTarget) {
                    long now = sl.getGameTime();

                    autoVisibleTargetId = null;
                    autoVisibleSinceTick = Long.MIN_VALUE;
                    String selectedId = selected.getId();

                    if (!Objects.equals(autoInvalidTargetId, selectedId)) {
                        autoInvalidTargetId = selectedId;
                        autoInvalidSinceTick = now;
                    }

                    long elapsed = now - autoInvalidSinceTick;

                    if (elapsed >= 20L) {
                        List<RadarTrack> alternatives = cachedTracks.stream().filter(track -> track != null && !Objects.equals(track.getId(), selectedId)).toList();

                        RadarTrack replacement = pickAutoTarget_PerCannon(sl, alternatives, safeZones);

                        if (replacement != null) {
                            applySelectedTarget(sl, data, group, replacement, true);
                            return;
                        }
                    }

                    long dropDelayTicks = RadarConfig.server().autoTargetDropDelaySeconds.get() * 20L;

                    if (elapsed >= dropDelayTicks) {
                        applySelectedTarget(sl, data, group, null, false);
                        return;
                    }

                } else {
                    autoInvalidTargetId = null;
                    autoInvalidSinceTick = Long.MIN_VALUE;

                    if (cycleVisibleTargets
                            && hasLoadedWeapon
                            && hasVisibleWeapon
                            && selectedPos != null) {

                        long now = sl.getGameTime();
                        String selectedId = selected.getId();

                        if (!Objects.equals(autoVisibleTargetId, selectedId)) {
                            autoVisibleTargetId = selectedId;
                            autoVisibleSinceTick = now;
                        }

                        long timeoutTicks = RadarConfig.server().autoTargetDropDelaySeconds.get() * 20L;

                        if (now - autoVisibleSinceTick >= timeoutTicks) {

                            autoTimedOutTargetId = selectedId;
                            autoTimedOutUntilTick = now + timeoutTicks;

                            RadarTrack replacement = pickAutoTarget_PerCannon(sl, cachedTracks, safeZones);

                            applySelectedTarget(sl, data, group, replacement, replacement != null);
                            return;
                        }

                    } else {
                        autoVisibleTargetId = null;
                        autoVisibleSinceTick = Long.MIN_VALUE;
                    }
                }
            }
        }

        if (selected != null
                && selectedWasAuto
                && targeting.autoTarget()) {

            boolean hasConfirmedWeapon = false;
            boolean hasPendingWeapon = false;
            boolean hasReachableWeapon = false;

            for (AutoTargetWeapon endpoint : getAutoTargetWeapons(sl)) {
                if (!hasResolvableAutoShot(sl, endpoint)) {
                    continue;
                }

                WeaponFiringControl control = endpoint.control();

                if (control == null) {
                    hasPendingWeapon = true;
                    continue;
                }

                Boolean reachable =
                        control.getAutoAimLimitReachability(
                                selected.getId(),
                                sl.getGameTime()
                        );

                if (reachable == null) {
                    hasPendingWeapon = true;
                    continue;
                }

                hasConfirmedWeapon = true;

                if (reachable) {
                    hasReachableWeapon = true;
                    break;
                }
            }


            if (hasConfirmedWeapon && !hasReachableWeapon && !hasPendingWeapon) {
                autoLimitRejectedTargetId = selected.getId();
                autoLimitRejectedUntilTick = sl.getGameTime() + 40L;

                List<RadarTrack> alternatives = cachedTracks.stream().filter(track -> track != null && !Objects.equals(track.getId(), selected.getId())).toList();
                RadarTrack replacement = pickAutoTarget_PerCannon(sl, alternatives, safeZones);
                applySelectedTarget(sl, data, group, replacement, replacement != null);
                return;
            }
        }

        if (selected == null) {
            long now = sl.getGameTime();
            if (now < suppressAutoUntilTick) {
                activeTrackCache = null;
                pushToEndpoints(null);
                return;
            }

            RadarTrack picked = pickAutoTarget_PerCannon(sl, cachedTracks, safeZones);
            if (picked != null) {
                selectedWasAuto = true;
                applySelectedTarget(sl, data, group, picked, true);
            }
            return;
        }

        // Once acquired, retain automatic targets while they are outside the
        // current mount limits. Controllers track the nearest legal boundary
        // and resume normally when the target re-enters the reachable sector.

        TargetingConfig cfg2 = targeting != null ? targeting : TargetingConfig.DEFAULT;

        String newId = selected == null ? null : selected.getId();
        TrackCategory newCategory = selected == null ? null : selected.getTrackCategory();
        int newCfgHash = cfgHash(cfg2);
        long newZonesHash = safeZonesHash(safeZones);

        boolean changed =
                endpointRepushRequired ||
                        !Objects.equals(lastPushedTrackId, newId) ||
                        lastPushedTrackCategory != newCategory ||
                        lastPushedCfgHash != newCfgHash ||
                        lastPushedSafeZonesHash != newZonesHash ||
                        lastPushedJammingToken != jammingToken(selected);

        activeTrackCache = selected;

        if (changed) {
            lastPushedTrackId = newId;
            lastPushedTrackCategory = newCategory;
            lastPushedCfgHash = newCfgHash;
            lastPushedSafeZonesHash = newZonesHash;
            lastPushedJammingToken = jammingToken(selected);
            endpointRepushRequired = false;
            pushToEndpoints(selected);
        } else {
            pushToYawOnlyEndpoints(selected);
            pushToAddonAimControllers(selected);
        }
    }

    private void warnRadarCallbackFailure(ServerLevel level, Object source, String callback, RuntimeException exception) {
        long now = level.getGameTime();

        if (nextRadarCallbackWarningTick != Long.MIN_VALUE && now < nextRadarCallbackWarningTick) {
            return;
        }

        nextRadarCallbackWarningTick = now + 1200L;
        LOGGER.warn("Radar callback {} failed from {} at {}", callback, source.getClass().getName(), worldPosition, exception);
    }

    @Nullable
    private Collection<? extends RadarContact> getContactsSafely(ServerLevel level, RadarSource source) {
        try {
            return source.getContacts();
        } catch (RuntimeException exception) {
            warnRadarCallbackFailure(level, source, "getContacts", exception);
            return null;
        }
    }

    @Nullable
    private RadarTrack toTrackSafely(ServerLevel level, RadarContact contact, long gameTime) {
        try {
            return RadarContactTrackAdapter.toTrack(contact, gameTime);
        } catch (RuntimeException exception) {
            warnRadarCallbackFailure(level, contact, "toTrack", exception);
            return null;
        }
    }

    @Nullable
    private String getContactIdSafely(ServerLevel level, RadarContact contact) {
        if (contact == null) {
            return null;
        }

        try {
            return contact.getId();
        } catch (RuntimeException exception) {
            warnRadarCallbackFailure(level, contact, "getId", exception);
            return null;
        }
    }

    private Set<UUID> getOwnSableSublevels(ServerLevel sl, NetworkData.Group group) {
        if (!Mods.SABLE.isLoaded()) {
            return Set.of();
        }

        Set<UUID> own = new HashSet<>(PhysicsHandler.getConnectedSublevelIds(sl, worldPosition));
        for (NetworkData.RadarEndpoint endpoint : group.getRadarEndpoints()) {
            own.addAll(PhysicsHandler.getConnectedSublevelIds(sl, endpoint.pos()));
        }

        for (BlockPos weaponPos : group.weaponEndpoints) {
            own.addAll(PhysicsHandler.getConnectedSublevelIds(sl, weaponPos));
        }

        return own;
    }

    private void refreshContactCache(ServerLevel sl, NetworkData.Group group, List<RadarSource> radars) {
        long gameTime = sl.getGameTime();
        if (lastContactRefreshTick == gameTime) {
            return;
        }

        detectionCache = DetectionConfig.fromTag(group.detectionTag);
        if (radars.isEmpty()) {
            cachedTracks = List.of();
            lastContactRefreshTick = gameTime;
            return;
        }

        Set<UUID> ownSublevels = getOwnSableSublevels(sl, group);
        LinkedHashMap<String, RadarTrack> merged = new LinkedHashMap<>();
        for (RadarSource radar : radars) {
            Collection<? extends RadarContact> contacts = getContactsSafely(sl, radar);

            if (contacts == null) {
                continue;
            }

            for (RadarContact contact : contacts) {
                RadarTrack track = toTrackSafely(sl, contact, gameTime);

                if (track == null || !detectionCache.test(track)) {
                    continue;
                }

                String id = track.getId();
                if (id == null || id.isBlank()) {
                    continue;
                }

                if (track.trackCategory() == TrackCategory.SABLE && !track.isSynthetic()) {
                    UUID shipId = parseUuid(id).orElse(null);

                    if (shipId != null && ownSublevels.contains(shipId)) {
                        continue;
                    }
                }

                merged.merge(id, track, DirectionalJammingService::preferObservation);
            }
        }

        Collection<RadarTrack> groupedTracks = RadarTrackUtil.groupConnectedSableTracks(sl, merged.values());

        IdentificationConfig identification = readIdentificationFromSlot();
        Set<String> friendlyIds = buildIgnoreList(identification == null ? IdentificationConfig.DEFAULT : identification);

        for (RadarTrack track : groupedTracks) {
            if (track.isFriendly()) {
                continue;
            }

            if (AutoTargetingHelper.isIgnoredByIdentification(track, sl, friendlyIds)) {
                track.setFriendly(true);
            }
        }

        if (group.selectedTargetId != null && Mods.SABLE.isLoaded()) {
            try {
                UUID selectedId = UUID.fromString(group.selectedTargetId);
                String canonicalId = SableAssemblyRegistry.get(sl).groupOf(selectedId).toString();

                if (!canonicalId.equals(group.selectedTargetId) && groupedTracks.stream().anyMatch(track -> canonicalId.equals(track.getId()))) {
                    NetworkData.get(sl).setSelectedTargetId(group, canonicalId);
                }
            } catch (IllegalArgumentException ignored) {}
        }

        cachedTracks = List.copyOf(groupedTracks);
        lastContactRefreshTick = gameTime;
    }

    private List<RadarRwrEmitter> getRunningRwrEmitters(ServerLevel sl, NetworkData.Group group) {
        List<RadarRwrEmitter> emitters = new ArrayList<>();

        for (NetworkData.RadarEndpoint endpoint : group.getRadarEndpoints()) {
            BlockEntity be = sl.getBlockEntity(endpoint.pos());

            if (!(be instanceof RadarRwrEmitter emitter)) {
                continue;
            }

            if (emitter instanceof IRadar) {
                if (emitter.isRwrEmitting()) {
                    emitters.add(emitter);
                }
                continue;
            }

            try {
                if (emitter.isRwrEmitting()) {
                    emitters.add(emitter);
                }
            } catch (RuntimeException exception) {
                warnRadarCallbackFailure(sl, emitter, "isRwrEmitting", exception);
            }
        }

        return List.copyOf(emitters);
    }

    private List<RadarSource> getRunningRadarSources(ServerLevel sl, NetworkData.Group group) {
        List<RadarSource> sources = new ArrayList<>();

        for (NetworkData.RadarEndpoint endpoint : group.getRadarEndpoints()) {
            BlockEntity be = sl.getBlockEntity(endpoint.pos());

            if (be instanceof RadarSource source) {
                try {
                    if (source.isRunning()) sources.add(source);
                } catch (RuntimeException exception) {
                    warnRadarCallbackFailure(sl, source, "isRunning", exception);
                }
            }
        }

        return List.copyOf(sources);
    }

    private @Nullable RadarRwrEvaluation evaluateRwrEmitter(ServerLevel sl, RadarRwrEmitter emitter, RwrTargetReference target) {
        Optional<Vec3> targetPosition = target.resolvePosition(sl);

        if (targetPosition.isEmpty()) {
            return null;
        }

        if (emitter instanceof IRadar radar) {
            RwrContactEvaluation evaluation = radar.evaluateRwrContact(sl, target, target);

            return new RadarRwrEvaluation(
                    evaluation.emitting(),
                    evaluation.detectableByReceiver(),
                    evaluation.lockCapable(),
                    evaluation.lockedOnExactTarget(),
                    evaluation.signalStrength()
            );
        }

        String targetId = null;

        if (target.kind() == RwrTargetReference.Kind.SABLE_SHIP && Mods.SABLE.isLoaded()) {
            targetId = SableNetworkFiltererAccess.resolveShipId(sl, target);
        }

        RadarRwrTarget publicTarget = new RadarRwrTarget(targetPosition.get(), targetId);

        try {
            RadarRwrEvaluation evaluation = emitter.evaluateRwrContact(sl, publicTarget, publicTarget);
            if (evaluation == null) {
                return RadarRwrEvaluation.notEmitting();
            }

            float signalStrength = evaluation.signalStrength();

            if (!Float.isFinite(signalStrength) || signalStrength < 0.0F) {
                return RadarRwrEvaluation.notEmitting();
            }

            return evaluation;

        } catch (RuntimeException exception) {
            warnRadarCallbackFailure(sl, emitter, "evaluateRwrContact", exception);
            return RadarRwrEvaluation.notEmitting();
        }
    }

    public @Nullable String getCommandGuidanceRadarSourceId(ServerLevel sl, UUID shipId) {
        NetworkData.Group group = NetworkData.get(sl).getGroup(sl.dimension(), worldPosition);

        if (group == null) {
            return null;
        }

        String targetId = shipId.toString();

        if (isChaffSuppressed(targetId)) {
            return null;
        }

        RwrTargetReference target = RwrTargetReference.sableShip(shipId);

        RadarRwrEmitter strongestEmitter = null;
        float strongestSignal = Float.NEGATIVE_INFINITY;

        for (RadarRwrEmitter emitter : getRunningRwrEmitters(sl, group)) {
            if (!(emitter instanceof RadarSource source)) {
                continue;
            }

            Collection<? extends RadarContact> contacts = getContactsSafely(sl, source);

            if (contacts == null) {
                continue;
            }

            boolean tracksTarget = false;

            for (RadarContact contact : contacts) {
                String contactId = getContactIdSafely(sl, contact);

                if (targetId.equals(contactId)) {
                    tracksTarget = true;
                    break;
                }
            }

            if (!tracksTarget) {
                continue;
            }

            RadarRwrEvaluation evaluation = evaluateRwrEmitter(sl, emitter, target);

            if (evaluation == null || !evaluation.emitting() || !evaluation.detectable() || !Float.isFinite(evaluation.signalStrength()) || evaluation.signalStrength() < 0.0F) {
                continue;
            }

            if (strongestEmitter == null || evaluation.signalStrength() > strongestSignal) {
                strongestEmitter = emitter;
                strongestSignal = evaluation.signalStrength();
            }
        }

        if (strongestEmitter == null) {
            strongestEmitter = findStrongestLockingRadar(sl, group, target);
        }

        if (strongestEmitter == null) {
            return null;
        }

        try {
            BlockPos emitterPos = strongestEmitter.getRwrEmitterPosition();
            return emitterPos == null ? null : RadarContactRegistry.radarSourceId(sl, emitterPos);
        } catch (RuntimeException exception) {
            if (strongestEmitter instanceof IRadar) {
                throw exception;
            }

            warnRadarCallbackFailure(sl, strongestEmitter, "getRwrEmitterPosition", exception);
            return null;
        }
    }

    private void markExactLocksForSelectedShip(ServerLevel sl, NetworkData.Group group, UUID shipId) {
        for (var member : SableAssemblyRegistry.get(sl).loadedMembers(sl, shipId)) {
            RwrTargetReference target = RwrTargetReference.sableShip(member.getUniqueId());
            RadarRwrEmitter strongestEmitter = findStrongestLockingRadar(sl, group, target);

            if (strongestEmitter == null) {
                continue;
            }

            try {
                UUID emitterId = strongestEmitter.getRwrEmitterId();

                if (emitterId != null) {
                    RadarContactRegistry.markExactLocked(sl, emitterId, target, 10);
                }
            } catch (RuntimeException exception) {
                if (strongestEmitter instanceof IRadar) {
                    throw exception;
                }

                warnRadarCallbackFailure(sl, strongestEmitter, "markExactLock", exception);
            }
        }
    }

    private @Nullable RadarRwrEmitter findStrongestLockingRadar(ServerLevel sl, NetworkData.Group group, RwrTargetReference target) {
        RadarRwrEmitter strongestEmitter = null;

        float strongestSignal = Float.NEGATIVE_INFINITY;

        for (RadarRwrEmitter emitter : getRunningRwrEmitters(sl, group)) {
            if (emitter instanceof IRadar radar && target.kind() == RwrTargetReference.Kind.SABLE_SHIP && target.uuid() != null && PhysicsHandler.getConnectedSublevelIds(sl, radar.getWorldPos()).contains(target.uuid())) {
                continue;
            }

            RadarRwrEvaluation evaluation = evaluateRwrEmitter(sl, emitter, target);
            if (evaluation == null || !evaluation.emitting() || !evaluation.lockCapable() || !Float.isFinite(evaluation.signalStrength()) || evaluation.signalStrength() < 0.0F) {
                continue;
            }

            if (strongestEmitter == null || evaluation.signalStrength() > strongestSignal) {
                strongestEmitter = emitter;
                strongestSignal = evaluation.signalStrength();
            }
        }

        return strongestEmitter;
    }

    private static long jammingToken(@Nullable RadarTrack track) {
        RadarTrack.JammingData jamming = track == null ? null : track.getJammingData();
        return jamming == null ? Long.MIN_VALUE : jamming.sampleToken();
    }

    private @Nullable RadarTrack resolveSelectedTrack(@Nullable String selectedId) {
        if (selectedId == null) return null;
        for (RadarTrack t : cachedTracks) {
            if (t == null) continue;
            if (selectedId.equals(t.getId())) return t;
        }
        return null;
    }

    private static Optional<UUID> parseUuid(String id) {
        try {
            return Optional.of(UUID.fromString(id));
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    private void applySelectedTarget(ServerLevel sl, NetworkData data, NetworkData.Group group, @Nullable RadarTrack track, boolean wasAuto) {
        if (track != null && track.trackCategory() == TrackCategory.SABLE && !track.isSynthetic()) {
            UUID shipId = parseUuid(track.getId()).orElse(null);

            if (shipId != null && getOwnSableSublevels(sl, group).contains(shipId)) {
                track = null;
                wasAuto = false;
            }
        }

        String prev = data.getSelectedTargetId(group);
        String next = track == null ? null : track.getId();

        if (chaffSuppressedTargetId != null && !Objects.equals(chaffSuppressedTargetId, next)) {
            clearChaffState();
        }

        if (!Objects.equals(prev, next) || this.selectedWasAuto != wasAuto) {
            autoInvalidTargetId = null;
            autoInvalidSinceTick = Long.MIN_VALUE;

            autoVisibleTargetId = null;
            autoVisibleSinceTick = Long.MIN_VALUE;

            autoUnloadedTargetId = null;
            autoUnloadedSinceTick = Long.MIN_VALUE;

            autoUnengageableTargetId = null;
            autoUnengageableSinceTick = Long.MIN_VALUE;
        }

        this.selectedWasAuto = next != null && wasAuto;
        group.selectedWasAuto = this.selectedWasAuto;

        data.setSelectedTargetId(group, next);

        if (Mods.SABLE.isLoaded()) {
            if (prev != null && track == null)
                parseUuid(prev).ifPresent(id -> RadarContactRegistry.unLock(sl, id));

            if (track != null && !track.isSynthetic() && track.trackCategory() == TrackCategory.SABLE && !isChaffSuppressed(next))
                parseUuid(track.getId()).ifPresent(id -> RadarContactRegistry.markLocked(sl, id, 10));
        }

        if (isChaffSuppressed(next)) {
            activeTrackCache = null;
            clearChaffEndpoints(sl);
            markPushedTrack(null);
        } else {
            activeTrackCache = track;
            pushToEndpoints(track);
            markPushedTrack(track);
        }
    }

    private void markPushedTrack(@Nullable RadarTrack track) {
        TargetingConfig cfg = targeting != null ? targeting : TargetingConfig.DEFAULT;
        lastPushedTrackId = track == null ? null : track.getId();
        lastPushedTrackCategory = track == null ? null : track.getTrackCategory();
        lastPushedCfgHash = cfgHash(cfg);
        lastPushedSafeZonesHash = safeZonesHash(safeZones);
        lastPushedJammingToken = jammingToken(track);
        endpointRepushRequired = false;
    }

    private record AutoTargetWeapon(@Nullable AutoPitchControllerBlockEntity pitch, @Nullable AutoYawControllerBlockEntity yaw, @Nullable WeaponFiringControl control) {}

    private List<AutoTargetWeapon> getAutoTargetWeapons(ServerLevel sl) {
        List<AutoTargetWeapon> result = new ArrayList<>();

        for (AutoPitchControllerBlockEntity pitch : getWeaponEndpointsCached(sl)) {
            pitch.getFiringControl();
            result.add(new AutoTargetWeapon(pitch, null, pitch.firingControl));
        }

        for (AutoYawControllerBlockEntity yaw : getYawOnlyEndpoints(sl)) {
            result.add(new AutoTargetWeapon(null, yaw, yaw.getOrCreateYawOnlyAimControl()));
        }

        return result;
    }

    private boolean hasResolvableAutoShot(ServerLevel sl, AutoTargetWeapon endpoint) {
        WeaponFiringControl control = endpoint.control();

        if (control == null) {
            return false;
        }

        if (control.cannonMount != null) {
            return WeaponFiringControl.hasResolvableShot(control.cannonMount, sl);
        }

        return WeaponFiringControl.hasResolvableShot(control.weapon, sl);
    }

    private boolean autoWeaponCanEngage(ServerLevel sl, AutoTargetWeapon endpoint, RadarTrack track, boolean requireLos, Map<AutoYawControllerBlockEntity, Double> yawRangeCache) {
        if (endpoint.pitch() != null) {
            return endpoint.pitch().canEngageTrack(track, requireLos);
        }

        WeaponFiringControl control = endpoint.control();
        AutoYawControllerBlockEntity yaw = endpoint.yaw();

        if (control == null || yaw == null) {
            return false;
        }

        boolean sableShip = track.trackCategory() == TrackCategory.SABLE && "Sable:ship".equals(track.entityType());
        boolean requireAimLos = requireLos && !sableShip;

        Vec3 aimPoint = control.resolveEngagementAimPoint(sl, track, requireAimLos);
        Vec3 origin = control.getCannonRayStart();
        if (aimPoint == null || origin == null) {
            return false;
        }

        if (control.cannonMount != null) {
            if (!control.canYawAimAtTarget(aimPoint)) {
                return false;
            }

            if (control.cannonMount.getContraption() != null && control.cannonMount.getContraption().getContraption() instanceof AbstractMountedCannonContraption cannon) {
                double range = yawRangeCache.computeIfAbsent(yaw, ignored -> CannonUtil.getMaxProjectileRangeBlocks(cannon, sl));

                if (range > 0.0 && origin.distanceToSqr(aimPoint) > range * range) {
                    return false;
                }
            }

        } else if (!yaw.canPossiblyAimAt(origin, aimPoint)) {
            return false;
        }

        return !requireLos || sableShip || control.hasLineOfSightTo(track, true);
    }

    private boolean anyCannonCanEngage(ServerLevel sl, List<AutoTargetWeapon> endpoints, RadarTrack track, boolean requireLos, Map<AutoYawControllerBlockEntity, Double> yawRangeCache) {
        if (track == null || track.position() == null) {
            return false;
        }

        for (AutoTargetWeapon endpoint : endpoints) {
            if (autoWeaponCanEngage(sl, endpoint, track, requireLos, yawRangeCache)) {
                return true;
            }
        }

        return false;
    }

    private boolean hasTargetConstrainedWeaponEndpoint(List<AutoTargetWeapon> endpoints) {
        for (AutoTargetWeapon endpoint : endpoints) {

            if (endpoint.pitch() != null && endpoint.pitch().canConstrainAutoTargeting()) {
                return true;
            }

            WeaponFiringControl control = endpoint.control();
            if (endpoint.yaw() != null && control != null) {
                if (control.cannonMount != null && control.cannonMount.getContraption() != null && control.getCannonRayStart() != null) {
                    return true;
                }

                if (control.weapon != null && control.weapon.isValid() && control.weapon.isAssembled() && control.getCannonRayStart() != null) {
                    return true;
                }
            }
        }

        return false;
    }

    private List<AutoYawControllerBlockEntity> getYawOnlyEndpoints(ServerLevel sl) {
        NetworkData data = NetworkData.get(sl);
        NetworkData.Group group = data.getGroup(sl.dimension(), worldPosition);

        if (group == null) {
            return List.of();
        }

        WeaponNetworkRuntime runtime = WeaponNetworkRuntime.get(sl);
        List<AutoYawControllerBlockEntity> result = new ArrayList<>();

        for (BlockPos pos : data.getWeaponEndpoints(group)) {
            if (!worldPosition.equals(data.getFiltererForEndpoint(sl.dimension(), pos))) {
                continue;
            }

            if (!(sl.getBlockEntity(pos) instanceof AutoYawControllerBlockEntity yaw)) {
                continue;
            }

            var weaponGroup = runtime.getWeaponGroupViewFromEndpoint(pos);
            if (weaponGroup == null
                    || weaponGroup.pitchPos() != null
                    || !pos.equals(weaponGroup.yawPos())
                    || !weaponGroup.mountPos().equals(
                    runtime.getMountForController(pos))) {
                continue;
            }

            result.add(yaw);
        }

        return result;
    }

    private void pushToYawOnlyEndpoints(@Nullable RadarTrack track) {
        if (!(level instanceof ServerLevel sl)) {
            return;
        }

        for (AutoYawControllerBlockEntity yaw : getYawOnlyEndpoints(sl)) {
            yaw.setAndAcquireYawOnlyTrack(track, targeting, safeZones);
        }
    }

    private void pushToEndpoints(@Nullable RadarTrack track) {
        TargetingConfig cfg = targeting != null ? targeting : TargetingConfig.DEFAULT;
        this.activeTrackCache = track;
        List<AutoPitchControllerBlockEntity> entities = (level instanceof ServerLevel sl) ? getWeaponEndpointsCached(sl) : List.of();
        for (AutoPitchControllerBlockEntity pitch : entities) {

            pitch.setAndAcquireTrack(track, cfg);
            pitch.setSafeZones(safeZones);
        }
        pushToYawOnlyEndpoints(track);
        pushToAddonAimControllers(track);
    }

    private void pushToAddonAimControllers(@Nullable RadarTrack track) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }

        NetworkData data = NetworkData.get(serverLevel);
        NetworkData.Group group = data.getGroup(serverLevel.dimension(), worldPosition);

        if (group == null) {
            return;
        }

        for (BlockPos endpointPos : data.getWeaponEndpoints(group)) {
            if (!serverLevel.hasChunkAt(endpointPos)) {
                continue;
            }

            if (!worldPosition.equals(data.getFiltererForEndpoint(serverLevel.dimension(), endpointPos))) {
                continue;
            }

            BlockEntity endpoint = serverLevel.getBlockEntity(endpointPos);
            if (endpoint == null || endpoint.isRemoved()) {
                continue;
            }

            if (endpoint instanceof AutoPitchControllerBlockEntity || endpoint instanceof AutoYawControllerBlockEntity) {
                continue;
            }

            if (endpoint instanceof RadarAimController controller) {
                controller.setContact(track);
            }
        }
    }

    public @Nullable RadarTrack getSelectedTrackForChaff(@Nullable String selectedId) {
        if (selectedId == null) {
            return null;
        }
        if (activeTrackCache != null && selectedId.equals(activeTrackCache.getId())) {
            return activeTrackCache;
        }
        return resolveSelectedTrack(selectedId);
    }

    /**
     * Resolves the selected radar contact to its backing entity or Sable sublevel.
     * The network selection and the live radar track are both validated before a
     * target position is returned, so consumers cannot retain an expired lock.
     */
    public @Nullable Vec3 resolveLiveSelectedTargetPosition() {
        if (!(level instanceof ServerLevel serverLevel)) {
            return null;
        }

        RadarTrack track = resolveLiveSelectedTrackForCompass(serverLevel);
        if (track == null) {
            return null;
        }

        if (track.isSynthetic()) {
            return track.position();
        }

        UUID targetId = parseUuid(track.getId()).orElse(null);
        if (targetId == null) {
            return null;
        }

        if (track.trackCategory() == TrackCategory.SABLE) {
            if (!Mods.SABLE.isLoaded()) {
                return null;
            }

            return SableNetworkFiltererAccess.resolveShipPosition(serverLevel, targetId);
        }

        Entity entity = serverLevel.getEntity(targetId);
        return entity == null || !entity.isAlive() ? null : entity.position();
    }

    private @Nullable RadarTrack resolveLiveSelectedTrackForCompass(ServerLevel serverLevel) {
        NetworkData data = NetworkData.get(serverLevel);
        NetworkData.Group group = data.getGroup(serverLevel.dimension(), worldPosition);
        if (group == null) {
            return null;
        }

        String selectedId = data.getSelectedTargetId(group);
        RadarTrack active = activeTrackCache;
        if (selectedId == null
                || active == null
                || !selectedId.equals(active.getId())
                || isChaffSuppressed(selectedId)) {
            return null;
        }

        long gameTime = serverLevel.getGameTime();
        if (compassTrackValidationTick == gameTime && Objects.equals(compassTrackValidationId, selectedId)) {
            return compassTrackValidationResult;
        }

        RadarTrack liveTrack = null;

        for (RadarSource radar : getRunningRadarSources(serverLevel, group)) {
            Collection<? extends RadarContact> contacts = getContactsSafely(serverLevel, radar);

            if (contacts == null) {
                continue;
            }

            for (RadarContact contact : contacts) {
                if (contact == null) {
                    continue;
                }

                RadarTrack track = toTrackSafely(serverLevel, contact, gameTime);
                if (track == null) {
                    continue;
                }

                if (!selectedId.equals(track.getId())) {
                    if (!Mods.SABLE.isLoaded() || active.trackCategory() != TrackCategory.SABLE || track.trackCategory() != TrackCategory.SABLE || active.isSynthetic() || track.isSynthetic()) {
                        continue;
                    }

                    UUID memberId = parseUuid(track.getId()).orElse(null);

                    if (memberId == null || !selectedId.equals(SableAssemblyRegistry.get(serverLevel).observe(serverLevel, memberId).toString())) {
                        continue;
                    }
                }

                liveTrack = liveTrack == null ? track : DirectionalJammingService.preferObservation(liveTrack, track);
            }
        }

        compassTrackValidationTick = gameTime;
        compassTrackValidationId = selectedId;
        compassTrackValidationResult = liveTrack != null && active.trackCategory() == TrackCategory.SABLE && !active.isSynthetic() ? active : liveTrack;
        return compassTrackValidationResult;
    }

    public boolean isChaffSuppressed(@Nullable String targetId) {
        return level != null
                && targetId != null
                && targetId.equals(chaffSuppressedTargetId)
                && level.getGameTime() < chaffSuppressedUntilTick;
    }

    public @Nullable ChaffSuppression getActiveChaffSuppression() {
        if (!isChaffSuppressed(chaffSuppressedTargetId)) {
            return null;
        }
        return new ChaffSuppression(chaffSuppressedTargetId, chaffSuppressedUntilTick);
    }

    public boolean beginChaffSuppression(String targetId, long untilTick) {
        if (!(level instanceof ServerLevel sl) || targetId == null || targetId.isBlank()) {
            return false;
        }

        NetworkData.Group group = NetworkData.get(sl).getGroup(sl.dimension(), worldPosition);
        if (group == null || !targetId.equals(group.selectedTargetId) || untilTick <= sl.getGameTime()) {
            return false;
        }

        boolean alreadySuppressed = isChaffSuppressed(targetId);
        if (alreadySuppressed && untilTick <= chaffSuppressedUntilTick) {
            return false;
        }

        RadarTrack selected = getSelectedTrackForChaff(targetId);
        chaffSuppressedTargetId = targetId;
        chaffSuppressedUntilTick = Math.max(chaffSuppressedUntilTick, untilTick);
        activeTrackCache = null;
        clearChaffEndpoints(sl);
        markPushedTrack(null);

        if (selected != null && selected.trackCategory() == TrackCategory.SABLE) {
            clearExactLocksForSelectedShip(sl, group, targetId);
        }
        return true;
    }

    /** Clears a lock outright and prevents auto-targeting from immediately reacquiring it. */
    public boolean breakChaffLock(String targetId) {
        if (!(level instanceof ServerLevel sl) || targetId == null || targetId.isBlank()) {
            return false;
        }

        NetworkData data = NetworkData.get(sl);
        NetworkData.Group group = data.getGroup(sl.dimension(), worldPosition);
        if (group == null || !targetId.equals(group.selectedTargetId)) {
            return false;
        }

        chaffAutoIgnoredTargetId = targetId;
        clearChaffState();
        applySelectedTarget(sl, data, group, null, false);
        return true;
    }

    private boolean updateChaffState(long now, @Nullable String selectedId) {
        if (chaffSuppressedTargetId == null) {
            return false;
        }
        if (!Objects.equals(chaffSuppressedTargetId, selectedId) || now >= chaffSuppressedUntilTick) {
            clearChaffState();
            return true;
        }
        return false;
    }

    private void clearChaffState() {
        chaffSuppressedTargetId = null;
        chaffSuppressedUntilTick = 0L;
    }

    private void clearChaffEndpoints(ServerLevel sl) {
        TargetingConfig cfg = targeting != null ? targeting : TargetingConfig.DEFAULT;
        for (AutoPitchControllerBlockEntity pitch : getWeaponEndpointsCached(sl)) {
            pitch.setAndAcquireTrack(null, cfg);
            pitch.setSafeZones(safeZones);
        }
        pushToYawOnlyEndpoints(null);
        pushToAddonAimControllers(null);
    }

    private void clearExactLocksForSelectedShip(ServerLevel sl, NetworkData.Group group, String targetId) {
        UUID shipId;
        try {
            shipId = UUID.fromString(targetId);
        } catch (IllegalArgumentException ignored) {
            return;
        }

        for (var member : SableAssemblyRegistry.get(sl).loadedMembers(sl, shipId)) {
            RwrTargetReference target = RwrTargetReference.sableShip(member.getUniqueId());

            for (NetworkData.RadarEndpoint endpoint : group.getRadarEndpoints()) {
                BlockEntity be = sl.getBlockEntity(endpoint.pos());

                if (be instanceof RadarRwrEmitter emitter) {
                    RadarContactRegistry.clearExactLocked(sl, emitter.getRwrEmitterId(), target);
                }
            }
        }
    }

    private final ItemStackHandler inventory = new ItemStackHandler(3) {
        @Override
        protected void onContentsChanged(int slot) {
            super.onContentsChanged(slot);

            // Keep slotNbt in sync with actual inserted item tags
            updateSlotNbtFromInventory(slot);
            if (level != null && !level.isClientSide) {
                applyFiltersToNetwork();
            }

            setChanged();

            if (level != null) {
                level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 3);
            }
        }

        @Override
        public int getSlotLimit(int slot) {
            return 1;
        }

        @Override
        public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            if (stack == null || stack.isEmpty()) return stack;

            ItemStack one = stack.copy();
            one.setCount(1);

            ItemStack remainder = super.insertItem(slot, one, simulate);
            if (remainder.isEmpty()) {
                ItemStack out = stack.copy();
                out.shrink(1);
                return out;
            }

            return stack;
        }
    };


    private final CompoundTag[] slotNbt = new CompoundTag[3];

    public NetworkFiltererBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
        Arrays.fill(slotNbt, null);
    }

    public void receiveSelectedTargetFromMonitor(@Nullable RadarTrack track, List<SafeZone> safeZones) {
        if (!(level instanceof ServerLevel sl)) return;

        endpointCacheUntilTick = -1;
        if (track != null) {
            chaffAutoIgnoredTargetId = null;
        }

        selectedWasAuto = false;

        NetworkData data = NetworkData.get(sl);
        NetworkData.Group group = data.getOrCreateGroup(sl.dimension(), worldPosition);


        // sets canonical selectedTargetId + pushes to endpoints
        applySelectedTarget(sl, data, group, track, false);

        long now = sl.getGameTime();
        if (track == null) {
            suppressAutoUntilTick = now + MANUAL_CLEAR_COOLDOWN_TICKS;
        } else {
            suppressAutoUntilTick = 0L;
        }
    }

    public void updateSafeZones(@Nullable List<SafeZone> safeZones) {
        List<SafeZone> updated = safeZones == null ? List.of() : List.copyOf(safeZones);
        boolean changed = !this.safeZones.equals(updated);

        if (changed) {
            this.safeZones = new ArrayList<>(updated);
            setChanged();
        }

        endpointCacheUntilTick = -1;
        endpointRepushRequired = true;

        if (level instanceof ServerLevel serverLevel) {
            for (AutoPitchControllerBlockEntity pitch : getWeaponEndpointBlockEntities()) {
                pitch.setSafeZones(this.safeZones);
            }
        }
    }

    public void onBinocularsTriggered(Player player, ItemStack binos, boolean reset) {
        if (!(level instanceof ServerLevel serverLevel)) return;

        BlockPos targetpos = Binoculars.getLastHit(binos);
        if(targetpos == null) return;
        //RadarTrack faketrack = new RadarTrack("binotarget", targetpos.getCenter(), Vec3.ZERO,10, TrackCategory.MISC,"misc",1);
        TargetingConfig cfg = targeting != null ? targeting : TargetingConfig.DEFAULT;

        List<AutoPitchControllerBlockEntity> entities = getWeaponEndpointBlockEntities();
        for (AutoPitchControllerBlockEntity pitch : entities) {
            pitch.setAndAcquirePos(targetpos, cfg,reset);
            pitch.setSafeZones(safeZones);
        }

        selectedWasAuto = false;

        NetworkData.Group group = NetworkData.get(serverLevel).getGroup(serverLevel.dimension(), worldPosition);
        if (group != null) {
            group.selectedWasAuto = false;
        }
    }


    public void dissolveNetwork(ServerLevel level) {
        NetworkData data = NetworkData.get(level);
        if (data == null) return;

        updateSafeZones(List.of());
        data.dissolveNetworkForBrokenController(level, worldPosition);
        data.setDirty();
    }
    private void updateSlotNbtFromInventory(int slot) {
        if (slot < 0 || slot >= inventory.getSlots()) return;

        CompoundTag tag = getCustomDataTag(inventory.getStackInSlot(slot));
        slotNbt[slot] = tag == null || tag.isEmpty() ? null : tag.copy();
    }

    // Compact format: SlotNbt: [ {Slot:0, Tag:{...}}, ... ]
    private void loadSlotNbt(CompoundTag nbt) {
        Arrays.fill(slotNbt, null);

        if (!nbt.contains(NBT_SLOT_NBT, Tag.TAG_LIST))
            return;

        ListTag list = nbt.getList(NBT_SLOT_NBT, Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            int slot = entry.getInt("Slot");
            if (slot < 0 || slot >= slotNbt.length) continue;

            CompoundTag t = entry.getCompound("Tag");
            slotNbt[slot] = t.isEmpty() ? null : t.copy();
        }
    }

    private List<AutoPitchControllerBlockEntity> getWeaponEndpointsCached(
            ServerLevel sl) {

        long now = sl.getGameTime();

        if (now <= endpointCacheUntilTick && endpointCache != null) {
            return endpointCache;
        }

        List<AutoPitchControllerBlockEntity> previous = endpointCache;
        List<AutoPitchControllerBlockEntity> refreshed =
                getWeaponEndpointBlockEntities();

        boolean instancesChanged =
                previous == null
                        || previous.size() != refreshed.size();

        if (!instancesChanged) {
            for (int i = 0; i < refreshed.size(); i++) {
                if (previous.get(i) != refreshed.get(i)) {
                    instancesChanged = true;
                    break;
                }
            }
        }

        endpointCache = refreshed;
        long signature = 1L;

        for (AutoPitchControllerBlockEntity endpoint : endpointCache) {
            signature = 31L * signature + endpoint.getBlockPos().asLong();
        }

        if (signature != endpointCacheSignature || instancesChanged) {
            endpointCacheSignature = signature;
            endpointRepushRequired = true;

            for (AutoPitchControllerBlockEntity pitch : endpointCache) {
                pitch.setSafeZones(safeZones);
            }
        }

        endpointCacheUntilTick = now + 20;
        return endpointCache;
    }

    public List<AutoPitchControllerBlockEntity> getWeaponEndpointBlockEntities() {
        if (!(level instanceof ServerLevel serverLevel))
            return List.of();
        NetworkData data = NetworkData.get(serverLevel);
        NetworkData.Group group = data.getGroup(serverLevel.dimension(), worldPosition);
        if (group == null)
            return List.of();
        Set<BlockPos> pos = data.getWeaponEndpoints(group);
        List<AutoPitchControllerBlockEntity> entities = new ArrayList<>();
        for(BlockPos pos1: pos){
            if(serverLevel.getBlockEntity(pos1) instanceof AutoPitchControllerBlockEntity pitch){
                entities.add(pitch);
            }
        }
        return entities;
    }


    private Set<String> buildIgnoreList(IdentificationConfig config) {
        Set<String> out = new HashSet<>();
        if (config == null) return out;

        for (String name : config.usernames()) {
            if (name == null || name.isBlank()) continue;
            out.add(name.toLowerCase(Locale.ROOT));
        }

        if (config.label() != null && !config.label().isBlank()) {
            out.add(config.label().toLowerCase(Locale.ROOT));
        }

        return out;
    }


    @Nullable
    private RadarTrack pickAutoTarget_PerCannon(ServerLevel sl, Collection<RadarTrack> tracks, List<SafeZone> safeZones) {
        TargetingConfig cfg = targeting != null ? targeting : TargetingConfig.DEFAULT;
        if (!cfg.autoTarget()) return null;

        IdentificationConfig ident = readIdentificationFromSlot();
        if (ident == null) ident = IdentificationConfig.DEFAULT;
        Set<String> ignoreList = buildIgnoreList(ident);

        boolean requireLos = cfg.lineOfSight();
        boolean skipTimedOutTarget = RadarConfig.server().autoTargetCycleVisibleTargets.get() && sl.getGameTime() < autoTimedOutUntilTick;

        // Build list of candidates sorted by distance to FILTERER
        ArrayList<RadarTrack> candidates = new ArrayList<>();
        for (RadarTrack track : tracks) {
            if (track == null) continue;
            if (track.isFriendly()) continue;

            if (skipTimedOutTarget && Objects.equals(track.getId(), autoTimedOutTargetId)) {
                continue;
            }

            if (chaffAutoIgnoredTargetId != null && chaffAutoIgnoredTargetId.equals(track.getId())) continue;
            if (Objects.equals(track.getId(), autoLimitRejectedTargetId) && sl.getGameTime() < autoLimitRejectedUntilTick) continue;

            if (!cfg.test(track.trackCategory())) continue;
            if (!isVsShipStillLoaded(sl, track)) continue;
            if (AutoTargetingHelper.exceedsUnderwaterDepthLimit(sl, track)) continue;

            Vec3 pos = track.position();
            if (pos == null) continue;

            if (AutoTargetingHelper.isIgnoredByIdentification(track, sl, ignoreList)) continue;
            if (AutoTargetingHelper.isInSafeZone(pos, safeZones, sl)) continue;

            candidates.add(track);
        }

        Vec3 filtererPos = worldPosition.getCenter();

        if (Mods.SABLE.isLoaded() && level != null && PhysicsHandler.isBlockInPlotyard(level, worldPosition)) {
            filtererPos = PhysicsHandler.getWorldVec(level, filtererPos);
        }

        final Vec3 sortOrigin = filtererPos;
        candidates.sort(Comparator.comparingDouble(t -> sortOrigin.distanceToSqr(t.position())));

        List<AutoTargetWeapon> allEndpoints = getAutoTargetWeapons(sl);
        List<AutoTargetWeapon> rangeBatchEndpoints = new ArrayList<>();

        for (AutoTargetWeapon endpoint : allEndpoints) {
            if (hasResolvableAutoShot(sl, endpoint)) {
                rangeBatchEndpoints.add(endpoint);
            }
        }

        if (!hasTargetConstrainedWeaponEndpoint(rangeBatchEndpoints)) {
            if (requireLos || (rangeBatchEndpoints.isEmpty() && !allEndpoints.isEmpty())) {
                return null;
            }

            return candidates.isEmpty() ? null : candidates.get(0);
        }

        List<AutoPitchControllerBlockEntity> batchingPitch = new ArrayList<>();
        try {
            for (AutoTargetWeapon endpoint : rangeBatchEndpoints) {
                if (endpoint.pitch() != null) {
                    endpoint.pitch().beginAutoTargetRangeBatch();
                    batchingPitch.add(endpoint.pitch());
                }
            }

            Map<AutoYawControllerBlockEntity, Double> yawRanges = new IdentityHashMap<>();
            for (RadarTrack track : candidates) {
                if (anyCannonCanEngage(sl, rangeBatchEndpoints, track, requireLos, yawRanges)) {
                    return track;
                }
            }

            return null;

        } finally {
            for (AutoPitchControllerBlockEntity pitch : batchingPitch) {
                pitch.endAutoTargetRangeBatch();
            }
        }
    }

    public boolean isSelectedTargetAutomatic() {
        return selectedWasAuto;
    }

    public @Nullable RadarContact getActiveRadarContact() {
        return activeTrackCache;
    }

    public List<RadarTrack> getRadarContacts() {
        if (level instanceof ServerLevel sl) {
            long gameTime = sl.getGameTime();

            if (gameTime % 5 == 0 && lastContactRefreshTick != gameTime) {
                NetworkData.Group group = NetworkData.get(sl).getGroup(sl.dimension(), worldPosition);

                if (group != null) {
                    refreshContactCache(sl, group, getRunningRadarSources(sl, group));
                }
            }
        }

        return cachedTracks;
    }

    private void saveSlotNbt(CompoundTag nbt) {
        ListTag list = new ListTag();

        for (int i = 0; i < slotNbt.length; i++) {
            CompoundTag t = slotNbt[i];
            if (t == null || t.isEmpty()) continue;

            CompoundTag entry = new CompoundTag();
            entry.putInt("Slot", i);
            entry.put("Tag", t.copy());
            list.add(entry);
        }

        if (!list.isEmpty()) {
            nbt.put(NBT_SLOT_NBT, list);
        }
    }

    // Legacy loader: old worlds had { slotTags: {slot0:{}, slot1:{}, ... } }
    private void loadLegacySlotTags(CompoundTag nbt) {
        if (!nbt.contains(LEGACY_SLOT_TAGS, Tag.TAG_COMPOUND))
            return;

        CompoundTag tagsTag = nbt.getCompound(LEGACY_SLOT_TAGS);
        for (int i = 0; i < slotNbt.length; i++) {
            String k = "slot" + i;
            if (tagsTag.contains(k, Tag.TAG_COMPOUND)) {
                CompoundTag t = tagsTag.getCompound(k);
                slotNbt[i] = t.isEmpty() ? null : t.copy();
            }
        }
    }

    @Override
    protected void saveAdditional(CompoundTag nbt, HolderLookup.Provider registries) {
        super.saveAdditional(nbt, registries);

        nbt.put(NBT_INVENTORY, inventory.serializeNBT(registries));
        saveSlotNbt(nbt);
        ListTag zonesTag = new ListTag();
        for (SafeZone zone : safeZones) {
            zonesTag.add(zone.save());
        }
        nbt.put(NBT_SAFE_ZONES, zonesTag);
        nbt.putLong("LastKnownPos", lastKnownPos.asLong());
        if (level instanceof ServerLevel serverLevel) {
            if (Mods.SABLE.isLoaded()) {
                SableLinkPersistence.writeControllerSnapshot(serverLevel, worldPosition, nbt);
            } else {
                CreateSchematicLinkPersistence.writeControllerSnapshot(serverLevel, worldPosition, nbt);
            }
        }
    }

    @Override
    public void writeSafe(CompoundTag nbt, HolderLookup.Provider registries) {
        super.saveAdditional(nbt, registries);
        nbt.put(NBT_INVENTORY, inventory.serializeNBT(registries));
        saveSlotNbt(nbt);

        if (pendingCreateSchematicSnapshot != null) {
            CreateSchematicLinkPersistence.markSchematicCopy(pendingCreateSchematicSnapshot);
            CreateSchematicLinkPersistence.putControllerSnapshot(nbt, pendingCreateSchematicSnapshot);
        } else if (level instanceof ServerLevel serverLevel) {
            CreateSchematicLinkPersistence.writeControllerSnapshot(serverLevel, worldPosition, nbt);
            CompoundTag snapshot = CreateSchematicLinkPersistence.readControllerSnapshot(nbt);
            if (snapshot != null) {
                CreateSchematicLinkPersistence.markSchematicCopy(snapshot);
                CreateSchematicLinkPersistence.putControllerSnapshot(nbt, snapshot);
            }
        }
    }

    @Override
    protected void loadAdditional(CompoundTag nbt, HolderLookup.Provider registries) {
        super.loadAdditional(nbt, registries);

        safeZones = new ArrayList<>();
        if (nbt.contains(NBT_SAFE_ZONES, Tag.TAG_LIST)) {
            ListTag zonesTag = nbt.getList(NBT_SAFE_ZONES, Tag.TAG_COMPOUND);

            for (int i = 0; i < zonesTag.size(); i++) {
                safeZones.add(SafeZone.load(level, zonesTag.getCompound(i)));
            }
        }

        endpointRepushRequired = true;
        lastPushedSafeZonesHash = Long.MIN_VALUE;
        selectedWasAuto = false;
        if (nbt.contains(NBT_INVENTORY, Tag.TAG_COMPOUND)) {
            inventory.deserializeNBT(registries, nbt.getCompound(NBT_INVENTORY));
        } else if (nbt.contains(LEGACY_INV, Tag.TAG_COMPOUND)) {
            inventory.deserializeNBT(registries, nbt.getCompound(LEGACY_INV));
        }

        if (nbt.contains(NBT_SLOT_NBT, Tag.TAG_LIST)) {
            loadSlotNbt(nbt);
        } else {
            loadLegacySlotTags(nbt);
        }

        if (Mods.SABLE.isLoaded() && SableLinkPersistence.isPlacingSchematic()) {
            lastKnownPos = worldPosition;
        } else if (nbt.contains("LastKnownPos", Tag.TAG_LONG)) {
            lastKnownPos = BlockPos.of(nbt.getLong("LastKnownPos"));
        } else {
            lastKnownPos = worldPosition;
        }

        pendingCreateSchematicSnapshot = null;

        boolean sableSnapshot = Mods.SABLE.isLoaded() && SableLinkPersistence.isPlacingSchematic();
        CompoundTag snapshot = sableSnapshot ? SableLinkPersistence.readControllerSnapshot(nbt) : CreateSchematicLinkPersistence.readControllerSnapshot(nbt);
        boolean schematicCopy = snapshot != null && (sableSnapshot || CreateSchematicLinkPersistence.restorationMode(snapshot) == NetworkData.RestorationMode.SCHEMATIC_COPY);

        if (schematicCopy) {
            if (sableSnapshot) {
                CreateSchematicLinkPersistence.markSchematicCopy(snapshot);
            }

            pendingCreateSchematicSnapshot = snapshot;
            lastKnownPos = worldPosition;
        }

        for (int i = 0; i < inventory.getSlots(); i++) {
            updateSlotNbtFromInventory(i);
        }
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = new CompoundTag();
        saveAdditional(tag, registries);
        return tag;
    }

    @Override
    public void transform(BlockEntity blockEntity, StructureTransform transform) {
        if (pendingCreateSchematicSnapshot == null) return;
        CompoundTag tag = new CompoundTag();
        CreateSchematicLinkPersistence.putControllerSnapshot(tag, pendingCreateSchematicSnapshot);
        CreateSchematicLinkPersistence.transformControllerSnapshot(tag, transform);
        pendingCreateSchematicSnapshot = CreateSchematicLinkPersistence.readControllerSnapshot(tag);
    }

    @Nullable
    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
    @Nullable
    private static CompoundTag getCustomDataTag(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;

        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null || data.isEmpty()) return null;

        return data.copyTag();
    }

    public void onSableMovedFrom(BlockPos oldPos) {
        if (!(level instanceof ServerLevel serverLevel) || oldPos == null || oldPos.equals(worldPosition)) {
            return;
        }

        NetworkData data = NetworkData.get(serverLevel);
        if (data.getGroup(serverLevel.dimension(), oldPos) == null) {
            return;
        }

        lastKnownPos = oldPos.immutable();
        setChanged();

        if (relocateNetworkIfNeeded(serverLevel)) {
            applyFiltersToNetwork();
        }
    }

    @Override
    public void onLoad() {
        super.onLoad();

        for (int i = 0; i < inventory.getSlots(); i++) {
            updateSlotNbtFromInventory(i);
        }

        if (level instanceof ServerLevel sl) {

            BlockPos movedFrom = SableDataLinkRelocation.getPreparedFiltererSource(sl, worldPosition);

            if (movedFrom != null) {
                pendingCreateSchematicSnapshot = null;
                lastKnownPos = movedFrom.immutable();
            }

            if (pendingCreateSchematicSnapshot != null) {
                CompoundTag snapshot = pendingCreateSchematicSnapshot;
                pendingCreateSchematicSnapshot = null;

                if (NetworkData.get(sl).getGroup(sl.dimension(), worldPosition) == null) {
                    if (Mods.SABLE.isLoaded()) {
                        SableLinkPersistence.restoreControllerSnapshot(sl, worldPosition, snapshot);
                    } else {
                        CreateSchematicLinkPersistence.restoreControllerSnapshot(sl, worldPosition, snapshot);
                    }

                    lastKnownPos = worldPosition;
                    setChanged();
                }
            }

            if (!lastKnownPos.equals(worldPosition) && !relocateNetworkIfNeeded(sl) && NetworkData.get(sl).getGroup(sl.dimension(), lastKnownPos) != null) {
                return;
            }

            applyFiltersToNetwork();
        }
    }


    public ItemStackHandler getItemHandler() {
        return inventory;
    }
    public void applyFiltersToNetwork() {
        if (level == null || level.isClientSide) return;
        if (!(level instanceof ServerLevel sl)) return;

        endpointCacheUntilTick = -1;
        endpointRepushRequired = true;

        DetectionConfig detection = readDetectionFromSlot();
        IdentificationConfig ident = readIdentificationFromSlot();
        targeting = readTargetingFromSlot();

        NetworkData data = NetworkData.get(sl);
        NetworkData.Group group = data.getOrCreateGroup(sl.dimension(), worldPosition);

        data.setAllFilters(group, targeting, ident, detection);
        lastContactRefreshTick = Long.MIN_VALUE;

        applyDetectionToRadar(sl, group, detection);
    }

    private void applyDetectionToRadar(
            ServerLevel level,
            NetworkData.Group group,
            DetectionConfig detection
    ) {
        RadarDetectionSettings settings = detection.toApiSettings();

        for (NetworkData.RadarEndpoint endpoint : group.getRadarEndpoints()) {
            BlockEntity be = level.getBlockEntity(endpoint.pos());

            if (be instanceof RadarDetectionConfigurable configurable) {
                configurable.applyRadarDetectionSettings(settings);
            }
        }
    }

    private DetectionConfig readDetectionFromSlot() {
        return readDetectionFromItem(inventory.getStackInSlot(SLOT_DETECTION));
    }

    private static DetectionConfig readDetectionFromItem(ItemStack stack) {
        CompoundTag det = extractConfigCompound(stack, "detection");
        if (det == null) return DetectionConfig.DEFAULT;

        boolean player     = det.contains("player", Tag.TAG_BYTE) ? det.getBoolean("player") : DetectionConfig.DEFAULT.player();
        boolean sable      = det.contains("sable", Tag.TAG_BYTE)
                ? det.getBoolean("sable")
                : (det.contains("vs2", Tag.TAG_BYTE) ? det.getBoolean("vs2") : DetectionConfig.DEFAULT.sable());
        boolean contraption= det.contains("contraption", Tag.TAG_BYTE) ? det.getBoolean("contraption") : DetectionConfig.DEFAULT.contraption();
        boolean mob        = det.contains("mob", Tag.TAG_BYTE) ? det.getBoolean("mob") : DetectionConfig.DEFAULT.mob();
        boolean projectile = det.contains("projectile", Tag.TAG_BYTE) ? det.getBoolean("projectile") : DetectionConfig.DEFAULT.projectile();
        boolean animal     = det.contains("animal", Tag.TAG_BYTE) ? det.getBoolean("animal") : DetectionConfig.DEFAULT.animal();
        boolean item       = det.contains("item", Tag.TAG_BYTE) ? det.getBoolean("item") : DetectionConfig.DEFAULT.item();

        return new DetectionConfig(player, sable, contraption, mob, projectile, animal, item);
    }
    private IdentificationConfig readIdentificationFromSlot() {
        return readIdentificationFromItem(inventory.getStackInSlot(SLOT_IDENT));
    }

    private static IdentificationConfig readIdentificationFromItem(ItemStack stack) {
        CompoundTag root = getCustomDataTag(stack);
        if (root == null) return IdentificationConfig.DEFAULT;

        if (root.contains("Filters", Tag.TAG_COMPOUND)) {
            CompoundTag filters = root.getCompound("Filters");
            if (filters.contains("identification", Tag.TAG_COMPOUND)) {
                return IdentificationConfig.fromTag(filters.getCompound("identification"));
            }
        }

        if (root.contains("identification", Tag.TAG_COMPOUND)) {
            return IdentificationConfig.fromTag(root.getCompound("identification"));
        }

        if (!root.contains("EntriesList", Tag.TAG_LIST)) {
            if (root.contains("IDSTRING", Tag.TAG_STRING))
                return new IdentificationConfig(List.of(), root.getString("IDSTRING"));
            return IdentificationConfig.DEFAULT;
        }

        ListTag entriesTag = root.getList("EntriesList", Tag.TAG_STRING);
        ListTag foeTag = root.getList("FriendOrFoeList", Tag.TAG_BYTE);

        int n = Math.min(entriesTag.size(), foeTag.size());
        if (n <= 0 && !root.contains("IDSTRING", Tag.TAG_STRING))
            return IdentificationConfig.DEFAULT;

        List<String> names = new ArrayList<>(n);

        String label = root.getString("IDSTRING");
        return new IdentificationConfig(names, label);
    }

    private TargetingConfig readTargetingFromSlot() {
        return readTargetingFromItem(inventory.getStackInSlot(SLOT_TARGETING));
    }

    private static TargetingConfig readTargetingFromItem(ItemStack stack) {
        CompoundTag inner = extractConfigCompound(stack, "targeting");
        if (inner == null) return TargetingConfig.DEFAULT;

        boolean player      = inner.contains("player", Tag.TAG_BYTE) ? inner.getBoolean("player") : TargetingConfig.DEFAULT.player();
        boolean contraption = inner.contains("contraption", Tag.TAG_BYTE) ? inner.getBoolean("contraption") : TargetingConfig.DEFAULT.contraption();
        boolean mob         = inner.contains("mob", Tag.TAG_BYTE) ? inner.getBoolean("mob") : TargetingConfig.DEFAULT.mob();
        boolean animal      = inner.contains("animal", Tag.TAG_BYTE) ? inner.getBoolean("animal") : TargetingConfig.DEFAULT.animal();
        boolean projectile  = inner.contains("projectile", Tag.TAG_BYTE) ? inner.getBoolean("projectile") : TargetingConfig.DEFAULT.projectile();
        boolean autoTarget  = inner.contains("autoTarget", Tag.TAG_BYTE) ? inner.getBoolean("autoTarget") : TargetingConfig.DEFAULT.autoTarget();
        boolean los         = inner.contains("lineSight", Tag.TAG_BYTE) ? inner.getBoolean("lineSight") : TargetingConfig.DEFAULT.lineOfSight();
        boolean preferHighArc = inner.contains("preferHighArc", Tag.TAG_BYTE) ? inner.getBoolean("preferHighArc") : TargetingConfig.DEFAULT.preferHighArc();
        return new TargetingConfig(player, contraption, mob, animal, projectile, autoTarget, true, los, preferHighArc);
    }

    @Nullable
    private static CompoundTag extractConfigCompound(ItemStack stack, String key) {
        CompoundTag root = getCustomDataTag(stack);
        if (root == null) return null;

        if (root.contains("Filters", Tag.TAG_COMPOUND)) {
            CompoundTag filters = root.getCompound("Filters");
            if (filters.contains(key, Tag.TAG_COMPOUND)) {
                return filters.getCompound(key);
            }
        }

        if (root.contains(key, Tag.TAG_COMPOUND)) {
            return root.getCompound(key);
        }

        return null;
    }

    private void dropOrReselectAuto(ServerLevel sl, NetworkData data, NetworkData.Group group) {
        RadarTrack picked = pickAutoTarget_PerCannon(sl, cachedTracks, safeZones);
        if (picked != null) {
            selectedWasAuto = true;
            applySelectedTarget(sl, data, group, picked, true);
        } else {
            selectedWasAuto = false;
            applySelectedTarget(sl, data, group, null, false);
        }
    }

    private static int cfgHash(TargetingConfig cfg) {
        return Objects.hash(
                cfg.autoTarget(),
                cfg.lineOfSight(),
                cfg.player(),
                cfg.mob(),
                cfg.animal(),
                cfg.projectile(),
                cfg.contraption(),
                cfg.preferHighArc()
        );
    }

    private static long safeZonesHash(List<SafeZone> zones) {
        long h = 1469598103934665603L;
        for (SafeZone zone : zones) {
            AABB a = zone.bounds();
            h ^= Double.doubleToLongBits(a.minX); h *= 1099511628211L;
            h ^= Double.doubleToLongBits(a.minY); h *= 1099511628211L;
            h ^= Double.doubleToLongBits(a.minZ); h *= 1099511628211L;
            h ^= Double.doubleToLongBits(a.maxX); h *= 1099511628211L;
            h ^= Double.doubleToLongBits(a.maxY); h *= 1099511628211L;
            h ^= Double.doubleToLongBits(a.maxZ); h *= 1099511628211L;
            h ^= Objects.hashCode(zone.subLevelId()); h *= 1099511628211L;
        }
        return h;
    }
}
