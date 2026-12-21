package io.snello.test.api;

import io.quarkus.test.junit.QuarkusTest;
import io.snello.api.service.JdbcRepository;
import jakarta.inject.Inject;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import io.snello.model.Metadata;
import io.snello.service.MetadataService;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Regression: GET /api/{table} on an {@code api_protected} table used to build the owner filter and then
 * discard it, returning every user's rows to any authenticated caller.
 */
@QuarkusTest
class ApiRowLevelSecurityTest {

    private static final String CALLER = "row-filter-test-user";
    private static final String OTHER_OWNER = "row-filter-other-owner";
    private static final String ACCESS_PUBLIC = "api_access_public_test";
    private static final String ACCESS_PERSONAL = "api_access_personal_test";
    private static final String ACCESS_CREATE_ONLY = "api_access_create_test";
    private static final String ACCESS_ADMIN_ONLY = "api_access_admin_test";

    @Inject
    JdbcRepository jdbcRepository;

    @Inject
    MetadataService metadataService;

    @Test
    @TestSecurity(user = CALLER, roles = {"User"})
    void listOnProtectedTableReturnsOnlyCallersRows() throws Exception {
        Metadata protectedMeta = findProtectedMetadata();
        // seed a row owned by someone else, straight through JDBC (bypasses API security and actions)
        String key = protectedMeta.table_key == null ? "uuid" : protectedMeta.table_key;
        String id = UUID.randomUUID().toString();
        Map<String, Object> foreign = new HashMap<>();
        foreign.put(key, id);
        foreign.put(protectedMeta.username_field, OTHER_OWNER);
        try {
            jdbcRepository.create(protectedMeta.table_name, key, foreign);
        } catch (Exception e) {
            Assumptions.abort("cannot seed a minimal row into " + protectedMeta.table_name + ": " + e.getMessage());
        }
        try {
            assertOnlyCallerRows(protectedMeta);
        } finally {
            jdbcRepository.delete(protectedMeta.table_name, key, id);
        }
    }

    private void assertOnlyCallerRows(Metadata protectedMeta) {
        List<Map<String, Object>> rows = given()
                .accept(ContentType.JSON)
                .queryParam("_limit", 100)
                .when()
                .get("/api/{table}", protectedMeta.table_name)
                .then()
                .statusCode(200)
                .extract().jsonPath().getList("");
        for (Map<String, Object> row : rows) {
            assertEquals(CALLER, row.get(protectedMeta.username_field),
                    "row of another owner leaked from " + protectedMeta.table_name);
        }
    }

    @Test
    void listOnProtectedTableRequiresAuthentication() {
        Metadata protectedMeta = findProtectedMetadata();
        given()
                .accept(ContentType.JSON)
                .when()
                .get("/api/{table}", protectedMeta.table_name)
                .then()
                .statusCode(401);
    }

    private static Metadata findProtectedMetadata() {
        List<Metadata> metadatas = given()
                .accept(ContentType.JSON)
                .queryParam("_limit", 500)
                .when()
                .get("/api/metadatas")
                .then()
                .statusCode(200)
                .extract().jsonPath().getList("", Metadata.class);
        Metadata found = metadatas.stream()
                .filter(m -> m.api_protected && m.username_field != null && !m.username_field.isBlank())
                .findFirst()
                .orElse(null);
        Assumptions.assumeTrue(found != null, "seed has no api_protected metadata with username_field");
        return found;
    }

    @Test
    void publicModeIsReadableButReadOnly() throws Exception {
        seedApiMode(ACCESS_PUBLIC, "public");
        try {
            given().get("/api/" + ACCESS_PUBLIC).then().statusCode(200);
            given().contentType(ContentType.JSON).body(Map.of("name", "blocked"))
                    .post("/api/" + ACCESS_PUBLIC).then().statusCode(403);
        } finally {
            removeApiMode(ACCESS_PUBLIC);
        }
    }

    @Test
    @TestSecurity(user = "alice", roles = {"User"})
    void personalModeFiltersReadsAndChecksOwnership() throws Exception {
        seedApiMode(ACCESS_PERSONAL, "personal");
        try {
            List<Map<String, Object>> rows = given().get("/api/" + ACCESS_PERSONAL)
                    .then().statusCode(200).extract().jsonPath().getList("");
            assertEquals(1, rows.size());
            assertEquals("alice", rows.getFirst().get("owner"));
            given().get("/api/" + ACCESS_PERSONAL + "/other").then().statusCode(403);
            given().contentType(ContentType.JSON).body(Map.of("name", "owned", "owner", "bob"))
                    .post("/api/" + ACCESS_PERSONAL).then().statusCode(200)
                    .body("owner", org.hamcrest.Matchers.equalTo("alice"));
            given().contentType(ContentType.JSON).body(Map.of("name", "takeover"))
                    .put("/api/" + ACCESS_PERSONAL + "/other").then().statusCode(403);
            given().delete("/api/" + ACCESS_PERSONAL + "/other").then().statusCode(403);
        } finally {
            removeApiMode(ACCESS_PERSONAL);
        }
    }

    @Test
    void createOnlyAcceptsAnonymousFormsWithoutReadOrMutation() throws Exception {
        seedApiMode(ACCESS_CREATE_ONLY, "create_only");
        try {
            given().contentType(ContentType.JSON).body(Map.of("name", "submitted"))
                    .post("/api/" + ACCESS_CREATE_ONLY).then().statusCode(200);
            given().get("/api/" + ACCESS_CREATE_ONLY).then().statusCode(404);
            given().get("/api/" + ACCESS_CREATE_ONLY + "/mine").then().statusCode(404);
            given().contentType(ContentType.JSON).body(Map.of("name", "changed"))
                    .put("/api/" + ACCESS_CREATE_ONLY + "/mine").then().statusCode(403);
            given().delete("/api/" + ACCESS_CREATE_ONLY + "/mine").then().statusCode(403);
        } finally {
            removeApiMode(ACCESS_CREATE_ONLY);
        }
    }

    @Test
    @TestSecurity(user = "regular", roles = {"User"})
    void adminOnlyModeRejectsRegularUsers() throws Exception {
        seedApiMode(ACCESS_ADMIN_ONLY, "admin_only");
        try {
            given().get("/api/" + ACCESS_ADMIN_ONLY).then().statusCode(403);
            given().contentType(ContentType.JSON).body(Map.of("name", "blocked"))
                    .post("/api/" + ACCESS_ADMIN_ONLY).then().statusCode(403);
        } finally {
            removeApiMode(ACCESS_ADMIN_ONLY);
        }
    }

    @Test
    @TestSecurity(user = "root", roles = {"Admin"})
    void adminCanReadAndWriteEveryMode() throws Exception {
        for (String[] mode : List.of(
                new String[]{ACCESS_PUBLIC, "public"},
                new String[]{ACCESS_PERSONAL, "personal"},
                new String[]{ACCESS_CREATE_ONLY, "create_only"},
                new String[]{ACCESS_ADMIN_ONLY, "admin_only"})) {
            seedApiMode(mode[0], mode[1]);
        }
        try {
            given().get("/api/" + ACCESS_CREATE_ONLY).then().statusCode(200);
            given().contentType(ContentType.JSON).body(Map.of("name", "admin insert"))
                    .post("/api/" + ACCESS_PUBLIC).then().statusCode(200);
            given().contentType(ContentType.JSON).body(Map.of("name", "admin update"))
                    .put("/api/" + ACCESS_PERSONAL + "/other").then().statusCode(200);
            given().contentType(ContentType.JSON).body(Map.of("name", "admin insert"))
                    .post("/api/" + ACCESS_ADMIN_ONLY).then().statusCode(200);
        } finally {
            removeApiMode(ACCESS_PUBLIC);
            removeApiMode(ACCESS_PERSONAL);
            removeApiMode(ACCESS_CREATE_ONLY);
            removeApiMode(ACCESS_ADMIN_ONLY);
        }
    }

    private void seedApiMode(String table, String mode) throws Exception {
        jdbcRepository.executeQuery("CREATE TABLE " + table
                + " (uuid varchar(50) PRIMARY KEY, owner varchar(100), name varchar(100))");
        jdbcRepository.executeQuery("INSERT INTO " + table + " (uuid, owner, name) VALUES ('mine', 'alice', 'mine')");
        jdbcRepository.executeQuery("INSERT INTO " + table + " (uuid, owner, name) VALUES ('other', 'bob', 'other')");
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("uuid", "test-" + table);
        metadata.put("table_name", table);
        metadata.put("table_key", "uuid");
        metadata.put("table_key_type", "uuid");
        metadata.put("api_access", mode);
        metadata.put("api_protected", "personal".equals(mode));
        if ("personal".equals(mode)) {
            metadata.put("username_field", "owner");
        }
        jdbcRepository.create("metadatas", "uuid", metadata);
        metadataService.invalidateMetadataCaches();
    }

    private void removeApiMode(String table) throws Exception {
        jdbcRepository.executeQuery("DROP TABLE IF EXISTS " + table);
        jdbcRepository.executeQuery("DELETE FROM metadatas WHERE table_name = '" + table + "'");
        metadataService.invalidateMetadataCaches();
    }
}
