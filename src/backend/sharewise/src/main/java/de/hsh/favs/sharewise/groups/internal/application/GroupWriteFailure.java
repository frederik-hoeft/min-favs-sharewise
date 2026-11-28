package de.hsh.favs.sharewise.groups.internal.application;

/** A write attempt either rejects the business operation or requires caller reconciliation. */
public sealed interface GroupWriteFailure permits GroupFailure, MissingCallerProjection {
}
