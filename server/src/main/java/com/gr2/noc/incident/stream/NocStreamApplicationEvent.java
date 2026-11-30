package com.gr2.noc.incident.stream;

/**
 * Internal Spring application event delivered to global SSE subscribers
 * after the enclosing transaction commits (or immediately when no transaction is active).
 */
public record NocStreamApplicationEvent(
    String eventName,
    Object payload
) {
}
