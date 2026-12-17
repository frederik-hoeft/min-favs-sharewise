package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.query.GroupFinanceReadService;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.web.ApiAccess;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Group-wide Finance reads: balances, the journal and the retained actors.
 *
 * <p>Like the expense routes, each handler requires a verified primary IAM bearer, rejects what the
 * request alone decides, and dispatches exactly one read operation through the request's ingress,
 * which checks membership evidence before any Finance state is read. Successes are non-cacheable.
 */
@RestController
@ApiAccess
@RequestMapping(GroupFinanceController.GROUP)
final class GroupFinanceController {

    static final String GROUP = "/api/finance/v1/groups/{groupId}";

    private final OperationIngressDispatcher ingress;

    GroupFinanceController(OperationIngressDispatcher ingress) {
        this.ingress = Objects.requireNonNull(ingress, "ingress");
    }

    /** Exact group balances at the requested revision, or the current head. */
    @GetMapping("/balances")
    ResponseEntity<?> balances(@PathVariable String groupId, @RequestParam MultiValueMap<String, String> parameters) {
        return FinancialReadResponses.answer(
            FinancialReadRequests.group(groupId, FinancialReadRequests.maxRevision(parameters)),
            query -> ingress.dispatch(GroupFinanceReadService.class, service -> service.balances(query)),
            FinancialReadBodies.BalanceViewDto::of);
    }

    /** Every journal entry from the bound down to the first, newest first. */
    @GetMapping("/history")
    ResponseEntity<?> journal(@PathVariable String groupId, @RequestParam MultiValueMap<String, String> parameters) {
        return FinancialReadResponses.answer(
            FinancialReadRequests.group(groupId, FinancialReadRequests.maxRevision(parameters)),
            query -> ingress.dispatch(GroupFinanceReadService.class, service -> service.journal(query)),
            FinancialReadBodies.JournalViewDto::of);
    }

    /** Every retained actor with its current state, at the current head; the route takes no bound. */
    @GetMapping("/actors")
    ResponseEntity<?> actors(@PathVariable String groupId) {
        return FinancialReadResponses.answer(FinancialReadRequests.unbounded(groupId),
            group -> ingress.dispatch(GroupFinanceReadService.class, service -> service.actors(group)),
            FinancialReadBodies.ActorListDto::of);
    }
}
