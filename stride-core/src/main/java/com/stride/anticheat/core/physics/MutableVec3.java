package com.stride.anticheat.core.physics;

/**
 * Mutable 3D vector for zero-allocation physics simulation in Netty threads.
 */
public final class MutableVec3 {
    public double x;
    public double y;
    public double z;

    public MutableVec3() {
    }

    public MutableVec3(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public void set(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public void set(MutableVec3 other) {
        this.x = other.x;
        this.y = other.y;
        this.z = other.z;
    }

    public void add(double dx, double dy, double dz) {
        this.x += dx;
        this.y += dy;
        this.z += dz;
    }

    public void scale(double sx, double sy, double sz) {
        this.x *= sx;
        this.y *= sy;
        this.z *= sz;
    }

    public double horizontalLengthSq() {
        return x * x + z * z;
    }

    public double horizontalLength() {
        return Math.hypot(x, z);
    }

    public double lengthSq() {
        return x * x + y * y + z * z;
    }

    public double distanceSq(double ox, double oy, double oz) {
        double dx = x - ox;
        double dy = y - oy;
        double dz = z - oz;
        return dx * dx + dy * dy + dz * dz;
    }

    public double distance(double ox, double oy, double oz) {
        return Math.sqrt(distanceSq(ox, oy, oz));
    }
}
