package com.example.elibrary;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.JSONAssert;
import org.skyscreamer.jsonassert.JSONCompareMode;
import com.jayway.jsonpath.JsonPath;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/** The error documentation is generated, so check that the generation actually reaches the document. */
class OpenApiTest extends IntegrationTest {

    private static final String BORROW = "$.paths['/api/v1/loans'].post.responses";

    @Autowired
    MockMvc mvc;

    @Test
    void borrowDocumentsEveryErrorWithAnExample() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(jsonPath(BORROW + "['409'].content['application/problem+json'].examples.ALREADY_BORROWED"
                        + ".value.code").value("ALREADY_BORROWED"))
                .andExpect(jsonPath(BORROW + "['409'].content['application/problem+json'].examples"
                        + ".NO_LICENCE_AVAILABLE").exists())
                .andExpect(jsonPath(BORROW + "['422'].content['application/problem+json'].examples"
                        + ".IDEMPOTENCY_KEY_REUSED").exists())
                .andExpect(jsonPath(BORROW + "['404'].content['application/problem+json'].examples.ITEM_NOT_FOUND")
                        .exists())
                .andExpect(jsonPath(BORROW + "['201']").exists())
                .andExpect(jsonPath(BORROW + "['200']").doesNotExist())
                .andExpect(jsonPath(BORROW + "['400']").exists())
                .andExpect(jsonPath(BORROW + "['401']").exists());
    }

    @Test
    void documentsJournalsAndAvailability() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(jsonPath("$.paths['/api/v1/journals/{id}'].get.responses['404']"
                        + ".content['application/problem+json'].examples.JOURNAL_NOT_FOUND").exists())
                .andExpect(jsonPath("$.paths['/api/v1/issues/{id}']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/v1/availability'].get.responses['400']").exists());
    }

    @Test
    void documentsTheReadingEndpointsAsMetadataAndPageImages() throws Exception {
        String reading = "$.paths['/api/v1/loans/{id}/content'].get.responses";
        String page = "$.paths['/api/v1/loans/{id}/pages/{pageNumber}'].get";
        String article = "$.paths['/api/v1/loans/{id}/articles/{articleId}/pages/{pageNumber}'].get";
        mvc.perform(get("/v3/api-docs"))
                // What there is to read: JSON, with its errors, and no whole-document download anywhere in the API.
                .andExpect(jsonPath(reading + "['200'].content['*/*'].schema").exists())
                .andExpect(jsonPath(reading + "['401']").exists())
                .andExpect(jsonPath(reading + "['409'].content['application/problem+json'].examples.LOAN_NOT_ACTIVE").exists())
                .andExpect(jsonPath(reading + "['500'].content['application/problem+json'].examples.CONTENT_UNAVAILABLE").exists())
                // One page: a binary image in either format, with every way it can fail.
                .andExpect(jsonPath(page + ".responses['200'].content['image/webp'].schema.format").value("binary"))
                .andExpect(jsonPath(page + ".responses['200'].content['image/png'].schema.format").value("binary"))
                .andExpect(jsonPath(page + ".responses['404'].content['application/problem+json'].examples.PAGE_NOT_FOUND").exists())
                .andExpect(jsonPath(page + ".responses['400'].content['application/problem+json'].examples['Invalid input']").exists())
                .andExpect(jsonPath(page + ".responses['401']").exists())
                .andExpect(jsonPath(page + ".responses['409'].content['application/problem+json'].examples.LOAN_NOT_ACTIVE").exists())
                .andExpect(jsonPath(page + ".responses['500'].content['application/problem+json'].examples.CONTENT_UNAVAILABLE").exists())
                .andExpect(jsonPath(page + ".parameters[?(@.name=='pageNumber')].schema.minimum").value(1))
                .andExpect(jsonPath(article + ".responses['200'].content['image/webp']").exists())
                .andExpect(jsonPath(article + ".responses['404'].content['application/problem+json'].examples.ARTICLE_NOT_FOUND").exists())
                .andExpect(jsonPath("$.paths['/api/v1/loans/{id}/articles/{articleId}/content']").doesNotExist());
    }

    @Test
    void publicEndpointsDoNotClaimToNeedAToken() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(jsonPath("$.paths['/api/v1/books/{id}'].get.responses['401']").doesNotExist());
    }

    /** docs/openapi.json is what a reader sees without running the app, so it must not drift from the real API. */
    @Test
    void theExportedSpecMatchesTheRealOne() throws Exception {
        String actual = mvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString();
        String exported = Files.readString(Path.of("../docs/openapi.json"));

        assertThat(exported).as("regenerate docs/openapi.json (see the README)").isNotBlank();
        // The server URL depends on where the spec was fetched from, so it is not compared.
        JSONAssert.assertEquals(JsonPath.parse(exported).delete("$.servers").jsonString(),
                JsonPath.parse(actual).delete("$.servers").jsonString(), JSONCompareMode.STRICT);
    }
}
