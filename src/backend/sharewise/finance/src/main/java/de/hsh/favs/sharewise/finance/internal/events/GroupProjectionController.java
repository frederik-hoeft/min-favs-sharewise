package de.hsh.favs.sharewise.finance.internal.events;

import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.projection.ActivateFinancialGroup;
import de.hsh.favs.sharewise.finance.internal.projection.ActivationOutcome;
import de.hsh.favs.sharewise.finance.internal.projection.ApplyMembershipChange;
import de.hsh.favs.sharewise.finance.internal.projection.FinanceProjectionService;
import de.hsh.favs.sharewise.finance.internal.projection.MembershipOutcome;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.web.ApiAccess;
import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.infra.web.FieldErrorDetail;
import de.hsh.favs.sharewise.shared.infra.web.MaxRequestBody;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ContentTooLargeException;

/**
 * Private HTTP ingress for Group facts, called only by the Finance Messaging Gateway. It dispatches
 * the same projection operations as {@link GroupEventListener}, so a fact may arrive through both.
 *
 * <p>Route admission is the only caller check. Each valid request dispatches exactly one operation.
 * The controller owns no transaction, so a success is written only after the operation committed or
 * abstained. Every input that can never become valid answers {@code 400 validation_failed}, on which
 * the gateway gives up the fact. Operation failures propagate to the common problem handling and
 * claim nothing about what was committed; the gateway delivers the fact again.
 */
@RestController
@ApiAccess(value = ApiAccess.Mode.SERVICE, principals = FinanceProjectionProtocol.GATEWAY_PRINCIPAL,
    audience = FinanceProjectionProtocol.AUDIENCE)
@RequestMapping(path = FinanceProjectionProtocol.EVENTS, produces = MediaType.APPLICATION_JSON_VALUE)
final class GroupProjectionController {

    private static final Logger LOG = LoggerFactory.getLogger(GroupProjectionController.class);

    private final OperationIngressDispatcher ingress;

    GroupProjectionController(OperationIngressDispatcher ingress) {
        this.ingress = Objects.requireNonNull(ingress, "ingress");
    }

    /** Whether the fact changed Finance state or was already reflected in it. */
    enum Outcome { COMMITTED, NO_OP }

    /** Echoes the fact's identity, so the gateway acknowledges only the fact it sent. */
    record ProjectionResult(UUID eventId, UUID groupId, Outcome outcome) {
    }

    @PostMapping(path = FinanceProjectionProtocol.GROUP_CREATED, consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ProjectionResult> groupCreated(@PathVariable String groupId,
            @MaxRequestBody(FinanceProjectionProtocol.MAX_FACT_BYTES) @RequestBody
            GroupFactRequest.GroupCreated fact) {
        fact.requireValid(groupId);
        ActivationOutcome outcome = ingress.dispatch(FinanceProjectionService.class,
            projection -> projection.activate(new ActivateFinancialGroup(fact.groupId())));
        return settled(fact, switch (outcome) {
            case ACTIVATED -> Outcome.COMMITTED;
            case UNCHANGED -> Outcome.NO_OP;
        });
    }

    @PostMapping(path = FinanceProjectionProtocol.MEMBER_ADDED, consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ProjectionResult> memberAdded(@PathVariable String groupId,
            @MaxRequestBody(FinanceProjectionProtocol.MAX_FACT_BYTES) @RequestBody
            GroupFactRequest.MembershipChanged fact) {
        return applyMembership(groupId, fact, MembershipState.ACTIVE);
    }

    @PostMapping(path = FinanceProjectionProtocol.MEMBER_REMOVED, consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ProjectionResult> memberRemoved(@PathVariable String groupId,
            @MaxRequestBody(FinanceProjectionProtocol.MAX_FACT_BYTES) @RequestBody
            GroupFactRequest.MembershipChanged fact) {
        return applyMembership(groupId, fact, MembershipState.REMOVED);
    }

    private ResponseEntity<ProjectionResult> applyMembership(String groupId, GroupFactRequest.MembershipChanged fact,
            MembershipState state) {
        fact.requireValid(groupId);
        MembershipOutcome outcome = ingress.dispatch(FinanceProjectionService.class,
            projection -> projection.applyMembershipChange(new ApplyMembershipChange(
                fact.groupId(), fact.userId(), fact.membershipRevision(), state)));
        return settled(fact, switch (outcome) {
            case INSERTED, SUPERSEDED -> Outcome.COMMITTED;
            case UNCHANGED -> Outcome.NO_OP;
        });
    }

    private static ResponseEntity<ProjectionResult> settled(GroupFactRequest fact, Outcome outcome) {
        LOG.debug("Settled {} {} for group {}: {}", fact.getClass().getSimpleName(), fact.eventId(), fact.groupId(),
            outcome);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(new ProjectionResult(fact.eventId(), fact.groupId(), outcome));
    }

    /**
     * A body that arrived but does not decode is a permanent fact error. A body that could not be
     * read from the connection says nothing about the fact and must not be reported as invalid. The
     * server may replace this answer with its own error response, which carries no problem code.
     */
    @ExceptionHandler
    ResponseEntity<ProblemDetail> undecodable(HttpMessageNotReadableException failure) {
        if (failure.getCause() instanceof IOException) {
            return ApiProblems.response(HttpStatus.BAD_REQUEST, ApiProblems.CODE_MALFORMED_REQUEST, "Bad Request",
                "Failed to read request");
        }
        return invalidBody("malformed", "Expected one JSON object with exactly the fact's fields.");
    }

    @ExceptionHandler
    ResponseEntity<ProblemDetail> oversized(ContentTooLargeException failure) {
        return invalidBody("too_large",
            "Expected at most " + FinanceProjectionProtocol.MAX_FACT_BYTES + " bytes.");
    }

    private static ResponseEntity<ProblemDetail> invalidBody(String code, String message) {
        return ApiProblems.toResponse(ApiProblems.validationFailed("Request validation failed.",
            List.of(new FieldErrorDetail("body", code, message))));
    }
}
