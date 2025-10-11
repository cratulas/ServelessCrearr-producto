package com.funciones.crearproducto;

import com.microsoft.azure.functions.*;
import com.microsoft.azure.functions.annotation.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.*;
import java.util.*;

/**
 * Function REST para crear producto + Publicar evento en Event Grid
 */
public class CrearProductoFunction {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // DTO entrada
    public static class ProductoReq {
        @JsonProperty("nombre") public String nombre;
        @JsonProperty("sku") public String sku;
        @JsonProperty("precio") public Double precio;
    }

    //  DTO salida
    public static class ProductoRes {
        public Long id;
        public String nombre;
        public String sku;
        public Double precio;
        public String message;

        public ProductoRes(Long id, String nombre, String sku, Double precio, String message) {
            this.id = id;
            this.nombre = nombre;
            this.sku = sku;
            this.precio = precio;
            this.message = message;
        }
    }

    @FunctionName("crearProducto")
    public HttpResponseMessage run(
        @HttpTrigger(
            name = "req",
            methods = {HttpMethod.POST},
            authLevel = AuthorizationLevel.ANONYMOUS,
            route = "productos/crear"
        ) HttpRequestMessage<Optional<String>> request,
        final ExecutionContext context
    ) {
        context.getLogger().info("Invocada Function crearProducto");

        try {
            String body = request.getBody().orElse("");
            if (body.isBlank()) {
                return badRequest(request, "Body vacío");
            }

            ProductoReq dto = MAPPER.readValue(body, ProductoReq.class);
            if (dto.nombre == null || dto.nombre.isBlank() ||
                dto.sku == null || dto.sku.isBlank() ||
                dto.precio == null || dto.precio < 0) {
                return badRequest(request, "Campos requeridos: nombre, sku, precio>=0");
            }

            // Variables de entorno
            String dbUrl  = getenvOrThrow("DB_URL");
            String dbUser = getenvOrThrow("DB_USER");
            String dbPass = getenvOrThrow("DB_PASS");
            String tnsAdmin = System.getenv("TNS_ADMIN");
            if (tnsAdmin != null && !tnsAdmin.isBlank()) {
                System.setProperty("oracle.net.tns_admin", tnsAdmin);
            }

            // Insertar producto
            Long newId = null;
            try (Connection conn = DriverManager.getConnection(dbUrl, dbUser, dbPass)) {
                conn.setAutoCommit(false);
                String sql = "INSERT INTO PRODUCTO (NOMBRE, SKU, PRECIO) VALUES (?,?,?)";
                try (PreparedStatement ps = conn.prepareStatement(sql, new String[]{"ID"})) {
                    ps.setString(1, dto.nombre.trim());
                    ps.setString(2, dto.sku.trim());
                    ps.setDouble(3, dto.precio);
                    int rows = ps.executeUpdate();
                    if (rows == 0) throw new SQLException("No se insertó el registro");

                    try (ResultSet rs = ps.getGeneratedKeys()) {
                        if (rs.next()) newId = rs.getLong(1);
                    }
                }
                conn.commit();
            }

            // Crear respuesta y publicar evento
            ProductoRes res = new ProductoRes(newId, dto.nombre, dto.sku, dto.precio, "Creado");
            publishEventGrid(res, context);

            String json = MAPPER.writeValueAsString(res);
            return request.createResponseBuilder(HttpStatus.CREATED)
                    .header("Content-Type", "application/json")
                    .body(json)
                    .build();

        } catch (SQLIntegrityConstraintViolationException dup) {
            return conflict(request, "Violación de integridad (¿SKU duplicado?)");
        } catch (Exception e) {
            String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
            return internalError(request, msg);
        }
    }

    // Publica evento en Event Grid
    private void publishEventGrid(ProductoRes producto, ExecutionContext context) {
        try {
            String topicEndpoint = getenvOrThrow("EVENT_GRID_TOPIC_ENDPOINT");
            String topicKey = getenvOrThrow("EVENT_GRID_ACCESS_KEY");

            Map<String, Object> event = new HashMap<>();
            event.put("id", UUID.randomUUID().toString());
            event.put("eventType", "ProductoCreado");
            event.put("subject", "nuevo/producto");
            event.put("eventTime", java.time.Instant.now().toString());
            event.put("dataVersion", "1.0");
            event.put("data", producto);

            String body = MAPPER.writeValueAsString(Collections.singletonList(event));

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(topicEndpoint))
                    .header("Content-Type", "application/json")
                    .header("aeg-sas-key", topicKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();

            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> response = client.send(req, HttpResponse.BodyHandlers.ofString());

            context.getLogger().info("Evento publicado a Event Grid: " + response.statusCode());

        } catch (Exception ex) {
            context.getLogger().warning("❌ Error publicando en Event Grid: " + ex.getMessage());
        }
    }

    private static String getenvOrThrow(String key) {
        String v = System.getenv(key);
        if (v == null || v.isBlank()) throw new IllegalStateException("Falta variable de entorno: " + key);
        return v;
    }

    private static HttpResponseMessage badRequest(HttpRequestMessage<?> req, String msg) {
        return req.createResponseBuilder(HttpStatus.BAD_REQUEST)
                .header("Content-Type", "application/json")
                .body("{\"error\":\"" + msg + "\"}")
                .build();
    }

    private static HttpResponseMessage conflict(HttpRequestMessage<?> req, String msg) {
        return req.createResponseBuilder(HttpStatus.CONFLICT)
                .header("Content-Type", "application/json")
                .body("{\"error\":\"" + msg + "\"}")
                .build();
    }

    private static HttpResponseMessage internalError(HttpRequestMessage<?> req, String msg) {
        return req.createResponseBuilder(HttpStatus.INTERNAL_SERVER_ERROR)
                .header("Content-Type", "application/json")
                .body("{\"error\":\"" + msg.replace("\"", "\\\"") + "\"}")
                .build();
    }
}
