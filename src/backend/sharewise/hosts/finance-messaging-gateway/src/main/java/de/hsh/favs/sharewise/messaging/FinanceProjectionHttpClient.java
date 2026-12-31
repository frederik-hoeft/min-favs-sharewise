package de.hsh.favs.sharewise.messaging;

import de.hsh.favs.sharewise.shared.infra.http.CompletedHttpResponse;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.JsonResponseContract;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Sends decoded Group facts to the single configured Finance projection target, either the
 * modulith or P9.6a's internal port (D3, D4).
 *
 * <p>The shared client supplies verified HTTPS, the gateway's own Service JWT, bounded timeouts
 * and exactly one attempt. This adapter owns the routes, the bodies and the correlation of a
 * success with the submitted fact. It has no shard awareness and no circuit breaker.
 */
public final class FinanceProjectionHttpClient {

    public static final DestinationId DESTINATION = new DestinationId("finance-projection");
    /** Audience of the Finance API's Service JWTs (P9.3c OQ-5). */
    public static final String AUDIENCE = "urn:sharewise:api:finance";

    private static final Set<String> OUTCOMES = Set.of("COMMITTED", "NO_OP");
    /** The codes of Finance, its admission and P9.6a. Codes reach logs, so any other remote text is dropped. */
    private static final Set<String> PROBLEM_CODES = Set.of(ApiProblems.CODE_VALIDATION_FAILED,
            ApiProblems.CODE_MALFORMED_REQUEST, ApiProblems.CODE_METHOD_NOT_ALLOWED,
            ApiProblems.CODE_UNSUPPORTED_MEDIA_TYPE, ApiProblems.CODE_NOT_FOUND, ApiProblems.CODE_INTERNAL_ERROR,
            "authentication_required", "invalid_credential", "access_denied", "invalid_routing_path",
            "route_not_found", "finance_shard_bad_gateway", "finance_shard_overloaded", "finance_shard_timeout",
            "finance_shard_unavailable");

    private final InterServiceHttpClient http;

    public FinanceProjectionHttpClient(InterServiceHttpClient http) {
        this.http = Objects.requireNonNull(http, "http");
        http.requireDestination(DESTINATION);
    }

    public ProjectionAttemptResult send(GroupFact fact) {
        Objects.requireNonNull(fact, "fact");
        String path = "/api/finance/v1/groups/" + fact.groupId() + "/internal/events/" + fact.projectionSubPath();
        InterServiceCall call = InterServiceCall.post(path, body(fact), InterServiceCallAuth.SERVICE_ONLY);
        Result<ProjectionOutcome, InterServiceHttpFailure> result =
                http.execute(DESTINATION, call, new CorrelatedOutcome(fact));
        return switch (result) {
            case Result.Ok<ProjectionOutcome, InterServiceHttpFailure>(ProjectionOutcome outcome) ->
                    new ProjectionAttemptResult.Succeeded(200, outcome.outcome());
            case Result.Err<ProjectionOutcome, InterServiceHttpFailure>(InterServiceHttpFailure failure) ->
                    failed(failure);
        };
    }

    private static ProjectionAttemptResult failed(InterServiceHttpFailure failure) {
        return switch (failure) {
            case InterServiceHttpFailure.Denied denied ->
                    new ProjectionAttemptResult.HttpRejected(denied.status(), knownCode(denied.problemCode()));
            case InterServiceHttpFailure.Unavailable unavailable -> {
                if (unavailable.status().isEmpty()) {
                    yield new ProjectionAttemptResult.TransportFailure(unavailable.reason());
                }
                int status = unavailable.status().get();
                yield status >= 200 && status < 300
                        ? new ProjectionAttemptResult.InvalidSuccessResponse(status, unavailable.reason())
                        : new ProjectionAttemptResult.HttpRejected(status, knownCode(unavailable.problemCode()));
            }
        };
    }

    private static String knownCode(Optional<String> problemCode) {
        return problemCode.filter(PROBLEM_CODES::contains).orElse(null);
    }

    private static Object body(GroupFact fact) {
        String occurredAt = fact.occurredAt().toString();
        return switch (fact) {
            case GroupFact.GroupCreatedFact created ->
                    new GroupCreatedBody(created.eventId(), created.groupId(), occurredAt);
            case GroupFact.MemberAddedFact added ->
                    new MembershipBody(added.eventId(), added.groupId(), added.userId(),
                            added.membershipRevision(), occurredAt);
            case GroupFact.MemberRemovedFact removed ->
                    new MembershipBody(removed.eventId(), removed.groupId(), removed.userId(),
                            removed.membershipRevision(), occurredAt);
        };
    }

    record GroupCreatedBody(String eventId, String groupId, String occurredAt) {
    }

    record MembershipBody(String eventId, String groupId, String userId, long membershipRevision,
            String occurredAt) {
    }

    record ProjectionOutcome(String eventId, String groupId, String outcome) {
    }

    /** Accepts only a {@code 200} that names the submitted fact and a known outcome (INV-2). */
    private record CorrelatedOutcome(GroupFact fact) implements ResponseContract<ProjectionOutcome> {

        private static final JsonResponseContract<ProjectionOutcome> JSON =
                JsonResponseContract.of(ProjectionOutcome.class);

        @Override
        public Result<ProjectionOutcome, String> readSuccess(CompletedHttpResponse response) {
            if (response.status() != 200) {
                return Result.err("unexpected_2xx_status");
            }
            return switch (JSON.readSuccess(response)) {
                case Result.Ok<ProjectionOutcome, String>(ProjectionOutcome outcome) -> correlate(outcome);
                case Result.Err<ProjectionOutcome, String> ignored -> Result.err("invalid_success_body");
            };
        }

        private Result<ProjectionOutcome, String> correlate(ProjectionOutcome outcome) {
            if (!fact.eventId().equals(outcome.eventId())) {
                return Result.err("event_id_mismatch");
            }
            if (!fact.groupId().equals(outcome.groupId())) {
                return Result.err("group_id_mismatch");
            }
            if (outcome.outcome() == null || !OUTCOMES.contains(outcome.outcome())) {
                return Result.err("unknown_outcome");
            }
            return Result.ok(outcome);
        }

        @Override
        public Optional<InterServiceHttpFailure.Denied> denial(
                DestinationId destination, int status, Optional<String> problemCode) {
            return Optional.empty();
        }
    }
}
