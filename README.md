# Diversion plugin for TeamCity

TeamCity VCS plugin for [Diversion](https://www.diversion.dev):

- **Change detection:** TeamCity finds new commits on a branch through the Diversion API, with each commit's added, changed, removed and renamed files.
- **Webhook:** with a Diversion webhook, TeamCity checks for changes as soon as a commit is made. Polling stays on as the fallback.
- **Checkout:** `dv download` writes the build's commit into the checkout dir, on the agent (agent-side checkout) or on the server (server-side checkout).

> This is a fork of [midgen/teamcity-diversion](https://github.com/midgen/teamcity-diversion). It
> works like the [Diversion plugin for Jenkins](https://github.com/DiversionCompany/jenkins-diversion):
> same API token, same sign-in and download commands, same webhook signature check.

## Requirements

- TeamCity 2023.11 or newer.
- A Diversion API token (`dvk_...`) whose user can read the repository.
- The Diversion CLI (`dv`) on every agent that runs agent-side checkout, and on the TeamCity server for server-side checkout. A version with `dv download` is needed.
- For the webhook: Diversion must be able to reach TeamCity over HTTPS, at `<TeamCity URL>/app/diversion/webhook`.

## Setup

1. **Install:** upload `teamcity-diversion-vcs.zip` in Administration > Plugins, then restart TeamCity if it asks.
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

For a self-hosted Diversion deployment, set both **API URL** and **Server address** in the VCS root. Set **Diversion executable** when `dv` is not on the `PATH` of the server or the agents.

### Upgrading from an earlier version of this plugin

- Add an API token to each Diversion VCS root. Until then, change detection fails with "The VCS root has no Diversion API token".
- The **Working Directory** setting is gone. TeamCity keeps the old value in the root and the plugin ignores it. You can delete the dedicated clone on the server.
- `dv login` on the server and the agents is no longer needed: the plugin signs `dv` in with the token.
- **Diversion executable** now applies on the agents too. If it holds a path that exists only on the server, set it back to `dv`, or to a path that is the same on the server and the agents.

## VCS root settings

| Setting | Default | Meaning |
|---|---|---|
| Repository ID | (required) | `dv.repo.<uuid>` |
| Branch name | `main` | the branch that TeamCity builds |
| API token | (required) | Diversion API token, stored as a password |
| Webhook secret | no webhook | the `whsec_...` secret of the Diversion webhook |
| API URL | `https://api.diversion.dev/v0` | Diversion API of a self-hosted deployment |
| Server address | Diversion cloud | address of a self-hosted deployment, for `dv authenticate --server` |
| Diversion executable | `dv` | name or full path of `dv`, on the server and on the agents |

## How it works

### Change detection

- The branch head comes from the API's branch list.
- New commits come from the history of the newest commit, read page by page until the last commit TeamCity knows. Commit numbers grow in the order commits reach Diversion, so no commit is missed, also after a branch reset.
- Each commit's files come from the API's compare of the commit with its first parent, like `dv show --name-status`. A rename is a removal plus an addition. Folders are left out of the list.
- One check lists at most 1,000 new commits. With more, TeamCity lists the newest 1,000 and the server log says so.
- An API error, such as 429 (too many requests), fails the check, and TeamCity tries again at the next check.

### Agent-side checkout

1. `dv authenticate <token>` (with `--server` for a self-hosted deployment). The account it signs in is passed to the next command in `DIVERSION_ACCOUNT_ID`.
2. `dv download --dir <checkout dir> --repo <repo> --ref <commit> -- <paths>`.

- The paths come from the checkout rules: `+:Source` downloads `Source`. Rules with wildcards or exclude rules download the whole repository. Rules with `=>` are not supported agent-side; use server-side checkout for them.
- A later build downloads only the changes since the last download into the same dir. It also deletes files that the commit no longer has, if dv wrote them. Files that the build made stay.
- A clean checkout deletes the checkout dir first, then runs `dv download --repair`.
- With TedFS on, the agent writes TedFS stubs, as `dv download` does by default.

### Server-side checkout

- The server runs the same two commands, with `--full-files`, into a cache dir per VCS root and checkout rules, under TeamCity's caches dir (`<TeamCity data dir>/system/caches/diversion`).
- A full patch holds every file of that dir. An incremental patch holds what the API's compare of the agent's commit with the new commit names.
- The cache dir holds a full copy of the downloaded paths. For a very large repository, use agent-side checkout.

## Security

- **Webhook URL:** it needs no TeamCity sign-in, because Diversion cannot sign in. TeamCity reads a request's body (at most 1 MB) only when the request has the signature headers and a timestamp at most 5 minutes from the TeamCity clock. It parses the body only after the signature matches the webhook secret of a VCS root. A request that fails one of these checks gets a 401. An event checks only the VCS roots whose secret signed it and whose repository and branch it names.
- **Repeated requests:** TeamCity remembers the last 1,000 delivery IDs in memory, so a delivery that Diversion sends again makes no second check. After a restart, a captured request can make one more check for changes while it is less than 5 minutes old. A check for changes builds nothing that polling would not build.
- **Sign-in on the agent and the server:** `dv authenticate` signs the OS user in, and the sign-in stays. Every later job of that OS user can run `dv` as the token's user. Run builds of different trust levels on agents with different OS users.
- **Token on the command line:** `dv authenticate` takes the token only as an argument. It is hidden in the build log, the server log and error messages, but other OS users on the same machine can see it in the process list while the command runs.
- **Patches:** server-side patches never hold symbolic links, files reached through a symbolic link, or `.diversion` folders.

## Limits of this version

- Each VCS root follows one branch.
- The webhook needs one VCS root per repository and branch with the secret set; there is no server-wide webhook setting.
- A commit with more than 100,000 changed paths lists only the first 100,000 in TeamCity. Patches are not affected.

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
