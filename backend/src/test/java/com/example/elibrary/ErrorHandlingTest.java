package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.example.elibrary.content.ContentStorage;
import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.User;

/**
 * Every error looks the same to a client: a problem detail with a stable code and a request id. A bug or an outage is a
 * generic 500 that says nothing about the cause, and Spring MVC's own 4xx errors stay 4xx.
 */
class ErrorHandlingTest extends IntegrationTest {

    private static final String ID = "[0-9a-f]{12}";

    @MockitoBean
    ContentStorage storage;

    @Autowired
    MockMvc mvc;
    @Autowired
    LoanService loans;

    // ------------------------------------------------------------------ the fallback

    @Test
    void anUnexpectedExceptionIsAGenericInternalErrorWithARequestId() throws Exception {
        String subject = "reader-" + UUID.randomUUID();
        UUID loan = loans.borrow(new User(subject, null), bookWithLicences(2), null).id();
        when(storage.loadPage(anyString())).thenThrow(new IllegalStateException("secret detail about /var/data/db"));

        String body = mvc.perform(get("/api/v1/loans/{id}/pages/1", loan).with(user(subject)))
                .andExpect(status().isInternalServerError())
                .andExpect(header().string("Content-Type", "application/problem+json"))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.title").value("Internal Server Error"))
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred"))
                .andExpect(jsonPath("$.requestId", matchesPattern(ID)))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("secret").doesNotContain("IllegalState").doesNotContain("/var/data");
    }

    @Test
    void theRequestIdInTheBodyIsTheOneInTheResponseHeader() throws Exception {
        String subject = "reader-" + UUID.randomUUID();
        UUID loan = loans.borrow(new User(subject, null), bookWithLicences(2), null).id();
        when(storage.loadPage(anyString())).thenThrow(new IllegalStateException("boom"));

        var response = mvc.perform(get("/api/v1/loans/{id}/pages/1", loan).with(user(subject))).andReturn().getResponse();

        assertThat(response.getHeader("X-Request-Id")).matches(ID);
        assertThat(response.getContentAsString()).contains("\"requestId\":\"" + response.getHeader("X-Request-Id") + "\"");
    }

    @Test
    void everyRequestGetsADifferentId() throws Exception {
        String first = mvc.perform(get("/api/v1/books")).andReturn().getResponse().getHeader("X-Request-Id");
        String second = mvc.perform(get("/api/v1/books")).andReturn().getResponse().getHeader("X-Request-Id");

        assertThat(first).matches(ID).isNotEqualTo(second);
    }

    @Test
    void aClientCannotChooseTheRequestId() throws Exception {
        String id = mvc.perform(get("/api/v1/books").header("X-Request-Id", "forged\nfake log line"))
                .andReturn().getResponse().getHeader("X-Request-Id");

        assertThat(id).matches(ID);
    }

    @Test
    void businessErrorsCarryTheRequestIdToo() throws Exception {
        mvc.perform(get("/api/v1/loans/{id}", UUID.randomUUID()).with(user("someone")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("LOAN_NOT_FOUND"))
                .andExpect(jsonPath("$.requestId", matchesPattern(ID)));
    }

    // ------------------------------------------------------------------ Spring MVC errors keep their own status

    @Test
    void aMissingFieldIsAValidationFailureThatNamesTheField() throws Exception {
        mvc.perform(post("/api/v1/loans").with(user("someone")).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Bad Request"))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.detail").value("Request validation failed"))
                .andExpect(jsonPath("$.errors", hasSize(1)))
                .andExpect(jsonPath("$.errors[0].field").value("itemId"))
                .andExpect(jsonPath("$.errors[0].message").isNotEmpty())
                .andExpect(jsonPath("$.requestId", matchesPattern(ID)));
    }

    @Test
    void aParameterOutOfRangeIsAValidationFailureThatNamesTheParameter() throws Exception {
        mvc.perform(get("/api/v1/books").param("size", "5000"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("size"))
                .andExpect(jsonPath("$.errors[0].message").isNotEmpty());
        mvc.perform(get("/api/v1/books").param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("page"));
    }

    /** page * size must not overflow the offset: an absurd page is refused as input, not turned into a 500. */
    @Test
    void anAbsurdPageNumberIsAValidationFailureOnEveryList() throws Exception {
        for (String url : new String[] { "/api/v1/books", "/api/v1/journals", "/api/v1/loans" }) {
            mvc.perform(get(url).param("page", "50000000").param("size", "50").with(user("someone")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.errors[0].field").value("page"));
            mvc.perform(get(url).param("page", "10000").param("size", "50").with(user("someone")))   // the largest allowed
                    .andExpect(status().isOk());
        }
    }

    @Test
    void aPageNumberOutOfRangeNamesThePageNumber() throws Exception {
        mvc.perform(get("/api/v1/loans/{id}/pages/0", UUID.randomUUID()).with(user("someone")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].field").value("pageNumber"));
    }

    @Test
    void malformedJsonIsAnInvalidRequestThatDoesNotQuoteTheParser() throws Exception {
        String body = mvc.perform(post("/api/v1/loans").with(user("someone")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"itemId\": "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.requestId", matchesPattern(ID)))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("JsonParse").doesNotContain("Unexpected end").doesNotContain("jackson");
    }

    @Test
    void anInvalidUuidIsAnInvalidRequestThatNamesTheParameter() throws Exception {
        mvc.perform(get("/api/v1/books/{id}", "not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value("id"));
        mvc.perform(post("/api/v1/loans").with(user("someone")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"itemId\": \"not-a-uuid\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    /** The fallback must not turn the framework's own 4xx errors into 500s. */
    @Test
    void otherFrameworkErrorsKeepTheirStatus() throws Exception {
        mvc.perform(delete("/api/v1/books").with(user("someone")))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.requestId", matchesPattern(ID)));
        mvc.perform(get("/api/v1/no-such-route").with(user("someone")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(post("/api/v1/loans").with(user("someone")).contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    // ------------------------------------------------------------------ authentication

    @Test
    void aMissingTokenIs401WithTheBearerChallengeAndABody() throws Exception {
        mvc.perform(get("/api/v1/loans"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", org.hamcrest.Matchers.startsWith("Bearer")))
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.startsWith("application/problem+json")))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.requestId", matchesPattern(ID)));
    }
}
