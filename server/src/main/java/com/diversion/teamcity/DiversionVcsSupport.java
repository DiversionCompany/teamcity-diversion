package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import com.diversion.teamcity.common.DvCheckout;
import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.buildTriggers.vcs.AbstractVcsPropertiesProcessor;
import jetbrains.buildServer.serverSide.InvalidProperty;
import jetbrains.buildServer.serverSide.PropertiesProcessor;
import jetbrains.buildServer.serverSide.ServerPaths;
import jetbrains.buildServer.vcs.*;
import jetbrains.buildServer.vcs.patches.PatchBuilder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * Diversion VCS support. Change detection, file contents and labels use the Diversion API with the
 * VCS root's API token. Checkout runs {@code dv download}: on the agent for agent-side checkout,
 * or on the server into a cache dir for server-side checkout.
 */
public class DiversionVcsSupport extends ServerVcsSupport implements BuildPatchByCheckoutRules, TestConnectionSupport {

    private static final Logger LOG = Logger.getInstance(DiversionVcsSupport.class.getName());
    /** TeamCity shows file contents in its diff view; a larger file is not read into memory. */
    static final int MAX_FILE_CONTENT_BYTES = 20 * 1024 * 1024;

    private final ServerCheckout serverCheckout;

    public DiversionVcsSupport(@NotNull ServerPaths serverPaths) {
        this(new ServerCheckout(serverPaths.getCacheDirectory(DiversionSettings.VCS_NAME), DvCheckout.PROCESS_RUNNER));
    }

    DiversionVcsSupport(@NotNull ServerCheckout serverCheckout) {
        this.serverCheckout = serverCheckout;
    }

    /** The API client for the root; tests return a fake. */
    @NotNull
    DiversionApi api(@NotNull VcsRoot root) throws VcsException {
        return DiversionApiClient.forRoot(root);
    }

    @NotNull
    @Override
    public String getName() {
        return DiversionSettings.VCS_NAME;
    }

    @NotNull
    @Override
    public String getDisplayName() {
        return "Diversion";
    }

    @NotNull
    @Override
    public String getVcsSettingsJspFilePath() {
        return "diversionSettings.jsp";
    }

    @NotNull
    @Override
    public String getCurrentVersion(@NotNull VcsRoot root) throws VcsException {
        return api(root).branchHead(DiversionCollectChangesPolicy.repoId(root), branchName(root));
    }

    @NotNull
    public List<ModificationData> collectChanges(@NotNull VcsRoot root,
                                                 @NotNull String fromVersion,
                                                 @NotNull String currentVersion,
                                                 @NotNull CheckoutRules checkoutRules) throws VcsException {
        return getCollectChangesPolicy().collectChanges(root, fromVersion, currentVersion, true);
    }

    /**
     * Server-side checkout. dv downloads toVersion into the root's cache dir. A full patch holds
     * every file there. An incremental patch holds what one compare of fromVersion to toVersion
     * names; the per-commit change lists are not used, so a merge or a reset branch cannot leave a
     * file out.
     */
    @Override
    public void buildPatch(@NotNull VcsRoot root,
                           @Nullable String fromVersion,
                           @NotNull String toVersion,
                           @NotNull PatchBuilder builder,
                           @NotNull CheckoutRules checkoutRules) throws VcsException {
        if (toVersion.equals(fromVersion)) {
            return;
        }
        serverCheckout.withCommit(root, checkoutRules, toVersion, dir -> {
            PatchWriter writer = new PatchWriter(builder, checkoutRules, dir);
            if (fromVersion == null) {
                writer.writeAll();
                return;
            }
            List<ApiChange> changes = new ArrayList<>();
            boolean restricted = api(root).compare(DiversionCollectChangesPolicy.repoId(root), fromVersion, toVersion,
                    change -> changes.add(change));
            if (restricted) {
                LOG.warn("The token's user cannot read some files that changed from " + fromVersion + " to "
                        + toVersion + ", so the patch leaves them out.");
            }
            writer.writeEdits(ChangeMapper.edits(changes));
        });
    }

    @Nullable
    @Override
    public BuildPatchPolicy getBuildPatchPolicy() {
        return this;
    }

    @NotNull
    @Override
    public DiversionCollectChangesPolicy getCollectChangesPolicy() {
        return new DiversionCollectChangesPolicy(this);
    }

    @Override
    public boolean isAgentSideCheckoutAvailable() {
        return true;
    }

    @Nullable
    @Override
    public VcsFileContentProvider getContentProvider() {
        return new DiversionFileContentProvider(this);
    }

    @Nullable
    @Override
    public LabelingSupport getLabelingSupport() {
        return new LabelingSupport() {
            @NotNull
            @Override
            public String label(@NotNull String label, @NotNull String version, @NotNull VcsRoot root,
                                @NotNull CheckoutRules checkoutRules) throws VcsException {
                String sanitizedLabel = label.trim().replace(' ', '_').replace('\t', '_').replace('\n', '_');
                api(root).createTag(DiversionCollectChangesPolicy.repoId(root), sanitizedLabel, version);
                return sanitizedLabel;
            }
        };
    }

    @Override
    public boolean sourcesUpdatePossibleIfChangesNotFound(@NotNull VcsRoot root) {
        return true;
    }

    @NotNull
    @Override
    public String describeVcsRoot(@NotNull VcsRoot root) {
        return "Diversion repository: " + root.getProperty(DiversionSettings.REPOSITORY_ID)
                + " (branch: " + branchName(root) + ")";
    }

    @NotNull
    @Override
    public Map<String, String> getDefaultVcsProperties() {
        Map<String, String> defaults = new HashMap<>();
        defaults.put(DiversionSettings.BRANCH_NAME, DiversionSettings.DEFAULT_BRANCH_NAME);
        defaults.put(DiversionSettings.DV_EXECUTABLE, DiversionSettings.DEFAULT_DV_EXECUTABLE);
        return defaults;
    }

    @NotNull
    @Override
    public PropertiesProcessor getVcsPropertiesProcessor() {
        return new AbstractVcsPropertiesProcessor() {
            @Override
            public Collection<InvalidProperty> process(Map<String, String> properties) {
                return DiversionSettingsValidator.validate(properties);
            }
        };
    }

    @NotNull
    @Override
    public String getVersionDisplayName(@NotNull String version, @NotNull VcsRoot root) throws VcsException {
        return "Commit #" + DiversionPaths.commitNumber(version) + " (" + version + ")";
    }

    @NotNull
    @Override
    public Comparator<String> getVersionComparator() {
        return (v1, v2) -> {
            try {
                return Long.compare(DiversionPaths.commitNumber(v1), DiversionPaths.commitNumber(v2));
            } catch (VcsException e) {
                return v1.compareTo(v2);
            }
        };
    }

    /**
     * The "Test connection" button. Reading the branch head checks the token, the repository ID
     * and the branch name; a failure throws, and TeamCity shows its message.
     */
    @Nullable
    @Override
    public String testConnection(@NotNull VcsRoot root) throws VcsException {
        return "Branch " + branchName(root) + " is at " + getCurrentVersion(root);
    }

    @NotNull
    private static String branchName(@NotNull VcsRoot root) {
        String branch = DiversionSettings.trimToNull(root.getProperty(DiversionSettings.BRANCH_NAME));
        return branch == null ? DiversionSettings.DEFAULT_BRANCH_NAME : branch;
    }
}
