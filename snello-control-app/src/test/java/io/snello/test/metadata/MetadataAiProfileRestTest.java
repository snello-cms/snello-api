package io.snello.test.metadata;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import io.snello.model.Metadata;
import io.snello.service.MetadataService;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

/**
 * ai_profile end to end: REST write (object form) → JSON column → Metadata.aiFacet.
 */
@QuarkusTest
// configuration writes (metadatas, fielddefinitions, import, table DDL) are Admin only
@TestSecurity(user = "test-admin", roles = {"Admin"})
class MetadataAiProfileRestTest {

    @Inject
    MetadataService metadataService;

    @Test
    void aiProfileIsStoredAndToolVisibleIsHonoured() throws Exception {
        String visible = "ai_visible_" + System.nanoTime();
        String hidden = "ai_hidden_" + System.nanoTime();
        String visibleUuid = create(visible, Map.of("summary", "test entity", "synonyms", List.of("demo thing")));
        String hiddenUuid = create(hidden, Map.of("tool_visible", false));
        try {
            Map<String, Object> stored = given().accept(ContentType.JSON)
                    .when().get("/api/metadatas/{uuid}", visibleUuid)
                    .then().statusCode(200)
                    .extract().jsonPath().getMap("");
            assertInstanceOf(String.class, stored.get("ai_profile"), "ai_profile must be persisted as JSON text");
            Metadata metadata = new Metadata(stored);
            assertEquals(List.of("demo thing"), metadata.aiFacet().synonyms());
            assertTrue(metadata.aiFacet().tool_visible());

            Map<String, Object> hiddenStored = given().accept(ContentType.JSON)
                    .when().get("/api/metadatas/{uuid}", hiddenUuid)
                    .then().statusCode(200)
                    .extract().jsonPath().getMap("");
            assertFalse(new Metadata(hiddenStored).aiFacet().tool_visible());

            metadataService.refreshIfChanged();
            assertTrue(metadataService.metadataMap().get(visible).aiFacet().tool_visible());
            assertFalse(metadataService.metadataMap().get(hidden).aiFacet().tool_visible());
        } finally {
            delete(visibleUuid);
            delete(hiddenUuid);
        }
    }

    @Test
    void invalidAiProfileIsRejected() {
        given().contentType(ContentType.JSON)
                .body(Map.of("table_name", "ai_invalid_" + System.nanoTime(), "table_key", "uuid",
                        "table_key_type", "uuid", "api_access", "public",
                        "description", "x", "ai_profile", "{broken"))
                .when().post("/api/metadatas")
                .then().statusCode(400);
    }

    private static String create(String tableName, Map<String, Object> aiProfile) {
        return given().contentType(ContentType.JSON)
                .body(Map.of("table_name", tableName, "table_key", "uuid", "table_key_type", "uuid",
                        "api_access", "public", "description", "AI profile test " + tableName, "ai_profile", aiProfile))
                .when().post("/api/metadatas")
                .then().statusCode(200)
                .extract().jsonPath().getString("uuid");
    }

    private static void delete(String uuid) {
        if (uuid != null) {
            given().when().delete("/api/metadatas/{uuid}", uuid);
        }
    }
}
