package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.shared.infra.web.RequestValidationException;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.net.URI;
import java.util.function.Function;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;

/** Common committed acknowledgments and structural command validation. */
final class MonetaryMutationResponses {
    private MonetaryMutationResponses() {}

    static ResponseEntity<?> created(Result<CommittedMutation, MonetaryFailure> result,
            Function<CommittedMutation, URI> location) {
        return result.fold(change -> ResponseEntity.created(location.apply(change)).cacheControl(CacheControl.noStore())
            .body(MonetaryMutationResult.of(change)), MonetaryProblems::response);
    }

    static ResponseEntity<?> acknowledged(Result<CommittedMutation, MonetaryFailure> result) {
        return result.fold(change -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(MonetaryMutationResult.of(change)), MonetaryProblems::response);
    }

    static <T> T valid(Result<T, ValidationErrors> command) {
        return command.fold(value -> value, errors -> {
            throw RequestValidationException.from(errors);
        });
    }
}
