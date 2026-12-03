package com.reallin;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.Random;

/**
 * Архитектура:
 *  - onTick (20 Гц): выбор и удержание цели (дорогие проверки: FOV, стены, категории).
 *  - onFrame (каждый кадр): поворот камеры к выбранной цели. Две независимые ротации:
 *      Legit - плавный набор скорости, сглаживание, ограничение скоростей;
 *      Rage  - те же настройки, но скорости умножаются на Rage Multiplier, без разгона (магнит).
 *  - getTarget(): единая точка, откуда другие модули читают цель.
 */
public class AimAssist extends Module {
    private final Setting.Bool mobs = bool("Mobs", false);
    private final Setting.Bool monsters = bool("Monsters", false);
    private final Setting.Bool players = bool("Players", true);
    private final Setting.Mode rotation = mode("Rotation", 0, "Legit", "Rage");
    private final Setting.Num rageMult = num("Rage Multiplier", 2, 20, 0.5, 8, 1, "x");
    private final Setting.Num hSpeed = num("Horizontal Speed", 200, 1000, 10, 500, 0, "°/s");
    private final Setting.Num vSpeed = num("Vertical Speed", 200, 1000, 10, 400, 0, "°/s");
    private final Setting.Num cSpeed = num("Combined Speed", 200, 1000, 10, 600, 0, "°/s");
    private final Setting.Num shake = num("Shake Strength", 0, 200, 1, 0, 0, "");
    private final Setting.Num shakeH = num("Shake Horizontal", 0, 200, 5, 100, 0, "%");
    private final Setting.Num shakeV = num("Shake Vertical", 0, 200, 5, 100, 0, "%");
    private final Setting.Num variation = num("Speed Variation", 0, 200, 5, 0, 0, "");
    private final Setting.Num distance = num("Target Distance", 2.0, 4.0, 0.1, 3.0, 1, "");
    private final Setting.Bool walls = bool("Through Walls", false);
    private final Setting.Num fov = num("Target FOV", 0, 360, 5, 90, 0, "°");

    private static final double AIM_HEIGHT = 0.7;      // доля высоты цели (грудь/шея)
    private static final double SHAKE_DEG_PER_UNIT = 0.008; // 200 ед. = 1.6° амплитуды

    private final Random rnd = new Random();
    private final SmoothNoise speedNoise = new SmoothNoise();
    private final SmoothNoise shakeYaw = new SmoothNoise();
    private final SmoothNoise shakePitch = new SmoothNoise();

    private LivingEntity target;
    private int ticksSinceSwitch;
    private long lastNs;
    private float ramp, pendYaw, pendPitch, stepYaw, stepPitch;

    public AimAssist() { super("AimAssist", Category.COMBAT); }

    /** Текущая цель наведения; null, если модуль выключен или цели нет. */
    public LivingEntity getTarget() {
        LivingEntity t = target;
        return (isEnabled() && t != null && t.isAlive() && !t.isRemoved()) ? t : null;
    }

    @Override protected void onDisable() { dropTarget(); }
    /** onTick не вызывается без игрока, поэтому цель (а с ней и весь мир) иначе оставалась бы в памяти после выхода с сервера. */
    @Override public void onWorldLeave() { if (target != null) dropTarget(); }

    private void dropTarget() {
        target = null;
        lastNs = 0;
        ramp = 0;
        pendYaw = pendPitch = 0;
        // шейк не накапливается и не остаётся после цели: сигнал обнуляется
        speedNoise.reset(); shakeYaw.reset(); shakePitch.reset();
    }

    // ------------------------------------------------------------------ тик: выбор цели
    @Override
    public void onTick() {
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.world == null || !p.isAlive() || mc.currentScreen != null) {
            if (target != null) dropTarget();
            return;
        }

        Vec3d eyes = p.getEyePos();
        Vec3d look = p.getRotationVec(1f);
        double maxSq = distance.value * distance.value;
        boolean full = fov.value >= 360;
        double half = Math.max(fov.value / 2.0, 1.0);
        double cosMin = full ? -2.0 : Math.cos(Math.toRadians(half));
        double cosKeep = full ? -2.0 : Math.cos(Math.toRadians(Math.min(180.0, half * 1.15))); // гистерезис FOV
        ticksSinceSwitch++;

        // 1) проверяем текущую цель
        double curCos = -9;
        if (target != null) {
            curCos = (target.isAlive() && !target.isRemoved())
                    ? score(p, target, eyes, look, maxSq, cosKeep, -9) : -9;
            if (curCos < -5) dropTarget();
        }

        // 2) ищем лучшего кандидата
        boolean m1 = mobs.value, m2 = monsters.value, m3 = players.value;
        LivingEntity best = null;
        double bestCos = -9;
        for (Entity e : mc.world.getEntities()) {
            if (e == p || e == target || !(e instanceof LivingEntity le) || !le.isAlive() || le.isSpectator()) continue;
            if (!Targets.category(e, m1, m2, m3)) continue;
            double c = score(p, le, eyes, look, maxSq, cosMin, bestCos);
            if (c > bestCos) { bestCos = c; best = le; }
        }

        // 3) новая цель берётся сразу, смена цели - только со значимым преимуществом
        if (target == null) {
            if (best != null) {
                target = best;
                ticksSinceSwitch = 0;
                ramp = 0; lastNs = 0; pendYaw = pendPitch = 0;
            }
        } else if (best != null && ticksSinceSwitch >= 10 && bestCos > curCos + 0.08) {
            target = best;
            ticksSinceSwitch = 0;
            pendYaw = pendPitch = 0;
        }
    }

    /** cos угла между взглядом и целью, либо -9, если цель не подходит. */
    private double score(ClientPlayerEntity p, LivingEntity e, Vec3d eyes, Vec3d look,
                         double maxSq, double cosMin, double floor) {
        if (Targets.distSq(eyes, e.getBoundingBox()) > maxSq) return -9;
        Vec3d pos = e.getPos();
        double ax = pos.x, ay = pos.y + e.getHeight() * AIM_HEIGHT, az = pos.z;
        double dx = ax - eyes.x, dy = ay - eyes.y, dz = az - eyes.z;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-6) return -9;
        double cos = (look.x * dx + look.y * dy + look.z * dz) / len;
        if (cos < cosMin || cos <= floor) return -9;
        if (!walls.value && !visible(p, eyes, ax, ay, az)) return -9;
        return cos;
    }

    private boolean visible(ClientPlayerEntity p, Vec3d eyes, double x, double y, double z) {
        return mc.world.raycast(new RaycastContext(eyes, new Vec3d(x, y, z),
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, p)).getType() == HitResult.Type.MISS;
    }

    // ------------------------------------------------------------------ кадр: поворот
    @Override
    public void onFrame() {
        ClientPlayerEntity p = mc.player;
        LivingEntity t = target;
        if (p == null || t == null || mc.world == null || mc.currentScreen != null
                || !p.isAlive() || !t.isAlive() || t.isRemoved()) {
            lastNs = 0;
            return;
        }

        long now = System.nanoTime();
        float dt = lastNs == 0 ? 0.008f : Math.min(0.05f, Math.max(0.001f, (now - lastNs) / 1.0e9f));
        lastNs = now;

        // интерполированные позиции: камера и цель сглажены между тиками
        float td = mc.getRenderTickCounter().getTickDelta(false);
        Vec3d eyes = p.getCameraPosVec(td);
        Vec3d tp = t.getLerpedPos(td);
        double dx = tp.x - eyes.x;
        double dy = tp.y + t.getHeight() * AIM_HEIGHT - eyes.y;
        double dz = tp.z - eyes.z;

        float wantYaw = (float) (MathHelper.atan2(dz, dx) * 57.29577951308232) - 90f;
        float wantPitch = (float) -(MathHelper.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * 57.29577951308232);

        // шейк: смещение ТОЛЬКО точки наведения (плавный шум), независимо по горизонтали и вертикали.
        // В камеру напрямую не добавляется, значит не накапливается и не конфликтует с мышью.
        double base = shake.value * SHAKE_DEG_PER_UNIT;
        if (base > 0) {
            wantYaw += (float) (shakeYaw.update(dt, rnd) * base * shakeH.value / 100.0);
            wantPitch += (float) (shakePitch.update(dt, rnd) * base * shakeV.value / 100.0);
        }

        float yaw = p.getYaw(), pitch = p.getPitch();
        float dYaw = MathHelper.wrapDegrees(wantYaw - yaw);
        float dPitch = wantPitch - pitch;
        double var = variation.value * speedNoise.update(dt, rnd);

        if (rotation.is("Rage")) rotateRage(dYaw, dPitch, dt, var);
        else rotateLegit(dYaw, dPitch, dt, var);

        applyRotation(p, yaw, pitch, dYaw, dPitch);
    }

    /** Legit: плавный разгон, мягкое сглаживание, лимиты скоростей. */
    private void rotateLegit(float dYaw, float dPitch, float dt, double var) {
        ramp = Math.min(1f, ramp + dt / 0.20f);
        float eased = ramp * ramp * (3f - 2f * ramp);
        float capH = (float) (Math.max(50, hSpeed.value + var) * dt * eased);
        float capV = (float) (Math.max(50, vSpeed.value + var) * dt * eased);
        float capC = (float) (Math.max(50, cSpeed.value + var) * dt * eased);
        float gain = 1f - (float) Math.exp(-dt * 14f);
        limit(dYaw * gain, dPitch * gain, capH, capV, capC);
    }

    /** Rage: те же настройки скоростей, но умноженные на Rage Multiplier; без разгона, жёсткое сглаживание. */
    private void rotateRage(float dYaw, float dPitch, float dt, double var) {
        ramp = 1f;
        float m = (float) rageMult.value;
        float capH = (float) (Math.max(50, hSpeed.value + var) * m * dt);
        float capV = (float) (Math.max(50, vSpeed.value + var) * m * dt);
        float capC = (float) (Math.max(50, cSpeed.value + var) * m * dt);
        float gain = 1f - (float) Math.exp(-dt * 45f);
        limit(dYaw * gain, dPitch * gain, capH, capV, capC);
    }

    private void limit(float sy, float sp, float capH, float capV, float capC) {
        sy = MathHelper.clamp(sy, -capH, capH);
        sp = MathHelper.clamp(sp, -capV, capV);
        float len = (float) Math.sqrt(sy * sy + sp * sp);
        if (len > capC && len > 0) { float k = capC / len; sy *= k; sp *= k; }
        stepYaw = sy;
        stepPitch = sp;
    }

    /** Общая часть: GCD под сенсу с накоплением остатка и применение с коррекцией prevYaw/prevPitch. */
    private void applyRotation(ClientPlayerEntity p, float yaw, float pitch, float dYaw, float dPitch) {
        float sy = stepYaw, sp = stepPitch;
        double f = mc.options.getMouseSensitivity().getValue() * 0.6 + 0.2;
        float gcd = (float) (f * f * f * 8.0 * 0.15);
        if (Math.abs(dYaw) < gcd * 0.5f) { pendYaw = 0; sy = 0; }
        if (Math.abs(dPitch) < gcd * 0.5f) { pendPitch = 0; sp = 0; }
        pendYaw += sy;
        pendPitch += sp;
        float ay = (int) (pendYaw / gcd) * gcd;
        float ap = (int) (pendPitch / gcd) * gcd;
        pendYaw -= ay;
        pendPitch -= ap;
        if (ay == 0 && ap == 0) return;

        // сдвигаем и prevYaw/prevPitch, как ванильная мышь: иначе интерполяция камеры даёт рывки
        p.setYaw(yaw + ay);
        p.prevYaw += ay;
        float np = MathHelper.clamp(pitch + ap, -90f, 90f);
        float dp = np - pitch;
        p.setPitch(np);
        p.prevPitch = MathHelper.clamp(p.prevPitch + dp, -90f, 90f);
    }

    /** Медленно меняющийся случайный сигнал в [-1; 1]. */
    private static final class SmoothNoise {
        private float value, goal, timeLeft;

        float update(float dt, Random r) {
            timeLeft -= dt;
            if (timeLeft <= 0) { goal = r.nextFloat() * 2f - 1f; timeLeft = 0.12f + r.nextFloat() * 0.25f; }
            value += (goal - value) * (1f - (float) Math.exp(-dt * 9f));
            return value;
        }

        void reset() { value = goal = timeLeft = 0; }
    }
}
