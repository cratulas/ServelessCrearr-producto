package com.funciones.crearproducto;

import com.microsoft.azure.functions.*;
import com.microsoft.azure.functions.annotation.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.sql.*;
import java.util.Optional;


public class CrearProductoFunction {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static class ProductoReq {
        @JsonProperty("nombre") public String nombre;
        @JsonProperty("sku") public String sku;
        @JsonProperty("precio") public Double precio;
    }

    public static class ProductoRes {
        public Long id;
        public String nombre;
        public String sku;
        public Double precio;
        public String message;

        public ProductoRes(Long id, String nombre, String sku, Double precio, String message) {
            this.id = id; this.nombre = nombre; this.sku = sku; this.precio = precio; this.message = message;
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
                return request.createResponseBuilder(HttpStatus.BAD_REQUEST)
                        .body("{\"error\":\"Body vacío\"}")
                        .header("Content-Type", "application/json")
                        .build();
            }
            ProductoReq dto = MAPPER.readValue(body, ProductoReq.class);
            if (dto.nombre == null || dto.nombre.isBlank() ||
                dto.sku == null || dto.sku.isBlank() ||
                dto.precio == null || dto.precio < 0) {
                return request.createResponseBuilder(HttpStatus.BAD_REQUEST)
                        .body("{\"error\":\"Campos requeridos: nombre, sku, precio>=0\"}")
                        .header("Content-Type", "application/json")
                        .build();
            }

            String dbUrl  = getenvOrThrow("DB_URL");
            String dbUser = getenvOrThrow("DB_USER");
            String dbPass = getenvOrThrow("DB_PASS");
            String tnsAdmin = System.getenv("TNS_ADMIN");
            if (tnsAdmin != null && !tnsAdmin.isBlank()) {
                System.setProperty("oracle.net.tns_admin", tnsAdmin);
            }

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

            ProductoRes res = new ProductoRes(newId, dto.nombre, dto.sku, dto.precio, "Creado");
            String json = MAPPER.writeValueAsString(res);
            return request.createResponseBuilder(HttpStatus.CREATED)
                    .header("Content-Type", "application/json")
                    .body(json)
                    .build();

        } catch (SQLIntegrityConstraintViolationException dup) {
            return request.createResponseBuilder(HttpStatus.CONFLICT)
                    .header("Content-Type", "application/json")
                    .body("{\"error\":\"Violación de integridad (¿SKU duplicado?)\"}")
                    .build();
        } catch (Exception e) {
            String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
            return request.createResponseBuilder(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header("Content-Type", "application/json")
                    .body("{\"error\":\"" + escape(msg) + "\"}")
                    .build();
        }
    }

    private static String getenvOrThrow(String key) {
        String v = System.getenv(key);
        if (v == null || v.isBlank()) {
            throw new IllegalStateException("Falta variable de entorno: " + key);
        }
        return v;
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\"","\\\"");
    }
}
