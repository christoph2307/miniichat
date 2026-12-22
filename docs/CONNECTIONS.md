# Connections (MCP): Outline, Kaneo and other servers

MiniiChat talks to servers through the **Model Context Protocol** (Streamable HTTP). Three kinds:

| Kind | What it does | Sign-in |
| --- | --- | --- |
| **Outline** | Sync: each project's page and its notes go into one Outline collection (default *MiniiChat*), updated in place. | API key (*Outline → Settings → API & Apps*) or browser sign-in |
| **Kaneo** | Source of truth for tasks: manual sync with a reviewed diff. | Browser sign-in (OAuth with PKCE; Kaneo's HTTP MCP needs it) |
| **Other MCP server** | Its tools can be used by the chat model. | API key / token, custom header, browser sign-in or none |

Set them up in **Settings → Tools and sync (MCP)**. For Outline and Kaneo you only enter the server address; the app
adds the MCP path (`/mcp` for Outline, `/api/mcp` for Kaneo). Email accounts are a separate entry:
**Settings → Email accounts**.

### MCP or REST API

Outline and Kaneo can be connected in two ways (**Connect via** in the server dialog):

- **MCP**: the server's MCP endpoint, with OAuth sign-in or a token. Needed for using their tools in chat.
- **REST API (API key)**: their normal API with an API key, for syncing. Enter the server address and a key:
  Outline → Settings → API & Apps → New API key; Kaneo → Settings → API keys. The key is sent as
  `Authorization: Bearer` (Kaneo also gets `x-api-key`).

Both ways run through the same sync code: the REST adapter (`mcp/RestApi.kt`) answers the sync's calls
(`list_tasks`, `create_document`, …) with the matching REST requests, following Kaneo's own MCP tools, which are
thin wrappers over its REST API. Kaneo's MCP address accepts only the browser sign-in, so with a Kaneo API key the
app always uses the REST API, also when MCP is chosen. *Test* checks address and key (Kaneo lists the workspaces, Outline `auth.info`).

**"No answer to initialize"**: the server replied, but not with an MCP answer. The message now says what came
back: *a web page* (with its title, and the address it was redirected to) means the request did not reach the
MCP endpoint: a wrong address or path, or a sign-in page / proxy in front of the server. Redirects on the same
host (for example http → https) are followed with the request intact. For Kaneo, enter the
address of its API (`KANEO_API_URL`; the app adds `/api/mcp`), which on some installs differs from the web address;
*an empty body* usually means a server that only speaks the older SSE transport, or a wrong path. Answers that
stream (SSE) are read until the reply arrives, so servers that keep the stream open no longer hang.

## Manual sync by default

Company servers are often only reachable on the company Wi-Fi or VPN, so **nothing runs in the background**:

- **Sync now** is in *Settings → Tools and sync (MCP)* and in the chat's **+** menu.
- If a server cannot be reached, the sync stops quickly (5 s connect timeout) with "not reachable — are you on the
  company network?". Nothing is lost: what changed in the meantime is sent with the next sync, because the app
  compares against what it sent last time (ids and content hashes in `files/mcp/<server>.json`).
- Outline can also sync when the app opens (**Also sync when the app opens**; only when the server answers). Kaneo never syncs by itself.

## Company network: certificates and errors

- **Company login (Authentik) in front of the servers.** Authentik redirects every request without its session
  cookie to the login page, before Kaneo or Outline sees it, so an API key alone does not help. When *Test*,
  *Sign in* or choosing a Kaneo workspace meets that login, the app asks for the Authentik **username and password**
  (and a one-time code when 2FA is on) and logs in by itself, the way a browser does: outpost start → authorize →
  login flow answered through Authentik's flow executor API (`/api/v3/flows/executor/<slug>/`) → outpost callback.
  Whether it worked is decided by a request to the server itself, not by the page the login ends on (that can be
  Authentik's home page).
  The web window (*use browser*) runs the same check after every page, and on *Done*. If the server turns out to
  live at another address of the same domain, the connection's address is changed to that one.
  Nothing has to be set up in Authentik. The resulting session cookie (any name; the web sessions of Outline and
  Kaneo themselves are left out) is sent along, only to the server
  it belongs to. Username and password stay encrypted on the phone, so an expired session renews itself; *Forget*
  under *Connections → Company login* removes them. Stages the app cannot answer (passkeys, push, captcha) fall back
  to **Log in in a web window**, which opens the server's start page. Without a login in the app: let
  `^/api/` and `^/\.well-known/` (Kaneo), `^/mcp`, `^/api/`, `^/oauth/` and `^/\.well-known/` (Outline) through in the
  Authentik proxy provider (*Unauthenticated Paths*); both services still check their own key or token there.
- **Client certificate.** If the company servers ask for a device certificate (the browser asks you to pick one),
  choose it once under *Connections → Client certificate*. Every MCP and API connection then presents it, also the
  token exchange after the browser sign-in. Certificate authorities installed on the phone are trusted, as in Chrome.
- **One connection per host.** Requests use HTTP/1.1 with their own connection pool, and IPv4 addresses are tried
  first. Over HTTP/2, one connection was shared by every host with the same IP address and wildcard certificate; a
  proxy that routes by TLS SNI then sent Kaneo requests to Outline or the other way round, and the answer was a 404.
- **Errors name who answered.** An HTTP error shows the URL, the IP address and `Server` header that answered, and
  the start of the reply. A redirect to another host is reported as a login page and not followed.
  Outline's own 404 (`not_found`) means MCP is switched off for the workspace.

## Kaneo sync: Kaneo is the source of truth

Kaneo always wins; the phone follows it. Kaneo is synced **only by hand** (chat **+** → *Sync now*, project screen
**⋮** → *Sync with Kaneo*, or *Sync* in Settings → Tools and sync (MCP)). There is no automatic Kaneo sync.

A sync has two steps:

1. **Compare** (read-only): the app reads the Kaneo projects and tasks and shows a diff. Nothing is changed yet.
   If Kaneo can't be reached (not on the company network), nothing happens and you can try again later.
2. **Review and apply** on the *Sync with Kaneo* screen:
   - **Send to Kaneo**: tasks created, changed, ticked off or deleted on the phone, one card per project (the project
     the sync was started from comes first) with its Kaneo project and old → new values. Only **ticked** tasks are
     written to Kaneo; tick one, a whole project (box in the card's header) or *Select all*. The rest stays on the
     phone and is listed again at the next sync.
   - **⋮** on a task throws the phone change away: a changed task takes Kaneo's version, a deleted one comes back, and
     a new one is deleted on the phone. *Undo* takes that back until you apply.
   - A project that is not in Kaneo yet is created there when one of its tasks is sent. A project with the same name
     in Kaneo is linked automatically.
   - **From Kaneo** (folded unless it replaces something): new, changed, done/reopened and deleted tasks. These are
     always taken over. If you had changed the same task on the phone, it says *Replaces your change on the phone*.
   - The button says what will happen (*Send 4 · take over 2*); deletions are listed in red above it.

Details:
- Each MiniiChat project ↔ one Kaneo project in the chosen workspace (project key made from the title,
  e.g. "Sf3 SuperFaser3" → `SS`).
- Appointments carry date, time and place in the description (`📅 2027-01-20 09:00–10:30`, `📍 Ulm`) and as due
  date. Editing that line in Kaneo moves the appointment on the phone.
- Ticked off on the phone → moved to Kaneo's done column (when pushed). Moved to a done column in Kaneo → done on
  the phone. Other board columns (e.g. *in progress*) are kept.
- Items finished on the phone before they were ever in Kaneo stay local.
- The AI task plan still pushes only the plan tasks you reviewed (task plan → *Push to Kaneo*).

## Project links

Settings → Tools and sync (MCP) → **Link projects** shows one card per project with its Kaneo project and its place in Outline, and whether that is *Automatic* or *Chosen*.
Tap a destination to change it. When Kaneo has no project of the same name but one with a similar name, the card
suggests it. In the picker, Outline collections unfold (⌄) to their pages.

- **Kaneo**: *Automatic* (the project of the same name, else a new one), a chosen project, or *Don't sync*. A Kaneo
  project belongs to one phone project only. After choosing another one, tasks are matched by origin and title and
  the rest is listed in the next review; nothing is deleted because of the change.
- **Outline**: the default collection, another collection, a page in it (the project's page goes below it), or
  *Don't sync*. A project's page that already exists is moved there at the next sync, with its notes.
- *Don't sync* leaves what is already on the server as it is.

## Outline sync

- One collection (name configurable). Each project page is a document; the project's notes are its child documents.
- Obsidian syntax is converted (callouts, block ids, task dates; see `export/OutlineMarkdown.kt`); `[[links]]`
  between synced notes become real Outline links, other links plain text, embedded files a 📎 line.
- Only changed documents are written. Notes deleted on the phone go to Outline's trash.

## Tools in chat

Per server: **Tools in chat → Off / Project chats / All chats**. When the model supports tool calling
(OpenAI-compatible `tools`), it can call the server's tools; each call shows as a line in the answer
(`🔧 Kaneo · Create task ✓`).

- Tools that only read (MCP annotation `readOnlyHint`) run directly.
- Everything else asks first (**Allow / No / Always allow this tool**); destructive tools say so.
- Unreachable servers are skipped quietly; a call to one answers "not reachable" to the model.
- If a model refuses the `tools` parameter, the request is repeated without tools. On-device models get no tools.

## Code

| File | Role |
| --- | --- |
| `mcp/McpClient.kt` | JSON-RPC over Streamable HTTP (JSON or SSE answers, session id, re-initialise) |
| `mcp/McpOAuth.kt` | protected-resource / auth-server discovery, client registration, PKCE, token refresh |
| `mcp/McpServers.kt` | server config, connection with auth headers |
| `mcp/RestApi.kt` | Outline and Kaneo over their REST API (same calls as the MCP tools) |
| `mcp/sync/ProjectLinks.kt`, `ui/ProjectLinksDialog.kt` | which project belongs to which section |
| `mcp/sync/KaneoSync.kt`, `mcp/sync/OutlineSync.kt` | the two sync engines (pure Kotlin) |
| `mcp/Connections.kt`, `mcp/OkHttpTransport.kt` | Android: encrypted storage, OkHttp, sign-in, chat tools |
| `api/LlmClient.kt` | `chatEvents`: text + tool calls (streamed and not) |
| `ui/ConnectionsScreen.kt` | settings screen, tool approval dialog |

Tests: `app/src/test/kotlin/com/miniichat/mcp/` (client, OAuth, both syncs against in-memory fakes).
Not tested against live servers yet.
