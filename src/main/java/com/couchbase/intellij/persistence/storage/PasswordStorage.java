package com.couchbase.intellij.persistence.storage;

import com.couchbase.intellij.persistence.SavedCluster;
import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.CredentialAttributesKt;
import com.intellij.credentialStore.Credentials;
import com.intellij.ide.passwordSafe.PasswordSafe;

public class PasswordStorage {

    public static void savePassword(SavedCluster sc, String password) {
        String key = credentialKey(sc);
        PasswordSafe.getInstance().set(createCredentialAttributes(key),
                password == null ? null : new Credentials(key, password));
    }

    public static String getPassword(SavedCluster sc) {
        Credentials credentials = PasswordSafe.getInstance().get(createCredentialAttributes(credentialKey(sc)));
        return credentials == null ? null : credentials.getPasswordAsString();
    }

    private static String credentialKey(SavedCluster sc) {
        if (sc.usesJwtAuthentication()) return sc.getId();
        return (sc.usesCertificateAuthentication() ? "certificate" : sc.getUsername()) + ":" + sc.getName();
    }

    private static CredentialAttributes createCredentialAttributes(String key) {
        return new CredentialAttributes(
                CredentialAttributesKt.generateServiceName("cbplugin", key)
        );
    }
}
