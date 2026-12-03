package com.reallin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Официальная цепочка входа: Microsoft identity platform (OAuth 2.0 Device Code) -> Xbox Live -> XSTS ->
 * Minecraft Services. Пароль клиент не видит: пользователь вводит его на сайте Microsoft.
 * Все методы БЛОКИРУЮЩИЕ - вызывать только из фонового потока (см. AltManager).
 *
 * ВАЖНО: нужен Azure Client ID приложения, у которого включён "public client flow" и которое одобрено
 * Mojang для Minecraft API (https://aka.ms/AppRegistration). Чужой Client ID в клиент не вшит.
 */
final class MicrosoftAuth {
    private MicrosoftAuth() {}

    // не final - тесты подменяют адреса на локальный сервер
    static String DEVICE_URL = "https://login.microsoftonline.com/consumers/oauth2/v2.0/devicecode";
    static String TOKEN_URL = "https://login.microsoftonline.com/consumers/oauth2/v2.0/token";
    static String XBL_URL = "https://user.auth.xboxlive.com/user/authenticate";
    static String XSTS_URL = "https://xsts.auth.xboxlive.com/xsts/authorize";
    static String MC_LOGIN_URL = "https://api.minecraftservices.com/authentication/login_with_xbox";
    static String MC_PROFILE_URL = "https://api.minecraftservices.com/minecraft/profile";
    static final String SCOPE = "XboxLive.signin offline_access";
    private static final int TIMEOUT_MS = 15000;

    static final class AuthException extends Exception {
        /** true - сохранённый вход больше недействителен, нужно авторизоваться заново. */
        final boolean relogin;
        AuthException(String m, boolean relogin) { super(m); this.relogin = relogin; }
        AuthException(String m) { this(m, false); }
    }

    record DeviceCode(String deviceCode, String userCode, String verificationUri, int expiresIn, int interval) {}

    record Result(String name, UUID uuid, String mcToken, long mcExpiryMs, String refreshToken) {}

    private record Resp(int code, String body) {}

    // ---------------------------------------------------------------- HTTP

    private static Resp http(String method, String url, String contentType, String body, String bearer) throws AuthException {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) URI.create(url).toURL().openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "ReallinClient/0.1");
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", contentType);
                try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            return new Resp(code, in == null ? "" : readAll(in));
        } catch (IOException | RuntimeException e) {
            throw new AuthException("Нет соединения с серверами Microsoft/Mojang: " + e.getClass().getSimpleName());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        try (in; ByteArrayOutputStream bo = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 1_000_000) throw new IOException("response too large");
                bo.write(buf, 0, n);
            }
            return bo.toString(StandardCharsets.UTF_8);
        }
    }

    private static String form(Map<String, String> p) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : p.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)).append('=')
              .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private static Resp postForm(String url, Map<String, String> p) throws AuthException {
        return http("POST", url, "application/x-www-form-urlencoded", form(p), null);
    }

    private static Resp postJson(String url, Object body) throws AuthException {
        return http("POST", url, "application/json", Json.write(body, false), null);
    }

    private static Map<String, Object> json(Resp r) throws AuthException {
        try {
            Map<String, Object> m = Json.obj(Json.parse(r.body()));
            if (m != null) return m;
        } catch (Json.JsonException ignored) {}
        throw new AuthException("Неожиданный ответ сервера (HTTP " + r.code() + ")");
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    // ---------------------------------------------------------------- шаг 1: код устройства

    static DeviceCode requestDeviceCode(String clientId) throws AuthException {
        if (clientId == null || clientId.isBlank()) throw new AuthException("Не указан Client ID");
        Resp r = postForm(DEVICE_URL, map2("client_id", clientId.trim(), "scope", SCOPE));
        Map<String, Object> m = json(r);
        if (r.code() != 200 || Json.str(m, "device_code") == null) throw new AuthException(describeOAuthError(m, r.code()));
        String uri = Json.str(m, "verification_uri");
        if (uri == null) uri = "https://www.microsoft.com/link";
        return new DeviceCode(Json.str(m, "device_code"), Json.str(m, "user_code"), uri,
                (int) Json.num(m, "expires_in", 900), (int) Math.max(1, Json.num(m, "interval", 5)));
    }

    private static Map<String, String> map2(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    // ---------------------------------------------------------------- шаг 2: ожидание входа пользователем

    /** Опрашивает Microsoft, пока пользователь не подтвердит вход, затем проходит всю цепочку до профиля. */
    static Result awaitLogin(String clientId, DeviceCode dc, BooleanSupplier cancelled) throws AuthException, InterruptedException {
        long deadline = System.currentTimeMillis() + dc.expiresIn() * 1000L;
        long intervalMs = dc.interval() * 1000L;
        while (true) {
            for (long waited = 0; waited < intervalMs; waited += 100) {
                if (cancelled.getAsBoolean()) throw new AuthException("Вход отменён");
                Thread.sleep(100);
            }
            if (cancelled.getAsBoolean()) throw new AuthException("Вход отменён");
            if (System.currentTimeMillis() > deadline) throw new AuthException("Время ввода кода истекло. Начните заново");
            Resp r = postForm(TOKEN_URL, map2("grant_type", "urn:ietf:params:oauth:grant-type:device_code",
                    "client_id", clientId.trim(), "device_code", dc.deviceCode()));
            Map<String, Object> m = json(r);
            if (r.code() == 200 && Json.str(m, "access_token") != null) {
                return finish(Json.str(m, "access_token"), Json.str(m, "refresh_token"));
            }
            String err = Json.str(m, "error");
            if ("authorization_pending".equals(err)) continue;
            if ("slow_down".equals(err)) { intervalMs += 5000; continue; }
            throw new AuthException(describeOAuthError(m, r.code()));
        }
    }

    // ---------------------------------------------------------------- обновление по refresh-токену

    static Result refresh(String clientId, String refreshToken) throws AuthException {
        if (clientId == null || clientId.isBlank()) throw new AuthException("Не указан Client ID");
        if (refreshToken == null || refreshToken.isBlank()) throw new AuthException("Нет сохранённого входа - войдите заново", true);
        Resp r = postForm(TOKEN_URL, map2("grant_type", "refresh_token", "client_id", clientId.trim(),
                "refresh_token", refreshToken, "scope", SCOPE));
        Map<String, Object> m = json(r);
        if (r.code() == 200 && Json.str(m, "access_token") != null) {
            String newRefresh = Json.str(m, "refresh_token");
            return finish(Json.str(m, "access_token"), newRefresh != null ? newRefresh : refreshToken);
        }
        boolean relogin = "invalid_grant".equals(Json.str(m, "error")) || "interaction_required".equals(Json.str(m, "error"));
        throw new AuthException(relogin ? "Сохранённый вход устарел - войдите заново" : describeOAuthError(m, r.code()), relogin);
    }

    // ---------------------------------------------------------------- Xbox -> XSTS -> Minecraft

    private static Result finish(String msToken, String refreshToken) throws AuthException {
        // Xbox Live
        Resp r = postJson(XBL_URL, map("Properties", map("AuthMethod", "RPS", "SiteName", "user.auth.xboxlive.com",
                "RpsTicket", "d=" + msToken), "RelyingParty", "http://auth.xboxlive.com", "TokenType", "JWT"));
        Map<String, Object> xbl = json(r);
        if (r.code() != 200 || Json.str(xbl, "Token") == null) throw new AuthException("Xbox Live отклонил вход (HTTP " + r.code() + ")");
        String xblToken = Json.str(xbl, "Token");

        // XSTS
        r = postJson(XSTS_URL, map("Properties", map("SandboxId", "RETAIL", "UserTokens", java.util.List.of(xblToken)),
                "RelyingParty", "rp://api.minecraftservices.com/", "TokenType", "JWT"));
        Map<String, Object> xsts = json(r);
        if (r.code() != 200 || Json.str(xsts, "Token") == null) throw new AuthException(describeXsts(xsts, r.code()));
        String uhs = userHash(xsts);
        if (uhs == null) throw new AuthException("Xbox не вернул идентификатор пользователя");

        // Minecraft Services
        r = postJson(MC_LOGIN_URL, map("identityToken", "XBL3.0 x=" + uhs + ";" + Json.str(xsts, "Token")));
        Map<String, Object> mc = json(r);
        String mcToken = Json.str(mc, "access_token");
        if (r.code() != 200 || mcToken == null) {
            if (r.code() == 403) throw new AuthException("Minecraft API отклонил приложение (403). Client ID должен быть одобрен Mojang: aka.ms/AppRegistration");
            throw new AuthException("Minecraft Services отклонил вход (HTTP " + r.code() + ")");
        }
        long expiry = System.currentTimeMillis() + Json.num(mc, "expires_in", 86400) * 1000L;

        // Профиль (заодно проверка, что игра куплена)
        r = http("GET", MC_PROFILE_URL, null, null, mcToken);
        if (r.code() == 404) throw new AuthException("На этом аккаунте нет лицензии Minecraft Java Edition");
        Map<String, Object> prof = json(r);
        String id = Json.str(prof, "id"), name = Json.str(prof, "name");
        if (r.code() != 200 || id == null || name == null) throw new AuthException("Не удалось получить профиль Minecraft (HTTP " + r.code() + ")");
        return new Result(name, parseUuid(id), mcToken, expiry, refreshToken);
    }

    private static String userHash(Map<String, Object> xsts) {
        Map<String, Object> dc = Json.obj(xsts.get("DisplayClaims"));
        java.util.List<Object> xui = dc == null ? null : Json.arr(dc.get("xui"));
        if (xui == null || xui.isEmpty()) return null;
        return Json.str(Json.obj(xui.get(0)), "uhs");
    }

    static UUID parseUuid(String s) throws AuthException {
        try {
            if (s.indexOf('-') >= 0) return UUID.fromString(s);
            if (s.length() != 32) throw new IllegalArgumentException();
            return UUID.fromString(s.substring(0, 8) + "-" + s.substring(8, 12) + "-" + s.substring(12, 16) + "-"
                    + s.substring(16, 20) + "-" + s.substring(20));
        } catch (IllegalArgumentException e) {
            throw new AuthException("Некорректный UUID профиля");
        }
    }

    // ---------------------------------------------------------------- тексты ошибок

    private static String describeXsts(Map<String, Object> m, int http) {
        long x = Json.num(m, "XErr", 0);
        if (x == 2148916233L) return "У этой учётной записи Microsoft нет профиля Xbox. Создайте его на xbox.com";
        if (x == 2148916235L) return "Xbox Live недоступен в стране этой учётной записи";
        if (x == 2148916236L || x == 2148916237L) return "Для аккаунта требуется подтверждение возраста (Xbox)";
        if (x == 2148916238L) return "Детский аккаунт: добавьте его в семейную группу Microsoft";
        return "Xbox (XSTS) отклонил вход (HTTP " + http + (x != 0 ? ", XErr " + x : "") + ")";
    }

    private static String describeOAuthError(Map<String, Object> m, int http) {
        String err = Json.str(m, "error");
        String desc = Json.str(m, "error_description");
        if (err == null) return "Ошибка Microsoft (HTTP " + http + ")";
        return switch (err) {
            case "authorization_declined" -> "Вход отклонён пользователем";
            case "expired_token", "code_expired" -> "Время ввода кода истекло. Начните заново";
            case "invalid_client", "unauthorized_client", "invalid_request" ->
                    "Client ID не подходит (проверьте, что в Azure включён public client flow)" + (desc != null && desc.startsWith("AADSTS") ? ": " + desc.substring(0, Math.min(desc.length(), 12)) : "");
            default -> "Ошибка Microsoft: " + err;
        };
    }
}
