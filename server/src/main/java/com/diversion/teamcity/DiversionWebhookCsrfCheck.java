package com.diversion.teamcity;

import jetbrains.buildServer.web.CsrfCheck;
import org.jetbrains.annotations.NotNull;

import javax.servlet.http.HttpServletRequest;

/**
 * Lets the webhook POST through without a TeamCity CSRF token. Diversion cannot send one, and the
 * request needs no session: the webhook signature authenticates it.
 */
final class DiversionWebhookCsrfCheck implements CsrfCheck {

    @NotNull
    @Override
    public CheckResult isSafe(@NotNull HttpServletRequest request) {
        return isWebhookPost(request) ? CheckResult.safe() : UNKNOWN;
    }

    static boolean isWebhookPost(@NotNull HttpServletRequest request) {
        if (!"POST".equals(request.getMethod())) {
            return false;
        }
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (uri == null) {
            return false;
        }
        String path = contextPath != null && uri.startsWith(contextPath) ? uri.substring(contextPath.length()) : uri;
        return path.equals(DiversionWebhookController.PATH) || path.equals(DiversionWebhookController.PATH + "/");
    }

    @NotNull
    @Override
    public String describe(boolean verbose) {
        return "Diversion webhook";
    }
}
