package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;

/** Test sequencing for destination circuit breakers without waiting on open-wait timers. */
public final class HttpClientBreakers {
    private HttpClientBreakers() {
    }

    public static void enterHalfOpen(InterServiceHttpClient client, DestinationId destination) {
        ((DefaultInterServiceHttpClient) client).enterHalfOpen(destination);
    }
}
