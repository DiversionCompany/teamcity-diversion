package com.diversion.teamcity;

import com.diversion.teamcity.common.DiversionSettings;
import jetbrains.buildServer.vcs.*;
import org.jetbrains.annotations.NotNull;

/** File contents for TeamCity's diff view, read from the Diversion API. */
public class DiversionFileContentProvider implements VcsFileContentProvider {

    private final DiversionVcsSupport myVcs;

    public DiversionFileContentProvider(@NotNull DiversionVcsSupport vcs) {
        this.myVcs = vcs;
    }

    @NotNull
    @Override
    public byte[] getContent(@NotNull String filePath, @NotNull VcsRoot root, @NotNull String version)
            throws VcsException {
        if (!DiversionPaths.isSafeRelativePath(filePath)) {
            throw new VcsFileNotFoundException("File " + filePath + " is not inside the repository");
        }
        return myVcs.api(root).fileContent(DiversionSettings.repoId(root), version, filePath);
    }

    @NotNull
    @Override
    public byte[] getContent(@NotNull VcsModification vcsModification,
                             @NotNull VcsChangeInfo change,
                             @NotNull VcsChangeInfo.ContentType contentType,
                             @NotNull VcsRoot vcsRoot) throws VcsException {
        String version = contentType == VcsChangeInfo.ContentType.BEFORE_CHANGE
                ? change.getBeforeChangeRevisionNumber()
                : change.getAfterChangeRevisionNumber();
        if (version == null) {
            // An added file has no content before, a removed file none after.
            return new byte[0];
        }
        return getContent(change.getRelativeFileName(), vcsRoot, version);
    }
}
