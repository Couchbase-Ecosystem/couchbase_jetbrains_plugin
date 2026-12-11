package com.couchbase.intellij.database;

import com.couchbase.client.core.env.JwtAuthenticator;
import com.couchbase.intellij.persistence.SavedCluster;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class JwtCredentialsTest {
    private static SavedCluster settings() {
        SavedCluster settings = new SavedCluster();
        settings.setAuthenticationType("oauth");
        settings.setOauthTokenEndpoint("https://idp.example/token");
        settings.setOauthClientId("client:id");
        return settings;
    }

    @Test
    public void basicClientAuthenticationFormEncodesCredentialsAndCanOmitTarget() throws Exception {
        SavedCluster settings = settings();
        settings.setOauthScope("read:docs write:docs");
        HttpRequest request = JwtCredentials.tokenRequest(settings, "s&cr+et");
        assertEquals("POST", request.method());
        assertEquals("application/x-www-form-urlencoded", request.headers().firstValue("Content-Type").orElseThrow());
        String auth = request.headers().firstValue("Authorization").orElseThrow();
        assertTrue(auth.startsWith("Basic "));
        assertEquals("client%3Aid:s%26cr%2Bet", new String(Base64.getDecoder().decode(auth.substring(6)), StandardCharsets.UTF_8));
        assertEquals("grant_type=client_credentials&scope=read%3Adocs+write%3Adocs", body(request));
    }

    @Test
    public void postClientAuthenticationSendsAudienceOrResourceAsConfigured() throws Exception {
        SavedCluster settings = settings();
        settings.setOauthSecretInBody(true);
        settings.setOauthTargetParameter("audience");
        settings.setOauthTargetValue("https://api.example/couchbase");
        HttpRequest request = JwtCredentials.tokenRequest(settings, "s&cr+et");
        assertTrue(request.headers().firstValue("Authorization").isEmpty());
        String grant = "grant_type=client_credentials&client_id=client%3Aid&client_secret=s%26cr%2Bet&";
        assertEquals(grant + "audience=https%3A%2F%2Fapi.example%2Fcouchbase", body(request));

        settings.setOauthTargetParameter("resource");
        assertEquals(grant + "resource=https%3A%2F%2Fapi.example%2Fcouchbase",
                body(JwtCredentials.tokenRequest(settings, "s&cr+et")));
        settings.setOauthTargetValue("/couchbase");
        assertThrows(IllegalArgumentException.class, () -> JwtCredentials.tokenRequest(settings, "s&cr+et"));
    }

    @Test
    public void rejectsInsecureEndpointsAndExpiredOrOpaqueAccessTokens() {
        SavedCluster settings = settings();
        settings.setOauthTokenEndpoint("http://idp.example/token");
        assertThrows(IllegalArgumentException.class, () -> JwtCredentials.tokenRequest(settings, "secret"));
        assertThrows(IllegalArgumentException.class, () -> JwtCredentials.Token.parse("opaque-token"));
        assertThrows(IllegalArgumentException.class, () -> JwtCredentials.Token.parse(token("expired", -60)));
        settings.setUrl("couchbase://db.example");
        assertThrows(IllegalArgumentException.class, () -> ConnectionAuthentication.load(settings, "secret"));
        settings.setUrl("couchbases://db.example");
        settings.setSslEnable(true);
        settings.setQueryParams("?tls_verify=none");
        assertThrows(IllegalArgumentException.class, () -> ConnectionAuthentication.load(settings, "secret"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void acceptsTheAccessTokenWithoutIncludingSensitiveProviderErrors() throws Exception {
        HttpClient client = mock(HttpClient.class);
        HttpResponse<String> response = mock(HttpResponse.class);
        HttpRequest request = JwtCredentials.tokenRequest(settings(), "secret");
        when(client.send(eq(request), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        when(response.statusCode()).thenReturn(200);
        String accessToken = token("first", 120);
        when(response.body()).thenReturn("{\"access_token\":\"" + accessToken + "\",\"token_type\":\"Bearer\"}");
        var credentials = new JwtCredentials(() -> JwtCredentials.requestToken(client, request),
                JwtCredentials.requestToken(client, request));
        assertEquals("Bearer " + accessToken, credentials.authenticator().getAuthHeaderValue());

        when(response.statusCode()).thenReturn(401);
        when(response.body()).thenReturn("echoed-sensitive-data");
        var error = assertThrows(IllegalArgumentException.class, () -> JwtCredentials.requestToken(client, request));
        assertTrue(error.getMessage().contains("HTTP 401"));
        assertFalse(error.getMessage().contains("echoed-sensitive-data"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void rotatesTheLiveAuthenticatorAndCancelsScheduledWorkOnDisconnect() {
        String replacement = token("replacement", 120);
        JwtCredentials credentials = new JwtCredentials(() -> JwtCredentials.Token.parse(replacement),
                JwtCredentials.Token.parse(token("original", 120)));
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        ScheduledFuture<?> initialRun = mock(ScheduledFuture.class);
        ScheduledFuture<?> nextRun = mock(ScheduledFuture.class);
        doReturn(initialRun, nextRun).when(scheduler).schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS));
        Consumer<JwtAuthenticator> update = mock(Consumer.class);

        credentials.startRefresh(scheduler, update);
        var task = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(task.capture(), longThat(delay -> delay > 0 && delay < 120000), eq(TimeUnit.MILLISECONDS));
        task.getValue().run();
        verify(update).accept(credentials.authenticator());
        assertEquals("Bearer " + replacement, credentials.authenticator().getAuthHeaderValue());
        credentials.stopRefresh();
        verify(nextRun).cancel(true);
    }

    private static String body(HttpRequest request) throws Exception {
        var result = new CompletableFuture<String>();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            private final StringBuilder content = new StringBuilder();

            @Override
            public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }

            @Override
            public void onNext(ByteBuffer data) { content.append(StandardCharsets.UTF_8.decode(data)); }

            @Override
            public void onError(Throwable error) { result.completeExceptionally(error); }

            @Override
            public void onComplete() { result.complete(content.toString()); }
        });
        return result.get(3, TimeUnit.SECONDS);
    }

    private static String token(String subject, long seconds) {
        long expiry = Instant.now().getEpochSecond() + seconds;
        return encode("{\"alg\":\"RS256\"}") + "." + encode("{\"sub\":\"" + subject + "\",\"exp\":" + expiry + "}") + ".AQ";
    }

    private static String encode(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
}
