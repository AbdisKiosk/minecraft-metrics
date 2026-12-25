package dev.minecraftmetrics;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.GZIPOutputStream;

/** Sends JSON to one url, with the login from the config. */
final class HttpPush {

    /** The backend received the data but refuses it, so sending it again is pointless. */
    static final class RejectedException extends IOException {
        RejectedException(String message) {
            super(message);
        }
    }

    private final URL url;
    private final String authorization;
    private final String tenant;

    HttpPush(Config config) throws IOException {
        this.url = new URL(config.getString("url", ""));
        if (!url.getProtocol().equals("http") && !url.getProtocol().equals("https")) {
            throw new IOException("url must start with http:// or https://");
        }
        String username = config.getString("username", "");
        this.authorization = username.isEmpty() ? null : "Basic " + Base64.getEncoder().encodeToString(
                (username + ':' + config.getString("password", "")).getBytes(StandardCharsets.UTF_8));
        this.tenant = config.getString("tenant-id", "");
    }

    String host() {
        return url.getHost();
    }

    void send(String json) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try (OutputStream gzip = new GZIPOutputStream(body)) {
            gzip.write(json.getBytes(StandardCharsets.UTF_8));
        }
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(10000);
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(body.size());
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("Content-Encoding", "gzip");
        if (authorization != null) {
            connection.setRequestProperty("Authorization", authorization);
        }
        if (!tenant.isEmpty()) {
            connection.setRequestProperty("X-Scope-OrgID", tenant);
        }
        try (OutputStream out = connection.getOutputStream()) {
            body.writeTo(out);
        }
        int status = connection.getResponseCode();
        boolean ok = status >= 200 && status < 300;
        String response = drain(ok ? connection.getInputStream() : connection.getErrorStream());
        if (!ok) {
            String error = "HTTP " + status + " " + response;
            // 401 and 403 are for the user to fix, 408 and 429 pass by themselves.
            boolean rejected = status == 400 || status == 413 || status == 422;
            throw rejected ? new RejectedException(error) : new IOException(error);
        }
    }

    /** Reads the whole response so the connection can be reused, and returns its start. */
    private static String drain(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream stream = in) {
            ByteArrayOutputStream start = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            for (int n; (n = stream.read(buffer)) != -1; ) {
                if (start.size() < 500) {
                    start.write(buffer, 0, Math.min(n, 500 - start.size()));
                }
            }
            return new String(start.toByteArray(), StandardCharsets.UTF_8).trim();
        }
    }
}
