/**
 * Broker publication of the versioned integration facts (P9.3a).
 *
 * <p>Host-local composition for the transitional modulith: Spring Modulith's registry-backed
 * externalizer publishes IAM and Group facts to their RabbitMQ exchanges with publisher confirms,
 * mandatory routing and one broker identity per producer. The module publishes no API; it only
 * consumes the producers' event and wire contracts. It is active only when
 * {@code sharewise.messaging.broker.enabled=true}.
 */
@ApplicationModule(allowedDependencies = {
    "identity::events", "identity::events-wire", "groups::events", "groups::events-wire"})
package de.hsh.favs.sharewise.brokerpublication;

import org.springframework.modulith.ApplicationModule;
