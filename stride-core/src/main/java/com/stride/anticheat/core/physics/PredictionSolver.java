package com.stride.anticheat.core.physics;

/**
 * Enumerates valid candidate client input & state branches and picks the closest explanation.
 */
public final class PredictionSolver {
    private static final int[] INPUT_TRI = {0, 1, -1};

    private PredictionSolver() {
    }

    /**
     * Evaluates candidate input branches for the current tick and writes the best match into {@code state.scratchBestPrediction}.
     */
    public static PredictionResult solveBestBranch(
            MovementState state,
            CollisionWorld world,
            double reportedX,
            double reportedY,
            double reportedZ,
            double epsilon
    ) {
        double epsSq = epsilon * epsilon;
        PredictionResult best = state.scratchBestPrediction;
        PredictionResult trial = state.scratchTrialPrediction;
        best.errorSq = Double.MAX_VALUE;

        // 1. Fast path: if 1.21.4 PlayerInput is available, test exact reported input first.
        if (state.hasPlayerInput) {
            int f = (state.inputForward ? 1 : 0) - (state.inputBackward ? 1 : 0);
            int s = (state.inputLeft ? 1 : 0) - (state.inputRight ? 1 : 0);
            boolean sprint = state.inputSprint || state.sprinting;
            boolean jump = state.inputJump;

            if (state.hasPendingVelocity) {
                PhysicsEngine.simulateSingleBranch(state, world, f, s, jump, sprint, true, reportedX, reportedY, reportedZ, trial);
                if (trial.errorSq <= epsSq) {
                    best.copyFrom(trial);
                    return best;
                }
                best.copyFrom(trial);
            }

            PhysicsEngine.simulateSingleBranch(state, world, f, s, jump, sprint, false, reportedX, reportedY, reportedZ, trial);
            if (trial.errorSq < best.errorSq) {
                best.copyFrom(trial);
            }
            if (best.errorSq <= epsSq) {
                return best;
            }
        }

        searchFullBranches(state, world, reportedX, reportedY, reportedZ, epsSq, best, trial);
        if (best.errorSq <= epsSq) {
            return best;
        }

        // 3. Disambiguate 0.003 velocity-zeroing threshold boundary when slowing/turning
        if (Math.abs(state.velX) < 0.015 || Math.abs(state.velZ) < 0.015) {
            double origVx = state.velX;
            double origVz = state.velZ;
            if (Math.abs(state.velX) < 0.015) state.velX = 0.0;
            if (Math.abs(state.velZ) < 0.015) state.velZ = 0.0;
            searchFullBranches(state, world, reportedX, reportedY, reportedZ, epsSq, best, trial);
            state.velX = origVx;
            state.velZ = origVz;
        }
        return best;
    }

    private static void searchFullBranches(
            MovementState state,
            CollisionWorld world,
            double reportedX,
            double reportedY,
            double reportedZ,
            double epsSq,
            PredictionResult best,
            PredictionResult trial
    ) {
        int kbBranches = state.hasPendingVelocity ? 2 : 1;
        for (int kb = 0; kb < kbBranches; kb++) {
            boolean applyKb = (kb == 1);
            for (int f : INPUT_TRI) {
                for (int s : INPUT_TRI) {
                    int sprintMax = (f > 0 || state.sprinting) ? 1 : 0;
                    for (int sp = 0; sp <= sprintMax; sp++) {
                        boolean sprint = sp == 1;
                        for (int jp = 0; jp <= 1; jp++) {
                            boolean jump = jp == 1;
                            PhysicsEngine.simulateSingleBranch(
                                    state, world, f, s, jump, sprint, applyKb,
                                    reportedX, reportedY, reportedZ, trial
                            );
                            if (trial.errorSq < best.errorSq) {
                                best.copyFrom(trial);
                                if (best.errorSq <= epsSq) {
                                    return;
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
