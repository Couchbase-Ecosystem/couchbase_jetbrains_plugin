package com.couchbase.intellij.database;

import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.json.JsonObject;
import com.couchbase.intellij.persistence.SavedCluster;
import com.couchbase.intellij.tree.DialogUiTestCase;
import com.couchbase.intellij.tree.NewConnectionDialog;
import com.couchbase.intellij.tree.TreeExpandListener;
import com.couchbase.intellij.tree.overview.apis.CouchbaseRestAPI;
import com.intellij.ui.treeStructure.Tree;
import org.assertj.swing.core.matcher.JButtonMatcher;
import org.assertj.swing.core.matcher.JLabelMatcher;
import org.assertj.swing.edt.GuiActionRunner;
import org.junit.Assume;
import org.junit.Test;

import javax.swing.text.JTextComponent;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Opt-in test against a real OAuth provider and an isolated JWT-enabled Couchbase cluster. */
public class JwtCouchbaseUiTest extends DialogUiTestCase {
    @Override
    protected void setUp() throws Exception {
        Assume.assumeTrue("Set CB_JWT_SECRET_FILE to run live JWT tests", System.getenv("CB_JWT_SECRET_FILE") != null);
        super.setUp();
    }

    @Test
    public void savesConnectsAndRefreshesTheLiveCluster() throws Exception {
        String clientId = required("CB_JWT_CLIENT_ID");
        String secret = Files.readString(Path.of(required("CB_JWT_SECRET_FILE"))).strip();
        String bucketName = required("CB_JWT_BUCKET");
        String connectionName = "JWT integration " + UUID.randomUUID();
        ActiveCluster previous = ActiveCluster.getInstance();
        ActiveCluster active = new ActiveCluster();
        ActiveCluster.setInstance(active);

        // Start the first refresh early so Auth0's normal token lifetime can stay configured.
        var scheduler = new ScheduledThreadPoolExecutor(1) {
            private final AtomicBoolean first = new AtomicBoolean(true);

            @Override
            public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
                if (first.getAndSet(false)) return super.schedule(command, 2, TimeUnit.SECONDS);
                return super.schedule(command, delay, unit);
            }
        };
        try {
            Tree tree = GuiActionRunner.execute(() -> {
                var explorer = new Tree(new DefaultTreeModel(new DefaultMutableTreeNode("Couchbase")));
                explorer.addTreeExpansionListener(new TreeExpandListener(explorer));
                return explorer;
            });
            var dialog = showDialog(() -> new NewConnectionDialog(getProject(), tree, null, null));
            dialog.comboBox("connectionAuthentication").selectItem("OAuth 2.0 (JWT)");
            dialog.textBox("connectionName").enterText(connectionName);
            dialog.textBox("connectionHost").enterText(required("CB_JWT_HOST"));
            dialog.textBox("connectionOauthEndpoint").enterText(required("CB_JWT_TOKEN_ENDPOINT"));
            dialog.textBox("connectionOauthClientId").enterText(clientId);
            dialog.textBox("connectionOauthCa").enterText(required("CB_JWT_SERVER_CA"));
            JTextComponent secretField = dialog.textBox("connectionOauthClientSecret").target();
            GuiActionRunner.execute(() -> { secretField.setText("invalid-test-credential"); });
            dialog.label(JLabelMatcher.withText("OAuth request options")).click();
            dialog.comboBox("connectionOauthClientAuthentication").selectItem("Request body (client_secret_post)");
            dialog.comboBox("connectionOauthTargetParameter").selectItem("audience");
            dialog.textBox("connectionOauthTargetValue").enterText(required("CB_JWT_AUDIENCE"));
            var connectionTest = dialog.button(JButtonMatcher.withText("Test Connection"));

            connectionTest.click();
            await("OAuth refusal is shown", () -> dialog.label("connectionError").text().contains("OAuth token endpoint returned HTTP"));
            GuiActionRunner.execute(() -> { secretField.setText(secret); });
            connectionTest.click();
            await("The connection dialog authenticates on the live cluster", () ->
                    "Connection was successful.".equals(dialog.label("connectionStatus").text())
                            || !dialog.label("connectionError").text().isEmpty());
            assertEquals(dialog.label("connectionError").text(), "Connection was successful.", dialog.label("connectionStatus").text());

            dialog.button(JButtonMatcher.withText("Save")).click();
            await("The saved profile finishes explorer setup", () -> active.get() != null
                    && active.getVersion() != null && GuiActionRunner.execute(() -> {
                var root = (DefaultMutableTreeNode) tree.getModel().getRoot();
                return root.getChildCount() == 1 && root.getFirstChild().getChildCount() > 0;
            }));
            assertTrue(active.usesJwtAuthentication());
            SavedCluster saved = active.getSavedCluster();
            assertEquals(clientId, saved.getOauthClientId());
            assertEquals("audience", saved.getOauthTargetParameter());
            assertEquals(required("CB_JWT_AUDIENCE"), saved.getOauthTargetValue());
            assertTrue(saved.isOauthSecretInBody());
            assertTrue("The connection reads its client secret from Password Safe",
                    secret.equals(DataLoader.getClusterPassword(saved)));

            Cluster sdk = active.get();
            verifyIdentityAndSql(clientId, sdk);
            var bucket = sdk.bucket(bucketName);
            bucket.waitUntilReady(Duration.ofSeconds(15));
            var collection = bucket.defaultCollection();
            String key = "jwt-ui-" + UUID.randomUUID();
            collection.upsert(key, JsonObject.create().put("source", "jwt-ui"));
            try {
                assertEquals("jwt-ui", collection.get(key).contentAsObject().getString("source"));

                var auth = active.getAuthentication();
                String initial = sdk.core().authenticator().getAuthHeaderValue();
                auth.stopRefresh();
                auth.startRefresh(sdk, scheduler);
                await("The scheduler applies a fresh Auth0 JWT to the same SDK cluster", () ->
                        !initial.equals(sdk.core().authenticator().getAuthHeaderValue()));
                verifyIdentityAndSql(clientId, sdk);
                assertEquals("jwt-ui", collection.get(key).contentAsObject().getString("source"));
            } finally {
                collection.remove(key);
            }
        } finally {
            active.disconnect();
            scheduler.shutdownNow();
            ActiveCluster.setInstance(previous);
            DataLoader.getSavedClusters().values().stream()
                    .filter(cluster -> connectionName.equals(cluster.getName())).findFirst()
                    .ifPresent(DataLoader::deleteSavedCluster);
        }
    }

    private static void verifyIdentityAndSql(String clientId, Cluster sdk) throws Exception {
        var identity = CouchbaseRestAPI.callWhoAmIEndpoint();
        assertEquals(clientId + "@clients", identity.getId());
        assertEquals("external", identity.getDomain());
        assertFalse(CouchbaseRestAPI.getOverview().getNodes().isEmpty());
        assertEquals(1, sdk.query("SELECT 1 AS result").rowsAsObject().getFirst().getInt("result").intValue());
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing integration test setting " + key);
        return value;
    }
}
