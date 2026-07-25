package app.pforge.app.codex.security;

import android.content.Context;

public final class ApiModelFetcher {
    private ApiModelFetcher() {
    }

    public static String fetch(
        Context context,
        String remoteBaseUrl,
        boolean allowInsecureRemote,
        int authMode,
        String credentialHeader,
        String enteredCredential
    ) throws Exception {
        String credential = enteredCredential == null ? "" : enteredCredential.trim();
        if (authMode != ApiCredentialProxy.AUTH_NONE && credential.isEmpty()) {
            credential = ApiKeyStore.loadOrThrow(context);
        }
        if (authMode == ApiCredentialProxy.AUTH_NONE && !credential.isEmpty()) {
            authMode = ApiCredentialProxy.AUTH_BEARER;
        }
        ApiCredentialProxy proxy = ApiCredentialProxy.start(
            remoteBaseUrl,
            allowInsecureRemote,
            authMode,
            credentialHeader,
            credential);
        try {
            return proxy.fetchModelList();
        } finally {
            proxy.close();
        }
    }
}
