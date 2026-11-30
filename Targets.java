package com.reallin;

import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

final class Targets {
    private Targets() {}

    /** Mobs = мирные, Monsters = враждебные, Players = игроки. */
    static boolean category(Entity e, boolean mobs, boolean monsters, boolean players) {
        if (e instanceof PlayerEntity) return players;
        if (e instanceof ArmorStandEntity || !(e instanceof LivingEntity)) return false;
        if (e instanceof Monster) return monsters;
        return mobs;
    }

    /** Квадрат расстояния от точки до ближайшей точки хитбокса. */
    static double distSq(Vec3d p, Box b) {
        double dx = Math.max(Math.max(b.minX - p.x, 0), p.x - b.maxX);
        double dy = Math.max(Math.max(b.minY - p.y, 0), p.y - b.maxY);
        double dz = Math.max(Math.max(b.minZ - p.z, 0), p.z - b.maxZ);
        return dx * dx + dy * dy + dz * dz;
    }
}
