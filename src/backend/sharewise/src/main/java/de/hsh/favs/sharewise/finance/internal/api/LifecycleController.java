package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleCommand;
import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleFailure;
import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleService;
import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleSnapshot;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.web.ApiAccess;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Financial lifecycle transitions (P5.3). The handler rejects only a malformed group ID before
 * dispatch; administrator evidence is checked by the operation before the body's fields are
 * validated. The acknowledgment is the committed transition and is non-cacheable.
 */
@RestController
@ApiAccess
final class LifecycleController {

    static final String TRANSITIONS = GroupFinanceController.GROUP + "/transitions";

    private final OperationIngressDispatcher ingress;

    LifecycleController(OperationIngressDispatcher ingress) {
        this.ingress = Objects.requireNonNull(ingress, "ingress");
    }

    /** The requested state and the group head the caller reviewed; zero is a valid head. */
    record TransitionRequest(String newState, String expectedRevision) { }

    /** The committed transition: the requested group, the exact successor head and the new state. */
    record SnapshotDto(UUID groupId, String revision, String state) {

        static SnapshotDto of(LifecycleSnapshot snapshot) {
            return new SnapshotDto(snapshot.groupId(), FinancialRevisionCodec.encode(snapshot.revision()),
                FinancialReadBodies.stateName(snapshot.state()));
        }
    }

    @PostMapping(value = TRANSITIONS, consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> transition(@PathVariable String groupId, @RequestBody TransitionRequest request) {
        LifecycleCommand command = MonetaryMutationResponses.valid(command(groupId, request));
        Result<LifecycleSnapshot, LifecycleFailure> result =
            ingress.dispatch(LifecycleService.class, service -> service.transition(command));
        return result.fold(snapshot -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(SnapshotDto.of(snapshot)), LifecycleProblems::response);
    }

    /** Only the path is checked here; the body's fields travel undecided to the admitted operation. */
    private static Result<LifecycleCommand, ValidationErrors> command(String groupId, TransitionRequest request) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<UUID> group = PathIdentifiers.parse(PathIdentifiers.GROUP_ID, groupId, errors);
        if (!errors.isEmpty()) {
            return Result.err(new ValidationErrors(errors));
        }
        TransitionRequest body = request == null ? new TransitionRequest(null, null) : request;
        return Result.ok(new LifecycleCommand(group.orElseThrow(), body.newState(),
            ExpectedRevision.decodeHead(body.expectedRevision())));
    }
}
