package com.couchbase.intellij.database;

import com.couchbase.client.core.env.CertificateAuthenticator;
import com.couchbase.client.core.env.PasswordAuthenticator;
import com.couchbase.client.core.env.SecurityConfig;
import com.couchbase.client.core.util.ConnectionString;
import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.ClusterOptions;
import com.couchbase.intellij.persistence.SavedCluster;

import javax.net.ssl.*;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.ScheduledExecutorService;

/** One authentication configuration for both the SDK and the explorer's REST requests. */
public final class ConnectionAuthentication {
    public static final int REST_CONNECT_TIMEOUT_MS = 10_000;
    /** Same budget as the SDK's default management, query and search timeouts, so a slow call still completes. */
    public static final int REST_READ_TIMEOUT_MS = 75_000;

    private final SavedCluster settings;
    private final String secret;
    private final KeyManagerFactory keyManagers;
    private final SSLSocketFactory sslSocketFactory;
    private final JwtCredentials jwt;

    private ConnectionAuthentication(SavedCluster settings, String secret, KeyManagerFactory keys,
                                     SSLSocketFactory sockets, JwtCredentials jwt) {
        this.settings = settings;
        this.secret = secret;
        this.keyManagers = keys;
        this.sslSocketFactory = sockets;
        this.jwt = jwt;
    }

    public static ConnectionAuthentication load(SavedCluster settings, String secret) {
        if (settings.usesJwtAuthentication()) {
            validateJwtTls(settings);
            SSLSocketFactory sockets;
            try {
                sockets = secureSockets(settings, null);
            } catch (Exception ex) {
                throw new IllegalArgumentException("Could not load the server CA certificate.", ex);
            }
            return new ConnectionAuthentication(settings, null, null, sockets, JwtCredentials.load(settings, secret));
        }
        if (!settings.usesCertificateAuthentication()) {
            return new ConnectionAuthentication(settings, secret, null, null, null);
        }
        if (!settings.isSslEnable() || settings.getUrl() == null || !settings.getUrl().startsWith("couchbases://")) {
            throw new IllegalArgumentException("Client certificate authentication requires a secure couchbases:// connection.");
        }
        try {
            char[] password = secret == null ? new char[0] : secret.toCharArray();
            KeyStore store;
            try {
                store = KeyStore.getInstance(Path.of(settings.getClientKeyStorePath()).toFile(), password);
                int keys = 0;
                for (String alias : Collections.list(store.aliases())) {
                    if (store.isKeyEntry(alias)) {
                        keys++;
                        if (!(store.getKey(alias, password) instanceof java.security.PrivateKey)) {
                            throw new IllegalArgumentException("The keystore must contain a client certificate and its private key.");
                        }
                        var chain = store.getCertificateChain(alias);
                        if (chain == null || chain.length == 0) {
                            throw new IllegalArgumentException("The keystore has no client certificate chain.");
                        }
                        for (var certificate : chain) ((X509Certificate) certificate).checkValidity();
                    }
                }
                if (keys != 1) {
                    throw new IllegalArgumentException("Choose a keystore containing exactly one client private key and its certificate chain.");
                }
                KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                kmf.init(store, password);
                return new ConnectionAuthentication(settings, null, kmf, secureSockets(settings, kmf), null);
            } finally {
                Arrays.fill(password, '\0');
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Could not open the client keystore or server CA. Check the files, keystore password, and certificate validity.", e);
        }
    }

    private static void validateJwtTls(SavedCluster settings) {
        if (!settings.isSslEnable() || settings.getUrl() == null || !settings.getUrl().startsWith("couchbases://")) {
            throw new IllegalArgumentException("JWT authentication requires a secure couchbases:// connection.");
        }
        var params = ConnectionString.create(settings.getUrl() + Objects.toString(settings.getQueryParams(), "")).params();
        for (String setting : List.of("enableTls", "enableHostnameVerification", "enableCertificateVerification")) {
            String name = "security." + setting;
            if (!"true".equalsIgnoreCase(params.getOrDefault(name, "true"))
                    || !"true".equalsIgnoreCase(System.getProperty("com.couchbase.env." + name, "true"))) {
                throw new IllegalArgumentException("JWT authentication requires TLS with certificate and hostname verification.");
            }
        }
        if (!"peer".equals(params.getOrDefault("tls_verify", "peer"))) {
            throw new IllegalArgumentException("JWT authentication requires server certificate verification.");
        }
    }

    private static SSLSocketFactory secureSockets(SavedCluster settings, KeyManagerFactory keys) throws Exception {
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        int index = 0;
        if (settings.getServerCaCertificatePath() == null || settings.getServerCaCertificatePath().isBlank()) {
            // Match the SDK's default trust, including its bundled Capella CA.
            for (X509Certificate certificate : SecurityConfig.defaultCaCertificates()) {
                trust.setCertificateEntry("default-" + index++, certificate);
            }
        } else {
            try (InputStream in = Files.newInputStream(Path.of(settings.getServerCaCertificatePath()))) {
                var certificates = CertificateFactory.getInstance("X.509").generateCertificates(in);
                if (certificates.isEmpty()) throw new IllegalArgumentException("The server CA file contains no certificates.");
                for (var certificate : certificates) trust.setCertificateEntry("ca-" + index++, certificate);
            }
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trust);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys == null ? null : keys.getKeyManagers(), tmf.getTrustManagers(), null);
        return context.getSocketFactory();
    }

    public ClusterOptions clusterOptions() {
        if (jwt != null) {
            return configureTls(ClusterOptions.clusterOptions(jwt.authenticator()));
        }
        if (keyManagers != null) {
            return configureTls(ClusterOptions.clusterOptions(CertificateAuthenticator.fromKeyManagerFactory(() -> keyManagers)));
        }
        return settings.getLDAP()
                ? ClusterOptions.clusterOptions(PasswordAuthenticator.ldapCompatible(settings.getUsername(), secret))
                : ClusterOptions.clusterOptions(settings.getUsername(), secret);
    }

    private ClusterOptions configureTls(ClusterOptions options) {
        return options.environment(env -> env.securityConfig(security -> {
            security.enableTls(true);
            if (settings.getServerCaCertificatePath() != null && !settings.getServerCaCertificatePath().isBlank()) {
                security.trustCertificate(Path.of(settings.getServerCaCertificatePath()));
            }
        }));
    }

    void startRefresh(Cluster cluster, ScheduledExecutorService scheduler) {
        if (jwt != null) jwt.startRefresh(scheduler, cluster::authenticator);
    }

    void stopRefresh() {
        if (jwt != null) jwt.stopRefresh();
    }

    public String clusterUrl() {
        return settings.getUrl();
    }

    public boolean tlsEnabled() {
        return settings.isSslEnable();
    }

    public boolean hasTlsConfiguration() {
        return sslSocketFactory != null;
    }

    public void configureRestConnection(HttpURLConnection connection) {
        if (sslSocketFactory != null) {
            if (!(connection instanceof HttpsURLConnection secure)) {
                throw new IllegalArgumentException("This authentication method requires HTTPS.");
            }
            secure.setSSLSocketFactory(sslSocketFactory);
            if (jwt != null) {
                secure.setInstanceFollowRedirects(false);
                secure.setRequestProperty("Authorization", jwt.authenticator().getAuthHeaderValue());
            }
        } else {
            String credentials = settings.getUsername() + ":" + secret;
            connection.setRequestProperty("Authorization", "Basic " + Base64.getEncoder()
                    .encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        }
        connection.setConnectTimeout(REST_CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(REST_READ_TIMEOUT_MS);
    }
}
