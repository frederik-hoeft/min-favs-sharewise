package de.hsh.favs.sharewise.messaging;

/**
 * Port supplying the Messaging Gateway's own Service Principal JWT ({@code finance-messaging-gateway})
 * for private Finance projection calls (D4, OQ-5). Production signing/renewal attaches in Phase D
 * once P9.2b1 lands; test stubs remain strictly in test sources (INV-6).
 */
@FunctionalInterface
public interface ServiceCredentialProvider {

    String bearerToken();
}
