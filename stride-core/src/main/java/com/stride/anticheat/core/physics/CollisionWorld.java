package com.stride.anticheat.core.physics;

/**
 * Thread-safe block collision interface implemented by both Netty chunk caches and unit test mocks.
 */
public interface CollisionWorld {
    BlockShape getBlock(int x, int y, int z);

    default boolean hasNearbyEntityPush(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return false;
    }

    default boolean hasNearbyPistonActivity(int blockX, int blockY, int blockZ) {
        return false;
    }

    default int nearbyEntityBoxCount() {
        return 0;
    }

    default double[] nearbyEntityBoxes() {
        return null;
    }

    /**
     * Resolves vanilla 1.21.4 AABB movement and step-up using caller-supplied scratch objects (zero allocations).
     */
    default void resolveCollision(
            Aabb entityBox,
            double dx,
            double dy,
            double dz,
            double stepHeight,
            boolean wasOnGround,
            Aabb scratchBox,
            MutableVec3 outResolved,
            CollisionResult outResult
    ) {
        outResult.reset();

        double rDx = dx;
        double rDy = dy;
        double rDz = dz;

        int minX = (int) Math.floor(Math.min(entityBox.minX, entityBox.minX + dx) - 1.0);
        int maxX = (int) Math.floor(Math.max(entityBox.maxX, entityBox.maxX + dx) + 1.0);
        int minY = (int) Math.floor(Math.min(entityBox.minY, entityBox.minY + dy) - 1.0);
        int maxY = (int) Math.floor(Math.max(entityBox.maxY, entityBox.maxY + dy) + 1.0);
        int minZ = (int) Math.floor(Math.min(entityBox.minZ, entityBox.minZ + dz) - 1.0);
        int maxZ = (int) Math.floor(Math.max(entityBox.maxZ, entityBox.maxZ + dz) + 1.0);

        scratchBox.set(entityBox);

        int entBoxCount = nearbyEntityBoxCount();
        double[] entBoxes = entBoxCount > 0 ? nearbyEntityBoxes() : null;

        // 1. Resolve Y axis first
        if (Math.abs(rDy) > 1e-9) {
            for (int bx = minX; bx <= maxX; bx++) {
                for (int by = minY; by <= maxY; by++) {
                    for (int bz = minZ; bz <= maxZ; bz++) {
                        BlockShape shape = getBlock(bx, by, bz);
                        int count = shape.boxCount();
                        for (int i = 0; i < count; i++) {
                            rDy = scratchBox.clipY(
                                    bx + shape.minX(i), by + shape.minY(i), bz + shape.minZ(i),
                                    bx + shape.maxX(i), by + shape.maxY(i), bz + shape.maxZ(i),
                                    rDy
                            );
                        }
                    }
                }
            }
            if (entBoxes != null) {
                for (int i = 0; i < entBoxCount; i++) {
                    int off = i * 6;
                    rDy = scratchBox.clipY(
                            entBoxes[off], entBoxes[off + 1], entBoxes[off + 2],
                            entBoxes[off + 3], entBoxes[off + 4], entBoxes[off + 5],
                            rDy
                    );
                }
            }
            scratchBox.offset(0.0, rDy, 0.0);
        }

        // 2. Resolve X and Z axes (larger delta first, matching vanilla Entity.collide)
        boolean xFirst = Math.abs(rDx) > Math.abs(rDz);
        if (xFirst) {
            rDx = clipAxisX(scratchBox, minX, maxX, minY, maxY, minZ, maxZ, rDx, entBoxes, entBoxCount);
            scratchBox.offset(rDx, 0.0, 0.0);
            rDz = clipAxisZ(scratchBox, minX, maxX, minY, maxY, minZ, maxZ, rDz, entBoxes, entBoxCount);
            scratchBox.offset(0.0, 0.0, rDz);
        } else {
            rDz = clipAxisZ(scratchBox, minX, maxX, minY, maxY, minZ, maxZ, rDz, entBoxes, entBoxCount);
            scratchBox.offset(0.0, 0.0, rDz);
            rDx = clipAxisX(scratchBox, minX, maxX, minY, maxY, minZ, maxZ, rDx, entBoxes, entBoxCount);
            scratchBox.offset(rDx, 0.0, 0.0);
        }

        boolean colX = Math.abs(rDx - dx) > 1e-7;
        boolean colY = Math.abs(rDy - dy) > 1e-7;
        boolean colZ = Math.abs(rDz - dz) > 1e-7;
        boolean groundHit = colY && dy < 0.0;

        // 3. Attempt step-up when horizontally blocked on or near ground
        if (stepHeight > 0.0 && (groundHit || wasOnGround) && (colX || colZ)) {
            scratchBox.set(entityBox);
            double upY = stepHeight;
            for (int bx = minX; bx <= maxX; bx++) {
                for (int by = minY; by <= maxY + 1; by++) {
                    for (int bz = minZ; bz <= maxZ; bz++) {
                        BlockShape shape = getBlock(bx, by, bz);
                        int count = shape.boxCount();
                        for (int i = 0; i < count; i++) {
                            upY = scratchBox.clipY(
                                    bx + shape.minX(i), by + shape.minY(i), bz + shape.minZ(i),
                                    bx + shape.maxX(i), by + shape.maxY(i), bz + shape.maxZ(i),
                                    upY
                            );
                        }
                    }
                }
            }
            if (entBoxes != null) {
                for (int i = 0; i < entBoxCount; i++) {
                    int off = i * 6;
                    upY = scratchBox.clipY(
                            entBoxes[off], entBoxes[off + 1], entBoxes[off + 2],
                            entBoxes[off + 3], entBoxes[off + 4], entBoxes[off + 5],
                            upY
                    );
                }
            }
            scratchBox.offset(0.0, upY, 0.0);

            double stepDx = dx;
            double stepDz = dz;
            if (xFirst) {
                stepDx = clipAxisX(scratchBox, minX, maxX, minY, maxY + 1, minZ, maxZ, stepDx, entBoxes, entBoxCount);
                scratchBox.offset(stepDx, 0.0, 0.0);
                stepDz = clipAxisZ(scratchBox, minX, maxX, minY, maxY + 1, minZ, maxZ, stepDz, entBoxes, entBoxCount);
                scratchBox.offset(0.0, 0.0, stepDz);
            } else {
                stepDz = clipAxisZ(scratchBox, minX, maxX, minY, maxY + 1, minZ, maxZ, stepDz, entBoxes, entBoxCount);
                scratchBox.offset(0.0, 0.0, stepDz);
                stepDx = clipAxisX(scratchBox, minX, maxX, minY, maxY + 1, minZ, maxZ, stepDx, entBoxes, entBoxCount);
                scratchBox.offset(stepDx, 0.0, 0.0);
            }

            double downY = -upY;
            for (int bx = minX; bx <= maxX; bx++) {
                for (int by = minY; by <= maxY + 1; by++) {
                    for (int bz = minZ; bz <= maxZ; bz++) {
                        BlockShape shape = getBlock(bx, by, bz);
                        int count = shape.boxCount();
                        for (int i = 0; i < count; i++) {
                            downY = scratchBox.clipY(
                                    bx + shape.minX(i), by + shape.minY(i), bz + shape.minZ(i),
                                    bx + shape.maxX(i), by + shape.maxY(i), bz + shape.maxZ(i),
                                    downY
                            );
                        }
                    }
                }
            }
            if (entBoxes != null) {
                for (int i = 0; i < entBoxCount; i++) {
                    int off = i * 6;
                    downY = scratchBox.clipY(
                            entBoxes[off], entBoxes[off + 1], entBoxes[off + 2],
                            entBoxes[off + 3], entBoxes[off + 4], entBoxes[off + 5],
                            downY
                    );
                }
            }
            double stepNetY = upY + downY;
            if (stepDx * stepDx + stepDz * stepDz > rDx * rDx + rDz * rDz + 1e-9) {
                rDx = stepDx;
                rDy = stepNetY;
                rDz = stepDz;
                colX = Math.abs(rDx - dx) > 1e-7;
                colZ = Math.abs(rDz - dz) > 1e-7;
                colY = true;
                groundHit = true;
                outResult.steppedUp = true;
            }
        }

        outResolved.set(rDx, rDy, rDz);
        outResult.collidedX = colX;
        outResult.collidedY = colY;
        outResult.collidedZ = colZ;
        outResult.onGround = groundHit;
        outResult.horizontalCollision = colX || colZ;

        // Inspect block environment around resolved bounding box
        scratchBox.set(entityBox);
        scratchBox.offset(rDx, rDy, rDz);
        inspectEnvironment(scratchBox, outResult);
    }

    default void inspectEnvironment(Aabb box, CollisionResult out) {
        int bMinX = (int) Math.floor(box.minX + 1e-4);
        int bMaxX = (int) Math.floor(box.maxX - 1e-4);
        int bMinY = (int) Math.floor(box.minY + 1e-4);
        int bMaxY = (int) Math.floor(box.maxY - 1e-4);
        int bMinZ = (int) Math.floor(box.minZ + 1e-4);
        int bMaxZ = (int) Math.floor(box.maxZ - 1e-4);

        for (int bx = bMinX; bx <= bMaxX; bx++) {
            for (int by = bMinY; by <= bMaxY; by++) {
                for (int bz = bMinZ; bz <= bMaxZ; bz++) {
                    BlockShape s = getBlock(bx, by, bz);
                    if (s.isWater()) {
                        double top = getBlock(bx, by + 1, bz).isWater() ? (by + 1.0) : (by + s.fluidHeight());
                        double overlap = Math.min(box.maxY, top) - Math.max(box.minY, (double) by);
                        if (overlap > 0.0) {
                            out.inWater = true;
                            if (overlap > out.waterHeight) {
                                out.waterHeight = overlap;
                            }
                            double selfH = s.fluidHeight();
                            if (selfH < 0.888 || selfH > 0.99) {
                                out.inFlowingWater = true;
                            }
                            double fvx = 0.0;
                            double fvz = 0.0;
                            for (int d = 0; d < 4; d++) {
                                int nx = bx + (d == 0 ? 1 : (d == 1 ? -1 : 0));
                                int nz = bz + (d == 2 ? 1 : (d == 3 ? -1 : 0));
                                BlockShape ns = getBlock(nx, by, nz);
                                if (ns.isWater()) {
                                    double diff = selfH - ns.fluidHeight();
                                    if (Math.abs(diff) > 0.01) {
                                        out.inFlowingWater = true;
                                        fvx += (nx - bx) * diff;
                                        fvz += (nz - bz) * diff;
                                    }
                                }
                            }
                            out.waterFlowX += fvx;
                            out.waterFlowZ += fvz;
                        }
                    }
                    if (s.isLava()) {
                        out.inLava = true;
                    }
                    if (s.kind() == BlockKind.BUBBLE_UP) {
                        out.inBubbleUp = true;
                        out.inWater = true;
                    } else if (s.kind() == BlockKind.BUBBLE_DOWN) {
                        out.inBubbleDown = true;
                        out.inWater = true;
                    } else if (s.kind() == BlockKind.COBWEB) {
                        out.inCobweb = true;
                    } else if (s.kind() == BlockKind.POWDER_SNOW) {
                        out.inPowderSnow = true;
                    } else if (s.isClimbable()) {
                        out.onClimbable = true;
                    }
                }
            }
        }

        // Supporting block slightly below feet (y - 0.2 matching getBlockPosBelowThatAffectsMyMovement)
        int supportY = (int) Math.floor(box.minY - 0.2);
        int centerX = (int) Math.floor((box.minX + box.maxX) * 0.5);
        int centerZ = (int) Math.floor((box.minZ + box.maxZ) * 0.5);
        BlockShape support = getBlock(centerX, supportY, centerZ);
        if (!support.isSolid()) {
            // Check corners if center is over an edge
            outer:
            for (int bx = bMinX; bx <= bMaxX; bx++) {
                for (int bz = bMinZ; bz <= bMaxZ; bz++) {
                    BlockShape corner = getBlock(bx, supportY, bz);
                    if (corner.isSolid()) {
                        support = corner;
                        break outer;
                    }
                }
            }
        }
        out.supportingBlock = support.kind();
        out.groundFriction = support.isSolid() ? support.friction() : 0.6f;

        // Honey wall sliding check (1px horizontally expanded)
        if (out.horizontalCollision) {
            int hMinX = (int) Math.floor(box.minX - 0.05);
            int hMaxX = (int) Math.floor(box.maxX + 0.05);
            int hMinZ = (int) Math.floor(box.minZ - 0.05);
            int hMaxZ = (int) Math.floor(box.maxZ + 0.05);
            for (int bx = hMinX; bx <= hMaxX; bx++) {
                for (int by = bMinY; by <= bMaxY; by++) {
                    for (int bz = hMinZ; bz <= hMaxZ; bz++) {
                        if (getBlock(bx, by, bz).kind() == BlockKind.HONEY) {
                            out.onHoneyWall = true;
                            return;
                        }
                    }
                }
            }
        }
    }

    private double clipAxisX(Aabb box, int minX, int maxX, int minY, int maxY, int minZ, int maxZ, double dx, double[] entBoxes, int entBoxCount) {
        if (Math.abs(dx) <= 1e-9) {
            return dx;
        }
        double r = dx;
        for (int bx = minX; bx <= maxX; bx++) {
            for (int by = minY; by <= maxY; by++) {
                for (int bz = minZ; bz <= maxZ; bz++) {
                    BlockShape shape = getBlock(bx, by, bz);
                    int count = shape.boxCount();
                    for (int i = 0; i < count; i++) {
                        r = box.clipX(
                                bx + shape.minX(i), by + shape.minY(i), bz + shape.minZ(i),
                                bx + shape.maxX(i), by + shape.maxY(i), bz + shape.maxZ(i),
                                r
                        );
                    }
                }
            }
        }
        if (entBoxes != null) {
            for (int i = 0; i < entBoxCount; i++) {
                int off = i * 6;
                r = box.clipX(
                        entBoxes[off], entBoxes[off + 1], entBoxes[off + 2],
                        entBoxes[off + 3], entBoxes[off + 4], entBoxes[off + 5],
                        r
                );
            }
        }
        return r;
    }

    private double clipAxisZ(Aabb box, int minX, int maxX, int minY, int maxY, int minZ, int maxZ, double dz, double[] entBoxes, int entBoxCount) {
        if (Math.abs(dz) <= 1e-9) {
            return dz;
        }
        double r = dz;
        for (int bx = minX; bx <= maxX; bx++) {
            for (int by = minY; by <= maxY; by++) {
                for (int bz = minZ; bz <= maxZ; bz++) {
                    BlockShape shape = getBlock(bx, by, bz);
                    int count = shape.boxCount();
                    for (int i = 0; i < count; i++) {
                        r = box.clipZ(
                                bx + shape.minX(i), by + shape.minY(i), bz + shape.minZ(i),
                                bx + shape.maxX(i), by + shape.maxY(i), bz + shape.maxZ(i),
                                r
                        );
                    }
                }
            }
        }
        if (entBoxes != null) {
            for (int i = 0; i < entBoxCount; i++) {
                int off = i * 6;
                r = box.clipZ(
                        entBoxes[off], entBoxes[off + 1], entBoxes[off + 2],
                        entBoxes[off + 3], entBoxes[off + 4], entBoxes[off + 5],
                        r
                );
            }
        }
        return r;
    }

    default boolean hasGroundSupport(double x, double y, double z) {
        double hw = PhysicsEngine.PLAYER_HALF_WIDTH;
        int minBx = (int) Math.floor(x - hw + 1e-4);
        int maxBx = (int) Math.floor(x + hw - 1e-4);
        int minBy = (int) Math.floor(y - 0.08);
        int maxBy = (int) Math.floor(y + 0.02);
        int minBz = (int) Math.floor(z - hw + 1e-4);
        int maxBz = (int) Math.floor(z + hw - 1e-4);
        for (int bx = minBx; bx <= maxBx; bx++) {
            for (int by = minBy; by <= maxBy; by++) {
                for (int bz = minBz; bz <= maxBz; bz++) {
                    BlockShape shape = getBlock(bx, by, bz);
                    int count = shape.boxCount();
                    for (int i = 0; i < count; i++) {
                        double maxX = bx + shape.maxX(i);
                        double minX = bx + shape.minX(i);
                        double maxY = by + shape.maxY(i);
                        double minY = by + shape.minY(i);
                        double maxZ = bz + shape.maxZ(i);
                        double minZ = bz + shape.minZ(i);
                        if (x + hw > minX && x - hw < maxX
                                && z + hw > minZ && z - hw < maxZ
                                && maxY >= y - 0.06 && minY <= y + 0.02) {
                            return true;
                        }
                    }
                }
            }
        }
        int entBoxCount = nearbyEntityBoxCount();
        double[] entBoxes = entBoxCount > 0 ? nearbyEntityBoxes() : null;
        if (entBoxes != null) {
            for (int i = 0; i < entBoxCount; i++) {
                int off = i * 6;
                if (x + hw > entBoxes[off] && x - hw < entBoxes[off + 3]
                        && z + hw > entBoxes[off + 2] && z - hw < entBoxes[off + 5]
                        && entBoxes[off + 4] >= y - 0.06 && entBoxes[off + 1] <= y + 0.02) {
                    return true;
                }
            }
        }
        return false;
    }
}
