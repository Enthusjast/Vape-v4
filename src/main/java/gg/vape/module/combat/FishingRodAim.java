package gg.vape.module.combat;

import gg.vape.Vape;
import gg.vape.config.ClientSettings;
import gg.vape.event.EventHandler;
import gg.vape.event.impl.EventPreTick;
import gg.vape.input.BindSet;
import gg.vape.input.KeyBindingInputState;
import gg.vape.mapping.MappedClasses;
import gg.vape.module.Category;
import gg.vape.module.Mod;
import gg.vape.module.control.SharedModuleControlClaims;
import gg.vape.notification.NotificationType;
import gg.vape.rotation.AdaptiveRotationController;
import gg.vape.rotation.MouseRotationController;
import gg.vape.rotation.RotationControlClaim;
import gg.vape.rotation.RotationManager;
import gg.vape.unmap.ModeOption;
import gg.vape.unmap.ModeSelection;
import gg.vape.utils.MathUtil;
import gg.vape.utils.RotationUtil;
import gg.vape.utils.TimerUtil;
import gg.vape.utils.Vec3d;
import gg.vape.value.BindValue;
import gg.vape.value.BooleanValue;
import gg.vape.value.ModeValue;
import gg.vape.value.NumberValue;
import gg.vape.value.Value;
import gg.vape.wrapper.impl.Entity;
import gg.vape.wrapper.impl.EntityLivingBase;
import gg.vape.wrapper.impl.EntityPlayerMacroBridge;
import gg.vape.wrapper.impl.EntityPlayerSP;
import gg.vape.wrapper.impl.InventoryPlayer;
import gg.vape.wrapper.impl.ItemStack;
import gg.vape.wrapper.impl.Minecraft;
import gg.vape.wrapper.impl.WorldClient;

/**
 * Portfolio of the fishing-rod PvP module: switches to the rod, silently snaps the aim
 * onto the closest target inside the crosshair circle and casts with a real right click.
 * Quick mode restores the previous hotbar slot right after the cast; with quick mode off
 * the module tracks the bobber for three ticks, simulates the remaining flight and either
 * reels in on a hit or re-casts on a miss.
 */
public class FishingRodAim
extends Mod {
    private static final long MODULE_ID = -8337117901292288035L;
    private static final double GRAVITY = 0.05;
    private static final int MAX_TICKS = 200;
    private static final long CAST_COOLDOWN_MS = 300L;
    private static final double HIT_RADIUS = 1.6;
    private static final int SAMPLE_TICKS = 3;

    private static final int PHASE_IDLE = 15;
    private static final int PHASE_SWITCH = 0;
    private static final int PHASE_WAIT_SWITCH = 8;
    private static final int PHASE_CAST_DOWN = 4;
    private static final int PHASE_CAST_UP = 5;
    private static final int PHASE_TRACK_WAIT = 9;
    private static final int PHASE_TRACK_SAMPLE = 10;
    private static final int PHASE_TRACK_DECIDE = 11;
    private static final int PHASE_RETRIEVE_DOWN = 12;
    private static final int PHASE_RETRIEVE_UP = 13;
    private static final int PHASE_RETRY_WAIT = 14;
    private static final int PHASE_WAIT_RESTORE = 16;
    private static final int PHASE_RESTORE = 7;
    private static final int PHASE_REPRESS_DOWN = 18;
    private static final int PHASE_REPRESS_UP = 19;

    private final BooleanValue aimEnabled;
    private final BooleanValue silentAim;
    private final BooleanValue prediction;
    private final BooleanValue targetMobs;
    private final BooleanValue quickMode;
    private final BooleanValue autoRetrieve;
    private final NumberValue range;
    private final NumberValue fov;
    private final NumberValue castSpeed;
    private final NumberValue castDelay;
    private final NumberValue restoreDelay;
    private final NumberValue retries;
    private final NumberValue timeout;
    private final NumberValue rodSlot;
    private final BindValue castKey;
    private final ModeOption headMode;
    private final ModeOption chestMode;
    private final ModeOption feetMode;
    private final ModeValue aimPointMode;
    private final RotationControlClaim rotationClaim = SharedModuleControlClaims.rotation;
    private final TimerUtil timer = new TimerUtil();

    private int phase = PHASE_IDLE;
    private boolean rotationClaimed;
    private int originalHotbarSlot = -1;
    private int waitTicks;
    private int trackTicks;
    private int sampleIndex;
    private int retriesLeft;
    private long lastCastTime;
    private long chainStartTime;
    private double effectiveCastSpeed;
    private float aimPointFactor = 0.5f;
    private double lastPredictX;
    private double lastPredictY;
    private double lastPredictZ;
    private final double[][] trackSamples = new double[SAMPLE_TICKS][3];
    private Entity targetEntity;
    private AdaptiveRotationController rotationController;
    private float aimYaw;
    private float aimPitch;

    public FishingRodAim() {
        super("FishingRodAim", (int)MODULE_ID, Category.COMBAT,
            "Switches to the rod, aims and casts.");
        this.aimEnabled = BooleanValue.create(this, "Aim", true,
            "Aims the fishing rod at the nearest valid target inside the FOV circle before casting");
        this.silentAim = BooleanValue.create(this, "Silent aim", true,
            "Aims without moving your visible view (rotation spoofing through the shared rotation system)");
        this.prediction = BooleanValue.create(this, "Prediction", true,
            "Leads the target with its lateral movement while the bobber is in flight");
        this.targetMobs = BooleanValue.create(this, "Target mobs", false,
            "Also aims at hostile/passive mobs instead of players only");
        this.quickMode = BooleanValue.create(this, "Quick mode", true,
            "After the bobber is thrown - hit or not - the original hotbar slot is restored after the restore delay. "
                + "Turn off to track the bobber, restore on hit and re-cast on miss");
        this.autoRetrieve = BooleanValue.create(this, "Auto retrieve", true,
            "Reels in and re-casts when the bobber would miss, so far targets still get hit (only when quick mode is off)");
        this.range = NumberValue.create(this, "Range", "#.#", "m", 1.0, 6.0, 12.0, 0.5,
            "Maximum distance used to search for a target");
        this.fov = NumberValue.create(this, "FOV", "#", "deg", 1.0, 30.0, 90.0, 1.0,
            "Radius of the target-picking circle around your crosshair (degrees); the target closest to the centre inside the circle is picked");
        this.castSpeed = NumberValue.create(this, "Cast speed", "#.##", "", 0.4, 0.8, 1.0, 0.01,
            "Assumed fishing bobber throw speed used by the trajectory solver.\nLower it if casts fall short, raise it if they overshoot high (the default 0.8 matches modern casts)");
        this.castDelay = NumberValue.create(this, "Cast delay", "#", "ms", 0.0, 0.0, 1000.0, 10.0,
            "Extra delay between switching to the fishing rod and casting (0 = instant)");
        this.restoreDelay = NumberValue.create(this, "Restore delay", "#", "ms", 50.0, 200.0, 2000.0, 10.0,
            "Delay after the bobber is thrown before switching back to the original hotbar slot (quick mode)");
        this.retries = NumberValue.create(this, "Retries", "#", "", 0.0, 2.0, 5.0, 1.0,
            "How many times the module re-casts after a missed bobber before giving up");
        this.timeout = NumberValue.create(this, "Timeout", "#", "ms", 200.0, 1500.0, 5000.0, 50.0,
            "Maximum duration of one cast chain; the module force-restores the slot afterwards (safety net)");
        this.rodSlot = NumberValue.create(this, "Rod slot", "#", "", 0.0, 0.0, 9.0, 1.0,
            "Which hotbar slot holds the rod: 0 = auto (first rod found), 1-9 = that specific slot");
        this.headMode = new ModeOption("Head");
        this.chestMode = new ModeOption("Torso");
        this.feetMode = new ModeOption("Feet");
        this.aimPointMode = ModeValue.create(this, "Aim point",
            "Which part of the target the bobber should be aimed at",
            (ModeSelection)this.chestMode, this.headMode, this.chestMode, this.feetMode);
        this.castKey = new BindValue(this, "Cast key", new CastBindSet(this));
        this.addValue(this.aimEnabled, this.silentAim, this.prediction, this.targetMobs, this.quickMode,
            this.autoRetrieve, this.range, this.fov, this.castSpeed, this.castDelay, this.restoreDelay,
            this.retries, this.timeout, this.rodSlot, this.aimPointMode, this.castKey);
        this.rotationClaim.setPriority(this, 7);
    }

    public void onEnable() {
        this.phase = PHASE_IDLE;
        this.rotationController = null;
        this.rotationClaimed = false;
        this.targetEntity = null;
        this.timer.reset();
    }

    public void onDisable() {
        this.cleanup();
        this.phase = PHASE_IDLE;
    }

    private void triggerCast() {
        if (this.phase != PHASE_IDLE) {
            this.phase = PHASE_REPRESS_DOWN;
            return;
        }
        long now = System.currentTimeMillis();
        if (now - this.lastCastTime < CAST_COOLDOWN_MS) {
            return;
        }
        this.lastCastTime = now;
        this.chainStartTime = now;
        this.phase = PHASE_SWITCH;
        this.originalHotbarSlot = -1;
        this.rotationClaimed = false;
        this.rotationController = null;
        this.targetEntity = null;
        this.waitTicks = 0;
        this.trackTicks = 0;
        this.retriesLeft = (int)this.retries.getValue().doubleValue();
        this.effectiveCastSpeed = Math.max(this.castSpeed.getValue(), 0.01);
        this.timer.reset();
    }

    @EventHandler
    public void onTick(EventPreTick event) {
        if (this.phase == PHASE_IDLE) {
            return;
        }
        EntityPlayerSP player = Minecraft.thePlayer();
        if (player == null || player.isNull() || player.M$src$Z$ff28xj()) {
            this.cleanup();
            this.phase = PHASE_IDLE;
            return;
        }
        if (System.currentTimeMillis() - this.chainStartTime >= (long)this.timeout.getValue().doubleValue()) {
            this.cleanup();
            this.phase = PHASE_IDLE;
            return;
        }
        switch (this.phase) {
            case PHASE_SWITCH: {
                if (!this.switchToRod(player)) break;
                if (this.castDelay.getValue() > 0.0) {
                    this.phase = PHASE_WAIT_SWITCH;
                    break;
                }
                this.aimAndSnap(player);
                break;
            }
            case PHASE_WAIT_SWITCH: {
                if (!this.timer.hasTimeElapsed((long)this.castDelay.getValue().doubleValue())) break;
                this.aimAndSnap(player);
                break;
            }
            case PHASE_CAST_DOWN: {
                if (ClientSettings.isUseItemButtonDown()) {
                    this.cleanup();
                    this.phase = PHASE_IDLE;
                    break;
                }
                KeyBindingInputState.sendUseKeyDown();
                this.phase = PHASE_CAST_UP;
                break;
            }
            case PHASE_CAST_UP: {
                KeyBindingInputState.sendUseKeyUp();
                this.releaseRotation();
                this.timer.reset();
                this.waitTicks = 0;
                this.trackTicks = 0;
                this.sampleIndex = 0;
                if (this.quickMode.getEffectiveValue().booleanValue()) {
                    this.phase = PHASE_WAIT_RESTORE;
                    break;
                }
                if (this.targetEntity != null && !this.targetEntity.isNull() && !this.targetEntity.M$src$Z$ff28xj()) {
                    this.phase = PHASE_TRACK_WAIT;
                    break;
                }
                this.phase = PHASE_WAIT_RESTORE;
                break;
            }
            case PHASE_TRACK_WAIT: {
                Entity hook = this.getOwnBobber(player);
                if (hook != null && !hook.isNull()) {
                    this.recordSample(hook);
                    this.trackTicks = 1;
                    this.phase = PHASE_TRACK_SAMPLE;
                    break;
                }
                if (++this.waitTicks < 40) break;
                this.phase = PHASE_WAIT_RESTORE;
                break;
            }
            case PHASE_TRACK_SAMPLE: {
                Entity hook = this.getOwnBobber(player);
                if (hook != null && !hook.isNull()) {
                    this.recordSample(hook);
                    if (++this.trackTicks < SAMPLE_TICKS) break;
                    this.phase = PHASE_TRACK_DECIDE;
                    break;
                }
                this.phase = PHASE_WAIT_RESTORE;
                break;
            }
            case PHASE_TRACK_DECIDE: {
                this.decideTrackResult(player);
                break;
            }
            case PHASE_RETRIEVE_DOWN: {
                if (!ClientSettings.isUseItemButtonDown()) {
                    KeyBindingInputState.sendUseKeyDown();
                }
                this.phase = PHASE_RETRIEVE_UP;
                break;
            }
            case PHASE_RETRIEVE_UP: {
                KeyBindingInputState.sendUseKeyUp();
                this.timer.reset();
                this.waitTicks = 0;
                this.phase = PHASE_RETRY_WAIT;
                break;
            }
            case PHASE_RETRY_WAIT: {
                EntityPlayerMacroBridge bridge = player.K$src$Lgg_vape_wrapper_impl_EntityPlayerMacroBridge_$1agjn9();
                boolean bobberGone = bridge == null || bridge.isNull();
                if (bobberGone) {
                    if (this.retriesLeft > 0) {
                        --this.retriesLeft;
                        this.timer.reset();
                        this.phase = PHASE_SWITCH;
                        break;
                    }
                    this.phase = PHASE_WAIT_RESTORE;
                    break;
                }
                if (++this.waitTicks < 60) break;
                this.phase = PHASE_WAIT_RESTORE;
                break;
            }
            case PHASE_WAIT_RESTORE: {
                if (!this.timer.hasTimeElapsed((long)this.restoreDelay.getValue().doubleValue())) break;
                this.phase = PHASE_RESTORE;
                break;
            }
            case PHASE_RESTORE: {
                this.restoreSlot();
                this.phase = PHASE_IDLE;
                break;
            }
            case PHASE_REPRESS_DOWN: {
                EntityPlayerMacroBridge bridge = player.K$src$Lgg_vape_wrapper_impl_EntityPlayerMacroBridge_$1agjn9();
                boolean bobberOut = bridge != null && bridge.isNotNull();
                if (bobberOut && !ClientSettings.isUseItemButtonDown()) {
                    KeyBindingInputState.sendUseKeyDown();
                    this.phase = PHASE_REPRESS_UP;
                    break;
                }
                this.cleanup();
                this.phase = PHASE_IDLE;
                break;
            }
            case PHASE_REPRESS_UP: {
                KeyBindingInputState.sendUseKeyUp();
                this.cleanup();
                this.phase = PHASE_IDLE;
                break;
            }
            default: {
                this.cleanup();
                this.phase = PHASE_IDLE;
            }
        }
    }

    private boolean switchToRod(EntityPlayerSP player) {
        int targetHotbarSlot = this.findRodSlot();
        if (targetHotbarSlot == -1) {
            if (Vape.INSTANCE.getNotificationManager() != null) {
                Vape.INSTANCE.getNotificationManager().show("FishingRodAim", "No fishing rod found in the hotbar",
                    NotificationType.WARNING, 2500L);
            }
            this.phase = PHASE_IDLE;
            return false;
        }
        InventoryPlayer inventory = player.V$src$Lgg_vape_wrapper_impl_InventoryPlayer_$erqak6();
        if (inventory.isNull()) {
            this.phase = PHASE_IDLE;
            return false;
        }
        if (this.originalHotbarSlot == -1) {
            this.originalHotbarSlot = inventory.v();
        }
        inventory.g(targetHotbarSlot);
        this.timer.reset();
        return true;
    }

    private void aimAndSnap(EntityPlayerSP player) {
        if (this.aimEnabled.getEffectiveValue().booleanValue()) {
            Entity target = this.selectTarget(player);
            if (target != null && !target.isNull() && !target.M$src$Z$ff28xj()) {
                this.targetEntity = target;
                if (this.computeAim(player, target) && this.tryAcquireRotation()) {
                    this.applyInstantAim(player);
                }
            }
        }
        this.phase = PHASE_CAST_DOWN;
    }

    private void applyInstantAim(EntityPlayerSP player) {
        if (this.silentAim.getEffectiveValue().booleanValue()) {
            AdaptiveRotationController adaptive = new AdaptiveRotationController();
            adaptive.setTargetRotation(this.aimYaw, this.aimPitch);
            adaptive.setCurrentYaw(this.aimYaw);
            adaptive.setCurrentPitch(this.aimPitch);
            adaptive.setTolerance(0.5f);
            adaptive.setRetainAfterCompletion(true);
            this.rotationController = adaptive;
            RotationManager.INSTANCE.setController(adaptive);
        } else {
            player.H(this.aimYaw);
            player.C(this.aimPitch);
        }
    }

    private Entity getOwnBobber(EntityPlayerSP player) {
        try {
            EntityPlayerMacroBridge bridge = player.K$src$Lgg_vape_wrapper_impl_EntityPlayerMacroBridge_$1agjn9();
            if (bridge != null && bridge.isNotNull()) {
                return new Entity(bridge.getObject());
            }
        }
        catch (Exception exception) {
            // ignore
        }
        return null;
    }

    private boolean isBobberHooked(EntityPlayerSP player) {
        try {
            EntityPlayerMacroBridge bridge = player.K$src$Lgg_vape_wrapper_impl_EntityPlayerMacroBridge_$1agjn9();
            if (bridge != null && bridge.isNotNull()) {
                Entity hooked = bridge.r$src$Lgg_vape_wrapper_impl_Entity_$18p7x3h();
                return hooked != null && hooked.isNotNull();
            }
        }
        catch (Exception exception) {
            // ignore
        }
        return false;
    }

    private void recordSample(Entity hook) {
        if (this.sampleIndex < SAMPLE_TICKS) {
            this.trackSamples[this.sampleIndex][0] = hook.z();
            this.trackSamples[this.sampleIndex][1] = hook.N();
            this.trackSamples[this.sampleIndex][2] = hook.h();
        }
        this.sampleIndex = Math.min(this.sampleIndex + 1, SAMPLE_TICKS - 1);
    }

    private void decideTrackResult(EntityPlayerSP player) {
        if (this.isBobberHooked(player)) {
            this.phase = PHASE_RESTORE;
            return;
        }
        Entity target = this.targetEntity;
        if (target == null || target.isNull() || target.M$src$Z$ff28xj()) {
            this.phase = PHASE_WAIT_RESTORE;
            return;
        }
        double bobberX = this.trackSamples[2][0];
        double bobberY = this.trackSamples[2][1];
        double bobberZ = this.trackSamples[2][2];
        double velocityX = (this.trackSamples[2][0] - this.trackSamples[0][0]) / 2.0;
        double velocityY = (this.trackSamples[2][1] - this.trackSamples[0][1]) / 2.0;
        double velocityZ = (this.trackSamples[2][2] - this.trackSamples[0][2]) / 2.0;
        double speed = Math.sqrt(velocityX * velocityX + velocityY * velocityY + velocityZ * velocityZ);
        double measuredHorizontal = Math.sqrt(velocityX * velocityX + velocityZ * velocityZ);
        if (measuredHorizontal > 0.1) {
            this.effectiveCastSpeed = Math.min(1.0, Math.max(0.4, measuredHorizontal));
        }
        double decisionX = target.z() + this.lastPredictX;
        double decisionY = target.N() + (double)(target.f$src$F$fst3ac() * this.aimPointFactor) + this.lastPredictY;
        double decisionZ = target.h() + this.lastPredictZ;
        double miss = speed < 0.02
            ? Math.sqrt(this.square(bobberX - decisionX) + this.square(bobberY - decisionY) + this.square(bobberZ - decisionZ))
            : this.simulateRemainingFlight(bobberX, bobberY, bobberZ, velocityX, velocityY, velocityZ, decisionX, decisionY, decisionZ);
        if (miss <= HIT_RADIUS) {
            this.phase = PHASE_RESTORE;
            return;
        }
        this.phase = this.autoRetrieve.getEffectiveValue().booleanValue() && this.retriesLeft > 0
            ? PHASE_RETRIEVE_DOWN
            : PHASE_WAIT_RESTORE;
    }

    private double simulateRemainingFlight(double x, double y, double z, double vx, double vy, double vz,
            double tx, double ty, double tz) {
        double bestMiss = Double.MAX_VALUE;
        for (int tick = 0; tick < MAX_TICKS; ++tick) {
            x += vx;
            y += vy;
            z += vz;
            vy -= GRAVITY;
            double miss = Math.sqrt(this.square(x - tx) + this.square(y - ty) + this.square(z - tz));
            if (miss < bestMiss) {
                bestMiss = miss;
            }
            if (y < -64.0) break;
        }
        return bestMiss;
    }

    private double square(double value) {
        return value * value;
    }

    private void restoreSlot() {
        if (this.originalHotbarSlot != -1) {
            try {
                EntityPlayerSP player = Minecraft.thePlayer();
                if (player != null && player.isNotNull()) {
                    InventoryPlayer inventory = player.V$src$Lgg_vape_wrapper_impl_InventoryPlayer_$erqak6();
                    if (inventory != null && inventory.isNotNull()) {
                        inventory.g(this.originalHotbarSlot);
                    }
                }
            }
            catch (Exception exception) {
                // ignore
            }
        }
        this.originalHotbarSlot = -1;
        this.targetEntity = null;
    }

    private void cleanup() {
        this.releaseRotation();
        this.restoreSlot();
    }

    private void releaseRotation() {
        if (this.rotationController != null && RotationManager.INSTANCE.getActiveController() == this.rotationController) {
            RotationManager.INSTANCE.releaseController((MouseRotationController)this.rotationController);
        }
        this.rotationController = null;
        if (this.rotationClaimed) {
            this.rotationClaim.release(this);
            this.rotationClaimed = false;
        }
    }

    private boolean tryAcquireRotation() {
        if (!this.silentAim.getEffectiveValue().booleanValue()) {
            return true;
        }
        if (this.rotationClaim.isOwnedBy(this)) {
            this.rotationClaimed = true;
            return true;
        }
        if (this.rotationClaim.acquire(this, true)) {
            this.rotationClaimed = true;
            return true;
        }
        return false;
    }

    private int findRodSlot() {
        try {
            int preferred = (int)this.rodSlot.getValue().doubleValue();
            if (preferred >= 1 && preferred <= 9 && this.isRodAt(preferred - 1)) {
                return preferred - 1;
            }
            for (int hotbarSlot = 0; hotbarSlot < 9; ++hotbarSlot) {
                if (this.isRodAt(hotbarSlot)) {
                    return hotbarSlot;
                }
            }
        }
        catch (Exception exception) {
            // ignore
        }
        return -1;
    }

    private boolean isRodAt(int hotbarSlot) {
        EntityPlayerSP player = Minecraft.thePlayer();
        if (player == null || player.isNull()) {
            return false;
        }
        InventoryPlayer inventory = player.V$src$Lgg_vape_wrapper_impl_InventoryPlayer_$erqak6();
        if (inventory == null || inventory.isNull()) {
            return false;
        }
        ItemStack itemStack = inventory.c(hotbarSlot);
        if (itemStack == null || itemStack.isNull() || itemStack.getObject() == null) {
            return false;
        }
        if (itemStack.getItem().isInstance(MappedClasses.Yi)) {
            return true;
        }
        try {
            String hoverName = itemStack.x();
            if (hoverName != null && hoverName.equalsIgnoreCase("fishing rod")) {
                return true;
            }
            String displayName = itemStack.getItem().getItemStackDisplayName(itemStack);
            if (displayName != null && displayName.equalsIgnoreCase("fishing rod")) {
                return true;
            }
        }
        catch (Exception exception) {
            // ignore
        }
        return false;
    }

    private Entity selectTarget(EntityPlayerSP player) {
        WorldClient world = Minecraft.theWorld();
        if (world == null || world.isNull()) {
            return null;
        }
        boolean mobsAllowed = this.targetMobs.getEffectiveValue().booleanValue();
        double maxRange = this.range.getValue();
        double fovRadius = this.fov.getValue();
        Entity best = null;
        double bestCircle = Double.MAX_VALUE;
        double bestDistance = Double.MAX_VALUE;
        for (Object handle : world.S()) {
            Entity entity = new Entity(handle);
            if (entity == null || entity.isNull()) continue;
            if (!entity.isInstance(MappedClasses.zm)) continue;
            if (entity.isInstance(MappedClasses.z5)) continue;
            if (!mobsAllowed && !entity.isInstance(MappedClasses.Yl)) continue;
            if (entity.M$src$Z$ff28xj()) continue;
            EntityLivingBase living = new EntityLivingBase(handle);
            if (living.w$src$F$15l9epb() <= 0.0f) continue;
            if (Vape.INSTANCE.getFriendManager().isFriend(living)) continue;
            if (Vape.INSTANCE.getClientSettings().isTeammate(player, entity)) continue;
            double distance = player.getDistanceToEntity(entity);
            if (distance < 1.0 || distance > maxRange) continue;
            double circle = this.fovCircleDistance(player, entity.z(),
                entity.N() + (double)(entity.f$src$F$fst3ac() * 0.5f), entity.h());
            if (circle > fovRadius) continue;
            if (!(circle < bestCircle) && (circle != bestCircle || !(distance < bestDistance))) {
                continue;
            }
            bestCircle = circle;
            bestDistance = distance;
            best = entity;
        }
        return best;
    }

    private double fovCircleDistance(EntityPlayerSP player, double targetX, double targetY, double targetZ) {
        float targetYaw = RotationUtil.k(player.z(), player.h(), targetX, targetZ);
        double deltaX = targetX - player.z();
        double deltaY = targetY - player.U();
        double deltaZ = targetZ - player.h();
        double horizontal = Math.sqrt(deltaX * deltaX + deltaZ * deltaZ);
        float targetPitch = (float)(-Math.toDegrees(Math.atan2(deltaY, Math.max(horizontal, 0.001))));
        float yawDelta = MathUtil.wrapAngleTo180(targetYaw - player.J());
        float pitchDelta = targetPitch - player.V();
        return Math.sqrt((double)(yawDelta * yawDelta) + (double)(pitchDelta * pitchDelta));
    }

    private boolean computeAim(EntityPlayerSP player, Entity target) {
        this.aimPointFactor = this.headMode.isSelected() ? 0.9f : (this.feetMode.isSelected() ? 0.15f : 0.5f);
        double flight = this.range.getValue() / this.effectiveCastSpeed;
        Vec3d point = this.predictTargetPosition(player, target, flight);
        float[] rotation = null;
        for (int iteration = 0; iteration < 2; ++iteration) {
            rotation = this.computeRotationTo(player, point.getX(), point.getY(), point.getZ());
            if (Float.isNaN(rotation[1])) {
                return false;
            }
            double horizontal = Math.sqrt(this.square(point.getX() - player.z()) + this.square(point.getZ() - player.h()));
            double cosPitch = Math.abs(Math.cos(Math.toRadians(rotation[1])));
            flight = horizontal / Math.max(this.effectiveCastSpeed * cosPitch, 0.01);
            if (flight <= 0.5) {
                flight = this.range.getValue() / this.effectiveCastSpeed;
            }
            point = this.predictTargetPosition(player, target, flight);
        }
        this.aimYaw = rotation[0];
        this.aimPitch = rotation[1];
        return true;
    }

    private Vec3d predictTargetPosition(EntityPlayerSP player, Entity target, double flightTime) {
        double targetX = target.z();
        double targetY = target.N() + (double)(target.f$src$F$fst3ac() * this.aimPointFactor);
        double targetZ = target.h();
        double offsetX = 0.0;
        double offsetY = 0.0;
        double offsetZ = 0.0;
        if (this.prediction.getEffectiveValue().booleanValue() && flightTime > 0.5) {
            double velocityX = target.z() - target.f();
            double velocityY = target.N() - target.H();
            double velocityZ = target.h() - target.R();
            double speed = Math.sqrt(velocityX * velocityX + velocityY * velocityY + velocityZ * velocityZ);
            if (speed > 0.01) {
                double factor = Math.min(0.8, 2.5 / Math.max(speed * flightTime, 0.01));
                offsetX = velocityX * flightTime * factor;
                offsetY = velocityY * flightTime * factor * 0.5;
                offsetZ = velocityZ * flightTime * factor;
            }
        }
        this.lastPredictX = offsetX;
        this.lastPredictY = offsetY;
        this.lastPredictZ = offsetZ;
        return new Vec3d(targetX + offsetX, targetY + offsetY, targetZ + offsetZ);
    }

    private float[] computeRotationTo(EntityPlayerSP player, double targetX, double targetY, double targetZ) {
        float yaw = RotationUtil.k(player.z(), player.h(), targetX, targetZ);
        double sourceX = player.z() - 0.25 * Math.cos(Math.toRadians(yaw));
        double sourceY = player.U() - 0.1;
        double sourceZ = player.h() + 0.25 * Math.sin(Math.toRadians(yaw));
        double horizontal = Math.sqrt(this.square(targetX - sourceX) + this.square(targetZ - sourceZ));
        double vertical = targetY - sourceY;
        float pitch = this.solvePitch(horizontal, vertical, this.effectiveCastSpeed);
        return new float[]{yaw, pitch};
    }

    private float solvePitch(double horizontalDistance, double verticalDistance, double speed) {
        if (horizontalDistance < 0.05) {
            return verticalDistance >= 0.0 ? -80.0f : 80.0f;
        }
        double v2 = speed * speed;
        double a = GRAVITY * horizontalDistance * horizontalDistance / (2.0 * v2);
        double discriminant = horizontalDistance * horizontalDistance - 4.0 * a * (verticalDistance + a);
        if (discriminant < 0.0) {
            return Float.NaN;
        }
        double root = Math.sqrt(discriminant);
        double tan1 = (horizontalDistance - root) / (2.0 * a);
        double tan2 = (horizontalDistance + root) / (2.0 * a);
        double flatTan = Math.abs(tan1) <= Math.abs(tan2) ? tan1 : tan2;
        double angleDeg = Math.toDegrees(Math.atan(flatTan));
        return (float)(-angleDeg);
    }

    private static final class CastBindSet
    extends BindSet {
        private final FishingRodAim module;

        CastBindSet(FishingRodAim module) {
            this.module = module;
        }

        @Override
        public void onBindActivated() {
            if (this.module.isEnabled()) {
                this.module.triggerCast();
            }
        }
    }
}
