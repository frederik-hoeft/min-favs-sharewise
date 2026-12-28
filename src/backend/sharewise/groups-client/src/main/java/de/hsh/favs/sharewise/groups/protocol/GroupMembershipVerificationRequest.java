package de.hsh.favs.sharewise.groups.protocol;

/** Self-scoped Group membership verification request. The subject is the admitted caller. */
public record GroupMembershipVerificationRequest(String kind, String scope) {
}
