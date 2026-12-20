// Local stand-in for the Telegram Bot API, for the automatic report check (12r) of scripts/acceptance.sh. Run with
// the JDK of the Nix shell (single-file source launch, no build):
//
//   java scripts/TelegramTestServer.java --port 8766 --token <test token> --chat <test chat id>
//
// Serves, on 127.0.0.1 only (the emulator reaches it through `adb reverse tcp:<port> tcp:<port>`):
//   POST /bot<token>/sendMessage    JSON {"chat_id": ..., "text": ...}
//   POST /bot<token>/sendDocument   multipart/form-data: chat_id, caption, document (file)
//   GET  /mode?m=<mode>[&retry=<s>] how the next requests are answered (default ok):
//          ok        200 {"ok":true,"result":{...}}
//          401, 403  the Bot API's refusal (Unauthorized; Forbidden: bot was blocked by the user)
//          429       Too Many Requests with parameters.retry_after = retry (default 10) and a Retry-After header
//          400chat   400 Bad Request: chat not found
//          400other  400 Bad Request: message text is empty
//          413       Request Entity Too Large
//          500       Internal Server Error (Bot API JSON)
//          redirect  302 to another path on this server (never to be followed)
//          stall     the request is read and never answered (until the server stops)
//   GET  /count                     "sendMessage=<n> sendDocument=<n> other=<n> total=<n>"
//   GET  /reset                     counts back to 0 (the mode stays)
// Every Bot API request is printed as one line on stdout:
//   POST sendMessage token=ok|bad chat=ok|bad|missing len=<chars> first="<first line of the text>" -> <answer>
//   POST sendDocument token=ok|bad chat=ok|bad|missing file=<file name> size=<bytes> caption_len=<chars> -> <answer>
// The token and the chat id are never printed (only whether they matched the expected test values); neither is the
// request path. Should a request carry the expected token (or its secret part after ':') or chat id (with or without
// its sign) elsewhere, in the first message line or the file name, it is printed as <redacted>. Test use only.

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TelegramTestServer {
    private static final int MAX_BODY = 4 << 20;
    private static final Pattern BOT_PATH = Pattern.compile("^/bot([^/]*)/(sendMessage|sendDocument)$");

    private static volatile String mode = "ok";
    private static volatile long retry = 10;
    private static final AtomicInteger messages = new AtomicInteger();
    private static final AtomicInteger documents = new AtomicInteger();
    private static final AtomicInteger others = new AtomicInteger();
    private static final AtomicInteger messageIds = new AtomicInteger(100);
    private static final CountDownLatch stopped = new CountDownLatch(1);

    public static void main(String[] args) throws Exception {
        int port = 8766;
        String token = null;
        String chat = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--token" -> token = args[++i];
                case "--chat" -> chat = args[++i];
                default -> throw new IllegalArgumentException("unknown argument " + args[i]);
            }
        }
        if (token == null || token.isEmpty() || chat == null || chat.isEmpty()) {
            throw new IllegalArgumentException("--token and --chat are required");
        }
        final String expectedToken = token;
        final String expectedChat = chat;
        final int serverPort = port;

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        // Threads of their own: a stalled request must not hold up /mode and /count.
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "telegram-test");
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/", ex -> {
            try {
                handle(ex, expectedToken, expectedChat, serverPort);
            } catch (Throwable t) {
                // Class name only: a message could carry the path, and with it the token.
                System.out.println("error " + t.getClass().getSimpleName());
                System.out.flush();
            } finally {
                ex.close();
            }
        });
        server.start();
        System.out.println("listening on 127.0.0.1:" + port + " mode=" + mode);
        System.out.flush();
    }

    private static void handle(HttpExchange ex, String expectedToken, String expectedChat, int port)
        throws IOException, InterruptedException {
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();
        byte[] body = readBody(ex.getRequestBody());
        if (method.equals("GET") && path.equals("/mode")) {
            Map<String, String> query = query(ex.getRequestURI().getRawQuery());
            String m = query.getOrDefault("m", "ok");
            if (!m.matches("ok|401|403|429|400chat|400other|413|500|redirect|stall")) {
                text(ex, 400, "unknown mode\n");
                return;
            }
            if (query.containsKey("retry")) retry = Long.parseLong(query.get("retry"));
            mode = m;
            System.out.println("mode " + m + (m.equals("429") ? " retry=" + retry : ""));
            System.out.flush();
            text(ex, 200, "mode=" + m + "\n");
            return;
        }
        if (method.equals("GET") && path.equals("/count")) {
            int total = messages.get() + documents.get() + others.get();
            text(ex, 200, "sendMessage=" + messages.get() + " sendDocument=" + documents.get() + " other="
                + others.get() + " total=" + total + "\n");
            return;
        }
        if (method.equals("GET") && path.equals("/reset")) {
            messages.set(0);
            documents.set(0);
            others.set(0);
            System.out.println("reset");
            System.out.flush();
            text(ex, 200, "reset\n");
            return;
        }
        Matcher bot = BOT_PATH.matcher(path);
        if (!method.equals("POST") || !bot.matches()) {
            others.incrementAndGet();
            System.out.println(method + " other -> 404");
            System.out.flush();
            json(ex, 404, "{\"ok\":false,\"error_code\":404,\"description\":\"Not Found\"}");
            return;
        }
        String tokenOk = bot.group(1).equals(expectedToken) ? "ok" : "bad";
        String kind = bot.group(2);
        String line;
        if (kind.equals("sendMessage")) {
            messages.incrementAndGet();
            String json = new String(body, StandardCharsets.UTF_8);
            String chat = jsonValue(json, "chat_id");
            String text = jsonValue(json, "text");
            String first = text == null ? "" : text.split("\n", 2)[0];
            line = "POST sendMessage token=" + tokenOk + " chat=" + matched(chat, expectedChat) + " len="
                + (text == null ? -1 : text.length()) + " first=\"" + first.replace("\"", "'") + "\"";
        } else {
            documents.incrementAndGet();
            Multipart parts = Multipart.parse(ex.getRequestHeaders().getFirst("Content-Type"), body);
            String chat = parts.fields.get("chat_id");
            String caption = parts.fields.get("caption");
            line = "POST sendDocument token=" + tokenOk + " chat=" + matched(chat, expectedChat) + " file="
                + (parts.fileName == null ? "-" : parts.fileName) + " size=" + parts.fileSize + " caption_len="
                + (caption == null ? -1 : caption.length());
        }
        String m = mode;
        System.out.println(redact(line, expectedToken, expectedChat) + " -> " + m);
        System.out.flush();
        answer(ex, m, port);
    }

    /** [line] with every occurrence of the expected credentials (and their parts) replaced; longest first. */
    static String redact(String line, String token, String chat) {
        String secret = token.contains(":") ? token.substring(token.indexOf(':') + 1) : token;
        String digits = chat.startsWith("-") ? chat.substring(1) : chat;
        String out = line;
        for (String value : new String[] {token, secret, chat, digits}) {
            if (!value.isEmpty()) out = out.replace(value, "<redacted>");
        }
        return out;
    }

    private static String matched(String value, String expected) {
        if (value == null) return "missing";
        return value.equals(expected) ? "ok" : "bad";
    }

    private static void answer(HttpExchange ex, String m, int port) throws IOException, InterruptedException {
        switch (m) {
            case "ok" -> json(ex, 200, "{\"ok\":true,\"result\":{\"message_id\":" + messageIds.incrementAndGet()
                + ",\"date\":" + (System.currentTimeMillis() / 1000) + ",\"chat\":{\"id\":1,\"type\":\"private\"}}}");
            case "401" -> json(ex, 401, "{\"ok\":false,\"error_code\":401,\"description\":\"Unauthorized\"}");
            case "403" -> json(ex, 403,
                "{\"ok\":false,\"error_code\":403,\"description\":\"Forbidden: bot was blocked by the user\"}");
            case "429" -> {
                ex.getResponseHeaders().set("Retry-After", Long.toString(retry));
                json(ex, 429, "{\"ok\":false,\"error_code\":429,\"description\":\"Too Many Requests: retry after "
                    + retry + "\",\"parameters\":{\"retry_after\":" + retry + "}}");
            }
            case "400chat" -> json(ex, 400,
                "{\"ok\":false,\"error_code\":400,\"description\":\"Bad Request: chat not found\"}");
            case "400other" -> json(ex, 400,
                "{\"ok\":false,\"error_code\":400,\"description\":\"Bad Request: message text is empty\"}");
            case "413" -> json(ex, 413,
                "{\"ok\":false,\"error_code\":413,\"description\":\"Request Entity Too Large\"}");
            case "500" -> json(ex, 500,
                "{\"ok\":false,\"error_code\":500,\"description\":\"Internal Server Error\"}");
            case "redirect" -> {
                ex.getResponseHeaders().set("Location", "http://127.0.0.1:" + port + "/redirected");
                ex.sendResponseHeaders(302, -1);
            }
            // Read, never answered: the connection stays open until the server stops.
            case "stall" -> stopped.await();
            default -> json(ex, 500, "{\"ok\":false,\"error_code\":500,\"description\":\"unknown mode\"}");
        }
    }

    private static byte[] readBody(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) > 0) {
            if (out.size() + n > MAX_BODY) throw new IOException("body too large");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> result = new HashMap<>();
        if (raw == null) return result;
        for (String part : raw.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0) result.put(part.substring(0, eq), part.substring(eq + 1));
        }
        return result;
    }

    /**
     * The value of a top-level key of a flat JSON object as text: a string (unescaped) or a bare number; null if
     * missing. Enough for the app's sendMessage body; not a general JSON parser.
     */
    static String jsonValue(String json, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*").matcher(json);
        if (!m.find()) return null;
        int i = m.end();
        if (i >= json.length()) return null;
        if (json.charAt(i) != '"') {
            int end = i;
            while (end < json.length() && "-0123456789".indexOf(json.charAt(end)) >= 0) end++;
            return end > i ? json.substring(i, end) : null;
        }
        StringBuilder out = new StringBuilder();
        for (i = i + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') return out.toString();
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (++i >= json.length()) return null;
            char e = json.charAt(i);
            switch (e) {
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'u' -> {
                    if (i + 4 >= json.length()) return null;
                    out.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                    i += 4;
                }
                default -> out.append(e);
            }
        }
        return null;
    }

    private static void json(HttpExchange ex, int status, String body) throws IOException {
        send(ex, status, body.getBytes(StandardCharsets.UTF_8), "application/json");
    }

    private static void text(HttpExchange ex, int status, String body) throws IOException {
        send(ex, status, body.getBytes(StandardCharsets.UTF_8), "text/plain; charset=utf-8");
    }

    private static void send(HttpExchange ex, int status, byte[] body, String type) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        }
    }

    /** The text fields and the one file of a multipart/form-data body. */
    static final class Multipart {
        final Map<String, String> fields = new HashMap<>();
        String fileName;
        int fileSize = -1;

        static Multipart parse(String contentType, byte[] body) {
            Multipart result = new Multipart();
            if (contentType == null) return result;
            Matcher b = Pattern.compile("boundary=\"?([^\";]+)\"?").matcher(contentType);
            if (!b.find()) return result;
            byte[] delimiter = ("--" + b.group(1)).getBytes(StandardCharsets.ISO_8859_1);
            int pos = indexOf(body, delimiter, 0);
            while (pos >= 0) {
                int start = pos + delimiter.length;
                if (start + 1 < body.length && body[start] == '-' && body[start + 1] == '-') break;
                start += 2; // CRLF after the delimiter
                int next = indexOf(body, delimiter, start);
                if (next < 0) break;
                int headerEnd = indexOf(body, "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1), start);
                if (headerEnd < 0 || headerEnd > next) break;
                String headers = new String(body, start, headerEnd - start, StandardCharsets.UTF_8);
                int contentStart = headerEnd + 4;
                int contentEnd = next - 2; // CRLF before the next delimiter
                Matcher name = Pattern.compile("name=\"([^\"]*)\"").matcher(headers);
                Matcher file = Pattern.compile("filename=\"([^\"]*)\"").matcher(headers);
                if (file.find()) {
                    result.fileName = file.group(1);
                    result.fileSize = Math.max(0, contentEnd - contentStart);
                } else if (name.find()) {
                    result.fields.put(name.group(1),
                        new String(body, contentStart, Math.max(0, contentEnd - contentStart), StandardCharsets.UTF_8));
                }
                pos = next;
            }
            return result;
        }

        private static int indexOf(byte[] haystack, byte[] needle, int from) {
            outer:
            for (int i = Math.max(0, from); i <= haystack.length - needle.length; i++) {
                for (int j = 0; j < needle.length; j++) {
                    if (haystack[i + j] != needle[j]) continue outer;
                }
                return i;
            }
            return -1;
        }
    }
}
