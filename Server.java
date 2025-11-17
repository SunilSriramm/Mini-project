import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpHandler;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.URLConnection;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.*;
import java.util.*;

/**
 * Simple Java HTTP server serving static files from ./web and API endpoints:
 *  - POST /api/register  (username, password)
 *  - POST /api/login     (username, password)
 *  - GET  /api/bookings  ?username=...
 *  - POST /api/bookings  (username, location, car_model, driver (optional), fare (optional))
 *  - GET  /api/drivers   (list drivers)
 *
 * Uses plain JDBC (DBConnection.getConnection()) to connect to MySQL.
 */
public class Server {

    public static void main(String[] args) throws Exception {
        int port = 8080;
        if (args.length > 0) {
            try { port = Integer.parseInt(args[0]); } catch (Exception ignored) {}
        }

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);

        server.createContext("/", new StaticHandler("web"));
        server.createContext("/api/register", new RegisterHandler());
        server.createContext("/api/login", new LoginHandler());
        server.createContext("/api/bookings", new BookingsHandler());
        server.createContext("/api/drivers", new DriversHandler());

        server.setExecutor(null);
        System.out.println("Server running at http://localhost:" + port);
        server.start();
    }

    // ----------------- Helpers -----------------
    static String readAll(InputStream is) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int r;
        while ((r = is.read(buf)) != -1) out.write(buf, 0, r);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static Map<String,String> parseForm(InputStream is) throws IOException {
        String body = readAll(is);
        Map<String,String> map = new HashMap<>();
        for (String part : body.split("&")) {
            if (part.isEmpty()) continue;
            String[] kv = part.split("=", 2);
            String key = URLDecoder.decode(kv[0], StandardCharsets.UTF_8);
            String value = kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "";
            map.put(key, value);
        }
        return map;
    }

    static void sendJSON(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        Headers h = ex.getResponseHeaders();
        h.set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    // ----------------- Static file handler -----------------
    static class StaticHandler implements HttpHandler {
        private final File root;
        StaticHandler(String rootDir) { this.root = new File(rootDir); }
        public void handle(HttpExchange ex) throws IOException {
            String path = ex.getRequestURI().getPath();
            if (path.equals("/")) path = "/index.html";
            File f = new File(root, path.substring(1)).getCanonicalFile();

            // prevent path traversal
            if (!f.getPath().startsWith(root.getCanonicalPath())) {
                ex.sendResponseHeaders(403, -1);
                return;
            }
            if (!f.exists() || f.isDirectory()) {
                ex.sendResponseHeaders(404, -1);
                return;
            }
            String mime = URLConnection.guessContentTypeFromName(f.getName());
            if (mime == null) mime = "application/octet-stream";
            byte[] data = Files.readAllBytes(f.toPath());
            ex.getResponseHeaders().set("Content-Type", mime + "; charset=utf-8");
            ex.sendResponseHeaders(200, data.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(data); }
        }
    }

    // ----------------- Register handler -----------------
    static class RegisterHandler implements HttpHandler {
        public void handle(HttpExchange ex) throws IOException {
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                sendJSON(ex, 405, "{\"ok\":false}");
                return;
            }
            Map<String,String> form = parseForm(ex.getRequestBody());
            String username = form.get("username");
            String password = form.get("password");
            if (username == null || password == null) {
                sendJSON(ex, 400, "{\"ok\":false,\"error\":\"missing\"}");
                return;
            }

            try (Connection con = DBConnection.getConnection()) {
                if (con == null) { sendJSON(ex, 500, "{\"ok\":false,\"error\":\"db_connection\"}"); return; }
                try (PreparedStatement ps = con.prepareStatement("INSERT INTO users (username, password) VALUES (?, ?)")) {
                    ps.setString(1, username);
                    ps.setString(2, password);
                    ps.executeUpdate();
                    sendJSON(ex, 200, "{\"ok\":true}");
                }
            } catch (SQLException e) {
                e.printStackTrace();
                if (e.getErrorCode() == 1062) sendJSON(ex, 200, "{\"ok\":false,\"error\":\"exists\"}");
                else sendJSON(ex, 500, "{\"ok\":false}");
            }
        }
    }

    // ----------------- Login handler -----------------
    static class LoginHandler implements HttpHandler {
        public void handle(HttpExchange ex) throws IOException {
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                sendJSON(ex, 405, "{\"ok\":false}");
                return;
            }
            Map<String,String> form = parseForm(ex.getRequestBody());
            String username = form.get("username");
            String password = form.get("password");
            if (username == null || password == null) {
                sendJSON(ex, 400, "{\"ok\":false}");
                return;
            }

            try (Connection con = DBConnection.getConnection()) {
                if (con == null) { sendJSON(ex, 500, "{\"ok\":false,\"error\":\"db_connection\"}"); return; }
                try (PreparedStatement ps = con.prepareStatement("SELECT password FROM users WHERE username = ?")) {
                    ps.setString(1, username);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next() && password.equals(rs.getString("password"))) {
                            sendJSON(ex, 200, "{\"ok\":true}");
                        } else {
                            sendJSON(ex, 200, "{\"ok\":false}");
                        }
                    }
                }
            } catch (SQLException e) {
                e.printStackTrace();
                sendJSON(ex, 500, "{\"ok\":false}");
            }
        }
    }

    // ----------------- Bookings handler (GET list, POST create) -----------------
    static class BookingsHandler implements HttpHandler {
        public void handle(HttpExchange ex) throws IOException {
            String method = ex.getRequestMethod();
            if ("GET".equalsIgnoreCase(method)) {
                handleList(ex);
            } else if ("POST".equalsIgnoreCase(method)) {
                handleCreate(ex);
            } else {
                sendJSON(ex, 405, "{\"ok\":false}");
            }
        }

        private void handleList(HttpExchange ex) throws IOException {
            String query = ex.getRequestURI().getQuery();
            String username = null;
            if (query != null) {
                for (String part : query.split("&")) {
                    String[] kv = part.split("=",2);
                    if (kv.length==2 && "username".equals(kv[0])) {
                        username = URLDecoder.decode(kv[1], StandardCharsets.UTF_8);
                    }
                }
            }
            if (username == null) { sendJSON(ex, 400, "{\"ok\":false}"); return; }

            try (Connection con = DBConnection.getConnection()) {
                if (con == null) { sendJSON(ex, 500, "{\"ok\":false}"); return; }
                try (PreparedStatement ps = con.prepareStatement("SELECT * FROM bookings WHERE username = ? ORDER BY booking_time DESC")) {
                    ps.setString(1, username);
                    try (ResultSet rs = ps.executeQuery()) {
                        StringBuilder sb = new StringBuilder();
                        sb.append("{\"ok\":true,\"bookings\":[");
                        boolean first = true;
                        while (rs.next()) {
                            if (!first) sb.append(",");
                            first = false;
                            sb.append("{");
                            sb.append("\"id\":").append(rs.getInt("id")).append(",");
                            sb.append("\"username\":\"").append(escapeJson(rs.getString("username"))).append("\",");
                            sb.append("\"location\":\"").append(escapeJson(rs.getString("location"))).append("\",");
                            sb.append("\"car_model\":\"").append(escapeJson(rs.getString("car_model"))).append("\",");
                            sb.append("\"driver\":\"").append(escapeJson(rs.getString("driver"))).append("\",");
                            sb.append("\"fare\":").append(rs.getDouble("fare")).append(",");
                            sb.append("\"booking_time\":\"").append(escapeJson(String.valueOf(rs.getTimestamp("booking_time")))).append("\"");
                            sb.append("}");
                        }
                        sb.append("]}");
                        sendJSON(ex, 200, sb.toString());
                    }
                }
            } catch (SQLException e) {
                e.printStackTrace();
                sendJSON(ex, 500, "{\"ok\":false}");
            }
        }

        private void handleCreate(HttpExchange ex) throws IOException {
            Map<String,String> form = parseForm(ex.getRequestBody());
            String username = form.get("username");
            String location = form.get("location");
            String car = form.get("car_model");
            String driver = form.get("driver"); // optional
            String fareS = form.get("fare");
            double fare = 0;
            try { fare = fareS == null || fareS.isEmpty() ? 0.0 : Double.parseDouble(fareS); } catch (NumberFormatException ignored) {}

            if (username == null || location == null) {
                sendJSON(ex, 400, "{\"ok\":false}");
                return;
            }

            try (Connection con = DBConnection.getConnection()) {
                if (con == null) { sendJSON(ex, 500, "{\"ok\":false}"); return; }

                // If no driver chosen, pick one
                if (driver == null || driver.trim().isEmpty()) {
                    String picked = pickAvailableDriverAndMark(con);
                    if (picked != null) driver = picked; else driver = "Pending";
                }

                // simple auto-fare if not provided
                if (fare <= 0) {
                    double base = 75.0;
                    double perChar = Math.min(200.0, Math.max(20.0, location.length() * 4.0));
                    fare = Math.round((base + perChar) * 100.0) / 100.0;
                }

                try (PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO bookings (username, location, car_model, driver, fare) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setString(1, username);
                    ps.setString(2, location);
                    ps.setString(3, car);
                    ps.setString(4, driver);
                    ps.setDouble(5, fare);
                    ps.executeUpdate();
                }

                String resp = String.format("{\"ok\":true,\"assigned_driver\":\"%s\",\"fare\":%s}",
                        driver.replace("\"","\\\""), String.valueOf(fare));
                sendJSON(ex, 200, resp);

            } catch (SQLException e) {
                e.printStackTrace();
                sendJSON(ex, 500, "{\"ok\":false}");
            }
        }

        // helper for JSON escaping
        private String escapeJson(String s) {
            if (s == null) return "";
            return s.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n").replace("\r","\\r");
        }
    }

    // ----------------- Drivers API -----------------
    static class DriversHandler implements HttpHandler {
        public void handle(HttpExchange ex) throws IOException {
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                sendJSON(ex, 405, "{\"ok\":false}");
                return;
            }
            try (Connection con = DBConnection.getConnection()) {
                if (con == null) { sendJSON(ex, 500, "{\"ok\":false}"); return; }
                StringBuilder sb = new StringBuilder();
                sb.append("{\"ok\":true,\"drivers\":[");
                boolean first = true;
                try (PreparedStatement ps = con.prepareStatement("SELECT id, name, car_model, available FROM drivers")) {
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            if (!first) sb.append(",");
                            first = false;
                            sb.append("{");
                            sb.append("\"id\":").append(rs.getInt("id")).append(",");
                            sb.append("\"name\":\"").append(escapeJson(rs.getString("name"))).append("\",");
                            sb.append("\"car_model\":\"").append(escapeJson(rs.getString("car_model"))).append("\",");
                            sb.append("\"available\":").append(rs.getInt("available"));
                            sb.append("}");
                        }
                    }
                }
                sb.append("]}");
                sendJSON(ex, 200, sb.toString());
            } catch (SQLException e) {
                e.printStackTrace();
                sendJSON(ex, 500, "{\"ok\":false}");
            }
        }

        private String escapeJson(String s) {
            if (s == null) return "";
            return s.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n").replace("\r","\\r");
        }
    }

    // ----------------- Driver assignment helpers -----------------
    static String pickAvailableDriverAndMark(Connection con) throws SQLException {
        String driverName = null;
        // select first available
        try (PreparedStatement ps = con.prepareStatement("SELECT id, name FROM drivers WHERE available = 1 LIMIT 1")) {
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    int id = rs.getInt("id");
                    driverName = rs.getString("name");
                    try (PreparedStatement up = con.prepareStatement("UPDATE drivers SET available = 0 WHERE id = ?")) {
                        up.setInt(1, id);
                        up.executeUpdate();
                    }
                }
            }
        }
        return driverName;
    }

    static void markDriverAvailable(Connection con, String driverName) throws SQLException {
        try (PreparedStatement ps = con.prepareStatement("UPDATE drivers SET available = 1 WHERE name = ?")) {
            ps.setString(1, driverName);
            ps.executeUpdate();
        }
    }
}
