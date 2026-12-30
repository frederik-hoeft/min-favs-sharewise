package de.hsh.favs.sharewise.finance.internal.events;

/**
 * Finance's side of the private projection HTTP contract: who may call it, for which audience, and
 * where. The Finance Messaging Gateway is a separate deployment that keeps its own copy of these
 * values; it does not depend on this module.
 */
public final class FinanceProjectionProtocol {

    /** Recipient audience of every Service JWT addressed to the Finance API. */
    public static final String AUDIENCE = "urn:sharewise:api:finance";
    /** The only Service Principal that may deliver Group facts. */
    public static final String GATEWAY_PRINCIPAL = "finance-messaging-gateway";

    /** Private prefix: public edges must not forward {@code .../internal} or any path below it. */
    public static final String EVENTS = "/api/finance/v1/groups/{groupId}/internal/events";
    public static final String GROUP_CREATED = "/group-created";
    public static final String MEMBER_ADDED = "/member-added";
    public static final String MEMBER_REMOVED = "/member-removed";

    /** The broker's limit for the body of one fact. */
    public static final int MAX_FACT_BYTES = 4096;

    private FinanceProjectionProtocol() {
    }
}
