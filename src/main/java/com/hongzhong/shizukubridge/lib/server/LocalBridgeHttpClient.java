package com.hongzhong.shizukubridge.lib.server;

import com.hongzhong.shizukubridge.lib.ShizukuBridgeLib;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Locale;

/**
 * 供游戏内测试指令使用的本地 HTTPS 客户端。
 *
 * <p>使用随库打包的自签名证书校验本机服务端证书，并复用当前配置中的 Token。</p>
 */
public final class LocalBridgeHttpClient {
    private static final String CERT_RESOURCE = "/shizukubridge-lib/localhost.cer";
    private static final int TIMEOUT_MILLIS = 3000;
    private static final String HEADER_TOKEN = "X-Bridge-Token";

    private static volatile SSLContext sslContext;

    private LocalBridgeHttpClient() {
        throw new AssertionError("No instances");
    }

    public record Response(int status, String body) {
    }

    public static Response post(String path, String body) throws IOException {
        return request("POST", path, body, true, null);
    }

    /**
     * 向本地 HTTPS 服务发送请求。
     *
     * @param method        HTTP 方法，例如 POST / GET
     * @param path          以 / 开头的路径；未以 / 开头时自动补全
     * @param body          请求体，可为 null
     * @param includeToken  是否携带 X-Bridge-Token 请求头
     * @param tokenOverride 非 null 时覆盖配置中的 Token（用于错误 Token 测试）
     */
    public static Response request(
            String method,
            String path,
            String body,
            boolean includeToken,
            String tokenOverride
    ) throws IOException {
        LocalHttpsBridgeServer server = ShizukuBridgeLib.getHttpsServer();
        if (server == null || !server.isRunning()) {
            throw new IOException("HTTPS bridge server is not running");
        }
        String normalizedMethod = method == null || method.isBlank()
                ? "POST"
                : method.trim().toUpperCase(Locale.ROOT);
        String normalizedPath = path == null || path.isBlank() ? "/api/hello" : path.trim();
        if (!normalizedPath.startsWith("/")) {
            normalizedPath = "/" + normalizedPath;
        }

        URL url = URI.create("https://" + LocalHttpsBridgeServer.HOST + ":" + server.getPort() + normalizedPath)
                .toURL();
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        try {
            connection.setSSLSocketFactory(getSslContext().getSocketFactory());
            connection.setRequestMethod(normalizedMethod);
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            if (includeToken) {
                String token;
                if (tokenOverride != null) {
                    token = tokenOverride;
                } else {
                    BridgeServerConfig config = BridgeServerConfig.load();
                    token = config.getToken();
                    if (token == null || token.isBlank()) {
                        throw new IOException(
                                "No runtime token available (only salted hash is stored). "
                                        + "Use /shizukubridge token set <token> first."
                        );
                    }
                }
                connection.setRequestProperty(HEADER_TOKEN, token == null ? "" : token);
            }

            if (body != null && !"GET".equals(normalizedMethod)) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(bytes);
                }
            }

            int status = connection.getResponseCode();
            InputStream responseStream = status >= 400
                    ? connection.getErrorStream()
                    : connection.getInputStream();
            String responseBody = "";
            if (responseStream != null) {
                try (InputStream in = responseStream) {
                    responseBody = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
            return new Response(status, responseBody);
        } finally {
            connection.disconnect();
        }
    }

    private static SSLContext getSslContext() throws IOException {
        SSLContext current = sslContext;
        if (current != null) {
            return current;
        }
        synchronized (LocalBridgeHttpClient.class) {
            current = sslContext;
            if (current != null) {
                return current;
            }
            try {
                CertificateFactory certificateFactory = CertificateFactory.getInstance("X.509");
                X509Certificate certificate;
                try (InputStream in = LocalBridgeHttpClient.class.getResourceAsStream(CERT_RESOURCE)) {
                    if (in == null) {
                        throw new IOException("Missing bundled certificate: " + CERT_RESOURCE);
                    }
                    certificate = (X509Certificate) certificateFactory.generateCertificate(in);
                }

                KeyStore trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
                trustStore.load(null, null);
                trustStore.setCertificateEntry("shizukubridge", certificate);

                TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(
                        TrustManagerFactory.getDefaultAlgorithm()
                );
                trustManagerFactory.init(trustStore);

                SSLContext created = SSLContext.getInstance("TLS");
                created.init(null, trustManagerFactory.getTrustManagers(), null);
                sslContext = created;
                return created;
            } catch (Exception e) {
                throw new IOException("Failed to initialize local HTTPS trust store", e);
            }
        }
    }
}
