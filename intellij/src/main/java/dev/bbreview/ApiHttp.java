package dev.bbreview;

import com.google.gson.JsonObject;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.ApplicationInfo;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.util.net.ssl.CertificateManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.security.GeneralSecurityException;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Flow;

import static java.nio.charset.StandardCharsets.UTF_8;

/** One connection profile, one TLS context. No ambient cookies or cross-server redirects. */
final class ApiHttp implements AutoCloseable {
    private static final int MAX_JSON = 16 * 1024 * 1024;
    // Clients are short-lived. Share a server pause across tools and the UI, never across accounts.
    private record Scope(String server, String login) {}
    private static final ConcurrentHashMap<Scope,Long> PAUSES = new ConcurrentHashMap<>();
    private final Scope scope;
    private final HttpClient client;
    private final String base;
    private final String authorization;
    private volatile String authenticatedUser = "";
    private volatile String authenticatedId = "";

    ApiHttp(Connection connection, String token) throws IOException {
        URI server;
        try {
            server = URI.create(connection.server());
        } catch (IllegalArgumentException ex) {
            throw new IOException("Некорректный адрес Bitbucket.");
        }
        if (!"https".equalsIgnoreCase(server.getScheme()) || server.getHost() == null ||
            server.getUserInfo() != null || server.getRawQuery() != null || server.getRawFragment() != null ||
            !server.normalize().equals(server) || server.getPath().contains("\\") ||
            server.getRawPath().toLowerCase(Locale.ROOT).matches(".*%(2e|2f|5c|25).*")) {
            throw new IOException("Укажите HTTPS-адрес Bitbucket без логина, пароля и параметров.");
        }
        if (connection.login().isBlank() || connection.login().contains(":") || token == null || token.isBlank()) {
            throw new IOException("Проверьте логин и укажите личный HTTP-токен Bitbucket.");
        }
        base = server.toASCIIString().replaceFirst("/+$", "");
        scope = new Scope(base,connection.login());
        authorization = "Basic " + Base64.getEncoder().encodeToString((connection.login() + ":" + token).getBytes(UTF_8));
        // The IDE supplies the default SSLContext and ProxySelector. Do not change global defaults.
        HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1);
        if (connection.insecure()) builder.sslContext(unverifiedServerContext());
        else if (legacyHeadlessTrust()) builder.sslContext(CertificateManager.getSystemSslContext());
        client = builder.build();
    }

    // Through 261 the IDE automatically accepts unknown certificates when it cannot show a dialog.
    // Only replace that headless trust manager. Desktop connections keep the IDE's certificate store.
    private static boolean legacyHeadlessTrust() {
        var app = ApplicationManager.getApplication();
        return app != null && app.isHeadlessEnvironment() && ApplicationInfo.getInstance().getBuild().getBaselineVersion() < 262;
    }

    String authenticatedUser() { return authenticatedUser; }
    String authenticatedId() { return authenticatedId; }

    JsonObject get(String path) throws IOException {
        return json("GET", path, null);
    }

    JsonObject json(String method, String path, JsonObject body) throws IOException {
        JsonElement result = response(method,path,body);
        if (!result.isJsonObject()) throw new IOException("Bitbucket вернул неожиданный формат ответа.");
        return result.getAsJsonObject();
    }

    JsonElement response(String method, String path, JsonObject body) throws IOException {
        var request = request(path, "application/json");
        if ("DELETE".equals(method)) {
            send(request.DELETE().build(),MAX_JSON);
            return JsonNull.INSTANCE;
        }
        if (body != null) {
            request.header("Content-Type", "application/json; charset=UTF-8")
                .method(method, HttpRequest.BodyPublishers.ofString(body.toString(), UTF_8));
        }
        return jsonBody(send(request.build(),MAX_JSON));
    }

    private static JsonElement jsonBody(HttpResponse<byte[]> response) throws IOException {
        String text = decode(response.body());
        try {
            JsonElement result = JsonParser.parseString(text);
            if (result.isJsonObject() && result.getAsJsonObject().has("errors"))
                throw new IOException("Bitbucket вернул ошибку вместо результата.");
            return result;
        } catch (RuntimeException ex) {
            throw new IOException("Вместо JSON получен другой ответ. Проверьте адрес сервера и вход через SSO.");
        }
    }

    String text(String path, int maxBytes) throws IOException {
        return decode(send(request(path,"*/*").build(),maxBytes).body());
    }

    String patch(String path) throws IOException {
        try {
            var response = send(request(path,"text/plain").build(),8 * 1024 * 1024);
            if (response.statusCode()!=200 || response.headers().firstValue("Content-Range").isPresent()) return "";
            return UTF_8.newDecoder().decode(ByteBuffer.wrap(response.body())).toString();
        } catch (TooLarge | CharacterCodingException unsupported) {
            return "";
        } catch (ApiStatusError ex) {
            if (List.of(404,405,406,413,415,501).contains(ex.status)) return "";
            throw ex;
        }
    }

    byte[] attachment(String path,int maxBytes) throws IOException {
        var response=send(request(path,"*/*").build(),maxBytes);
        byte[] bytes=response.body();
        if (response.statusCode()!=200 || bytes.length==0 || response.headers().firstValue("Content-Range").isPresent())
            throw new IOException("Bitbucket вернул пустое или неполное вложение.");
        // Login proxies sometimes return a 200 HTML page labelled as a binary file.
        String start=new String(bytes,0,Math.min(bytes.length,1024),UTF_8)
            .replace("\uFEFF","").stripLeading().toLowerCase(Locale.ROOT);
        if (start.startsWith("<!doctype html") || start.startsWith("<html") || start.startsWith("<head")
            || start.startsWith("<body") || start.startsWith("<form"))
            throw new IOException("Получен HTML вместо вложения. Проверьте вход через SSO.");
        return bytes;
    }

    private HttpRequest.Builder request(String path, String accept) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Запрос отменён.");
        if (!path.startsWith("/") || path.startsWith("//")) throw new IOException("Недопустимый путь Bitbucket.");
        URI uri = URI.create(base + path);
        if (!uri.equals(uri.normalize())) throw new IOException("Некорректный путь запроса.");
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
            .header("Accept", accept).header("Authorization", authorization);
    }

    private HttpResponse<byte[]> send(HttpRequest request, int limit) throws IOException {
        Long until = PAUSES.get(scope);
        if (until!=null) {
            long remaining = until - System.currentTimeMillis();
            if (remaining>0) throw new RateLimited((remaining+999)/1000);
            PAUSES.remove(scope,until);
        }
        HttpResponse<byte[]> response;
        try {
            response = client.send(request, info -> new LimitedBody(limit));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Запрос отменён.");
        } catch (SSLException ex) {
            throw tlsError(ex);
        } catch (HttpTimeoutException ex) {
            throw new IOException("Истекло время ожидания ответа Bitbucket.");
        } catch (IOException ex) {
            String message = String.valueOf(ex.getMessage()).toLowerCase(Locale.ROOT);
            if (message.contains("407")) throw statusError(407);
            if (message.contains("limit") || message.contains("exceed"))
                throw new TooLarge();
            throw new IOException("Нет соединения с Bitbucket. Проверьте адрес, сеть и прокси IDE.");
        }
        int status = response.statusCode();
        if (status==429) {
            long now = System.currentTimeMillis();
            long seconds = retrySeconds(response.headers().firstValue("Retry-After").orElse(""),now);
            long deadline = PAUSES.merge(scope,now+seconds*1000,Math::max);
            throw new RateLimited((deadline-now+999)/1000);
        }
        if (status < 200 || status >= 300) throw statusError(status);
        if ("DELETE".equals(request.method()) && status != 204) throw new IOException("Ожидался ответ HTTP 204.");
        String type = response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
        if (type.startsWith("text/html") || type.startsWith("application/xhtml")) {
            throw new IOException("Получен HTML вместо данных Bitbucket. Проверьте вход через SSO.");
        }
        String user = response.headers().firstValue("X-AUSERNAME").orElse("");
        String id = response.headers().firstValue("X-AUSERID").orElse("");
        if ("anonymous".equalsIgnoreCase(user) || "anonymous".equalsIgnoreCase(id)) throw statusError(401);
        if (!user.isBlank()) authenticatedUser = user;
        if (!id.isBlank()) authenticatedId = id;
        return response;
    }

    // Java 21 has no BodyHandlers.limiting. Count bytes before retaining each batch, even with chunked HTTP.
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> bytes = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private int remaining;

        LimitedBody(int limit) { remaining = limit; }
        @Override public CompletionStage<byte[]> getBody() { return bytes.getBody(); }
        @Override public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            bytes.onSubscribe(value);
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                if (buffer.remaining() > remaining) {
                    subscription.cancel();
                    bytes.onError(new IOException("Response size limit exceeded"));
                    return;
                }
                remaining -= buffer.remaining();
            }
            bytes.onNext(buffers);
        }
        @Override public void onError(Throwable error) { bytes.onError(error); }
        @Override public void onComplete() { bytes.onComplete(); }
    }

    private static String decode(byte[] bytes) throws IOException {
        try {
            return UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            throw new IOException("Содержимое двоичное или имеет кодировку, отличную от UTF-8.");
        }
    }

    private static IOException tlsError(SSLException ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            var reason = cause instanceof CertPathValidatorException e ? e.getReason() : null;
            if (cause instanceof CertificateExpiredException || reason == CertPathValidatorException.BasicReason.EXPIRED)
                return new IOException("Ошибка TLS. Истёк срок действия сертификата Bitbucket.");
            if (cause instanceof CertificateNotYetValidException || reason == CertPathValidatorException.BasicReason.NOT_YET_VALID)
                return new IOException("Ошибка TLS. Сертификат Bitbucket ещё не вступил в силу.");
            String message = String.valueOf(cause.getMessage()).toLowerCase(Locale.ROOT);
            if (message.contains("subject alternative") || message.contains("no name matching"))
                return new IOException("Ошибка TLS. Имя сервера не соответствует сертификату Bitbucket.");
        }
        return new IOException("Ошибка TLS. Проверьте адрес сервера и доверие к его сертификату в PyCharm.");
    }

    private static ApiStatusError statusError(int status) {
        String explanation = switch (status) {
            case 401 -> "Проверьте логин и срок действия токена.";
            case 403 -> "Недостаточно прав у аккаунта или токена.";
            case 404 -> "Ресурс не найден или недоступен. Проверьте привязку репозитория.";
            case 407 -> "Проверьте вход на прокси в настройках PyCharm.";
            case 409 -> "Данные изменились. Обновите PR и проверьте новую версию.";
            default -> status >= 300 && status < 400
                ? "Перенаправление заблокировано. Проверьте основной адрес сервера и SSO."
                : "Сервер отклонил запрос.";
        };
        return new ApiStatusError(status, "Bitbucket HTTP " + status + ". " + explanation);
    }

    static long retrySeconds(String value, long now) {
        try {
            long seconds = value.matches("[0-9]+") ? Long.parseLong(value)
                : (ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()-now+999)/1000;
            return Math.clamp(seconds,1L,86_400L);
        } catch (NumberFormatException | DateTimeParseException | ArithmeticException invalid) {
            return 30;
        }
    }

    private static final class TooLarge extends IOException {
        TooLarge() { super("Превышен размер ответа Bitbucket. Откройте файл в браузере."); }
    }

    static final class RateLimited extends ApiStatusError {
        final long seconds;
        RateLimited(long seconds) {
            super(429,"Bitbucket HTTP 429. Повторите через "+seconds+" с.");
            this.seconds=seconds;
        }
    }

    static class ApiStatusError extends IOException {
        final int status;
        ApiStatusError(int status, String message) { super(message); this.status = status; }
    }

    @Override public void close() {
        client.shutdownNow();
    }

    // Explicit, local opt-out only. This SSLContext must never be installed as a JVM-wide default.
    private static SSLContext unverifiedServerContext() throws IOException {
        X509ExtendedTrustManager manager = new X509ExtendedTrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("Client authentication not supported");
            }
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
                checkClientTrusted(chain, authType);
            }
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
                checkClientTrusted(chain, authType);
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {}
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {}
        };
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[]{manager}, null);
            return context;
        } catch (GeneralSecurityException ex) {
            throw new IOException("Не удалось создать защищённое соединение с сервером.");
        }
    }
}
