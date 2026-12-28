/**
 * Broker wire codecs for the versioned Group integration facts (P9.3a, D2).
 *
 * <p>Each logical type has one explicit codec built on the shared
 * {@code identity::events-wire} rules. Consumers dispatch only on the logical type.
 */
@NamedInterface("events-wire")
package de.hsh.favs.sharewise.groups.events.wire;

import org.springframework.modulith.NamedInterface;
