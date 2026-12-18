package com.stride.anticheat.core.settings;

/**
 * Identifies who triggered a settings mutation for auditing and sync propagation.
 */
public record ActorContext(
        String actorName,
        String source,
        boolean propagateToCluster
) {
    public static ActorContext of(String actorName, String source) {
        return new ActorContext(actorName, source, true);
    }

    public static ActorContext fromSync(String actorName, String source) {
        return new ActorContext(actorName, source, false);
    }
}
