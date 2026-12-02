package tz.co.nlolo.lifeplatform.iam.infrastructure;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tz.co.nlolo.lifeplatform.iam.api.AccessChangeRefusedException;

import java.util.UUID;

/** The iam module's own refusals, in the shape every module uses: a status, the reason, and an errorCode. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class IamExceptionHandler {

    @ExceptionHandler(AccessChangeRefusedException.class)
    public ProblemDetail handle(AccessChangeRefusedException ex) {
        HttpStatus status = switch (ex.reason()) {
            case SELF_CHANGE, SAME_PERSON_APPROVES -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case ROLE_CODE_TAKEN, USERNAME_TAKEN, NOT_PENDING, LAST_ADMINISTRATOR -> HttpStatus.CONFLICT;
            // The login's own state refused it (no login yet). A 409 that says what to do -- not a 502: the sign-in is
            // part of this backend since 2026-12-01, so there is no outside provider to blame, and a 5xx makes the
            // console add "something went wrong on our side" with a support reference.
            case LOGIN_PROVIDER -> HttpStatus.CONFLICT;
            case UNKNOWN_ROLE, UNKNOWN_PERMISSION, INVALID_CONTACT -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, ex.getMessage());
        problem.setProperty("errorCode", "ACCESS_" + ex.reason().name());
        problem.setProperty("traceId", UUID.randomUUID().toString());
        return problem;
    }
}
