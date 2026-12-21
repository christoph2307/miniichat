# Mail and task plans (1.16)

## Mail accounts

Settings → **Email accounts** (or the account button on the Mail tab):

- **Exchange (EWS)**: on-premises Exchange over Exchange Web Services. Enter the host (`mail.firma.de`) or the full
  `https://…/EWS/Exchange.asmx` URL, user (`DOMAIN\user`, or `user@firma.de`) and password. The app answers whatever
  the server asks for: **NTLMv2** (also inside `Negotiate`, which Windows servers accept) or Basic. Pure Kerberos
  (NTLM disabled by domain policy) cannot work from a phone that is not in the domain; the app says so. Microsoft 365
  (OAuth) is not supported.
- **IMAP**: host, port (993 SSL / 143 STARTTLS), folder (default `INBOX`).

Passwords are stored in encrypted preferences on the phone.

## Mail inbox

The **Mail** tab at the bottom: **Fetch** lists the newest mails with sender, subject and date only. Nothing else is
downloaded. Select mails and **Assign to project**; with "Download content now" (or later from the project's
**Emails** section → *Download*) the whole mail is fetched:

- the mail becomes a note `✉️ <subject>` in the project folder (type `email`),
- attachments are stored as wiki files and embedded (`![[file]]`); text-like attachments (txt, csv, json, xml, html…)
  are also included as text so the AI can read them. PDFs and Office files are stored but not read as text.

Downloaded mails are part of the project's AI context like every other project note.

## Task plan from all sources

Project → **Task plan** → *Generate*. The plan is built from:

| Source | What |
| --- | --- |
| Project | summary and all tasks/to-dos (with their links to Kaneo) |
| Notes | downloaded mails (with attachment text) and other project notes |
| Chats | the last messages of the project's chats |
| Kaneo | live tasks of the linked Kaneo project that are not yet in the app (if reachable) |
| Outline | full-text search for the project title, the best 5 pages (the app's own synced pages excluded) |

The model returns tasks with subtasks, dependencies ("must be finished before" = Kaneo *blocks*), optional hour
estimates, deadlines found in the sources, a priority and the sources it used. Every task is matched against the
existing tasks: **NEW**, **EXISTS** (same task in other wording) or **EXTEND** (exists, but the sources add
information — only the addition is proposed).

The app checks the answer (unknown references, circular parents/dependencies are removed) and computes the
**critical path** over the subtasks (a dependency on a parent means all its subtasks). With a start date and working
hours per day, tasks with estimates get start and due dates on weekdays; deadlines from the sources win.

### Review — nothing happens automatically

All tasks start as *to review*. Accept (✓) or reject (✗) each one (on a parent this includes its subtasks), tap a task
to edit title, description, addition, hours, due date, priority or dependencies.

- **Add to project**: accepted NEW tasks become tasks (subtasks: to-dos in a list named after the parent); EXTEND adds
  the addition to the existing task's notes.
- **Push to Kaneo** (with a confirmation): adds to the project first, then creates the tasks in the linked Kaneo
  project (start/due date, priority), updates extended tasks, and links them with `subtask` (parent → child) and
  `blocks` (dependency → task) relations. Pushed tasks are linked like synced ones, so the next sync does not create
  duplicates, and pushing again only adds what is missing.

Plans are stored per project (`files/plans/<project>.json`) until discarded.

**Ignore**: mails that belong to no project can be selected and *ignored*; they are hidden from the list (and the
Mail badge) and stay hidden after the next fetch.
