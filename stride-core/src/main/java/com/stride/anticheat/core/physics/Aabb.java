package com.stride.anticheat.core.physics;

/**
 * Mutable Axis-Aligned Bounding Box matching vanilla Minecraft collision semantics without allocations.
 */
public final class Aabb {
    public double minX;
    public double minY;
    public double minZ;
    public double maxX;
    public double maxY;
    public double maxZ;

    public Aabb() {
    }

    public Aabb(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        set(minX, minY, minZ, maxX, maxY, maxZ);
    }

    public void set(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
    }

    public void set(Aabb other) {
        this.minX = other.minX;
        this.minY = other.minY;
        this.minZ = other.minZ;
        this.maxX = other.maxX;
        this.maxY = other.maxY;
        this.maxZ = other.maxZ;
    }

    public void setPlayerAt(double x, double y, double z, double halfWidth, double height) {
        this.minX = x - halfWidth;
        this.minY = y;
        this.minZ = z - halfWidth;
        this.maxX = x + halfWidth;
        this.maxY = y + height;
        this.maxZ = z + halfWidth;
    }

    public void offset(double dx, double dy, double dz) {
        this.minX += dx;
        this.minY += dy;
        this.minZ += dz;
        this.maxX += dx;
        this.maxY += dy;
        this.maxZ += dz;
    }

    public void grow(double gx, double gy, double gz) {
        this.minX -= gx;
        this.minY -= gy;
        this.minZ -= gz;
        this.maxX += gx;
        this.maxY += gy;
        this.maxZ += gz;
    }

    public boolean intersects(double oMinX, double oMinY, double oMinZ, double oMaxX, double oMaxY, double oMaxZ) {
        return this.maxX > oMinX && this.minX < oMaxX
                && this.maxY > oMinY && this.minY < oMaxY
                && this.maxZ > oMinZ && this.minZ < oMaxZ;
    }

    public double clipX(double oMinX, double oMinY, double oMinZ, double oMaxX, double oMaxY, double oMaxZ, double dx) {
        if (this.maxY <= oMinY + 1e-7 || this.minY >= oMaxY - 1e-7
                || this.maxZ <= oMinZ + 1e-7 || this.minZ >= oMaxZ - 1e-7) {
            return dx;
        }
        if (dx > 0.0 && this.maxX <= oMinX + 1e-7) {
            double gap = oMinX - this.maxX;
            if (gap < dx) {
                return Math.max(0.0, gap);
            }
        } else if (dx < 0.0 && this.minX >= oMaxX - 1e-7) {
            double gap = oMaxX - this.minX;
            if (gap > dx) {
                return Math.min(0.0, gap);
            }
        }
        return dx;
    }

    public double clipY(double oMinX, double oMinY, double oMinZ, double oMaxX, double oMaxY, double oMaxZ, double dy) {
        if (this.maxX <= oMinX + 1e-7 || this.minX >= oMaxX - 1e-7
                || this.maxZ <= oMinZ + 1e-7 || this.minZ >= oMaxZ - 1e-7) {
            return dy;
        }
        if (dy > 0.0 && this.maxY <= oMinY + 1e-7) {
            double gap = oMinY - this.maxY;
            if (gap < dy) {
                return Math.max(0.0, gap);
            }
        } else if (dy < 0.0 && this.minY >= oMaxY - 1e-7) {
            double gap = oMaxY - this.minY;
            if (gap > dy) {
                return Math.min(0.0, gap);
            }
        }
        return dy;
    }

    public double clipZ(double oMinX, double oMinY, double oMinZ, double oMaxX, double oMaxY, double oMaxZ, double dz) {
        if (this.maxX <= oMinX + 1e-7 || this.minX >= oMaxX - 1e-7
                || this.maxY <= oMinY + 1e-7 || this.minY >= oMaxY - 1e-7) {
            return dz;
        }
        if (dz > 0.0 && this.maxZ <= oMinZ + 1e-7) {
            double gap = oMinZ - this.maxZ;
            if (gap < dz) {
                return Math.max(0.0, gap);
            }
        } else if (dz < 0.0 && this.minZ >= oMaxZ - 1e-7) {
            double gap = oMaxZ - this.minZ;
            if (gap > dz) {
                return Math.min(0.0, gap);
            }
        }
        return dz;
    }
}
