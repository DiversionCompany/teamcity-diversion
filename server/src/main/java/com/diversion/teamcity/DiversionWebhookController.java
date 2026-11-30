package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import jetbrains.buildServer.controllers.AuthorizationInterceptor;
import jetbrains.buildServer.controllers.BaseController;
import jetbrains.buildServer.serverSide.SBuildServer;
import jetbrains.buildServer.serverSide.SBuildType;
import jetbrains.buildServer.vcs.OperationRequestor;
import jetbrains.buildServer.vcs.SVcsRoot;
import jetbrains.buildServer.vcs.VcsManager;
import jetbrains.buildServer.vcs.VcsRootInstance;
import jetbrains.buildServer.web.CsrfCheck;
import jetbrains.buildServer.web.openapi.WebControllerManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.springframework.web.servlet.ModelAndView;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Receives Diversion webhooks at {@code <TeamCity URL>/app/diversion/webhook}. Diversion cannot
 * sign in to TeamCity, so the URL needs no TeamCity user: the webhook signature authenticates
 * each request (see {@link DiversionWebhookHandler}).
 */
public class DiversionWebhookController extends BaseController {

    static final String PATH = "/app/diversion/webhook";

    private final VcsManager vcsManager;
    private final DiversionWebhookHandler handler = new DiversionWebhookHandler();

    public DiversionWebhookController(@NotNull SBuildServer server,
                                      @NotNull WebControllerManager webControllerManager,
                                      @NotNull AuthorizationInterceptor authorizationInterceptor,
                                      @NotNull VcsManager vcsManager) {
        super(server);
        this.vcsManager = vcsManager;
        webControllerManager.registerController(PATH, this);
        authorizationInterceptor.addPathNotRequiringAuth(PATH);
        server.registerExtension(CsrfCheck.class, DiversionWebhookCsrfCheck.class.getName(),
                new DiversionWebhookCsrfCheck());
    }

    @Nullable
    @Override
    protected ModelAndView doHandle(@NotNull HttpServletRequest request, @NotNull HttpServletResponse response)
            throws Exception {
        DiversionWebhookHandler.Answer answer;
        if (!isPost(request)) {
            answer = new DiversionWebhookHandler.Answer(405, "{\"error\":\"Use POST\"}");
        } else {
            try (InputStream body = request.getInputStream()) {
                answer = handler.handle(request::getHeader, body, this::listeners, System.currentTimeMillis() / 1000);
            }
        }
        byte[] bytes = answer.body.getBytes(StandardCharsets.UTF_8);
        response.setStatus(answer.status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.setContentLength(bytes.length);
        try (OutputStream out = response.getOutputStream()) {
            out.write(bytes);
        }
        return null;
    }

    /** Each build configuration that uses a Diversion VCS root with a webhook secret, with the root's values resolved. */
    @NotNull
    private Collection<DiversionWebhookHandler.Listener> listeners() {
        List<DiversionWebhookHandler.Listener> result = new ArrayList<>();
        for (SVcsRoot root : vcsManager.findRootsByVcsName(DiversionSettings.VCS_NAME)) {
            for (SBuildType buildType : root.getUsagesInConfigurations()) {
                VcsRootInstance instance = buildType.getVcsRootInstanceForParent(root);
                if (instance == null) {
                    continue;
                }
                String secret = DiversionSettings.trimToNull(instance.getProperty(DiversionSettings.WEBHOOK_SECRET));
                if (secret != null) {
                    result.add(new BuildTypeListener(buildType, instance, secret));
                }
            }
        }
        return result;
    }

    private static final class BuildTypeListener implements DiversionWebhookHandler.Listener {
        private final SBuildType buildType;
        private final VcsRootInstance instance;
        private final String secret;

        BuildTypeListener(@NotNull SBuildType buildType, @NotNull VcsRootInstance instance, @NotNull String secret) {
            this.buildType = buildType;
            this.instance = instance;
            this.secret = secret;
        }

        @NotNull
        @Override
        public String secret() {
            return secret;
        }

        @Nullable
        @Override
        public String repoId() {
            return DiversionSettings.trimToNull(instance.getProperty(DiversionSettings.REPOSITORY_ID));
        }

        @Nullable
        @Override
        public String branchName() {
            String branch = DiversionSettings.trimToNull(instance.getProperty(DiversionSettings.BRANCH_NAME));
            return branch == null ? DiversionSettings.DEFAULT_BRANCH_NAME : branch;
        }

        @NotNull
        @Override
        public String name() {
            return buildType.getExternalId();
        }

        @Override
        public void checkForChanges() {
            buildType.forceCheckingForChanges(OperationRequestor.COMMIT_HOOK);
        }
    }
}
