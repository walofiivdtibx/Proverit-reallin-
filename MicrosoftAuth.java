package com.reallin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Официальная цепочка входа Microsoft -> Xbox Live -> XSTS -> Minecraft Services:
 *  1. OAuth 2.0 Device Code Flow (login.microsoftonline.com/consumers) - пароль вводится ТОЛЬКО на сайте Microsoft;
 *  2. user.auth.xboxlive.com/user/authenticate;
 *  3. xsts.auth.xboxlive.com/xsts/authorize (rp://api.minecraftservices.com/);
 *  4. api.minecraftservices.com/authentication/login_with_xbox;
 *  5. api.minecraftservices.com/minecraft/profile (проверка, что игра куплена).
 * Все методы блокирующие - вызывать только из фонового потока. От Minecraft не зависит.
 *
 * Нужен Client ID приложения Azure (public client, "Personal Microsoft accounts"). Подробности - в README.
 */
final class MicrosoftAuth {
    static final String SCOPE = "XboxLive.signin offline_access";
    private static final String BASE = "https://login.microsoftonline.com/consumers/oauth2/v2.0/";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    static final class AuthException extends Exception {
        /** true - повторять бессмысленно (токен отозван, аккаунт без игры и т.п.). */
        final boolean permanent;
        AuthException(String msg, boolean permanent) { super(msg); this.permanent = permanent; }
    }

    record DeviceCode(String deviceCode, String userCode, String verificationUri, int interval, int expiresIn) {}
    record Result(String name, UUID uuid, String mcToken, String refreshToken) {}

    private MicrosoftAuth() {}

    // ---------------------------------------------------------------- шаг 1: device code

    static DeviceCode requestDeviceCode(String clientId) throws AuthException {
        JsonObject o = postForm(BASE + "devicecode", "client_id=" + enc(clientId) + "&scope=" + enc(SCOPE));
        if (o.has("error")) throw oauthError(o);
        try {
            return new DeviceCode(o.get("device_code").getAsString(), o.get("user_code").getAsString(),
                    o.get("verification_uri").getAsString(),
                    Math.max(2, o.has("interval") ? o.get("interval").getAsInt() : 5),
                    o.has("expires_in") ? o.get("expires_in").getAsInt() : 900);
        } catch (RuntimeException e) {
            throw new AuthException("Некорректный ответ Microsoft (devicecode)", true);
        }
    }

    /** Ждёт, пока пользователь подтвердит вход на сайте, затем проходит всю цепочку. */
    static Result awaitLogin(String clientId, DeviceCode dc, BooleanSupplier cancelled) throws AuthException {
        long deadline = System.currentTimeMillis() + dc.expiresIn() * 1000L;
        int interval = dc.interval();
        while (System.currentTimeMillis() < deadline) {
            sleep(interval * 1000L, cancelled);
            if (cancelled.getAsBoolean()) throw new AuthException("Отменено", true);
            JsonObject o = postForm(BASE + "token", "grant_type=" + enc("urn:ietf:params:oauth:grant-type:device_code")
                    + "&client_id=" + enc(clientId) + "&device_code=" + enc(dc.deviceCode()));
            if (!o.has("error")) return chain(str(o, "access_token"), str(o, "refresh_token"));
            String err = str(o, "error");
            if (err.equals("authorization_pending")) continue;
            if (err.equals("slow_down")) { interval += 5; continue; }
            throw oauthError(o);
        }
        throw new AuthException("Время ожидания истекло - начните заново", true);
    }

    static Result refresh(String clientId, String refreshToken) throws AuthException {
        JsonObject o = postForm(BASE + "token", "grant_type=refresh_token&client_id=" + enc(clientId)
                + "&refresh_token=" + enc(refreshToken) + "&scope=" + enc(SCOPE));
        if (o.has("error")) throw oauthError(o);
        String newRefresh = str(o, "refresh_token");
        return chain(str(o, "access_token"), newRefresh.isEmpty() ? refreshToken : newRefresh);
    }

    // ---------------------------------------------------------------- шаги 2-5

    private static Result chain(String msAccess, String refresh) throws AuthException {
        if (msAccess.isEmpty()) throw new AuthException("Microsoft не вернул access token", true);

        JsonObject xbl = postJson("https://user.auth.xboxlive.com/user/authenticate", "{\"Properties\":{\"AuthMethod\":\"RPS\","
                + "\"SiteName\":\"user.auth.xboxlive.com\",\"RpsTicket\":" + q("d=" + msAccess) + "},"
                + "\"RelyingParty\":\"http://auth.xboxlive.com\",\"TokenType\":\"JWT\"}", null);
        String xblToken = str(xbl, "Token");
        if (xblToken.isEmpty()) throw new AuthException("Xbox Live не вернул токен", true);

        JsonObject xsts = postJson("https://xsts.auth.xboxlive.com/xsts/authorize", "{\"Properties\":{\"SandboxId\":\"RETAIL\","
                + "\"UserTokens\":[" + q(xblToken) + "]},\"RelyingParty\":\"rp://api.minecraftservices.com/\",\"TokenType\":\"JWT\"}", null);
        if (xsts.has("XErr")) throw new AuthException(xstsMessage(xsts.get("XErr").getAsLong()), true);
        String xstsToken = str(xsts, "Token");
        String uhs;
        try { uhs = xsts.getAsJsonObject("DisplayClaims").getAsJsonArray("xui").get(0).getAsJsonObject().get("uhs").getAsString(); }
        catch (RuntimeException e) { throw new AuthException("XSTS не вернул userhash", true); }
        if (xstsToken.isEmpty()) throw new AuthException("XSTS не вернул токен", true);

        JsonObject mc = postJson("https://api.minecraftservices.com/authentication/login_with_xbox",
                "{\"identityToken\":" + q("XBL3.0 x=" + uhs + ";" + xstsToken) + "}", null);
        String mcToken = str(mc, "access_token");
        if (mcToken.isEmpty()) {
            String m = str(mc, "errorMessage");
            if (m.contains("Invalid app registration"))
                throw new AuthException("Mojang отклонил приложение (Invalid app registration): Client ID нужно одобрить, см. aka.ms/AppRegInfo", true);
            throw new AuthException("Minecraft Services отказал во входе" + (m.isEmpty() ? "" : ": " + m), true);
        }

        JsonObject prof = get("https://api.minecraftservices.com/minecraft/profile", mcToken);
        if (!prof.has("id") || !prof.has("name"))
            throw new AuthException("На этом Microsoft-аккаунте нет Minecraft Java Edition", true);
        UUID uuid = parseUuid(str(prof, "id"));
        if (uuid == null) throw new AuthException("Некорректный UUID профиля", true);
        return new Result(str(prof, "name"), uuid, mcToken, refresh);
    }

    static String xstsMessage(long xerr) {
        if (xerr == 2148916233L) return "У этого Microsoft-аккаунта нет профиля Xbox - создайте его на xbox.com";
        if (xerr == 2148916235L) return "Xbox Live недоступен в вашей стране";
        if (xerr == 2148916236L || xerr == 2148916237L) return "Для аккаунта нужна проверка возраста (xbox.com)";
        if (xerr == 2148916238L) return "Детский аккаунт: добавьте его в семью Microsoft и разрешите мультиплеер";
        return "Ошибка Xbox Live (XErr " + xerr + ")";
    }

    static UUID parseUuid(String s) {
        try {
            if (s.length() == 32)
                s = s.substring(0, 8) + "-" + s.substring(8, 12) + "-" + s.substring(12, 16) + "-" + s.substring(16, 20) + "-" + s.substring(20);
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) { return null; }
    }

    // ---------------------------------------------------------------- HTTP

    private static AuthException oauthError(JsonObject o) {
        String err = str(o, "error");
        String desc = str(o, "error_description");
        int nl = desc.indexOf('\n');
        if (nl > 0) desc = desc.substring(0, nl);
        return switch (err) {
            case "authorization_declined" -> new AuthException("Вход отклонён пользователем", true);
            case "expired_token", "code_expired" -> new AuthException("Код истёк - начните заново", true);
            case "invalid_grant" -> new AuthException("Сессия истекла или отозвана - войдите в аккаунт заново", true);
            case "invalid_client", "unauthorized_client" -> new AuthException("Неверный Client ID или приложение не настроено как public client (" + desc + ")", true);
            default -> new AuthException("Ошибка Microsoft: " + err + (desc.isEmpty() ? "" : " - " + desc), false);
        };
    }

    private static JsonObject postForm(String url, String body) throws AuthException {
        return send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build());
    }

    private static JsonObject postJson(String url, String body, String bearer) throws AuthException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json").header("Accept", "application/json");
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        return send(b.POST(HttpRequest.BodyPublishers.ofString(body)).build());
    }

    private static JsonObject get(String url, String bearer) throws AuthException {
        return send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + bearer).header("Accept", "application/json").GET().build());
    }

    /** Возвращает JSON тела даже при HTTP 4xx (в нём описание ошибки); сетевые сбои - AuthException (не permanent). */
    private static JsonObject send(HttpRequest req) throws AuthException {
        try {
            HttpResponse<String> r = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String body = r.body() == null ? "" : r.body().trim();
            if (body.isEmpty()) {
                if (r.statusCode() / 100 == 2) return new JsonObject();
                throw new AuthException("HTTP " + r.statusCode() + " от " + req.uri().getHost(), false);
            }
            JsonElement el = JsonParser.parseString(body);
            if (!el.isJsonObject()) throw new AuthException("Неожиданный ответ от " + req.uri().getHost(), false);
            return el.getAsJsonObject();
        } catch (AuthException e) {
            throw e;
        } catch (IOException e) {
            throw new AuthException("Нет связи с " + req.uri().getHost() + ": " + e.getMessage(), false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AuthException("Прервано", true);
        } catch (RuntimeException e) {
            throw new AuthException("Некорректный ответ от " + req.uri().getHost(), false);
        }
    }

    private static void sleep(long ms, BooleanSupplier cancelled) throws AuthException {
        long end = System.currentTimeMillis() + ms;
        try {
            while (System.currentTimeMillis() < end && !cancelled.getAsBoolean()) Thread.sleep(200);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AuthException("Прервано", true);
        }
    }

    private static String str(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e == null || e.isJsonNull() || !e.isJsonPrimitive() ? "" : e.getAsString();
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }

    private static String q(String s) { return new com.google.gson.JsonPrimitive(s).toString(); }
}
