package io.snello.service.rs;

import io.quarkus.logging.Log;
import io.quarkus.arc.properties.IfBuildProperty;
import io.snello.management.SnelloPlane;

import tools.jackson.databind.json.JsonMapper;
import io.smallrye.common.annotation.RunOnVirtualThread;
import io.snello.api.service.AbstractServiceRs;
import io.snello.model.Metadata;
import io.snello.model.ApiAccessMode;
import io.snello.model.events.MetadataCreateUpdateEvent;
import io.snello.model.events.MetadataDeleteEvent;
import io.snello.model.pojo.JsonFormData;
import io.snello.service.AiProfileValidator;
import io.snello.service.ApiService;
import io.snello.service.ConfigTransferService;
import io.snello.service.MetadataTransferService;
import io.snello.service.TableSchemaService;
import io.snello.util.MetadataUtils;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import jakarta.validation.constraints.NotNull;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.snello.management.AppConstants.*;
import static jakarta.ws.rs.core.Response.ok;
import static jakarta.ws.rs.core.Response.serverError;

@Path(METADATA_PATH)
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@ApplicationScoped
@RunOnVirtualThread
@IfBuildProperty(name = SnelloPlane.CONTROL_PLANE_PROPERTY, stringValue = "true", enableIfMissing = true)
public class MetadataServiceRs extends AbstractServiceRs {
    private static String table = METADATAS;
    private static final Set<String> IMPORTABLE_METADATA_COLUMNS = new HashSet<>(List.of(
            UUID,
            TABLE_NAME,
            "icon",
            "select_fields",
            "search_fields",
            "description",
            "alias_table",
            "alias_condition",
            "table_key",
            "table_key_type",
            "table_key_addition",
            "creation_query",
            "order_by",
            "metadata_group",
            "tab_groups",
            "already_exist",
            "api_protected",
            "api_access",
            "username_field",
            "calendar_enabled",
            "calendar_field",
            "calendar_label",
            "ai_profile",
            CREATED
    ));
            private static final Set<String> IMPORTABLE_FIELD_DEFINITION_COLUMNS = new HashSet<>(List.of(
                UUID,
                "metadata_uuid",
                "metadata_name",
                "name",
                "label",
                "description",
                "type",
                "input_type",
                "options",
                "group_name",
                "tab_name",
                "validations",
                "view_index",
                "table_key",
                "input_disabled",
                "function_def",
                "join_table_name",
                "join_table_key",
                "join_table_select_fields",
                "sql_type",
                "sql_definition",
                "default_value",
                "pattern",
                "searchable",
                "search_condition",
                "search_field_name",
                "show_in_list",
                "mandatory",
                "order_num",
                "ai_profile"
            ));

    @Inject
    Event<MetadataCreateUpdateEvent> eventCreateUpdatePublisher;
    @Inject
    Event<MetadataDeleteEvent> eventDeletePublisher;
    @Inject
    TableSchemaService tableSchemaService;
    @Inject
    AiProfileValidator aiProfileValidator;
    @Inject
    MetadataTransferService metadataTransferService;
    @Inject
    ConfigTransferService configTransferService;

    private static final String ZIP_MEDIA_TYPE = "application/zip";


    @Inject
    MetadataServiceRs(ApiService apiService) {
        super(apiService, METADATAS, "table_name asc");
    }

    public MetadataServiceRs() {
    }

    @Override
    protected void postUpdate(Map<String, Object> map) {
        eventCreateUpdatePublisher.fireAsync(new MetadataCreateUpdateEvent(map));
    }

    @Override
    protected void postDelete(String id) {
        eventDeletePublisher.fireAsync(new MetadataDeleteEvent(id));
    }

    @Override
    protected void postPersist(Map<String, Object> map) {
        eventCreateUpdatePublisher.fireAsync(new MetadataCreateUpdateEvent(map));
    }

    // Table DDL changes data, so it is POST (every GET on /api/* is public by HTTP policy) and Admin only.
    @POST
    @Path("/{uuid}/create")
    @RolesAllowed({"Admin", "admin"})
    @Consumes(MediaType.WILDCARD) // no body; the class-level JSON @Consumes would answer 415
    public Response createTable(@PathParam("uuid") @NotNull String uuid) throws Exception {
        getApiService().createMetadataTable(uuid);
        Map<String, Object> updateMetadataMap = new HashMap<>();
        updateMetadataMap.put(CREATED, true);
        getApiService().merge(METADATAS, updateMetadataMap, uuid, UUID);
        return ok(getApiService().fetch(null, table, uuid, UUID)).build();
    }

    @POST
    @Path("/{uuid}/delete")
    @RolesAllowed({"Admin", "admin"})
    @Consumes(MediaType.WILDCARD) // no body; the class-level JSON @Consumes would answer 415
    public Response deleteTable(@PathParam("uuid") @NotNull String uuid) throws Exception {
        boolean result = getApiService().deleteTable(uuid);
        if (result) {
            Map<String, Object> updateMetadataMap = new HashMap<>();
            updateMetadataMap.put(CREATED, false);
            getApiService().merge(METADATAS, updateMetadataMap, uuid, UUID);
        }
        return ok(getApiService().fetch(null, table, uuid, UUID)).build();
    }

    @POST
    @Path("/{uuid}/truncate")
    @RolesAllowed({"Admin", "admin"})
    @Consumes(MediaType.WILDCARD) // no body; the class-level JSON @Consumes would answer 415
    public Response truncateTable(@PathParam("uuid") @NotNull String uuid) throws Exception {
        getApiService().truncateTable(uuid);
        return ok(getApiService().fetch(null, table, uuid, UUID)).build();
    }

    @Override
    @DELETE
    @Path("/{id}")
    public Response delete(@PathParam("id") String id) throws Exception {
        preDelete(id);
        boolean result = getApiService().delete(table, id, UUID);
        boolean deleteFieldDefinitionsByMetadataUuid = getApiService().deleteFieldDefinitionsByMetadataUuid(id);
        if (result && deleteFieldDefinitionsByMetadataUuid) {
            postDelete(id);
            return ok().build();
        }
        return serverError().build();
    }

    @Override
    protected void preUpdate(String id, Map<String, Object> object) throws Exception {
        Map<String, Object> stored = getApiService().fetch(null, METADATAS, id, UUID);
        preUpdateObject(object, stored);
        // table already created? then a renamed table_name needs the table renamed
        tableSchemaService.onMetadataUpdated(stored, object);
    }

    @Override
    protected void preUpdate(Map<String, Object> object) throws Exception {
        preUpdateObject(object, null);
    }

    private void preUpdateObject(Map<String, Object> object, Map<String, Object> stored) throws Exception {
        if (object.get(TABLE_NAME) == null) {
            throw new Exception(MSG_TABLE_NAME_IS_EMPTY);
        }
        if (MetadataUtils.isReserved(object.get(TABLE_NAME))) {
            throw new Exception(MSG_TABLE_NAME_IS_EMPTY);
        }
        aiProfileValidator.prepareMetadataRow(object);
        normalizeApiAccess(object, stored);
    }

    @Override
    protected void prePersist(Map<String, Object> object) throws Exception {
        if (object.get(TABLE_NAME) == null) {
            throw new Exception(MSG_TABLE_NAME_IS_EMPTY);
        }
        if (MetadataUtils.isReserved(object.get(TABLE_NAME))) {
            throw new Exception(MSG_TABLE_NAME_IS_EMPTY);
        }
        aiProfileValidator.prepareMetadataRow(object);
        normalizeApiAccess(object, null);
    }

    private static void normalizeApiAccess(Map<String, Object> object, Map<String, Object> stored) {
        if (!object.containsKey("api_access") && !object.containsKey("api_protected")) {
            return;
        }
        Object protectedValue = object.containsKey("api_protected")
                ? object.get("api_protected") : stored == null ? null : stored.get("api_protected");
        boolean legacyProtected = Boolean.TRUE.equals(protectedValue)
                || "true".equalsIgnoreCase(String.valueOf(protectedValue));
        ApiAccessMode mode;
        try {
            mode = ApiAccessMode.from(
                    object.containsKey("api_access")
                            ? object.get("api_access") == null ? null : object.get("api_access").toString()
                            : stored == null || stored.get("api_access") == null
                            ? null : stored.get("api_access").toString(),
                    legacyProtected);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage());
        }
        if (mode == ApiAccessMode.PERSONAL) {
            Object ownerField = object.containsKey("username_field")
                    ? object.get("username_field") : stored == null ? null : stored.get("username_field");
            if (ownerField == null || ownerField.toString().isBlank()) {
                throw new BadRequestException("personal api_access requires username_field");
            }
        }
        object.put("api_access", mode.value());
        object.put("api_protected", mode == ApiAccessMode.PERSONAL);
    }

    @GET
    @Path("/groups")
    public Response groups() throws Exception {
        List<Map<String, Object>> rows = getApiService().list(
                "SELECT DISTINCT metadata_group FROM metadatas WHERE metadata_group IS NOT NULL ORDER BY metadata_group");
        List<String> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Object val = row.get("metadata_group");
            if (val != null) {
                result.add(val.toString());
            }
        }
        return ok(result).build();
    }

    /**
     * Body: {@code {"metadatas": [uuid...]} | {"all": true}}, optional {@code "data": true} to include the table
     * rows and {@code "format": "json" | "zip"} (default json). See {@link MetadataTransferService} for the layouts.
     * Config flags {@code "actions", "conditions", "select_queries", "scheduled_actions", "print_templates"} add a
     * {@code "config"} object (see {@link ConfigTransferService}); with a flag set the metadata list may be empty.
     */
    @POST
    @Path("/export")
    @Produces({MediaType.APPLICATION_JSON, ZIP_MEDIA_TYPE})
    public Response export(Map<String, Object> body) throws Exception {
        List<String> uuids = resolveExportUuids(body);
        boolean withConfig = ConfigTransferService.anyRequested(body);
        if (uuids.isEmpty() && !withConfig) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("metadatas list is required (or pass \"all\": true, or a config flag)").build();
        }
        boolean withData = body != null && Boolean.TRUE.equals(body.get("data"));
        String format = body == null || body.get("format") == null ? "json" : body.get("format").toString().trim().toLowerCase();
        if (!format.equals("json") && !format.equals("zip")) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("format must be json or zip, got '" + format + "'").build();
        }
        Log.infof("metadata export: metadatas=%d withData=%s format=%s config=%s", uuids.size(), withData, format,
                withConfig);
        List<Map<String, Object>> result = new ArrayList<>();
        List<String> tableNames = new ArrayList<>();
        for (String uuid : uuids) {
            Map<String, Object> raw = getApiService().fetch(null, METADATAS, uuid, UUID);
            if (raw != null) {
                String tableName = (String) raw.get(TABLE_NAME);
                Metadata full = getApiService().metadataWithFields(tableName);
                if (full != null) {
                    tableNames.add(tableName);
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("metadata", full);
                    entry.put("fields", full.fields != null ? full.fields : List.of());
                    result.add(entry);
                }
            }
        }
        Map<String, Object> config = configTransferService.export(body, tableNames);
        if (format.equals("zip")) {
            return BackupServiceRs.zipDownload(metadataTransferService.buildExportZip(result, withData, config),
                    "metadatas-export.zip");
        }
        if (withData) {
            metadataTransferService.attachInlineData(result);
        }
        String filename = "metadatas-export.json";
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("metadatas", result);
        if (!config.isEmpty()) {
            out.put(ConfigTransferService.CONFIG_KEY, config);
        }
        return Response.ok(out)
                .header("Content-Disposition", "attachment; filename=\"" + filename + "\"")
                .build();
    }

    /**
     * Resolves metadata UUIDs to export. Body may list explicit ids under {@code metadatas},
     * or set {@code "all": true} to export every row (admin panel / dump round-trip).
     */
    private List<String> resolveExportUuids(Map<String, Object> body) throws Exception {
        if (body != null && Boolean.TRUE.equals(body.get("all"))) {
            List<Map<String, Object>> rows = getApiService().list(METADATAS, null, "table_name asc", 10_000, 0);
            List<String> all = new ArrayList<>(rows.size());
            for (Map<String, Object> row : rows) {
                Object id = row.get(UUID);
                if (id != null && !id.toString().isBlank()) {
                    all.add(id.toString());
                }
            }
            return all;
        }
        if (body == null) {
            return List.of();
        }
        @SuppressWarnings("unchecked")
        List<String> uuids = (List<String>) body.get("metadatas");
        return uuids != null ? uuids : List.of();
    }

    @POST
    @Path("/import")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public Response importMetadatas(@BeanParam JsonFormData formData) throws Exception {
        if (formData == null || formData.data == null) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("missing multipart form field 'file'")
                    .build();
        }

        InputStream in = MetadataTransferService.buffered(formData.data);
        if (MetadataTransferService.isZip(in)) {
            Log.info("metadata import: multipart file is a zip");
            return importMetadatasZip(in);
        }
        Log.info("metadata import: multipart file is json");
        JsonMapper mapper = JsonMapper.builder().build();
        @SuppressWarnings("unchecked")
        Map<String, Object> body = mapper.readValue(in, Map.class);
        return importMetadatasInternal(body, null);
    }

    /** Raw zip body: {@code curl -X POST -H 'Content-Type: application/zip' --data-binary @export.zip}. */
    @POST
    @Path("/import")
    @Consumes({ZIP_MEDIA_TYPE, MediaType.APPLICATION_OCTET_STREAM})
    public Response importMetadatasZip(InputStream zip) throws Exception {
        if (zip == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity("request body is empty").build();
        }
        java.nio.file.Path root = metadataTransferService.unzipImport(zip);
        try {
            return importMetadatasInternal(metadataTransferService.readMetadatas(root), root);
        } finally {
            metadataTransferService.cleanup(root);
        }
    }

    @POST
    @Path("/import")
    @Consumes(MediaType.APPLICATION_JSON)
    public Response importMetadatasJson(Map<String, Object> body) throws Exception {
        return importMetadatasInternal(body, null);
    }

    /** @param zipRoot unzipped zip import (rows under data/), or null for JSON (rows inline under "data") */
    private Response importMetadatasInternal(Map<String, Object> body, java.nio.file.Path zipRoot) throws Exception {
        if (body == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity("request body is empty").build();
        }

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> metadatasList = (List<Map<String, Object>>) body.get("metadatas");
        boolean withConfig = ConfigTransferService.hasConfig(body);
        if ((metadatasList == null || metadatasList.isEmpty()) && !withConfig) {
            return Response.status(Response.Status.BAD_REQUEST).entity("metadatas list is empty or missing").build();
        }
        if (metadatasList == null) {
            metadatasList = List.of();
        }
        Log.infof("metadata import: metadatas=%d config=%s", metadatasList.size(), withConfig);
        // Fase 1: verifica che nessun metadata esista già
        for (Map<String, Object> entry : metadatasList) {
            @SuppressWarnings("unchecked")
            Map<String, Object> metaMap = (Map<String, Object>) entry.get("metadata");
            if (metaMap == null) {
                return Response.status(Response.Status.BAD_REQUEST).entity("invalid entry: missing 'metadata' object").build();
            }
            String tableName = (String) metaMap.get(TABLE_NAME);
            if (tableName == null || tableName.isBlank()) {
                return Response.status(Response.Status.BAD_REQUEST).entity("metadata missing table_name").build();
            }
            if (getApiService().metadata(tableName) != null) {
                return Response.status(Response.Status.CONFLICT)
                        .entity("metadata already exists: " + tableName).build();
            }
        }
        // Fase 2: salva i metadati e le field definitions (one cache refresh at the end —
        // per-row async resets race with field inserts and leave empty field maps).
        List<Map<String, Object>> saved = new ArrayList<>();
        for (Map<String, Object> entry : metadatasList) {
            @SuppressWarnings("unchecked")
            Map<String, Object> metaMap = (Map<String, Object>) entry.get("metadata");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> fieldsList = (List<Map<String, Object>>) entry.get("fields");
            Map<String, Object> metadataToPersist = filterImportableMetadataColumns(metaMap);

            // Genera UUID per il metadata se mancante
            if (metadataToPersist.get(UUID) == null || metadataToPersist.get(UUID).toString().isBlank()) {
                metadataToPersist.put(UUID, java.util.UUID.randomUUID().toString());
            }
            String metaUuid = metadataToPersist.get(UUID).toString();
            metaMap.put(UUID, metaUuid); // the data import step finds the metadata (and creates its table) by uuid
            // the exported flag says whether the table existed at the source; here it must say whether it exists now
            String importedTable = (String) metadataToPersist.get(TABLE_NAME);
            boolean tableExists = getApiService().tableExists(importedTable);
            metadataToPersist.put(CREATED, tableExists);
            Log.infof("import metadata %s: table exists=%s -> created=%s", importedTable, tableExists, tableExists);
            // Salva il metadata
            Map<String, Object> savedMeta = getApiService().createIfNotExists(METADATAS, metadataToPersist, UUID);
            // Salva le field definitions
            if (fieldsList != null) {
                for (Map<String, Object> fdMap : fieldsList) {
                    Map<String, Object> fieldToPersist = filterImportableFieldDefinitionColumns(
                            fdMap,
                            metaUuid,
                            (String) metadataToPersist.get(TABLE_NAME)
                    );
                    // Genera UUID per la field definition se mancante
                    if (fieldToPersist.get(UUID) == null || fieldToPersist.get(UUID).toString().isBlank()) {
                        fieldToPersist.put(UUID, java.util.UUID.randomUUID().toString());
                    }
                    getApiService().createFromMap(FIELD_DEFINITIONS, fieldToPersist);
                }
            }
            saved.add(savedMeta);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("imported", saved);
        if (metadataTransferService.hasData(metadatasList, zipRoot)) {
            response.put("data", metadataTransferService.importData(metadatasList, zipRoot));
        }
        if (withConfig) {
            response.put(ConfigTransferService.CONFIG_KEY, configTransferService.importConfig(body));
        }
        if (!saved.isEmpty()) {
            eventCreateUpdatePublisher.fireAsync(new MetadataCreateUpdateEvent(saved.getLast()));
        }
        Log.infof("metadata import: metadatas=%d data=%s config=%s", saved.size(), response.get("data"),
                response.get(ConfigTransferService.CONFIG_KEY));
        return ok(response).build();
    }

    private Map<String, Object> filterImportableMetadataColumns(Map<String, Object> metaMap) {
        Map<String, Object> filtered = new HashMap<>();
        if (metaMap == null || metaMap.isEmpty()) {
            return filtered;
        }
        for (Map.Entry<String, Object> entry : metaMap.entrySet()) {
            if (IMPORTABLE_METADATA_COLUMNS.contains(entry.getKey())) {
                filtered.put(entry.getKey(), entry.getValue());
            }
        }
        aiProfileValidator.prepareMetadataRow(filtered);
        return filtered;
    }

    private Map<String, Object> filterImportableFieldDefinitionColumns(Map<String, Object> fdMap,
                                                                        String metadataUuid,
                                                                        String metadataName) {
        Map<String, Object> filtered = new HashMap<>();
        if (fdMap != null && !fdMap.isEmpty()) {
            for (Map.Entry<String, Object> entry : fdMap.entrySet()) {
                if (IMPORTABLE_FIELD_DEFINITION_COLUMNS.contains(entry.getKey())) {
                    filtered.put(entry.getKey(), entry.getValue());
                }
            }
            if (!filtered.containsKey("mandatory") && fdMap.containsKey("required")) {
                filtered.put("mandatory", fdMap.get("required"));
            }
        }

        aiProfileValidator.prepareFieldRow(filtered);
        filtered.put("metadata_uuid", metadataUuid);
        if (metadataName != null && !metadataName.isBlank()) {
            filtered.putIfAbsent("metadata_name", metadataName);
        }
        return filtered;
    }

}
