package com.diversion.teamcity;

import com.intellij.openapi.diagnostic.Logger;
import jetbrains.buildServer.log.Loggers;

/**
 * The plugin's server log. TeamCity writes only its own "jetbrains.*" categories to its log files,
 * so this one is under the VCS category (teamcity-vcs.log). Never log a token or a secret.
 */
final class DiversionLog {

    static final Logger LOG = Logger.getInstance(Loggers.VCS_CATEGORY + ".diversion");

    private DiversionLog() {
    }
}
