# Diversion plugin for TeamCity

TeamCity VCS plugin for [Diversion](https://www.diversion.dev):

- **Change detection:** TeamCity finds new commits on a branch through the Diversion API, with each commit's added, changed, removed and renamed files.
- **Webhook:** with a Diversion webhook, TeamCity checks for changes as soon as a commit is made. Polling stays on as the fallback.
- **Checkout:** `dv download` writes the build's commit into the checkout dir, on the agent (agent-side checkout) or on the server (server-side checkout).

> This is a fork of [midgen/teamcity-diversion](https://github.com/midgen/teamcity-diversion). It
> works like the Diversion plugin for Jenkins: same API token, same sign-in and download commands, same webhook signature check.

## Requirements

- TeamCity 2023.11 or newer.
- A Diversion API token (`dvk_...`) whose user can read the repository.
- The Diversion CLI (`dv`) on every agent that runs agent-side checkout, and on the TeamCity server for server-side checkout. A version with `dv download` is needed.
- For the webhook: Diversion must be able to reach TeamCity over HTTPS, at `<TeamCity URL>/app/diversion/webhook`.

## Setup

1. **Install:** download `teamcity-diversion-vcs.zip` from the [latest release](https://github.com/DiversionCompany/teamcity-diversion/releases/latest), upload it in Administration > Plugins, then restart TeamCity if it asks.
2. **API token:** in Diversion, create an API token (`dvk_...`).
3. **VCS root:** create a VCS root of type "Diversion" and fill in:
   - **Repository ID:** `dv.repo.<uuid>`. Run `dv repo` in a clone to see it.
   - **Branch name:** the branch to build. The name must match exactly.
   - **API token:** the token from step 2. TeamCity stores it as a password.
   - Click "Test connection": it reads the branch head with the token.
4. **Webhook (optional):** in Diversion, add a webhook to the repository:
   - URL: `<TeamCity URL>/app/diversion/webhook`
   - Event: commit created.
   - Copy the webhook secret (`whsec_...`) into the VCS root's **Webhook secret** field.
5. **Checkout mode:** in the build configuration's Version Control Settings, choose agent-side checkout (recommended for large repositories) or server-side checkout.

For a self-hosted Diversion deployment, set both **API URL** and **Server address** in the VCS root. **API URL** also works alone, when TeamCity must call another API while `dv` signs in to Diversion cloud. **Server address** needs its **API URL**: without it, the token would go to Diversion cloud. Set **Diversion executable** when `dv` is not on the `PATH` of the server or the agents.

When the TeamCity server reaches the internet through a proxy, add `-Dhttps.proxyHost=<host> -Dhttps.proxyPort=<port>` to `TEAMCITY_SERVER_OPTS`. The plugin's API calls use these Java proxy settings; `dv` does not read them.

### Upgrading from an earlier version of this plugin

- **API token:** each Diversion VCS root now needs one. Until you add it, change detection fails with "The VCS root has no Diversion API token".
- **Diversion executable:** it now applies on the agents too. If it holds a path that exists only on the server, agent-side checkout fails: set it back to `dv`, or to a path that is the same on the server and the agents.
- **Working Directory:** the setting is gone, and the plugin ignores the old value. On the server, run `dv unregister` in the old clone, then delete it.
- **Agent checkout dirs:** earlier versions ran `dv clone` in them, so each one is a registered Diversion workspace that the dv agent keeps syncing. Adding the token changes the VCS settings, so TeamCity usually moves the old checkout dir to `<agent work dir>/.old` and uses a new checkout dir before the plugin runs. Clean up by hand on each agent that used agent-side checkout, as the OS user that runs the agent:
  1. Find the old workspaces: open the dv config file (`~/.diversion/config.json`, on Windows `%USERPROFILE%\.diversion\config.json`) and look in `workspaces` for paths under the agent's work dir. The Desktop app shows them as paused, with "Workspace directory not found".
  2. For each path that still exists, run `dv unregister -f` in it. `dv` finds the workspace from the `dv.ws.*` file in the dir's `.diversion` folder.
  3. When TeamCity has already deleted the dir, the registration stays paused and syncs nothing. Disconnect it in the Desktop app if the agent has one; otherwise it does no harm.

  When an old workspace is still in the checkout dir that a build uses, the plugin finds it (a `dv.ws.*` file in its `.diversion` folder), runs `dv unregister -f`, empties the dir and downloads again with `--repair`.
- `dv login` on the server and the agents is no longer needed: the plugin signs `dv` in with the token.

## VCS root settings

| Setting | Default | Meaning |
|---|---|---|
| Repository ID | (required) | `dv.repo.<uuid>` |
| Branch name | `main` | the branch that TeamCity builds |
| API token | (required) | Diversion API token, stored as a password |
| Webhook secret | no webhook | the `whsec_...` secret of the Diversion webhook |
| API URL | `https://api.diversion.dev/v0` | the Diversion API that TeamCity calls; set it for a self-hosted deployment |
| Server address | Diversion cloud | address of a self-hosted deployment, for `dv authenticate --server`; set it for a self-hosted deployment |
| Diversion executable | `dv` | name or full path of `dv`, on the server and on the agents |

## How it works

### Change detection

- The branch head comes from the API's branch list.
- New commits come from the history of the newest commit, read page by page until the last commit TeamCity knows. Commit numbers grow in the order commits reach Diversion, so no commit is missed, also after a branch reset.
- Each commit's files come from the API's compare of the commit with its first parent, like `dv show --name-status`. A rename is a removal plus an addition. Folders are left out of the list.
- One check lists at most 1,000 new commits, and stops after the commit that reaches 200,000 changed paths. Older commits are then left out, and the server log says so.
- When the token's user cannot read some files, TeamCity does not list them, and the server log says so. This does not fail the check, so a token with path rules can still find new commits.
- When the file list of one commit takes too long to read, TeamCity lists that commit without files and the server log says so, so the next checks move on.
- An API error, such as 429 (too many requests), fails the check, and TeamCity tries again at the next check.

### Agent-side checkout

1. `dv authenticate <token>` (with `--server` for a self-hosted deployment). The account it signs in is passed to the next command in `DIVERSION_ACCOUNT_ID`.
2. `dv download --dir <checkout dir> --repo <repo> --ref <commit> -- <paths>`.

- The paths come from the checkout rules: `+:Source` downloads `Source`. Exclude rules are ignored, so dv downloads the excluded files too. Rules with wildcards download the whole repository. Rules with `=>` are not supported agent-side; use server-side checkout for them.
- `dv download` keeps its temp files in a `.diversion` folder in the checkout dir. That folder does not make the dir a workspace: nothing syncs it.
- A later build downloads only the changes since the last download into the same dir. It also deletes files that the commit no longer has, if dv wrote them. Files that the build made stay.
- A clean checkout deletes the contents of the checkout dir first, then runs `dv download --repair`. Links and junctions in the dir are deleted as entries; what they point to stays.
- With TedFS on, the agent writes TedFS stubs, as `dv download` does by default.

### Server-side checkout

- The server runs the same two commands, with `--full-files`, into a cache dir per VCS root and checkout rules, under TeamCity's caches dir (`<TeamCity data dir>/system/caches/diversion`). A rule with `=>` downloads its repository side, and the patch puts the files at the rule's target path.
- A full patch holds every file of that dir. An incremental patch holds what the API's compare of the agent's commit with the new commit names.
- An incremental patch fails when the token's user cannot read some changed files, because the agent would get an incomplete checkout. It also fails when more than 200,000 paths changed; run a clean checkout (a full patch) or use agent-side checkout then.
- The cache dir holds a full copy of the downloaded paths. For a very large repository, use agent-side checkout.
- A download that did not end well, or a dir that was partly deleted, makes the next download check every file again (`--repair`).
- A cache dir that no checkout used for 14 days is deleted, for example after its VCS root was deleted or its checkout rules changed. The check runs at the end of each server-side checkout, and never deletes a dir that a checkout is using.

### Logs and stopping

- The server logs the plugin's messages to `teamcity-vcs.log` (category `jetbrains.buildServer.VCS.diversion`). Agent-side checkout writes to the build log.
- A stopped build stops its `dv` command. A `dv` command that runs longer than 4 hours is stopped, and the checkout fails.

## Security

- **Webhook URL:** it needs no TeamCity sign-in, because Diversion cannot sign in. TeamCity reads a request's body only when the request has the signature headers and a timestamp at most 5 minutes from the TeamCity clock; otherwise it answers 401. A body over 1 MB gets 413. TeamCity parses the body only after the signature matches the webhook secret of a VCS root, and answers 401 when none matches.
- **What an event checks:** only the VCS roots whose secret signed it, whose repository it names, and whose branch it names. An event without a branch name checks every root of the repository that the secret signed.
- **Repeated requests:** a request sent again makes one more check for changes, while it is less than 5 minutes old. A check builds nothing that polling would not build.
- **Who can edit the VCS root:** a user who can edit it can change the API URL, so TeamCity sends the token there, and the Diversion executable, so the server and the agents run that program. Give edit rights on projects with Diversion VCS roots only to trusted users.
- **Sign-in on the agent and the server:** `dv authenticate` signs the OS user in, and the sign-in stays. Every later job of that OS user can run `dv` as the token's user. Run builds of different trust levels on agents with different OS users.
- **Token on the command line:** `dv authenticate` takes the token only as an argument. It is hidden in the build log, the server log and error messages, but other OS users on the same machine can see it in the process list while the command runs.
- **Patches:** server-side patches never hold symbolic links or junctions, files reached through them, or `.diversion` folders. TeamCity patches cannot create links, so a committed symlink is missing on the agent in server-side mode; use agent-side checkout for repositories with symlinks.

## Limits of this version

- dv keeps a small record of each download dir in its own data dir (`download-state/<hash>`). Deleting a cache dir does not delete that record, and dv has no command to delete it.

- Each VCS root follows one branch.
- The webhook needs one VCS root per repository and branch with the secret set; there is no server-wide webhook setting.
- A commit with more than 100,000 changed paths lists only the first 100,000 in TeamCity. TeamCity then does not know whether the token's user can read every file of that commit. Patches are not affected.

## Development

```bash
mvn verify      # build and tests; writes build/target/teamcity-diversion-vcs.zip
```

```
common/   code the server and the agent share: settings names, dv commands
server/   change detection, server-side patches, webhook
agent/    agent-side checkout
build/    plugin packaging
```

## License

MIT License - see [LICENSE](LICENSE).
