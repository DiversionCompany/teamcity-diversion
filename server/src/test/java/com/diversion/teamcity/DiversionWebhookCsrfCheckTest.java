package com.diversion.teamcity;

import org.junit.Test;

import javax.servlet.http.HttpServletRequest;
import java.lang.reflect.Proxy;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DiversionWebhookCsrfCheckTest {

    @Test
    public void onlyAPostToTheWebhookPathIsLetThrough() {
        DiversionWebhookCsrfCheck check = new DiversionWebhookCsrfCheck();
        assertTrue(check.isSafe(request("POST", "", "/app/diversion/webhook")).isSafe());
        assertTrue(check.isSafe(request("POST", "/tc", "/tc/app/diversion/webhook/")).isSafe());
        assertFalse(check.isSafe(request("GET", "", "/app/diversion/webhook")).isSafe());
        assertFalse(check.isSafe(request("POST", "", "/app/diversion/webhook/../admin")).isSafe());
        assertFalse(check.isSafe(request("POST", "", "/admin/action.html")).isSafe());
        // Other requests are left to TeamCity's own checks, not marked unsafe.
        assertFalse(check.isSafe(request("POST", "", "/admin/action.html")).isUnsafe());
    }

    private static HttpServletRequest request(String method, String contextPath, String uri) {
        return (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (self, m, args) -> {
                    switch (m.getName()) {
                        case "getMethod":
                            return method;
                        case "getContextPath":
                            return contextPath;
                        case "getRequestURI":
                            return uri;
                        default:
                            throw new UnsupportedOperationException(m.getName());
                    }
                });
    }
}
