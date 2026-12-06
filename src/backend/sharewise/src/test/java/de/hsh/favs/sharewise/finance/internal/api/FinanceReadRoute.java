package de.hsh.favs.sharewise.finance.internal.api;

import java.util.UUID;

/** Test inventory of all Finance read routes and their snapshot/subject semantics. */
enum FinanceReadRoute {
    EXPENSES("/expenses", "expense", false, false),
    EXPENSE("/expenses/%s", "expense", true, false),
    EXPENSE_HISTORY("/expenses/%s/history", "expense", true, true),
    SETTLEMENTS("/settlements", "settlement", false, false),
    SETTLEMENT("/settlements/%s", "settlement", true, false),
    SETTLEMENT_HISTORY("/settlements/%s/history", "settlement", true, true),
    BALANCES("/balances", null, false, false),
    JOURNAL("/history", null, false, true),
    ACTORS("/actors", null, false, false);

    private final String suffix;
    private final String subject;
    private final boolean entity;
    private final boolean history;

    FinanceReadRoute(String suffix, String subject, boolean entity, boolean history) {
        this.suffix = suffix;
        this.subject = subject;
        this.entity = entity;
        this.history = history;
    }

    String path(UUID group, Object key) {
        return "/api/finance/v1/groups/" + group + (entity ? suffix.formatted(key) : suffix);
    }

    boolean bounded() { return this != ACTORS; }
    String subject() { return subject; }
    boolean entity() { return entity; }
    boolean history() { return history; }
    boolean list() { return subject != null && !entity; }
    String notFoundCode() { return "finance_" + subject + "_not_found"; }
}
