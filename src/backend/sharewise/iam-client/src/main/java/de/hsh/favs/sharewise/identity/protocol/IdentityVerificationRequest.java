package de.hsh.favs.sharewise.identity.protocol;

/** Self-scoped IAM identity verification request. The subject is the admitted caller. */
public record IdentityVerificationRequest(String kind) {
}
