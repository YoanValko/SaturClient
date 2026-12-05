package dev.kuro.client.web;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Gson;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import dev.kuro.client.SaturnClient;
import dev.kuro.client.module.Category;
import dev.kuro.client.module.Module;
import dev.kuro.client.setting.Setting;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Loopback-only HTTP bridge for the bundled LiquidBounce-style GUI.
 *
 * The bridge deliberately exposes only module/settings APIs and harmless local
 * UI state. Account, proxy, cloud, browser, file-dialog, clipboard and remote
 * resource endpoints are not implemented.
 */
public final class LocalGuiServer {
    private static final Logger LOGGER = LoggerFactory.getLogger("Saturn/LocalGui");
    private static final Gson GSON = new Gson();
    private static final Minecraft MC = Minecraft.getInstance();
    private static final String API = "/api/v1";
    private static final int MAX_BODY = 1_048_576;

    /** Kept as an explicit policy hook; currently no Saturn modules are blocked from the web API. */
    private static final Set<String> BLOCKED_MODULES = Set.of();

    private static final Map<String, String> LOCAL_STORAGE = new ConcurrentHashMap<>();
    private static HttpServer server;
    private static ExecutorService executor;
    private static volatile int port = -1;

    private LocalGuiServer() {}

    public static synchronized void start() {
        if (server != null) return;
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", new Handler());
            executor = Executors.newFixedThreadPool(3, r -> {
                Thread t = new Thread(r, "saturn-local-gui");
                t.setDaemon(true);
                return t;
            });
            server.setExecutor(executor);
            server.start();
            port = server.getAddress().getPort();
            LOGGER.info("Local GUI ready at {} (loopback only)", url());
        } catch (IOException e) {
            LOGGER.warn("Could not start local GUI server", e);
            server = null;
            port = -1;
        }
    }

    public static synchronized void stop() {
        if (server != null) server.stop(0);
        if (executor != null) executor.shutdownNow();
        server = null;
        executor = null;
        port = -1;
    }

    public static String url() {
        return port < 0 ? "local GUI is not running" : "http://127.0.0.1:" + port + "/";
    }

    private static final class Handler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) {
            try {
                String path = exchange.getRequestURI().getPath();
                if (path == null || path.isEmpty()) path = "/";
                if (path.startsWith(API)) handleApi(exchange, path.substring(API.length()));
                else serveStatic(exchange, path);
            } catch (Exception e) {
                LOGGER.debug("Local GUI request failed", e);
                try { sendJson(exchange, 500, error("request failed")); } catch (IOException ignored) {}
            } finally {
                exchange.close();
            }
        }
    }

    private static void serveStatic(HttpExchange exchange, String path) throws IOException {
        if (!exchange.getRequestMethod().equals("GET") && !exchange.getRequestMethod().equals("HEAD")) {
            sendJson(exchange, 405, error("method not allowed"));
            return;
        }
        String decoded = URLDecoder.decode(path, StandardCharsets.UTF_8);
        if (decoded.equals("/")) decoded = "/index.html";
        if (decoded.contains("..") || decoded.contains("\\") || decoded.startsWith("//")) {
            sendJson(exchange, 400, error("invalid path"));
            return;
        }
        String resource = "/saturn-web" + decoded;
        try (var input = LocalGuiServer.class.getResourceAsStream(resource)) {
            if (input == null) {
                sendJson(exchange, 404, error("not found"));
                return;
            }
            byte[] body = input.readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", contentType(decoded));
            exchange.getResponseHeaders().set("Content-Security-Policy",
                    "default-src 'self'; connect-src 'self'; img-src 'self' data: blob:; " +
                    "font-src 'self' data:; style-src 'self' 'unsafe-inline'; script-src 'self'; " +
                    "object-src 'none'; frame-ancestors 'none'; form-action 'self'; base-uri 'self'");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            if (exchange.getRequestMethod().equals("HEAD")) {
                exchange.sendResponseHeaders(200, -1);
            } else {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        }
    }

    private static void handleApi(HttpExchange exchange, String endpoint) throws Exception {
        String method = exchange.getRequestMethod();
        if (endpoint.equals("/client/modules") && method.equals("GET")) {
            sendJson(exchange, 200, client(LocalGuiServer::modules));
            return;
        }
        if (endpoint.equals("/client/modules/categories") && method.equals("GET")) {
            sendJson(exchange, 200, client(LocalGuiServer::categories));
            return;
        }
        if (endpoint.startsWith("/client/module/") && method.equals("GET")) {
            String name = decodeSegment(endpoint.substring("/client/module/".length()));
            sendJson(exchange, 200, client(() -> module(name)));
            return;
        }
        if (endpoint.equals("/client/modules/settings") && (method.equals("GET") || method.equals("PUT"))) {
            String name = query(exchange, "name");
            if (name == null || name.isBlank()) { sendJson(exchange, 400, error("module name required")); return; }
            if (method.equals("GET")) sendJson(exchange, 200, client(() -> settings(name)));
            else {
                JsonObject body = readJson(exchange);
                sendJson(exchange, 200, client(() -> updateSettings(name, body)));
            }
            return;
        }
        if (endpoint.equals("/client/modules/toggle") && method.equals("POST")) {
            JsonObject body = readJson(exchange);
            String name = string(body, "name");
            boolean enabled = body.has("enabled") && body.get("enabled").getAsBoolean();
            sendJson(exchange, 200, client(() -> toggle(name, enabled)));
            return;
        }
        if (endpoint.equals("/client/localStorage/all") && method.equals("GET")) {
            sendJson(exchange, 200, localStorage());
            return;
        }
        if (endpoint.equals("/client/localStorage/all") && method.equals("PUT")) {
            storeLocalStorage(readJson(exchange));
            sendJson(exchange, 200, localStorage());
            return;
        }
        if (endpoint.equals("/client/info") && method.equals("GET")) {
            JsonObject o = new JsonObject();
            o.addProperty("name", "Saturn Client");
            o.addProperty("version", "1.0.0-alpha");
            o.addProperty("os", System.getProperty("os.name", "windows").toLowerCase(Locale.ROOT));
            sendJson(exchange, 200, o);
            return;
        }
        if (endpoint.equals("/client/session") && method.equals("GET")) {
            JsonObject o = new JsonObject();
            o.addProperty("username", "Local");
            o.addProperty("service", "Local");
            o.addProperty("online", false);
            o.add("avatar", JsonNull.INSTANCE);
            sendJson(exchange, 200, o);
            return;
        }
        if (endpoint.equals("/client/virtualScreen") && method.equals("GET")) {
            JsonObject o = new JsonObject();
            o.addProperty("name", "clickgui");
            sendJson(exchange, 200, o);
            return;
        }
        if (endpoint.equals("/client/window") && method.equals("GET")) {
            JsonObject o = new JsonObject();
            o.addProperty("scaleFactor", 1.0);
            sendJson(exchange, 200, o);
            return;
        }
        if (endpoint.equals("/client/global") && (method.equals("GET") || method.equals("PUT"))) {
            JsonObject o = new JsonObject();
            o.add("value", new JsonArray());
            sendJson(exchange, 200, o);
            return;
        }
        if (endpoint.equals("/client/player") && method.equals("GET")) {
            JsonObject position = new JsonObject();
            position.addProperty("x", 0);
            position.addProperty("y", 0);
            position.addProperty("z", 0);
            JsonObject player = new JsonObject();
            player.add("position", position);
            JsonObject out = new JsonObject();
            out.add("playerData", player);
            sendJson(exchange, 200, out);
            return;
        }
        sendJson(exchange, 404, error("endpoint unavailable in Saturn local mode"));
    }

    private static JsonArray modules() {
        JsonArray out = new JsonArray();
        for (Module m : SaturnClient.modules.sorted()) {
            if (!allowed(m)) continue;
            out.add(moduleJson(m));
        }
        return out;
    }

    private static JsonArray categories() {
        JsonArray out = new JsonArray();
        for (Category c : Category.values()) {
            JsonObject o = new JsonObject();
            o.addProperty("name", c.label);
            o.add("icon", JsonNull.INSTANCE);
            out.add(o);
        }
        return out;
    }

    private static JsonObject module(String name) {
        Module m = find(name);
        if (m == null || !allowed(m)) throw new IllegalArgumentException("module unavailable");
        return moduleJson(m);
    }

    private static JsonObject moduleJson(Module m) {
        JsonObject o = new JsonObject();
        o.addProperty("name", m.name);
        o.addProperty("displayName", m.name);
        o.addProperty("description", "");
        o.add("aliases", new JsonArray());
        o.addProperty("category", m.category.label);
        o.addProperty("enabled", m.isEnabled());
        o.addProperty("hidden", false);
        o.add("tag", JsonNull.INSTANCE);
        o.add("keyBind", keyBind(m));
        return o;
    }

    private static JsonObject keyBind(Module m) {
        JsonObject key = new JsonObject();
        key.addProperty("boundKey", m.key);
        key.addProperty("action", "TOGGLE");
        key.add("modifiers", new JsonArray());
        return key;
    }

    private static JsonObject settings(String name) {
        Module m = find(name);
        if (m == null || !allowed(m)) throw new IllegalArgumentException("module unavailable");
        JsonObject out = new JsonObject();
        JsonArray values = new JsonArray();
        JsonObject bind = new JsonObject();
        bind.addProperty("name", "Bind");
        bind.addProperty("valueType", "BIND");
        bind.add("value", keyBind(m));
        values.add(bind);
        for (Setting s : m.settings) {
            JsonObject value = settingJson(s);
            if (value != null) values.add(value);
        }
        out.add("value", values);
        return out;
    }

    private static JsonObject settingJson(Setting s) {
        if (s instanceof Setting.Button) return null;
        JsonObject o = new JsonObject();
        o.addProperty("name", s.name);
        o.addProperty("hidden", false);
        if (s instanceof Setting.Bool b) {
            o.addProperty("valueType", "BOOLEAN");
            o.addProperty("value", b.value);
        } else if (s instanceof Setting.Num n) {
            if (n.labels != null && n.labels.length > 0) {
                o.addProperty("valueType", "CHOICE");
                o.addProperty("value", n.display());
                JsonArray choices = new JsonArray();
                for (String label : n.labels) choices.add(label);
                o.add("choices", choices);
            } else {
                o.addProperty("valueType", n.step >= 1 ? "INT" : "FLOAT");
                o.addProperty("value", n.value);
                JsonObject range = new JsonObject();
                range.addProperty("from", n.min);
                range.addProperty("to", n.max);
                o.add("range", range);
                o.addProperty("step", n.step);
            }
        } else if (s instanceof Setting.Hue h) {
            o.addProperty("valueType", "COLOR");
            o.addProperty("value", h.rgb() | 0xFF000000);
        } else if (s instanceof Setting.Text t) {
            o.addProperty("valueType", "TEXT");
            o.addProperty("value", t.value);
            o.addProperty("maxLength", t.maxLen);
        } else {
            return null;
        }
        return o;
    }

    private static JsonObject updateSettings(String name, JsonObject body) {
        Module m = find(name);
        if (m == null || !allowed(m)) throw new IllegalArgumentException("module unavailable");
        JsonArray values = body.has("value") && body.get("value").isJsonArray() ? body.getAsJsonArray("value") : new JsonArray();
        for (JsonElement element : values) {
            if (!element.isJsonObject()) continue;
            JsonObject item = element.getAsJsonObject();
            String settingName = string(item, "name");
            if (settingName.equals("Bind")) {
                JsonElement raw = item.get("value");
                if (raw != null && raw.isJsonObject() && raw.getAsJsonObject().has("boundKey"))
                    m.key = Math.max(-1, Math.min(512, raw.getAsJsonObject().get("boundKey").getAsInt()));
                continue;
            }
            Setting setting = findSetting(m, settingName);
            if (setting == null || !item.has("value")) continue;
            JsonElement raw = item.get("value");
            if (setting instanceof Setting.Bool b && raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isBoolean()) {
                b.value = raw.getAsBoolean();
            } else if (setting instanceof Setting.Num n) {
                if (raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isNumber()) n.value = clamp(raw.getAsDouble(), n.min, n.max);
                else if (n.labels != null && raw.isJsonPrimitive()) {
                    String label = raw.getAsString();
                    for (int i = 0; i < n.labels.length; i++) if (n.labels[i].equalsIgnoreCase(label)) n.value = clamp(n.min + i, n.min, n.max);
                }
            } else if (setting instanceof Setting.Hue h && raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isNumber()) {
                applyColor(h, raw.getAsInt());
            }
        }
        return settings(name);
    }

    private static JsonObject toggle(String name, boolean enabled) {
        Module m = find(name);
        if (m == null || !allowed(m)) throw new IllegalArgumentException("module unavailable");
        m.setEnabled(enabled);
        return moduleJson(m);
    }

    private static JsonObject localStorage() {
        JsonObject out = new JsonObject();
        JsonArray items = new JsonArray();
        LOCAL_STORAGE.forEach((key, value) -> {
            JsonObject item = new JsonObject();
            item.addProperty("key", key);
            item.addProperty("value", value);
            items.add(item);
        });
        out.add("items", items);
        return out;
    }

    private static void storeLocalStorage(JsonObject body) {
        LOCAL_STORAGE.clear();
        if (!body.has("items") || !body.get("items").isJsonArray()) return;
        for (JsonElement e : body.getAsJsonArray("items")) {
            if (!e.isJsonObject()) continue;
            String key = string(e.getAsJsonObject(), "key");
            if (!key.isEmpty()) LOCAL_STORAGE.put(key, string(e.getAsJsonObject(), "value"));
        }
    }

    private static Module find(String name) {
        if (name == null) return null;
        for (Module m : SaturnClient.modules.modules) if (m.name.equals(name)) return m;
        return null;
    }

    private static Setting findSetting(Module m, String name) {
        for (Setting s : m.settings) if (s.name.equals(name)) return s;
        return null;
    }

    private static boolean allowed(Module m) {
        return !BLOCKED_MODULES.contains(normalize(m.name));
    }

    private static String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    /** Converts the GUI's packed ARGB color value back into the Hue setting. */
    private static void applyColor(Setting.Hue setting, int argb) {
        int red = (argb >>> 16) & 0xFF;
        int green = (argb >>> 8) & 0xFF;
        int blue = argb & 0xFF;
        float r = red / 255f, g = green / 255f, b = blue / 255f;
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float delta = max - min;
        if (delta > 0.00001f) {
            float hue;
            if (max == r) hue = ((g - b) / delta) % 6f;
            else if (max == g) hue = ((b - r) / delta) + 2f;
            else hue = ((r - g) / delta) + 4f;
            if (hue < 0) hue += 6f;
            setting.hue = hue / 6f;
        }
        if (setting.wheel) {
            setting.sat = max <= 0.00001f ? 0f : delta / max;
            setting.val = max;
        }
    }

    private static String query(HttpExchange exchange, String key) {
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null) return null;
        for (String item : raw.split("&")) {
            String[] pair = item.split("=", 2);
            if (pair.length == 2 && URLDecoder.decode(pair[0], StandardCharsets.UTF_8).equals(key))
                return URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
        }
        return null;
    }

    private static String decodeSegment(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String string(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : "";
    }

    private static JsonObject readJson(HttpExchange exchange) throws IOException {
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        if (bytes.length > MAX_BODY) throw new IOException("request too large");
        JsonElement element = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
        if (!element.isJsonObject()) throw new IOException("object required");
        return element.getAsJsonObject();
    }

    private static <T> T client(Supplier<T> task) throws Exception {
        return MC.submit(task).get(5, TimeUnit.SECONDS);
    }

    private static JsonObject error(String message) {
        JsonObject o = new JsonObject();
        o.addProperty("error", message);
        return o;
    }

    private static void sendJson(HttpExchange exchange, int status, JsonElement json) throws IOException {
        byte[] bytes = GSON.toJson(json).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static String contentType(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".html")) return "text/html; charset=utf-8";
        if (lower.endsWith(".js")) return "text/javascript; charset=utf-8";
        if (lower.endsWith(".css")) return "text/css; charset=utf-8";
        if (lower.endsWith(".json")) return "application/json; charset=utf-8";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".woff2")) return "font/woff2";
        if (lower.endsWith(".woff")) return "font/woff";
        if (lower.endsWith(".ttf")) return "font/ttf";
        if (lower.endsWith(".otf")) return "font/otf";
        return "application/octet-stream";
    }
}
