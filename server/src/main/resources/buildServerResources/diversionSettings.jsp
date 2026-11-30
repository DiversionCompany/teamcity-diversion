<%@ taglib prefix="props" tagdir="/WEB-INF/tags/props" %>
<%@ taglib prefix="c" uri="http://java.sun.com/jsp/jstl/core" %>
<%@ taglib prefix="bs" tagdir="/WEB-INF/tags" %>

<jsp:useBean id="propertiesBean" scope="request" type="jetbrains.buildServer.controllers.BasePropertiesBean"/>

<table class="runnerFormTable">
    <tr class="groupingTitle"><td colspan="2">Repository</td></tr>
    <tr>
        <th><label for="repositoryId">Repository ID:<span class="mandatoryAsterix" title="Mandatory field">*</span></label></th>
        <td>
            <props:textProperty name="repositoryId" className="longField" maxlength="256"/>
            <span class="error" id="error_repositoryId"></span>
            <span class="smallNote">For example dv.repo.f7445f1c-4508-4bdb-984e-fd430be37258. Run <code>dv repo</code> in a clone to see it.</span>
        </td>
    </tr>
    <tr>
        <th><label for="branchName">Branch name:<span class="mandatoryAsterix" title="Mandatory field">*</span></label></th>
        <td>
            <props:textProperty name="branchName" className="longField" maxlength="256"/>
            <span class="error" id="error_branchName"></span>
            <span class="smallNote">The branch that TeamCity builds. The name must match exactly.</span>
        </td>
    </tr>
    <tr>
        <th><label for="secure:apiToken">API token:<span class="mandatoryAsterix" title="Mandatory field">*</span></label></th>
        <td>
            <props:passwordProperty name="secure:apiToken" className="longField"/>
            <span class="error" id="error_secure:apiToken"></span>
            <span class="smallNote">A Diversion API token (dvk_...). Its user must be able to read the repository. TeamCity uses it to find new commits, and dv uses it to download files on the server and on the agents.</span>
        </td>
    </tr>

    <tr class="groupingTitle"><td colspan="2">Webhook (optional)</td></tr>
    <tr>
        <th><label for="secure:webhookSecret">Webhook secret:</label></th>
        <td>
            <props:passwordProperty name="secure:webhookSecret" className="longField"/>
            <span class="error" id="error_secure:webhookSecret"></span>
            <span class="smallNote">With a webhook, TeamCity checks for changes as soon as a commit is made, instead of at the next check. In Diversion, add a webhook to the repository with the URL <code>&lt;TeamCity URL&gt;/app/diversion/webhook</code> and the event "commit created", then copy its secret (whsec_...) here.</span>
        </td>
    </tr>

    <tr class="groupingTitle"><td colspan="2">Self-hosted Diversion and the CLI (optional)</td></tr>
    <tr>
        <th><label for="apiUrl">API URL:</label></th>
        <td>
            <props:textProperty name="apiUrl" className="longField" maxlength="512"/>
            <span class="error" id="error_apiUrl"></span>
            <span class="smallNote">The Diversion API that TeamCity calls to find commits. Leave empty for Diversion cloud (https://api.diversion.dev/v0). Set it for a self-hosted deployment, together with the server address, or for any other API URL.</span>
        </td>
    </tr>
    <tr>
        <th><label for="serverAddress">Server address:</label></th>
        <td>
            <props:textProperty name="serverAddress" className="longField" maxlength="512"/>
            <span class="error" id="error_serverAddress"></span>
            <span class="smallNote">Address of a self-hosted Diversion deployment, as you open it in the browser: <code>dv authenticate --server</code> signs in to it. Leave empty when dv signs in to Diversion cloud. A self-hosted deployment needs both this and the API URL.</span>
        </td>
    </tr>
    <tr>
        <th><label for="dvExecutablePath">Diversion executable:</label></th>
        <td>
            <props:textProperty name="dvExecutablePath" className="longField" maxlength="512"/>
            <span class="error" id="error_dvExecutablePath"></span>
            <span class="smallNote">Name or full path of the Diversion CLI on the server and on the agents. Leave <code>dv</code> when it is on the PATH.</span>
        </td>
    </tr>
</table>
