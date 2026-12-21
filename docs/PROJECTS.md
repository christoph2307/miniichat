# Projects: tasks, appointments and to-do lists by voice

Projects are made for people who find it hard to keep appointments and to-dos in their head.
You **talk** (or type) in a project chat, and the app saves what you said as appointments,
tasks and to-do lists. It reminds you, and keeps one up-to-date page per project in the wiki.

## Using it

The app opens on the **Projects** tab. The bar at the bottom has four tabs: **Projects · Today · Mail · Wiki**
(Today shows how many things are due, Mail how many mails are not assigned yet). Settings is the gear at the
top of the Projects tab. Swiping in from the left edge opens a **quick menu** with the same places plus
*New chat* and *Settings*. All four tabs use the same header (title at the same place, same size); other screens
have a back arrow with the title.

The button left of the chat input (a grid, not a "+") opens the chat's tools: attachments, template, model, wiki
and sync.

**Error log**: messages shown in the app, errors with their stack traces and crashes are written to `error.log`.
Settings → About & updates → *Error log* shows it, with *Share* (to send it for bug fixing) and *Clear*.

**Every chat belongs to a project.** Quick questions go into the **Inbox** (chosen under *New chat*; it is not
listed on the Projects tab, its chats are found with the 🔍 search); a chat can be moved to another project later (chat ⋮ → *Move to project…*). On the update to 1.21,
chats that had no project were moved into the Inbox; nothing was deleted.

- **New chat** (button at the bottom right) asks *where*: Inbox, a recent project, all projects, or a new project.
- The Projects tab lists only the projects (name and number of chats); tasks are on the **Today** tab and in
  each project. Archived projects are folded at the end. The 🔍 searches projects and chats.
- In a chat, ← goes back to the project's chats (or to where the chat was opened from); ⋮ has
  *Move to project…*, *Rename*, *Archive* and *Delete*. Templates and the model stay in the **+** menu.

1. Projects tab → **+ New project** (or *New chat* → *New project*).
2. Tap a project: its **project screen** opens. At the top: name, short summary and progress
   ("3 of 12 done"). Below, four tabs:
   - **Tasks**: open tasks and appointments grouped by *Overdue*, *Today*, *Upcoming* and *No date*;
     done items folded at the end. *Add task* and *Plan with AI* (the AI task plan) are at the top.
   - **Chats**: every chat about the project, newest first, and *New chat*.
   - **Mails**: the mails assigned in the mailbox (with *Download content*) and the emails shared into the
     app or imported as `.eml`; *Add* from the mailbox or an `.eml` file.
   - **Files**: the **project page** (summary and description, also used by the AI), the project's
     **notes**, and *Add*: an Outline export.
   - ⋮ at the top: rename, export, archive, delete.
   The bar at the bottom ("Ask or tell the project…") opens the project chat; the 🎤 starts recording.
3. Tap 🎤 and say, for example: *"We're moving on 12 January. Book the van for the 10th at 9,
   call the landlord this week, and the packing list is boxes, tape, labels."*
   When the recording is transcribed it is **sent automatically** (Settings → Projects & reminders).
4. Under the reply, a small green box lists every change (`📅 Book van · Sat 10 Jan 09:00`), followed by
   "Saved in …" and **Undo**. Regenerating, discarding or deleting a reply undoes its changes as well.
5. Later: *"Move the van to 10:30"*, *"Tape is done"*, *"What do I have this week?"*

In a project chat the line under the title names the project (`🚚 Moving ›`): tap it to go to the project screen.
Back from a chat opened on the project screen returns there. The **+** button next to the input opens the chat
menu: camera, photos, files, recording, then *Open project*, *Add task*, *Task plan*, and the chat settings.
A new normal chat shows a small **Today** box (up to three items) above the template chips, and the projects
are offered as chips next to the templates.

Side menu → **Today** shows appointments for today, what is due, what is still open from earlier,
the next 7 days, and tasks without a date, across all projects. Tick items with the large checkboxes. A tap opens a
small editor for corrections. The bar at the bottom opens the **Inbox** project chat (the mic starts recording
right away). Whatever is said there is saved in *Inbox*. It is not yet sorted into other projects.

### Importing emails

- **Share** a mail (or an `.eml` file) from a mail app to MiniiChat. A dialog asks for the project, offers
  *New project from this email* (the subject becomes the title) or *Normal chat* (the mail becomes the draft).
- **Project → Files → Import email** picks an `.eml` or text file directly.
- The mail is saved as a note `✉️ <subject>` in the project folder (`type: email`), then sent in a new project
  chat with the instruction to add all tasks, appointments and deadlines and to update the project summary
  (the project description, at most 5 sentences). Changes show up in the usual change box with Undo.
- Parsing: headers with encoded words, multipart, base64 / quoted-printable, charsets, HTML → text, nested
  forwarded mails. Attachments are listed by name only; long quote chains are cut.

### Reminders

- Appointments with a time: 1 day, 1 hour and 15 minutes before.
- All-day appointments: at 18:00 the evening before and at 08:00 on the day.
- Tasks / to-dos with a date: at 09:00 on the day, or 1 hour before and at their time.
- A different lead time can be said in the chat ("remind me 2 days before" → `remind: [2880]`).
- **Daily overview** at 08:00 ("Today: 09:00 Doctor · ☐ Pay rent · 1 still open"). The time can
  be changed or the overview turned off in Settings.
- Notification buttons: **Done** (tasks), **In 15 min**, **In 1 hour** (snooze).
- Repeating items (`daily | weekly | monthly | yearly`) move on to the next date when ticked off.

Only one alarm is ever scheduled: the next reminder. When it fires, every reminder since the
last check is shown and the next alarm is set. Edits therefore never leave stale alarms behind.
Reminders that are more than 6 hours late (phone was off) are skipped; the Today view still
shows those items.

## Storage (git-friendly)

```
files/wiki/notes/<projectId>.md                 generated hub page (type: project, generated: true)
files/wiki/notes/<id>.md                        project notes: folder "Projects/<title>", project: <projectId>
files/wiki/projects/<projectId>/project.md      title, icon, description
files/wiki/projects/<projectId>/items/<id>.md   one task / appointment / to-do per file
files/wiki/projects/<projectId>/log.md          append-only history of every change
```

Each item file is Markdown with YAML frontmatter (readable with Obsidian Dataview):

```markdown
---
id: A-k3f9a2
project: 3f2a9c1d0b7e4a55
kind: appointment          # appointment | task | todo
title: Book van
status: open               # open | done | cancelled
date: 2027-01-10
time: "09:00"
end: "10:00"
location: Depot
list: Packing              # to-dos only
remind: [1440, 60]         # minutes before; omitted = defaults
repeat: weekly
created: 2026-12-19T10:00:00Z
updated: 2026-12-19T10:00:00Z
source: "chat:<conversationId>/<messageId>"
---
Bring driving licence.
```

Item ids (`T-`, `A-`, `D-` + 6 random characters) are unique without a central counter, so two
devices can add items at the same time. One file per item means that a later git sync only
conflicts when the *same* item is changed in two places.

### The hub page

`notes/<projectId>.md` is **generated** from the items after every change, and never edited.
Its frontmatter flags (`type: project`, `generated: true`, `project: <id>`) mark it:

- In the app the page is read-only. Ticking a checkbox on it ticks the item (each line ends in an
  Obsidian block id `^A-k3f9a2`, hidden in the reading view). Text edits are refused with a
  hint. Renaming the page renames the project.
- The page uses the Obsidian Tasks syntax (`- [ ] Book van 📅 2027-01-10 ⏰ 09:00 ^A-k3f9a2`)
  and links every project note as `[[Title]]`, so it reads well in Obsidian and in every export
  (ZIP, Nextcloud, Outline).
- The Outline export converts Obsidian syntax into Outline's: callouts become `:::info` / `:::tip` /
  `:::warning` notices, block ids and `%% comments %%` are removed, links to blocks become plain note links,
  task emojis become readable dates ("· 14 Jan 2027, 08:00 (done 3 Jan 2027)"), and Dataview/Tasks queries are
  replaced by a short hint.
- **Project → + → Export project** preselects the hub page and all project notes in the export screen.

## How the model changes a project

The model never writes files. In a project chat the system prompt carries:

- the date and time, so that "next Friday" can be resolved,
- every open item with its id, the 15 most recently done ones, and the project's notes (full text
  up to ~12 000 characters, the rest as one-line summaries; less for on-device models),
- the protocol: after a short confirmation, the model appends one block

````
```project-actions
{"actions":[
 {"op":"add","kind":"appointment","title":"Book van","date":"2027-01-10","time":"09:00"},
 {"op":"add","kind":"todo","list":"Packing","title":"Tape"},
 {"op":"update","id":"A-k3f9a2","time":"10:30"},
 {"op":"complete","id":"T-x7p2qm"},
 {"op":"delete","id":"D-a8b9c2"},
 {"op":"project","title":"Moving to Berlin","description":"…"}
]}
```
````

`ProjectActions.apply` validates the block before anything is saved:

- Dates and times are normalised (`2027-1-10`, `10.01.2027`, `9 Uhr`, `9pm`).
- An appointment without a date becomes a task, with a warning on the card.
- Unknown ids are reported and nothing else happens. The same open item is never added twice.
- Every change is stored on the reply as `before`/`after` snapshots, which is how **Undo** and
  **Redo** work.

A plain ` ```json ` fence that contains `"actions"` is accepted too, for models that ignore the
label. A reply that is stopped before it finishes applies nothing.

Saving a project-chat reply to the wiki (**Save to wiki**, or **Accept** on longer documents such
as meeting minutes) files the note under `Projects/<title>` with `project: <id>`. The chat is not
archived and continues.

## Code

| File | Role |
| --- | --- |
| `projects/ProjectModels.kt` | `Project`, `ProjectItem`, `ItemChange` |
| `projects/ProjectFiles.kt` | Markdown/frontmatter encoding, lenient date/time parsing |
| `projects/ProjectStore.kt` | file-backed store (process-wide, shared with the reminder receiver) |
| `projects/ProjectActions.kt` | actions block: extract, validate, apply, undo |
| `projects/ProjectHub.kt` | generated hub page |
| `projects/ProjectPrompt.kt` | project context for the system prompt |
| `projects/Agenda.kt` | Today grouping, repeats, reminder planning, daily overview |
| `projects/Reminders.kt` | AlarmManager, notifications, Done/Snooze, boot receiver |
| `ui/ProjectScreens.kt` | Today screen, item rows, item editor |
| `ui/ProjectHome.kt` | project start screen in the chat, Today box, change box |
| `email/EmailParser.kt` | `.eml` / shared-text parser for the email import |
| `export/OutlineMarkdown.kt` | Obsidian → Outline markdown conversion |

The pure-Kotlin parts have JVM unit tests in `app/src/test/kotlin/com/miniichat/` (`projects/`, `email/`, `export/`).

## Not done yet

- Git sync of `files/wiki` with a repository (the layout is ready for it).
- PC access through Open WebUI: tool, filter and action plugins working on the same files.
