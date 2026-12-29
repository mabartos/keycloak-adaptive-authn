package io.github.mabartos.engine.core;

import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.Configurable;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.impl.client.CloseableHttpClient;
import org.keycloak.models.KeycloakSession;

import static io.github.mabartos.engine.core.BackgroundRiskEvaluation.START_NANOS;
import static io.github.mabartos.engine.core.BackgroundRiskEvaluation.remainingMillis;

public final class BackgroundHttpTimeout {
    private BackgroundHttpTimeout() {
    }

    /** Keep stricter client settings and skip requests after the worker deadline. */
    public static boolean apply(KeycloakSession session, CloseableHttpClient client, HttpRequestBase request) {
        var start = session.getAttribute(START_NANOS, Long.class);
        if (start == null) {
            return true;
        }
        int millis = remainingMillis(start, System.nanoTime());
        if (millis == 0) {
            return false;
        }
        var defaults = client instanceof Configurable configurable ? configurable.getConfig() : RequestConfig.DEFAULT;
        request.setConfig(limit(defaults, millis));
        return true;
    }

    static RequestConfig limit(RequestConfig defaults, int millis) {
        return RequestConfig.copy(defaults)
                .setConnectionRequestTimeout(cap(defaults.getConnectionRequestTimeout(), millis))
                .setConnectTimeout(cap(defaults.getConnectTimeout(), millis))
                .setSocketTimeout(cap(defaults.getSocketTimeout(), millis))
                .build();
    }

    private static int cap(int configured, int remaining) {
        return configured > 0 ? Math.min(configured, remaining) : remaining;
    }
}
