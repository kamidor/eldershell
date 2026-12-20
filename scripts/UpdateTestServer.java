// Local stand-in for the GitHub Releases API, for the self-update check of scripts/acceptance.sh. Run with the JDK of
// the Nix shell (single-file source launch, no build):
//
//   java scripts/UpdateTestServer.java --port 8765 --apk <file> --code <versionCode> [--tag <tag>] [--prerelease]
//       [--published-days-ago <n>] [--checksum] [--bad-checksum]
//
// Serves, on 127.0.0.1 only (the emulator reaches it through `adb reverse tcp:<port> tcp:<port>`):
//   GET /repos/<owner>/<repo>/releases           one release with the asset eldershell-<code>.apk (ETag, 304)
//   GET /repos/<owner>/<repo>/releases/assets/1  302 to /cdn/eldershell-<code>.apk (the APK)
//   GET /repos/<owner>/<repo>/releases/assets/2  302 to /cdn/eldershell-<code>.apk.sha256 (with --checksum)
// Every request is printed as one line "<method> <path> ua=<User-Agent>" on stdout. Test use only.

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;

public class UpdateTestServer {
    public static void main(String[] args) throws Exception {
        int port = 8765;
        Path apk = null;
        long code = -1;
        String tag = null;
        boolean prerelease = false;
        long publishedDaysAgo = 30;
        boolean checksum = false;
        boolean badChecksum = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--apk" -> apk = Path.of(args[++i]);
                case "--code" -> code = Long.parseLong(args[++i]);
                case "--tag" -> tag = args[++i];
                case "--prerelease" -> prerelease = true;
                case "--published-days-ago" -> publishedDaysAgo = Long.parseLong(args[++i]);
                case "--checksum" -> checksum = true;
                case "--bad-checksum" -> badChecksum = true;
                default -> throw new IllegalArgumentException("unknown argument " + args[i]);
            }
        }
        if (apk == null || code <= 0) throw new IllegalArgumentException("--apk and --code are required");
        byte[] bytes = Files.readAllBytes(apk);
        String name = "eldershell-" + code + ".apk";
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        String sums = (badChecksum ? "0".repeat(64) : sha) + "  " + name + "\n";
        String published = Instant.now().minus(publishedDaysAgo, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString();
        String assets = "{\"id\":1,\"name\":\"" + name + "\",\"size\":" + bytes.length + ",\"state\":\"uploaded\"}";
        if (checksum || badChecksum) {
            assets += ",{\"id\":2,\"name\":\"" + name + ".sha256\",\"size\":" + sums.length() + ",\"state\":\"uploaded\"}";
        }
        String list = "[{\"tag_name\":\"" + (tag == null ? "v" + code : tag) + "\",\"draft\":false,\"prerelease\":"
            + prerelease + ",\"published_at\":\"" + published + "\",\"assets\":[" + assets + "]}]";
        String etag = "\"test-" + code + "-" + sha.substring(0, 12) + "\"";
        final int serverPort = port;

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        server.createContext("/", ex -> {
            try {
                String path = ex.getRequestURI().getPath();
                System.out.println(ex.getRequestMethod() + " " + path + " ua=" + ex.getRequestHeaders().getFirst("User-Agent"));
                System.out.flush();
                if (path.matches("/repos/[^/]+/[^/]+/releases")) {
                    if (etag.equals(ex.getRequestHeaders().getFirst("If-None-Match"))) {
                        ex.sendResponseHeaders(304, -1);
                    } else {
                        ex.getResponseHeaders().set("ETag", etag);
                        send(ex, 200, list.getBytes(StandardCharsets.UTF_8), "application/json");
                    }
                } else if (path.matches("/repos/[^/]+/[^/]+/releases/assets/1")) {
                    redirect(ex, "http://127.0.0.1:" + serverPort + "/cdn/" + name);
                } else if (path.matches("/repos/[^/]+/[^/]+/releases/assets/2")) {
                    redirect(ex, "http://127.0.0.1:" + serverPort + "/cdn/" + name + ".sha256");
                } else if (path.equals("/cdn/" + name)) {
                    send(ex, 200, bytes, "application/octet-stream");
                } else if (path.equals("/cdn/" + name + ".sha256")) {
                    send(ex, 200, sums.getBytes(StandardCharsets.US_ASCII), "text/plain");
                } else {
                    send(ex, 404, new byte[0], "text/plain");
                }
            } finally {
                ex.close();
            }
        });
        server.start();
        System.out.println("listening on 127.0.0.1:" + port + " serving " + name + " (" + bytes.length + " bytes)");
        System.out.flush();
    }

    private static void redirect(HttpExchange ex, String location) throws IOException {
        ex.getResponseHeaders().set("Location", location);
        ex.sendResponseHeaders(302, -1);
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
}
