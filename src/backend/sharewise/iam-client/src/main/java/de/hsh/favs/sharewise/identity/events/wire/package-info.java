/**
 * Broker wire contract for versioned integration facts (P9.3a, D2).
 *
 * <p>{@link de.hsh.favs.sharewise.identity.events.wire.WireFact} is the transport-neutral view of
 * one AMQP message: logical type, message ID, content type and UTF-8 JSON body. Each logical type
 * has one explicit codec; there is no Java type header, class-name dispatch or polymorphic
 * deserialization. {@link de.hsh.favs.sharewise.identity.events.wire.FactJson} holds the strict
 * decoding rules that every codec shares.
 */
@NamedInterface("events-wire")
package de.hsh.favs.sharewise.identity.events.wire;

import org.springframework.modulith.NamedInterface;
