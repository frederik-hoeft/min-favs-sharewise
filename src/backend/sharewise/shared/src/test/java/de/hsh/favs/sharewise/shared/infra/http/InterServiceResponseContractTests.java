package de.hsh.favs.sharewise.shared.infra.http;

import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.GROUPS;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.groupNotFoundContract;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.oversizeInvalidCredential;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.paddedOk;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.paddedProblem;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.utf8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.AuthorityResponse;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Probe;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Role;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.RoleResponse;
import de.hsh.favs.sharewise.shared.result.Result;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Success JSON, problem documents, denial mapping and protocol failures. */
class InterServiceResponseContractTests {
    @TempDir Path directory;
    private InterServiceHttpsFixture https;

    @BeforeEach
    void start() throws Exception {
        https = InterServiceHttpsFixture.start(directory);
    }

    @AfterEach
    void stop() {
        if (https != null) {
            https.close();
        }
    }

    @Test
    void problemDocumentsPreserveStatusWithoutInferringDenial() {
        InterServiceHttpFailure.Unavailable forbidden = https.problem(403, utf8("{\"code\":\"access_denied\"}"));
        assertEquals("http_error", forbidden.reason());
        assertEquals(Optional.of(403), forbidden.status());
        assertEquals(Optional.of("access_denied"), forbidden.problemCode());

        InterServiceHttpFailure.Unavailable nested = https.problem(403,
            utf8("{\"error\":{\"code\":\"invalid_credential\"},\"detail\":\"nested\"}"));
        assertEquals("http_error", nested.reason());
        assertEquals(Optional.of(403), nested.status());
        assertEquals(Optional.empty(), nested.problemCode());

        InterServiceHttpFailure.Unavailable duplicate = https.problem(403,
            utf8("{\"code\":\"access_denied\",\"code\":\"invalid_credential\"}"));
        assertEquals("http_error", duplicate.reason());
        assertEquals(Optional.empty(), duplicate.problemCode());

        InterServiceHttpFailure.Unavailable malformed = https.problem(500, utf8("{not json"));
        assertEquals("http_error", malformed.reason());
        assertEquals(Optional.of(500), malformed.status());
        assertEquals(Optional.empty(), malformed.problemCode());

        InterServiceHttpFailure.Unavailable numeric = https.problem(403, utf8("{\"code\":123}"));
        assertEquals(Optional.empty(), numeric.problemCode());
        assertEquals("http_error", numeric.reason());

        InterServiceHttpFailure.Unavailable oversize = https.problem(403, oversizeInvalidCredential());
        assertEquals("http_error", oversize.reason());
        assertEquals(Optional.of(403), oversize.status());
        assertEquals(Optional.empty(), oversize.problemCode());

        InterServiceHttpFailure.Unavailable exactLimit = https.problem(403, paddedProblem("access_denied", 8_192));
        assertEquals(Optional.of("access_denied"), exactLimit.problemCode());

        InterServiceHttpFailure.Unavailable contradictory = https.problem(403,
            utf8("{\"status\":503,\"title\":42,\"code\":\"access_denied\"}"));
        assertEquals("http_error", contradictory.reason());
        assertEquals(Optional.of(403), contradictory.status());
        assertEquals(Optional.empty(), contradictory.problemCode());
    }

    @Test
    void textPlainJsonDoesNotEstablishDenial() {
        https.problemStatus.set(404);
        https.problemContentType.set("text/plain");
        https.problemBody.set(utf8("{\"code\":\"group_not_found\"}"));
        InterServiceHttpClient client = https.client(false, Optional::empty);
        ResponseContract<Probe> contract = new ResponseContract<>() {
            @Override
            public Result<Probe, String> readSuccess(CompletedHttpResponse response) {
                return Result.err("unused");
            }

            @Override
            public Optional<InterServiceHttpFailure.Denied> denial(
                    DestinationId destination, int status, Optional<String> problemCode) {
                if (status == 404 && problemCode.filter("group_not_found"::equals).isPresent()) {
                    return Optional.of(InterServiceHttpFailure.denied(destination, status, "group_not_found"));
                }
                return Optional.empty();
            }
        };
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> result = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            contract);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            result.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Optional.of(404), unavailable.status());
        assertEquals(Optional.empty(), unavailable.problemCode());
        assertEquals(1, https.hits.get());
    }

    @Test
    void contradictoryProblemMembersDoNotEstablishDenial() {
        https.problemStatus.set(404);
        https.problemBody.set(utf8("{\"status\":503,\"title\":42,\"code\":\"group_not_found\"}"));
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> result = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            groupNotFoundContract());
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            result.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals(Optional.empty(), unavailable.problemCode());
        assertEquals(1, https.hits.get());
    }

    @Test
    void ambiguousContentTypeDoesNotEstablishDenial() {
        https.extraContentType.set("text/plain");
        https.problemStatus.set(404);
        https.problemBody.set(utf8("{\"code\":\"group_not_found\"}"));
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> result = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            groupNotFoundContract());
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            result.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals(Optional.empty(), unavailable.problemCode());
        assertEquals(1, https.hits.get());
    }

    @Test
    void blankContentTypeOnTransientStatusIsProtocolFailureWithoutRetry() {
        https.problemStatus.set(503);
        https.problemContentType.set("");
        https.problemBody.set(utf8("{\"code\":\"temporary\"}"));
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
            InterServiceHttpFailure.Unavailable.class,
            failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Optional.of(503), unavailable.status());
        assertEquals(Optional.empty(), unavailable.problemCode());
        assertEquals(1, https.hits.get());
    }

    @Test
    void combinedContentTypeOnTransientStatusIsProtocolFailureWithoutRetryAndOpensTheBreaker() {
        https.problemStatus.set(503);
        https.problemContentType.set("application/problem+json, text/plain");
        https.problemBody.set(utf8("{\"code\":\"temporary\"}"));
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        for (int i = 0; i < 4; i++) {
            Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
                Probe.class);
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
            assertEquals("http_error", unavailable.reason());
            assertEquals(Optional.of(503), unavailable.status());
            assertEquals(Optional.empty(), unavailable.problemCode());
        }
        assertEquals(4, https.hits.get());
        Result<Probe, InterServiceHttpFailure> open = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            Probe.class);
        assertEquals("circuit_open", ((InterServiceHttpFailure.Unavailable) open.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        assertEquals(4, https.hits.get());
    }

    @Test
    void malformedClaimedProblemOnTransientStatusIsNotRetried() {
        https.problemStatus.set(503);
        https.problemBody.set(utf8("{\"code\":123}"));
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            failed.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Optional.of(503), unavailable.status());
        assertEquals(Optional.empty(), unavailable.problemCode());
        assertEquals(1, https.hits.get());
    }

    @Test
    void malformedSuccessJsonIsUnavailableWithWireStatus() {
        https.assertMalformedSuccess("{\"permitted\":\"true\",\"user\":\"alice\",\"revision\":1}", AuthorityResponse.class);
        https.assertMalformedSuccess("{\"permitted\":true,\"user\":42,\"revision\":1}", AuthorityResponse.class);
        https.assertMalformedSuccess("{\"permitted\":true,\"user\":\"alice\",\"revision\":1.5}", AuthorityResponse.class);
        https.assertMalformedSuccess("{\"permitted\":true,\"user\":\"alice\",\"revision\":1,\"extra\":0}",
            AuthorityResponse.class);
        https.assertMalformedSuccess("{\"permitted\":true,\"permitted\":false,\"user\":\"alice\",\"revision\":1}",
            AuthorityResponse.class);
        https.assertMalformedSuccess("{\"permitted\":null,\"user\":\"alice\",\"revision\":1}", AuthorityResponse.class);
        https.assertMalformedSuccess("{\"role\":1}", RoleResponse.class);
        https.successBody.set(utf8("{\"permitted\":true,\"user\":\"alice\",\"revision\":1}"));
        Result<AuthorityResponse, InterServiceHttpFailure> ok = https.client(false, Optional::empty)
            .execute(GROUPS, InterServiceCall.get("/v1/verify"), AuthorityResponse.class);
        assertEquals(new AuthorityResponse(true, "alice", 1),
            ok.fold(value -> value, failure -> { throw new AssertionError(failure); }));
        https.successBody.set(utf8("{\"role\":\"ADMIN\"}"));
        Result<RoleResponse, InterServiceHttpFailure> role = https.client(false, Optional::empty)
            .execute(GROUPS, InterServiceCall.get("/v1/verify"), RoleResponse.class);
        assertEquals(new RoleResponse(Role.ADMIN),
            role.fold(value -> value, failure -> { throw new AssertionError(failure); }));
    }

    @Test
    void oversizedSuccessJsonIsUnavailableWithoutPublishingTheBody() {
        https.successBody.set(paddedOk(8_193));
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> oversize = client.execute(GROUPS,
            InterServiceCall.replaySafePost("/v1/verify", Map.of("kind", "identity"), InterServiceCallAuth.SERVICE_ONLY),
            Probe.class);
        InterServiceHttpFailure.Unavailable failure = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            oversize.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("http_error", failure.reason());
        assertEquals(1, https.hits.get());
    }

    @Test
    void recognizedDenialIsUnavailableToTheCallerAndDoesNotRetry() {
        https.problemStatus.set(404);
        https.problemBody.set(utf8("{\"code\":\"group_not_found\"}"));
        InterServiceHttpClient client = https.client(false, Optional::empty);
        ResponseContract<Probe> contract = new ResponseContract<>() {
            @Override
            public Result<Probe, String> readSuccess(CompletedHttpResponse response) {
                return Result.err("unused");
            }

            @Override
            public Optional<InterServiceHttpFailure.Denied> denial(
                    DestinationId destination, int status, Optional<String> problemCode) {
                if (status == 404 && problemCode.filter("group_not_found"::equals).isPresent()) {
                    return Optional.of(InterServiceHttpFailure.denied(destination, status, "group_not_found"));
                }
                return Optional.empty();
            }
        };
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> denied = client.execute(GROUPS, InterServiceCall.get("/v1/problem"),
            contract);
        InterServiceHttpFailure.Denied failure = assertInstanceOf(InterServiceHttpFailure.Denied.class,
            denied.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals(404, failure.status());
        assertEquals(Optional.of("group_not_found"), failure.problemCode());
        assertEquals(1, https.hits.get());
    }

    @Test
    void mismatchedSuccessBodyIsProtocolFailureWithoutRetry() {
        https.successBody.set(utf8("{\"ok\":\"true\"}"));
        InterServiceHttpClient client = https.client(false, Optional::empty);
        ResponseContract<Probe> contract = new ResponseContract<>() {
            @Override
            public Result<Probe, String> readSuccess(CompletedHttpResponse response) {
                return Result.err("identity_mismatch");
            }

            @Override
            public Optional<InterServiceHttpFailure.Denied> denial(
                    DestinationId destination, int status, Optional<String> problemCode) {
                return Optional.empty();
            }
        };
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            contract);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            failed.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("identity_mismatch", unavailable.reason());
        assertEquals(Optional.of(200), unavailable.status());
        assertEquals(1, https.hits.get());
    }

    @Test
    void unexpectedSuccessStatusIsProtocolFailureWithoutRetryAndOpensTheBreaker() {
        https.status.set(202);
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        for (int i = 0; i < 4; i++) {
            Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
            assertEquals("http_error", unavailable.reason());
            assertEquals(Optional.of(202), unavailable.status());
        }
        assertEquals(4, https.hits.get());
        Result<Probe, InterServiceHttpFailure> open = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("circuit_open", ((InterServiceHttpFailure.Unavailable) open.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        assertEquals(4, https.hits.get());
    }

    @Test
    void wildcardSuccessMediaTypeIsProtocolFailureWithoutRetry() {
        https.successContentType.set("application/*+json");
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Optional.of(200), unavailable.status());
        assertEquals(1, https.hits.get());
    }

    @Test
    void unexpectedSuccessMediaTypeIsProtocolFailureWithoutRetry() {
        https.successContentType.set("text/plain");
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("http_error", unavailable.reason());
        assertEquals(Optional.of(200), unavailable.status());
        assertEquals(1, https.hits.get());
    }

    @Test
    void refusalsDoNotOpenTheBreaker() {
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        for (int i = 0; i < 8; i++) {
            Result<Probe, InterServiceHttpFailure> refused = client.execute(GROUPS, InterServiceCall.get("/v1/unauth"),
                Probe.class);
            assertEquals("unauthorized", ((InterServiceHttpFailure.Unavailable) refused.fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());
        }
        https.status.set(200);
        Result<Probe, InterServiceHttpFailure> ok = client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
        assertEquals("true", ok.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
    }
}
