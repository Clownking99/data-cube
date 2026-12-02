package com.datacube.agent.catalog;

/** Evidence for one visible source-row occurrence, from the same account, statement and ordered key comparison. */
public enum RelationRowMatch {
    NULL_SOURCE_KEY, NO_VISIBLE_MATCH, ONE_VISIBLE_MATCH, MULTIPLE_VISIBLE_MATCHES, INCOMPLETE;

    /** Input counts actual target matches, excluding any null-extended row from an outer join. */
    public static RelationRowMatch classify(boolean hasNullKeyMember, long visibleMatches, boolean observationComplete) {
        if (visibleMatches < 0 || (hasNullKeyMember && visibleMatches != 0)) {
            throw new IllegalArgumentException("Inconsistent match evidence");
        }
        if (hasNullKeyMember) return NULL_SOURCE_KEY;
        if (visibleMatches > 1) return MULTIPLE_VISIBLE_MATCHES;
        if (!observationComplete) return INCOMPLETE;
        return visibleMatches == 0 ? NO_VISIBLE_MATCH : ONE_VISIBLE_MATCH;
    }
}
