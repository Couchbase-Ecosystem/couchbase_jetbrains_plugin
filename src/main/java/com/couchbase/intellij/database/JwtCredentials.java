package com.couchbase.intellij.database;

import com.couchbase.client.core.env.JwtAuthenticator;
import com.couchbase.intellij.persistence.SavedCluster;
import com.couchbase.intellij.workbench.Log;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.StringJoiner;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Keeps the SDK and the REST client on the same access token. */
final class JwtCredentials {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER).build();

    private final Supplier<Token> tokenSource;
    private volatile Token token;
    private ScheduledFuture<?> refreshTask;
    private boolean refreshFailed;

    JwtCredentials(Supplier<Token> tokenSource, Token token) {
        this.tokenSource = tokenSource;
        this.token = token;
    }

    static JwtCredentials load(SavedCluster settings, String secret) {
        HttpRequest request = tokenRequest(settings, secret);
        Supplier<Token> source = () -> requestToken(CLIENT, request);
        return new JwtCredentials(source, source.get());
    }

    static HttpRequest tokenRequest(SavedCluster settings, String secret) {
        URI endpoint = tokenEndpoint(settings.getOauthTokenEndpoint());
        String clientId = settings.getOauthClientId();
        if (clientId == null || clientId.isBlank() || secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("Enter the OAuth client ID and client secret.");
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint)
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json");
        StringJoiner body = new StringJoiner("&");
        body.add("grant_type=client_credentials");
        if (settings.isOauthSecretInBody()) {
            body.add("client_id=" + formEncode(clientId));
            body.add("client_secret=" + formEncode(secret));
        } else {
            String credentials = formEncode(clientId) + ":" + formEncode(secret);
            request.header("Authorization", "Basic " + Base64.getEncoder()
                    .encodeToString(credentials.getBytes(StandardCharsets.US_ASCII)));
        }
        String scope = settings.getOauthScope();
        if (scope != null && !scope.isBlank()) body.add("scope=" + formEncode(scope));
        String target = settings.getOauthTargetParameter();
        if (target != null && !target.isBlank()) {
            if (!"audience".equals(target) && !"resource".equals(target)) {
                throw new IllegalArgumentException("Select audience or resource as the OAuth target parameter.");
            }
            String value = settings.getOauthTargetValue();
            if (value == null || value.isBlank()) throw new IllegalArgumentException("Enter the OAuth target value.");
            if ("resource".equals(target)) {
                try {
                    URI resource = URI.create(value);
                    if (!resource.isAbsolute() || resource.getRawFragment() != null) throw new IllegalArgumentException();
                } catch (IllegalArgumentException ex) {
                    throw new IllegalArgumentException("Enter an absolute resource URI without a fragment.");
                }
            }
            body.add(target + "=" + formEncode(value));
        }
        return request.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
    }

    private static String formEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static URI tokenEndpoint(String value) {
        URI endpoint;
        try {
            endpoint = URI.create(value == null ? "" : value);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Enter a valid HTTPS OAuth token endpoint.");
        }
        if (!"https".equalsIgnoreCase(endpoint.getScheme()) || endpoint.getHost() == null
                || endpoint.getRawUserInfo() != null || endpoint.getRawFragment() != null) {
            throw new IllegalArgumentException("Enter a valid HTTPS OAuth token endpoint without embedded credentials or a fragment.");
        }
        return endpoint;
    }

    static Token requestToken(HttpClient client, HttpRequest request) {
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("The OAuth token request was interrupted.");
        } catch (IOException ex) {
            throw new IllegalArgumentException("Could not reach the OAuth token endpoint over HTTPS. Check the URL and certificate.");
        }
        if (response.statusCode() != 200) {
            throw new IllegalArgumentException("The OAuth token endpoint returned HTTP " + response.statusCode()
                    + ". Check the client credentials, audience, and application grant.");
        }
        String accessToken;
        try {
            accessToken = JsonParser.parseString(response.body()).getAsJsonObject().get("access_token").getAsString();
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("The OAuth token response did not contain an access token.");
        }
        return Token.parse(accessToken);
    }

    JwtAuthenticator authenticator() {
        Token current = token;
        if (!current.expiresAt.isAfter(Instant.now())) {
            throw new IllegalArgumentException("The OAuth access token has expired. Check the token endpoint and client credentials.");
        }
        return current.authenticator;
    }

    synchronized void startRefresh(ScheduledExecutorService scheduler, Consumer<JwtAuthenticator> update) {
        if (refreshTask == null) schedule(scheduler, update, refreshDelay());
    }

    private long refreshDelay() {
        Duration remaining = Duration.between(Instant.now(), token.expiresAt);
        if (remaining.isNegative()) return 0;
        Duration lead = remaining.dividedBy(5);
        return TimeUnit.SECONDS.toMillis(remaining.minus(lead).toSeconds());
    }

    private void schedule(ScheduledExecutorService scheduler, Consumer<JwtAuthenticator> update, long delay) {
        refreshTask = scheduler.schedule(() -> refresh(scheduler, update), delay, TimeUnit.MILLISECONDS);
    }

    private void refresh(ScheduledExecutorService scheduler, Consumer<JwtAuthenticator> update) {
        try {
            Token next = tokenSource.get();
            synchronized (this) {
                if (refreshTask == null) return;
                update.accept(next.authenticator);
                token = next;
                refreshFailed = false;
                schedule(scheduler, update, Math.max(1000, refreshDelay()));
            }
        } catch (RuntimeException ex) {
            synchronized (this) {
                if (refreshTask == null) return;
                if (!refreshFailed) Log.warning("Could not refresh the Couchbase OAuth token. Check the token endpoint and client credentials.");
                refreshFailed = true;
                // Retry sooner while a short-lived access token can still be replaced before expiry.
                long delay = refreshDelay();
                schedule(scheduler, update, delay == 0 ? 1000 : Math.min(delay, 15000));
            }
        }
    }

    synchronized void stopRefresh() {
        if (refreshTask != null) {
            refreshTask.cancel(true);
            refreshTask = null;
        }
    }

    static final class Token {
        private final JwtAuthenticator authenticator;
        private final Instant expiresAt;

        private Token(JwtAuthenticator authenticator, Instant expiresAt) {
            this.authenticator = authenticator;
            this.expiresAt = expiresAt;
        }

        static Token parse(String value) {
            String token = value.trim();
            Instant expiry;
            JwtAuthenticator authenticator;
            try {
                String[] parts = token.split("\\.", -1);
                if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
                    throw new IllegalArgumentException();
                }
                byte[] claims = Base64.getUrlDecoder().decode(parts[1]);
                long seconds = JsonParser.parseString(new String(claims, StandardCharsets.UTF_8))
                        .getAsJsonObject().get("exp").getAsBigDecimal().longValueExact();
                expiry = Instant.ofEpochSecond(seconds);
                authenticator = JwtAuthenticator.create(token);
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("Expected a signed JWT access token with an expiration (exp) claim.");
            }
            if (!expiry.isAfter(Instant.now())) {
                throw new IllegalArgumentException("The JWT access token has expired. Obtain a new token.");
            }
            return new Token(authenticator, expiry);
        }
    }
}
