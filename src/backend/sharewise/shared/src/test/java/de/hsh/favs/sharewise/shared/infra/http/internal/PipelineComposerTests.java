package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.JsonResponseContract;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PipelineComposerTests {
    private static final DestinationId GROUPS = new DestinationId("groups");
    private static final HttpDestination ENDPOINT = HttpDestination.of(
        GROUPS, URI.create("https://groups.test"), "urn:sharewise:api:groups", false);

    @Test
    void shuffledAttemptPrioritiesProduceTheSameInvocationOrder() {
        List<String> first = new ArrayList<>();
        List<String> second = new ArrayList<>();
        LogicalDispatch outerFirst = PipelineComposer.compose(ENDPOINT, List.of(),
            new RecordingAdapter("adapter"),
            List.of(recordingAttempt("gate", 0, first), recordingAttempt("prepared", 200, first)));
        LogicalDispatch outerSecond = PipelineComposer.compose(ENDPOINT, List.of(),
            new RecordingAdapter("adapter"),
            List.of(recordingAttempt("prepared", 200, second), recordingAttempt("gate", 0, second)));
        assertEquals("ok", dispatch(outerFirst));
        assertEquals("ok", dispatch(outerSecond));
        assertEquals(List.of("gate", "prepared"), first);
        assertEquals(List.of("gate", "prepared"), second);
    }

    @Test
    void duplicateAttemptPriorityIsRejected() {
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, List.of(), new RecordingAdapter("adapter"),
                List.of(recordingAttempt("gate", 0, new ArrayList<>()),
                    recordingAttempt("prepared", 0, new ArrayList<>()))));
        assertTrue(duplicate.getMessage().contains("priority"));
    }

    @Test
    void duplicateAttemptIdIsRejected() {
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, List.of(), new RecordingAdapter("adapter"),
                List.of(recordingAttempt("gate", 0, new ArrayList<>()),
                    recordingAttempt("gate", 100, new ArrayList<>()))));
        assertTrue(duplicate.getMessage().contains("id"));
    }

    @Test
    void missingAttemptHandlersAreRejected() {
        IllegalStateException missing = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, List.of(), new RecordingAdapter("adapter"), List.of()));
        assertTrue(missing.getMessage().contains("attempt"));
    }

    @Test
    void attemptWrapperRequiresNext() {
        IllegalStateException missing = assertThrows(IllegalStateException.class,
            () -> PipelineComposer.compose(ENDPOINT, List.of(), new RecordingAdapter("adapter"),
                List.of(new WrapperWithoutNext())));
        assertTrue(missing.getMessage().contains("next"));
    }

    private static String dispatch(LogicalDispatch pipeline) {
        PreparedCall<String> call = new PreparedCall<>(ENDPOINT, InterServiceCall.get("/v1/echo"),
            URI.create("https://groups.test/v1/echo"), Optional.empty(), Optional.empty(),
            JsonResponseContract.of(String.class));
        return pipeline.dispatch(call).fold(value -> value, error -> {
            throw new AssertionError(error);
        });
    }

    private static AttemptHandlerFactory recordingAttempt(String id, int priority, List<String> trace) {
        return new AttemptHandlerFactory() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public int priority() {
                return priority;
            }

            @Override
            public AttemptDispatch create(HttpDestination destination, Optional<AttemptDispatch> next) {
                return new AttemptDispatch() {
                    @Override
                    public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
                        trace.add(id);
                        if (next.isPresent()) {
                            return next.get().attempt(call);
                        }
                        return success();
                    }
                };
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> AttemptOutcome<T> success() {
        return (AttemptOutcome<T>) new AttemptOutcome<String>(Result.ok("ok"),
            AttemptOutcome.BreakerClass.SUCCESS,
            AttemptOutcome.RetryClass.NOT_RETRYABLE,
            false);
    }

    private static final class RecordingAdapter implements LogicalAttemptAdapterFactory {
        private final String id;

        private RecordingAdapter(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public LogicalDispatch create(HttpDestination destination, AttemptDispatch attempts) {
            return new OnceHandler(attempts);
        }
    }

    private static final class WrapperWithoutNext implements AttemptHandlerFactory {
        @Override
        public String id() {
            return "wrapper";
        }

        @Override
        public int priority() {
            return 0;
        }

        @Override
        public AttemptDispatch create(HttpDestination destination, Optional<AttemptDispatch> next) {
            return new AttemptGateHandler(destination.id(), List.of(),
                next.orElseThrow(() -> new IllegalStateException("Attempt wrapper requires next")));
        }
    }
}
