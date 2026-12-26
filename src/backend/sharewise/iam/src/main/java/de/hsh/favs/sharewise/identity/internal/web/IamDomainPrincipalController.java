package de.hsh.favs.sharewise.identity.internal.web;

import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.identity.internal.verification.IamCurrentIdentityVerification;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.identity.protocol.IdentityVerificationRequest;
import de.hsh.favs.sharewise.identity.protocol.IdentityVerificationResponse;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.web.ApiAccess;
import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.infra.web.RequestValidationException;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Self-scoped current-identity verification for direct IAM callers and Groups delegation. */
@RestController
@RequestMapping("/api/iam/v1/domain-principal")
@ConditionalOnProperty(prefix = "sharewise.iam.auth", name = "enabled", havingValue = "true")
final class IamDomainPrincipalController {
    private final OperationIngressDispatcher ingress;

    IamDomainPrincipalController(OperationIngressDispatcher ingress) {
        this.ingress = Objects.requireNonNull(ingress, "ingress");
    }

    @PostMapping(value = "/verify", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ApiAccess(value = ApiAccess.Mode.AUTHENTICATED_IAM, also = ApiAccess.Mode.DELEGATED,
            principals = IamIdentityVerificationProtocol.DELEGATED_PRINCIPAL,
            audience = IamIdentityVerificationProtocol.AUDIENCE)
    ResponseEntity<?> verify(@RequestBody IdentityVerificationRequest request) {
        if (request == null || !IamIdentityVerificationProtocol.KIND.equals(request.kind())) {
            throw RequestValidationException.ofSingleField("kind", "invalid_kind", "Expected identity verification.");
        }
        Result<VerifiedIdentity, IdentityVerificationFailure> result =
                ingress.dispatch(IamCurrentIdentityVerification.class, IamCurrentIdentityVerification::verifyAdmittedCaller);
        return result.fold(IamDomainPrincipalController::success, IamDomainPrincipalController::failure);
    }

    private static ResponseEntity<IdentityVerificationResponse> success(VerifiedIdentity verified) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new IdentityVerificationResponse(verified.userId(), verified.sessionId(), verified.checkedAt()));
    }

    private static ResponseEntity<?> failure(IdentityVerificationFailure failure) {
        return switch (failure) {
            case INELIGIBLE -> noStore(ApiProblems.response(HttpStatus.FORBIDDEN,
                    IamIdentityVerificationProtocol.INELIGIBLE_CODE, "Identity Ineligible",
                    "The admitted identity is not currently eligible."));
            case UNAVAILABLE -> noStore(ApiProblems.response(HttpStatus.SERVICE_UNAVAILABLE,
                    IamIdentityVerificationProtocol.UNAVAILABLE_CODE, "Identity Unavailable",
                    "Current identity could not be verified."));
        };
    }

    private static ResponseEntity<?> noStore(ResponseEntity<?> response) {
        return ResponseEntity.status(response.getStatusCode()).headers(response.getHeaders())
                .cacheControl(CacheControl.noStore()).body(response.getBody());
    }
}
