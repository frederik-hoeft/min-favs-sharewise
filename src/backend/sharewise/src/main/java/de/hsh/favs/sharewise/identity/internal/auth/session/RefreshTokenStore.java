package de.hsh.favs.sharewise.identity.internal.auth.session;

/** Persists caller-allocated refresh generations; the application owns issuance and rotation. */
public interface RefreshTokenStore {

    /** Store only the verifier, never the raw secret or cookie bearer value. */
    void insert(RefreshTokenRecord record);
}
