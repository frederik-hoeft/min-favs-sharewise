package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.finance.internal.settlement.SettlementCommands;
import de.hsh.favs.sharewise.finance.internal.query.SettlementReadService;
import de.hsh.favs.sharewise.finance.internal.settlement.SettlementMutationService;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.web.ApiAccess;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

/** Settlement reports, using the same scoped ingress and committed acknowledgments as Expenses. */
@RestController
@ApiAccess
@RequestMapping(SettlementController.SETTLEMENTS)
final class SettlementController {
    static final String SETTLEMENTS = "/api/finance/v1/groups/{groupId}/settlements";
    private final OperationIngressDispatcher ingress;

    SettlementController(OperationIngressDispatcher ingress) {
        this.ingress = Objects.requireNonNull(ingress, "ingress");
    }

    @GetMapping
    ResponseEntity<?> list(@PathVariable String groupId, @RequestParam MultiValueMap<String, String> parameters) {
        return FinancialReadResponses.answer(
            FinancialReadRequests.group(groupId, FinancialReadRequests.maxRevision(parameters)),
            query -> ingress.dispatch(SettlementReadService.class, service -> service.list(query)),
            FinancialReadBodies.SettlementListDto::of);
    }

    @GetMapping("/{settlementKey}")
    ResponseEntity<?> detail(@PathVariable String groupId, @PathVariable String settlementKey,
            @RequestParam MultiValueMap<String, String> parameters) {
        return FinancialReadResponses.answer(
            FinancialReadRequests.settlement(groupId, settlementKey, FinancialReadRequests.maxRevision(parameters)),
            query -> ingress.dispatch(SettlementReadService.class, service -> service.detail(query)),
            FinancialReadBodies.SettlementDetailDto::of);
    }

    @GetMapping("/{settlementKey}/history")
    ResponseEntity<?> history(@PathVariable String groupId, @PathVariable String settlementKey,
            @RequestParam MultiValueMap<String, String> parameters) {
        return FinancialReadResponses.answer(
            FinancialReadRequests.settlement(groupId, settlementKey, FinancialReadRequests.maxRevision(parameters)),
            query -> ingress.dispatch(SettlementReadService.class, service -> service.history(query)),
            FinancialReadBodies.JournalViewDto::of);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> create(@PathVariable String groupId, @RequestBody SettlementRequests.Create request) {
        SettlementCommands.Create command = MonetaryMutationResponses.valid(SettlementRequests.create(groupId, request));
        Result<CommittedMutation, MonetaryFailure> result =
            ingress.dispatch(SettlementMutationService.class, service -> service.create(command));
        return MonetaryMutationResponses.created(result, SettlementController::location);
    }

    @PutMapping(value = "/{settlementKey}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> correct(@PathVariable String groupId, @PathVariable String settlementKey,
            @RequestBody SettlementRequests.Correct request) {
        SettlementCommands.Correct command = MonetaryMutationResponses.valid(SettlementRequests.correct(groupId, settlementKey, request));
        return MonetaryMutationResponses.acknowledged(ingress.dispatch(SettlementMutationService.class, service -> service.correct(command)));
    }

    @DeleteMapping("/{settlementKey}")
    ResponseEntity<?> remove(@PathVariable String groupId, @PathVariable String settlementKey,
            @RequestParam MultiValueMap<String, String> parameters) {
        SettlementCommands.Remove command = MonetaryMutationResponses.valid(SettlementRequests.remove(groupId, settlementKey,
            parameters.getOrDefault(ExpectedRevision.FIELD, List.of())));
        return MonetaryMutationResponses.acknowledged(ingress.dispatch(SettlementMutationService.class, service -> service.remove(command)));
    }

    private static URI location(CommittedMutation change) {
        return UriComponentsBuilder.fromPath(SETTLEMENTS).pathSegment("{settlementKey}")
            .buildAndExpand(change.groupId(), change.key()).toUri();
    }
}
