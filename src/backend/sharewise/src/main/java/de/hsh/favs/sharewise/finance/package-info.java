/**
 * Finance owns the financial group lifecycle, actor identities and financial history.
 *
 * <p>It consumes Group Management's integration events to project group roots and retained actors,
 * and its authorization contract to admit group members. It publishes no Java API.
 */
@ApplicationModule(allowedDependencies = {
    "groups", "groups::events", "shared::claims", "shared::di", "shared::jooq", "shared::result",
    "shared::transactions", "shared::validation", "shared::web"})
package de.hsh.favs.sharewise.finance;

import org.springframework.modulith.ApplicationModule;
