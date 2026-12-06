package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.accounting.AllocationCandidate;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import de.hsh.favs.sharewise.finance.internal.accounting.SplitConfiguration;
import de.hsh.favs.sharewise.finance.internal.accounting.SplitIssue;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.validation.CanonicalUuid;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.DomainObjectFactory;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Validates untrusted expense input and determines its shares, reporting every detectable error, up to
 * the limit of {@link FieldErrors}, with the property names and indices of the request. Errors of single
 * properties precede those of list elements, so the limit omits only further list elements.
 *
 * <p>Errors that belong to one property or list element are detected here, because the calculator
 * reports only its first issue without a position. The sum of fixed shares is the calculator's
 * decision alone and is checked once the total and all shares are individually valid.
 */
final class ExpenseTermsFactory implements DomainObjectFactory<ExpenseTerms, ExpenseInput> {

    private static final String NAME = "name";
    private static final String DESCRIPTION = "description";
    private static final String TOTAL = "totalAmountMinor";
    private static final String STRATEGY = "splitStrategy";
    private static final String PARTICIPANTS = "participantIds";
    private static final String ALLOCATIONS = "allocations";

    @Override
    public Result<ExpenseTerms, ValidationErrors> createFrom(ExpenseInput input) {
        FieldErrors errors = new FieldErrors();
        Optional<ExpenseTerms> terms = terms(input, errors);
        return errors.count() == 0 ? Result.ok(terms.orElseThrow()) : Result.err(errors.toValidationErrors());
    }

    /**
     * Validates a correction. The expected revision is the request's first property, so its error is
     * reported first and counts toward the same limit.
     */
    Result<Correction, ValidationErrors> correctionFrom(Result<FinancialRevision, ValidationError> expectedRevision,
            ExpenseInput input) {
        FieldErrors errors = new FieldErrors();
        Optional<FinancialRevision> revision = switch (expectedRevision) {
            case Result.Ok<FinancialRevision, ValidationError>(FinancialRevision valid) -> Optional.of(valid);
            case Result.Err<FinancialRevision, ValidationError>(ValidationError error) -> {
                errors.add(error);
                yield Optional.empty();
            }
        };
        Optional<ExpenseTerms> terms = terms(input, errors);
        return errors.count() == 0
            ? Result.ok(new Correction(revision.orElseThrow(), terms.orElseThrow()))
            : Result.err(errors.toValidationErrors());
    }

    /** Validated correction input: the version the caller edited and the complete new content. */
    record Correction(FinancialRevision expectedRevision, ExpenseTerms terms) {
    }

    /** The validated terms, or empty after adding at least one error. */
    private static Optional<ExpenseTerms> terms(ExpenseInput input, FieldErrors errors) {
        int before = errors.count();
        Optional<ExpenseName> name = name(input.name(), errors);
        Optional<Optional<ExpenseDescription>> description = description(input.description(), errors);
        Optional<ExpenseAmount> total = total(input.totalAmountMinor(), errors);
        Optional<RequestedSplit> requested = requestedSplit(input, errors);
        Optional<ExpenseSplit> split = total.isPresent() && requested.isPresent()
            ? calculate(total.get(), requested.get(), errors)
            : Optional.empty();
        if (errors.count() > before) {
            return Optional.empty();
        }
        return Optional.of(new ExpenseTerms(name.orElseThrow(), description.orElseThrow(), split.orElseThrow()));
    }

    private static Optional<ExpenseName> name(String raw, FieldErrors errors) {
        return switch (ExpenseName.parse(raw)) {
            case Result.Ok<ExpenseName, ExpenseTextViolation>(ExpenseName name) -> Optional.of(name);
            case Result.Err<ExpenseName, ExpenseTextViolation>(ExpenseTextViolation violation) -> {
                errors.add(new ValidationError(NAME, code(violation), switch (violation) {
                    case REQUIRED -> "Enter an expense name.";
                    case TOO_LONG -> "Use at most " + ExpenseName.MAX_CODE_POINTS + " characters.";
                    case CONTROL_CHARACTER -> "Remove tabs, line breaks and other control characters.";
                    case UNSUPPORTED_CHARACTER -> "Enter supported text containing a letter or number.";
                }));
                yield Optional.empty();
            }
        };
    }

    /** The outer optional is empty for a rejected description, the inner one for an absent description. */
    private static Optional<Optional<ExpenseDescription>> description(String raw, FieldErrors errors) {
        return switch (ExpenseDescription.parse(raw)) {
            case Result.Ok<Optional<ExpenseDescription>, ExpenseTextViolation>(
                Optional<ExpenseDescription> description) -> Optional.of(description);
            case Result.Err<Optional<ExpenseDescription>, ExpenseTextViolation>(ExpenseTextViolation violation) -> {
                errors.add(new ValidationError(DESCRIPTION, code(violation), switch (violation) {
                    case REQUIRED -> "Enter a description.";
                    case TOO_LONG -> "Use at most " + ExpenseDescription.MAX_CODE_POINTS + " characters.";
                    case CONTROL_CHARACTER -> "Line breaks are allowed; remove tabs and other control characters.";
                    case UNSUPPORTED_CHARACTER -> "Enter supported text without invisible or decorative characters.";
                }));
                yield Optional.empty();
            }
        };
    }

    private static Optional<ExpenseAmount> total(BigInteger minor, FieldErrors errors) {
        if (minor == null) {
            errors.add(required(TOTAL, "Enter the total amount."));
            return Optional.empty();
        }
        Optional<ExpenseAmount> amount = bounded(minor).filter(candidate -> candidate.value() > 0);
        if (amount.isEmpty()) {
            errors.add(new ValidationError(TOTAL, "out_of_range",
                "Enter a positive amount of at most " + ExpenseAmount.MAX_VALUE + " cents."));
        }
        return amount;
    }

    /**
     * The split the request asks for, or empty if its strategy or the list of that strategy is invalid.
     * A list of the other strategy is an error of the request, but it does not prevent calculating the
     * requested split, so a mismatched sum is still reported. An unknown strategy does not say which
     * list is meant, but malformed elements of the given lists are still errors.
     */
    private static Optional<RequestedSplit> requestedSplit(ExpenseInput input, FieldErrors errors) {
        return switch (input.splitStrategy()) {
            case "equal" -> {
                rejectForeignList(ALLOCATIONS, input.allocations(), errors);
                yield equal(input.participantIds(), errors);
            }
            case "fixed" -> {
                rejectForeignList(PARTICIPANTS, input.participantIds(), errors);
                yield fixed(input.allocations(), errors);
            }
            case null, default -> {
                errors.add(input.splitStrategy() == null
                    ? required(STRATEGY, "Select how to split the expense.")
                    : new ValidationError(STRATEGY, "invalid", "Select an equal or a fixed split."));
                if (input.participantIds() != null) {
                    participantIds(input.participantIds(), errors);
                }
                if (input.allocations() != null) {
                    allocations(input.allocations(), errors);
                }
                yield Optional.empty();
            }
        };
    }

    private static void rejectForeignList(String field, List<?> list, FieldErrors errors) {
        if (list != null) {
            errors.add(new ValidationError(field, "not_allowed", "This list does not belong to the selected split."));
        }
    }

    /** The equal split, or empty if the list is missing or any participant is invalid. */
    private static Optional<RequestedSplit> equal(List<String> raw, FieldErrors errors) {
        if (raw == null || raw.isEmpty()) {
            errors.add(required(PARTICIPANTS, "Select at least one participant."));
            return Optional.empty();
        }
        List<UUID> participants = participantIds(raw, errors);
        return participants.size() == raw.size()
            ? Optional.of(new RequestedSplit(participants, new SplitConfiguration.Equal()))
            : Optional.empty();
    }

    /** The fixed split, or empty if the list is missing or any share is invalid. */
    private static Optional<RequestedSplit> fixed(List<ExpenseInput.Share> raw, FieldErrors errors) {
        if (raw == null || raw.isEmpty()) {
            errors.add(required(ALLOCATIONS, "Enter at least one share."));
            return Optional.empty();
        }
        List<AllocationCandidate> candidates = allocations(raw, errors);
        return candidates.size() == raw.size()
            ? Optional.of(new RequestedSplit(candidates.stream().map(AllocationCandidate::participantId).toList(),
                new SplitConfiguration.Fixed(candidates)))
            : Optional.empty();
    }

    /** The valid participants; every other element adds an error. */
    private static List<UUID> participantIds(List<String> raw, FieldErrors errors) {
        Set<UUID> seen = new HashSet<>();
        List<UUID> participants = new ArrayList<>(raw.size());
        for (int index = 0; index < raw.size(); index++) {
            participant(PARTICIPANTS + "[" + index + "]", raw.get(index), seen, errors).ifPresent(participants::add);
        }
        return participants;
    }

    /** The valid shares; every other element adds at least one error. */
    private static List<AllocationCandidate> allocations(List<ExpenseInput.Share> raw, FieldErrors errors) {
        Set<UUID> seen = new HashSet<>();
        List<AllocationCandidate> candidates = new ArrayList<>(raw.size());
        for (int index = 0; index < raw.size(); index++) {
            String path = ALLOCATIONS + "[" + index + "]";
            ExpenseInput.Share share = raw.get(index);
            if (share == null) {
                errors.add(required(path, "Enter a participant and a share."));
                continue;
            }
            Optional<UUID> participant = participant(path + ".participantId", share.participantId(), seen, errors);
            Optional<ExpenseAmount> amount = share(path + ".amountMinor", share.amountMinor(), errors);
            if (participant.isPresent() && amount.isPresent()) {
                candidates.add(new AllocationCandidate(participant.get(), amount.get().toMoney()));
            }
        }
        return candidates;
    }

    private static Optional<UUID> participant(String path, String raw, Set<UUID> seen, FieldErrors errors) {
        if (raw == null) {
            errors.add(required(path, "Select a participant."));
            return Optional.empty();
        }
        Optional<UUID> participant = CanonicalUuid.parse(raw);
        if (participant.isEmpty()) {
            errors.add(new ValidationError(path, "invalid", "Select a valid participant."));
            return Optional.empty();
        }
        if (!seen.add(participant.get())) {
            errors.add(new ValidationError(path, "duplicate", "Select each participant only once."));
            return Optional.empty();
        }
        return participant;
    }

    private static Optional<ExpenseAmount> share(String path, BigInteger minor, FieldErrors errors) {
        if (minor == null) {
            errors.add(required(path, "Enter a share."));
            return Optional.empty();
        }
        Optional<ExpenseAmount> amount = bounded(minor);
        if (amount.isEmpty()) {
            errors.add(new ValidationError(path, "out_of_range",
                "Enter a nonnegative amount of at most " + ExpenseAmount.MAX_VALUE + " cents."));
        }
        return amount;
    }

    /** The calculator's own range rule, so both always agree. */
    private static Optional<ExpenseAmount> bounded(BigInteger minor) {
        return ExpenseAmount.tryFromMoney(Money.ofMinor(minor)).fold(Optional::of, issue -> Optional.empty());
    }

    private static Optional<ExpenseSplit> calculate(ExpenseAmount total, RequestedSplit requested,
            FieldErrors errors) {
        return switch (ExpenseSplit.calculate(total, requested.participants(), requested.configuration())) {
            case Result.Ok<ExpenseSplit, SplitIssue>(ExpenseSplit split) -> Optional.of(split);
            case Result.Err<ExpenseSplit, SplitIssue>(SplitIssue issue) -> {
                errors.add(switch (issue) {
                    case NONCONSERVATION -> new ValidationError(ALLOCATIONS, "sum_mismatch",
                        "The shares must add up to the total amount.");
                    // Every other issue was already reported with its position.
                    case INVALID_TOTAL, INVALID_PARTICIPANTS, INVALID_ALLOCATIONS, INVALID_SHARE ->
                        throw new IllegalStateException("Split calculation rejected validated input: " + issue);
                });
                yield Optional.empty();
            }
        };
    }

    private static ValidationError required(String field, String message) {
        return new ValidationError(field, "required", message);
    }

    private static String code(ExpenseTextViolation violation) {
        return switch (violation) {
            case REQUIRED -> "required";
            case TOO_LONG -> "too_long";
            case CONTROL_CHARACTER -> "control_character";
            case UNSUPPORTED_CHARACTER -> "unsupported_character";
        };
    }

    private record RequestedSplit(List<UUID> participants, SplitConfiguration configuration) {
    }
}
