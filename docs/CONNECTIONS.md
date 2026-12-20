# Connections (MCP): Outline, Kaneo and other servers

MiniiChat talks to servers through the **Model Context Protocol** (Streamable HTTP). Three kinds:

| Kind | What it does | Sign-in |
| --- | --- | --- |
| **Outline** | Sync: each project's page and its notes go into one Outline collection (default *MiniiChat*), updated in place. | API key (*Outline → Settings → API & Apps*) or browser sign-in |
| **Kaneo** | Two-way sync of projects and tasks. | Browser sign-in (OAuth with PKCE; Kaneo's HTTP MCP needs it) |
| **Other MCP server** | Its tools can be used by the chat model. | API key / token, custom header, browser sign-in or none |

Set them up in **Settings → Connections (MCP)**. For Outline and Kaneo you only enter the server address; the app
adds the MCP path (`/mcp` for Outline, `/api/mcp` for Kaneo).

## Manual sync by default

Company servers are often only reachable on the company Wi-Fi or VPN, so **nothing runs in the background**:

- **Sync now** is in *Settings → Connections* and in the chat's **+** menu.
- If a server cannot be reached, the sync stops quickly (5 s connect timeout) with "not reachable — are you on the
  company network?". Nothing is lost: what changed in the meantime is sent with the next sync, because the app
  compares against what it sent last time (ids and content hashes in `files/mcp/<server>.json`).
- Per server you can switch on **Also sync when the app opens**. It only does something when the server answers.

## Kaneo sync

- Each MiniiChat project ↔ one Kaneo project in the chosen workspace (matched by name the first time, otherwise
  created; the project key is made from the title, e.g. "Sf3 SuperFaser3" → `SS`).
- New and changed tasks, to-dos and appointments become Kaneo tasks. Appointments carry date, time and place in the
  description and as due date. Items that were already finished before the first sync stay local.
- Ticked off here → moved to Kaneo's done column. Moved to a done column in Kaneo → ticked off here (and reopened
  when moved back).
- Tasks created in Kaneo come in as new tasks of the project.
- Deleted here → deleted in Kaneo. Deleted in Kaneo and unchanged here → deleted here.
- Both sides changed since the last sync → the phone wins.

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
| `mcp/sync/KaneoSync.kt`, `mcp/sync/OutlineSync.kt` | the two sync engines (pure Kotlin) |
| `mcp/Connections.kt`, `mcp/OkHttpTransport.kt` | Android: encrypted storage, OkHttp, sign-in, chat tools |
| `api/LlmClient.kt` | `chatEvents`: text + tool calls (streamed and not) |
| `ui/ConnectionsScreen.kt` | settings screen, tool approval dialog |

Tests: `app/src/test/kotlin/com/miniichat/mcp/` (client, OAuth, both syncs against in-memory fakes).
Not tested against live servers yet.
