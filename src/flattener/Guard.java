package flattener;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.pathing.goals.GoalRunAway;
import baritone.api.process.IBaritoneProcess;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import baritone.api.utils.Rotation;
import baritone.api.utils.RotationUtils;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.item.Items;

/** Keeps the bot alive. While it is busy, Baritone's digging and walking wait and then carry on where they were. */
final class Guard implements IBaritoneProcess {
    enum State { CALM, FIGHTING, RUNNING, RESTING }

    private final Minecraft mc = Minecraft.getInstance();
    private final Runnable drawWeapon;
    private State state = State.CALM;
    private Goal goal;
    private boolean registered, healing, savedBreak, savedPlace, handsOff;
    private int now, chaseSince, chasing = -1, runSince, runAgain, jumpedAt = -100, aimedAt = -1, aimedTicks;
    private final Map<Integer, Integer> ignoreUntil = new HashMap<>();
    private float lastHealth;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("Flattener");
    private int shieldUntil;
    private LivingEntity blockFrom;
    private boolean shieldUp;
    int hits, crits, blocks;
    boolean hunting, caught;
    private boolean backing;
    private LivingEntity prey;
    private static final java.util.Set<String> GAME = java.util.Set.of("cow", "pig", "sheep", "chicken", "rabbit", "mooshroom");

    /** The interrupted chest trip is off, so digging is allowed again once things are calm. */
    void freeHandsAfter() {
        savedBreak = savedPlace = true;
        BaritoneAPI.getSettings().allowBreak.value = BaritoneAPI.getSettings().allowPlace.value = false;
    }

    /** No way to heal right now, so stop waiting for it. */
    void skipRest() { healing = false; restAgain = now + 600; if (state == State.RESTING) calm(); }
    private int restAgain;

    private LivingEntity findPrey(LocalPlayer me) {
        LivingEntity best = null;
        for (var e : mc.level.entitiesForRendering())
            if (e instanceof LivingEntity l && l.isAlive() && !l.isBaby() && !l.hasCustomName() && GAME.contains(l.getType().toShortString())
                && me.distanceTo(l) < 40 && !ignoreUntil.containsKey(l.getId()) && (best == null || me.distanceTo(l) < me.distanceTo(best))) best = l;
        return best;
    }

    /** Step out of arm's length between swings, if there is ground to step on. */
    private void backOff(LocalPlayer me, LivingEntity e) {
        var away = me.position().subtract(e.position()).multiply(1, 0, 1).normalize();
        var box = me.getBoundingBox().move(away);
        backing = me.distanceTo(e) < 2.8 && mc.level.noCollision(me, box) && !mc.level.noCollision(me, box.move(0, -1.1, 0));
        mc.options.keyDown.setDown(backing);
    }

    Guard(Runnable drawWeapon) { this.drawWeapon = drawWeapon; }

    State state() { return state; }
    boolean healing() { return healing; }

    void reset() {
        calm();
        healing = false;
        ignoreUntil.clear();
    }

    private void raise(LocalPlayer me) {
        if (shieldUp && me.isUsingItem()) return;
        mc.gameMode.useItem(me, InteractionHand.OFF_HAND);
        shieldUp = me.isUsingItem(); // false while an axe hit has it on cooldown
        mc.options.keyUse.setDown(shieldUp);
        if (shieldUp) blocks++;
    }

    private void lower() {
        if (!shieldUp) return;
        shieldUp = false;
        mc.options.keyUse.setDown(false);
        if (mc.player != null && mc.player.isUsingItem()) mc.gameMode.releaseUsingItem(mc.player);
    }

    private void look(LocalPlayer me, LivingEntity e, IBaritone bot) {
        Rotation r = RotationUtils.calcRotationFromVec3d(me.getEyePosition(), e.getBoundingBox().getCenter(), new Rotation(me.getYRot(), me.getXRot()));
        bot.getLookBehavior().updateTarget(r, true);
    }

    private void calm() {
        if (backing) { backing = false; mc.options.keyDown.setDown(false); }
        lower();
        state = State.CALM;
        goal = null;
        chasing = aimedAt = -1;
        blocksAllowed(true);
    }

    State tick(LocalPlayer me) {
        now++;
        IBaritone bot = BaritoneAPI.getProvider().getPrimaryBaritone();
        if (!registered) { bot.getPathingControlManager().registerProcess(this); registered = true; }
        if (backing) { backing = false; mc.options.keyDown.setDown(false); }
        if (me.getHealth() <= 8 && now > restAgain) healing = true;
        else if (me.getHealth() >= Math.min(15, me.getMaxHealth())) healing = false;

        List<LivingEntity> threats = threats(me);
        if (me.getHealth() < lastHealth - 0.5f || (state != State.CALM && now % 10 == 0)) {
            StringBuilder sb = new StringBuilder();
            for (LivingEntity e : threats) sb.append(e.getType().toShortString()).append(String.format(" %.1f%s hp%.0f, ", me.distanceTo(e), e instanceof Creeper c ? " swell" + c.getSwellDir() : "", e.getHealth()));
            LOG.debug("[guard] {} hp {} -> {} charge={} goal={} | {}", state, lastHealth, me.getHealth(), me.getAttackStrengthScale(0), goal != null, sb);
        }
        lastHealth = me.getHealth();
        if (prey != null && !prey.isAlive()) { caught = true; hunting = false; prey = null; }
        if (!hunting) prey = null;
        else if (threats.isEmpty() && (prey == null || now % 40 == 0)) prey = findPrey(me);
        LivingEntity near = threats.isEmpty() ? prey : threats.getFirst();
        // A creeper we can hit goes first: every hit knocks it out of blasting range.
        for (LivingEntity e : threats) if (e instanceof Creeper && inReach(me, e)) { near = e; break; }
        List<BlockPos> flee = new ArrayList<>();
        for (LivingEntity e : threats) {
            if (e instanceof Creeper c && (c.getSwellDir() > 0 || c.isIgnited()) && me.distanceTo(c) < 8) flee.add(c.blockPosition());
            else if (tooStrong(e)) flee.add(e.blockPosition());
        }
        boolean shield = me.getOffhandItem().is(Items.SHIELD);
        if (shield) {
            // Face the blast or the archer and hold the shield up until it is over.
            LivingEntity from = null;
            boolean melee = false; // something at our back matters more than an arrow
            for (LivingEntity e : threats) melee |= !(e instanceof RangedAttackMob) && me.distanceTo(e) < 5;
            for (LivingEntity e : threats) {
                if (e instanceof Creeper c && c.getSwellDir() > 0 && c.getSwelling(1) > 0.4f && me.distanceTo(c) < 6) { from = e; break; }
                if (from == null && !melee && e instanceof RangedAttackMob && e.isUsingItem() && e.getTicksUsingItem() >= 12 && !inReach(me, e)) from = e;
            }
            if (from != null) { shieldUntil = now + 5; blockFrom = from; }
            else if (melee && !(blockFrom instanceof Creeper)) shieldUntil = 0;
            if (now < shieldUntil && blockFrom != null && blockFrom.isAlive()) {
                goal = null;
                enter(State.FIGHTING, bot);
                look(me, blockFrom, bot);
                raise(me);
                return state;
            }
        }
        boolean mustRun = !flee.isEmpty();
        // Nearly dead: gain some distance once, then stand and fight, because walkers keep up with us anyway.
        boolean nearlyDead = me.getHealth() <= 4 && (state == State.RUNNING || now > runAgain);
        if (!mustRun && nearlyDead) for (LivingEntity e : threats) if (me.distanceTo(e) < 13) flee.add(e.blockPosition());

        if (!flee.isEmpty()) {
            if (state != State.RUNNING) runSince = now;
            if (mustRun || now - runSince < 160) {
                lower();
                if (!mustRun) runAgain = now + 600;
                if (state != State.RUNNING || now % (mustRun ? 20 : 40) == 0) goal = new GoalRunAway(mustRun ? 12 : 24, flee.toArray(BlockPos[]::new));
                enter(State.RUNNING, bot);
                // Turning round to hit something else would cost the sprint, so only a creeper right behind us gets a swing.
                if (near != null && inReach(me, near) && (!mustRun || near instanceof Creeper && me.distanceTo(near) < 3.2 && me.getAttackStrengthScale(0) >= 1)) strike(me, near, bot, false);
                return state;
            }
        }
        if (near != null && (inReach(me, near) || wantsFight(me, near))) {
            boolean reach = inReach(me, near);
            if (chasing != near.getId()) { chasing = near.getId(); chaseSince = now; }
            if (reach) chaseSince = now;
            if (now - chaseSince > (near == prey ? 600 : 200)) ignoreUntil.put(near.getId(), now + 600); // can't get to it
            // Let walkers come to us, go and get the ones that shoot.
            if (!reach) lower();
            boolean go = !reach && (near == prey || near instanceof RangedAttackMob || now - chaseSince > 60);
            if (!go) goal = null;
            else if (goal == null || now % 10 == 0) goal = new GoalNear(near.blockPosition(), 1);
            enter(State.FIGHTING, bot);
            drawWeapon.run();
            strike(me, near, bot, !go);
            return state;
        }
        if (healing) {
            lower();
            goal = null;
            enter(State.RESTING, bot);
            return state;
        }
        if (state != State.CALM) calm();
        return state;
    }

    private void enter(State s, IBaritone bot) {
        if (state == State.CALM || goal == null) bot.getInputOverrideHandler().clearAllKeys(); // stop swinging at blocks
        blocksAllowed(false);
        state = s;
    }

    /** No digging or building through somebody's walls while fighting or running. */
    private void blocksAllowed(boolean yes) {
        var s = BaritoneAPI.getSettings();
        if (!yes && !handsOff) {
            savedBreak = s.allowBreak.value;
            savedPlace = s.allowPlace.value;
            s.allowBreak.value = s.allowPlace.value = false;
            handsOff = true;
        } else if (yes && handsOff) {
            s.allowBreak.value = savedBreak;
            s.allowPlace.value = savedPlace;
            handsOff = false;
        }
    }

    private void strike(LocalPlayer me, LivingEntity e, IBaritone bot, boolean aim) {
        boolean reach = inReach(me, e);
        if (aim || reach) look(me, e, bot);
        double dist = me.distanceTo(e);
        if (!reach) {
            lower();
            aimedAt = -1;
            // Jump as it walks up, so the first hit is already a crit at full reach.
            if (aim && e != prey && !(e instanceof Creeper) && dist < 4.4 && me.onGround() && me.getAttackStrengthScale(0) >= 1 && now - jumpedAt > 12
                && !me.isInWater() && mc.level.noCollision(me, me.getBoundingBox().move(0, 1, 0))) { me.jumpFromGround(); jumpedAt = now; }
            return;
        }
        if (aimedAt != e.getId()) { aimedAt = e.getId(); aimedTicks = 0; }
        aimedTicks++;
        float charge = me.getAttackStrengthScale(0);
        boolean standing = state == State.FIGHTING;
        // Covered while the sword recovers, with time left to lower the shield and swing.
        if (standing && charge < 0.5f && me.getOffhandItem().is(Items.SHIELD)) { raise(me); backOff(me, e); return; }
        lower();
        if (standing && charge < 0.8f) backOff(me, e);
        // Jump halfway through the recovery, so the full-strength hit lands on the way down: a critical hit.
        boolean canJump = standing && (dist > 2.2 || charge < 1) && !(e instanceof Creeper) && !me.isInWater() && !me.onClimbable()
            && mc.level.noCollision(me, me.getBoundingBox().move(0, 1, 0));
        if (canJump && me.onGround() && charge >= 0.5f && now - jumpedAt > 12) { me.jumpFromGround(); jumpedAt = now; }
        boolean falling = !me.onGround() && me.getDeltaMovement().y < 0 && me.fallDistance > 0;
        if (aimedTicks < (dist < 2.2 ? 1 : 2) || me.isUsingItem() || charge < 1) return;
        if (!falling && canJump && now - jumpedAt < 10) return; // on the way up
        if (standing) me.setSprinting(false);
        if (falling) crits++;
        mc.gameMode.attack(me, e);
        me.swing(InteractionHand.MAIN_HAND, me.getMainHandItem().getAttackAnimation(), false);
        me.connection.send(net.minecraft.network.protocol.game.ServerboundPunchPacket.INSTANCE); // as a normal click does
        hits++;
    }

    private boolean inReach(LocalPlayer me, LivingEntity e) {
        return me.isWithinEntityInteractionRange(e, 0) && me.hasLineOfSight(e);
    }

    private boolean wantsFight(LocalPlayer me, LivingEntity e) {
        if (e == prey) return !ignoreUntil.containsKey(e.getId());
        if (e instanceof Phantom || !me.hasLineOfSight(e)) return false;
        double d = me.distanceTo(e);
        return d < 6 || (e instanceof RangedAttackMob && d < 15);
    }

    private static boolean tooStrong(LivingEntity e) {
        return e instanceof Warden || e instanceof WitherBoss || e instanceof EnderDragon;
    }

    /** Monsters that mean harm, nearest first. Endermen and the like only once angry, named mobs and players never. */
    private List<LivingEntity> threats(LocalPlayer me) {
        ignoreUntil.values().removeIf(t -> t < now);
        List<LivingEntity> out = new ArrayList<>();
        for (var e : mc.level.entitiesForRendering())
            if (e instanceof Enemy && e instanceof LivingEntity l && l.isAlive() && !l.hasCustomName() && me.distanceTo(l) < 18
                && !(l instanceof Ghast) && !(l instanceof Shulker) && !(l instanceof NeutralMob && !((Mob) l).isAggressive())
                && (!ignoreUntil.containsKey(l.getId()) || inReach(me, l))
                && (me.hasLineOfSight(l) || me.distanceTo(l) < 5)) out.add(l);
        out.sort(Comparator.comparingDouble(me::distanceToSqr));
        return out;
    }

    // ---- Baritone process: outranks digging, but only borrows control
    @Override public boolean isActive() { return state != State.CALM; }
    @Override public boolean isTemporary() { return true; }
    @Override public double priority() { return 10; }
    @Override public void onLostControl() {}
    @Override public String displayName0() { return "Flattener guard"; }
    @Override public PathingCommand onTick(boolean calcFailed, boolean safe) {
        return goal == null ? new PathingCommand(null, PathingCommandType.REQUEST_PAUSE)
            : new PathingCommand(goal, PathingCommandType.REVALIDATE_GOAL_AND_PATH);
    }
}
