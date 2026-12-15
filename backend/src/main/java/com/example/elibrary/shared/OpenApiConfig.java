package com.example.elibrary.shared;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;

/** Swagger UI's "Authorize" button, and error responses generated from {@link ErrorCode}. */
@Configuration(proxyBeanMethods = false)
@OpenAPIDefinition(info = @Info(title = "E-Library API", version = "v1"))
@SecurityScheme(name = "bearer", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
class OpenApiConfig {

    private static final String PROBLEM_JSON = "application/problem+json";

    private static final Schema<?> PROBLEM = new ObjectSchema()
            .addProperty("title", new StringSchema())
            .addProperty("status", new IntegerSchema())
            .addProperty("detail", new StringSchema())
            .addProperty("code", new StringSchema()._enum(
                    Arrays.stream(ErrorCode.values()).map(Enum::name).toList()))
            .addProperty("requestId", new StringSchema().description("Quote this when reporting a problem"))
            .addProperty("errors", new io.swagger.v3.oas.models.media.ArraySchema().items(new ObjectSchema()
                    .addProperty("field", new StringSchema()).addProperty("message", new StringSchema()))
                    .description("The invalid fields, for VALIDATION_FAILED"));

    /** One place decides what every endpoint documents, so the docs cannot drift from the enum. */
    @Bean
    OperationCustomizer errorResponses() {
        return (operation, method) -> {
            var declared = method.getMethodAnnotation(Errors.class);
            var codes = new ArrayList<ErrorCode>(declared == null ? List.of() : List.of(declared.value()));
            boolean secured = method.getBeanType().isAnnotationPresent(SecurityRequirement.class);
            // Any request that carries a valid token is counted, public endpoints included. Anonymous requests
            // are limited at the edge instead.
            codes.add(ErrorCode.RATE_LIMITED);
            codes.add(ErrorCode.INTERNAL_ERROR);

            if (operation.getResponses() == null) {
                operation.setResponses(new ApiResponses());
            }
            codes.stream()
                    .collect(Collectors.groupingBy(code -> code.status().value(), LinkedHashMap::new,
                            Collectors.toList()))
                    .forEach((status, group) ->
                            operation.getResponses().addApiResponse(String.valueOf(status), response(status, group)));

            boolean takesInput = operation.getRequestBody() != null
                    || (operation.getParameters() != null && !operation.getParameters().isEmpty());
            if (takesInput) {
                addInvalidInput(operation.getResponses());
            }
            if (secured) {
                operation.getResponses().addApiResponse("401", response(401, List.of(ErrorCode.UNAUTHORIZED)));
            }
            return operation;
        };
    }

    /**
     * Any endpoint that reads input can answer 400 for malformed input. If the endpoint already documents its own 400
     * (for example ARTICLE_REQUIRED), this adds to it instead of replacing it.
     */
    private static void addInvalidInput(ApiResponses responses) {
        Example invalid = example("Invalid input", 400, "Bad Request", ErrorCode.VALIDATION_FAILED.message(),
                ErrorCode.VALIDATION_FAILED.name());
        ApiResponse existing = responses.get("400");
        if (existing == null) {
            responses.addApiResponse("400", new ApiResponse()
                    .description("The request is malformed or a parameter is out of range")
                    .content(problemContent(Map.of("Invalid input", invalid))));
            return;
        }
        existing.setDescription(existing.getDescription() + "; the request is malformed or a parameter is out of range");
        existing.getContent().get(PROBLEM_JSON).addExamples("Invalid input", invalid);
    }

    private static ApiResponse response(int status, List<ErrorCode> codes) {
        var examples = new LinkedHashMap<String, Example>();
        codes.forEach(code -> examples.put(code.name(),
                example(code.message(), status, code.status().getReasonPhrase(), code.message(), code.name())));
        var response = new ApiResponse()
                .description(codes.stream().map(ErrorCode::message).collect(Collectors.joining("; ")))
                .content(problemContent(examples));
        if (status == ErrorCode.RATE_LIMITED.status().value()) {
            response.addHeaderObject("Retry-After", new Header()
                    .description("Seconds to wait before retrying").schema(new IntegerSchema()));
        }
        return response;
    }

    private static Content problemContent(Map<String, Example> examples) {
        return new Content().addMediaType(PROBLEM_JSON, new MediaType().schema(PROBLEM).examples(examples));
    }

    private static Example example(String summary, int status, String title, String detail, String code) {
        var body = new LinkedHashMap<String, Object>();
        body.put("title", title);
        body.put("status", status);
        body.put("detail", detail);
        if (code != null) {
            body.put("code", code);
        }
        return new Example().summary(summary).value(body);
    }
}
