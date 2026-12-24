/**
 * Destination-scoped authenticated HTTP for authority-client adapters.
 *
 * <p>The {@code shared::http} named interface exposes bounded RestClient calls that
 * attach a fresh Service JWT and, when the operation is a direct IAM user, the
 * original admitted user credential. Adapters own request/response DTOs and
 * result mapping. This package does not authorize domain actions.
 */
@NamedInterface("http")
package de.hsh.favs.sharewise.shared.infra.http;

import org.springframework.modulith.NamedInterface;
