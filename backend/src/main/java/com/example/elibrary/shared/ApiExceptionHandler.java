package com.example.elibrary.shared;

import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** RFC 9457 problem details. The base class covers Spring MVC's own errors (validation, bad types). */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler
    ProblemDetail handle(ApiException exception) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                exception.code().status(), exception.getMessage());
        problem.setProperty("code", exception.code().name());
        return problem;
    }
}
