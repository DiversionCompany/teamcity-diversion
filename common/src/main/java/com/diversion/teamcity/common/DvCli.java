package com.diversion.teamcity.common;

import jetbrains.buildServer.vcs.CheckoutRules;
import jetbrains.buildServer.vcs.IncludeRule;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The dv commands of a checkout: sign in with the API token, then download a commit into a dir. */
public final class DvCli {

    public static final String HIDDEN = "*****";
    /** The pattern for every file of the repo. */
    public static final String WHOLE_REPO = "...";

    private static final Pattern SIGNED_IN_AS = Pattern.compile("Logged in as (\\S+)");

    private DvCli() {
    }

    /**
     * {@code dv authenticate [--server <address>] -- <token>}. The token comes after "--", so a
     * token that starts with "-" is not read as a flag. dv takes the token only as an argument, so
     * it is in the process list while the command runs; log the command with {@link #forLog}.
     */
    @NotNull
    public static List<String> authenticate(@NotNull String dv, @NotNull String token, @Nullable String serverAddress) {
        List<String> command = new ArrayList<>(Arrays.asList(dv, "authenticate"));
        if (serverAddress != null) {
            command.add("--server");
            command.add(serverAddress);
        }
        command.add("--");
        command.add(token);
        return command;
    }

    /**
     * {@code dv download --dir <dir> --repo <repo> --ref <commit> [--repair] [--full-files] -- <patterns>}.
     * A later run into the same dir applies only the changes since the last run that ended well.
     */
    @NotNull
    public static List<String> download(@NotNull String dv, @NotNull File dir, @NotNull String repoId,
                                        @NotNull String ref, @NotNull List<String> patterns,
                                        boolean repair, boolean fullFiles) {
        List<String> command = new ArrayList<>(Arrays.asList(
                dv, "download", "--dir", dir.getAbsolutePath(), "--repo", repoId, "--ref", ref));
        if (repair) {
            command.add("--repair");
        }
        if (fullFiles) {
            command.add("--full-files");
        }
        // Patterns start with "--" so that a path that starts with "-" is not read as a flag.
        command.add("--");
        command.addAll(patterns);
        return command;
    }

    /**
     * The account that {@code dv authenticate} signed in, or null. The OS user can hold several
     * sign-ins, and then dv needs DIVERSION_ACCOUNT_ID to know which one to use.
     */
    @Nullable
    public static String accountId(@NotNull String authenticateOutput) {
        Matcher matcher = SIGNED_IN_AS.matcher(authenticateOutput);
        return matcher.find() ? matcher.group(1) : null;
    }

    /** The command as one line, with each secret replaced by {@link #HIDDEN}. */
    @NotNull
    public static String forLog(@NotNull List<String> command, @NotNull List<String> secrets) {
        return hide(String.join(" ", command), secrets);
    }

    @NotNull
    public static String hide(@NotNull String text, @NotNull List<String> secrets) {
        String result = text;
        for (String secret : secrets) {
            if (secret != null && !secret.isEmpty()) {
                result = result.replace(secret, HIDDEN);
            }
        }
        return result;
    }

    /**
     * The dv download patterns for agent-side checkout. Same as {@link #sourcePatterns}, but a rule
     * that puts files at another path ("+:src=>dest") throws, because dv writes each file at its
     * repo path.
     */
    @NotNull
    public static List<String> downloadPatterns(@NotNull CheckoutRules rules) throws UnsupportedRulesException {
        for (IncludeRule rule : rules.getIncludeRules()) {
            if (!normalize(rule.getFrom()).equals(normalize(rule.getTo()))) {
                throw new UnsupportedRulesException("The checkout rule \"" + rule + "\" puts files at another path."
                        + " Diversion agent-side checkout writes each file at its repo path. Use server-side checkout,"
                        + " or a rule without \"=>\".");
            }
        }
        return sourcePatterns(rules);
    }

    /**
     * The dv download patterns for the repo paths that the include rules name. An include rule for
     * a path gives two patterns: the path itself (a file) and everything under it (a dir). Exclude
     * rules are ignored, so dv downloads the excluded files too. Rules with wildcards give the
     * whole repo.
     */
    @NotNull
    public static List<String> sourcePatterns(@NotNull CheckoutRules rules) {
        List<String> patterns = new ArrayList<>();
        // Only include rules count: rules.containsWildcards() is also true for a wildcard exclude.
        boolean wholeRepo = false;
        for (IncludeRule rule : rules.getIncludeRules()) {
            String from = normalize(rule.getFrom());
            if (from.isEmpty() || !isPlainPath(from)) {
                wholeRepo = true;
            } else {
                patterns.add(from);
                patterns.add(from + "/" + WHOLE_REPO);
            }
        }
        if (wholeRepo || patterns.isEmpty()) {
            return Collections.singletonList(WHOLE_REPO);
        }
        return patterns;
    }

    @NotNull
    private static String normalize(@Nullable String path) {
        if (path == null) {
            return "";
        }
        String result = path.replace('\\', '/');
        while (result.startsWith("./")) {
            result = result.substring(2);
        }
        if (result.equals(".")) {
            return "";
        }
        while (result.startsWith("/")) {
            result = result.substring(1);
        }
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    /** A path dv reads as itself: no wildcard, no "." or ".." segment. */
    private static boolean isPlainPath(@NotNull String path) {
        if (path.contains("*") || path.contains("...")) {
            return false;
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                return false;
            }
        }
        return true;
    }

    /** Checkout rules that agent-side checkout cannot follow. */
    public static final class UnsupportedRulesException extends Exception {
        private static final long serialVersionUID = 1L;

        public UnsupportedRulesException(@NotNull String message) {
            super(message);
        }
    }
}
