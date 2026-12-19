---
updated: 2026-12-18
---

# Building: snag lists (walkthroughs)

The **Snag lists** tab of a project record is where the company walks the finished work and lists what is left to fix. A
**walkthrough** is one such visit: a title, a day, who took part, notes, and a list of **items**. Its items are the project's
existing **issues** ([building-projects](building-projects.md#issues-and-change-orders)): the same number, owner (an employee or a
supplier), due day, photos, history and supplier link, so a supplier fixes a snag from the link they already have and nothing is
typed twice. Two things are new on an issue: the **list** it is on, and a **critical** flag, for an item that has to be closed
before the work is handed over. Everything here needs the Projects **and** the Site issues module (the tab shows with
`hasModule('site-issues')`; the gate is `DashboardFeature(PROJECTS, SITE_ISSUES)`, the same as [quality](building-quality.md)).

## Two kinds of list

- **Internal** is the team's own. It is never shown to the client and has no page of its own.
- **Joint** is the list agreed with the client on a visit made together. The team can put it on **a page of its own link**
  (below), where the client follows each item and says whether a fix is right.

The kind is chosen when the list is made and **cannot change** (`409 kind_locked`): turning an internal list into a joint one
would show the client items the team wrote for itself. To agree an internal item with the client, put the issue on a joint list
(an item is on one list, so it leaves the other).

A list is numbered per company, `VS-001`, `VS-002`… from a sequence (`walkthrough_number`), so a number is never reused. Its day
defaults to today in the company's zone. Limits: the title (required) 160 characters, who took part 1,000, notes 4,000.

## Items are issues

- An issue carries `walkthroughId` (one list, or none) and `critical`. The issue form has a **Snag list** select (shown when the
  project has any) and a **Critical** checkbox; the form opened from a list's "Add item" starts on that list and offers
  **Save and add another**, which keeps the form open for the next item.
- **Adding existing issues** (`POST /walkthroughs/{id}/items`) moves them onto the list: what the site director found before the
  visit, or what was agreed from the internal list. At most 200 at once; every id must be one of the project's issues
  (`issue_not_found`, and then nothing moves); an issue already on the list is not counted. The team is asked to confirm when the
  list is already shared, because the items and their photos become visible to the client.
- **Deleting a list keeps its items**: they stay on the project as ordinary issues (`detachWalkthrough`). Deleting the project
  deletes its lists with the rest. An issue edit that leaves `walkthroughId` out keeps the list; a blank takes it off; a list of
  another project is refused (`walkthrough_not_found`).
- **Critical blocks until it is closed.** `SiteIssue.blocksHandover` is `critical && status != CLOSED`, so a critical item that
  is *fixed* still blocks until someone checks it. The project's list of lists carries `criticalOpen`, every such item of the
  project, on a list or not, which is what the handover reads.

## What a list counts (`WalkthroughCounts`)

Nothing about a list's progress is stored, so it cannot drift from the issues. `total`, `open` (open or being fixed), `fixed`
(resolved, waiting for a check), `closed`, `criticalOpen`, `overdue` (open items past their day) and `done` (**at least one item
and every one closed**; an empty list is not done) are computed from the items each time, in the list, the detail and the PDF.

## The client's page (joint lists only)

`POST /walkthroughs/{id}/share` turns it on: a secret token (32 random bytes, base64url) is stored on the list
(`clientToken`, a unique partial index) and the page is `/app/share/snags/{token}`, under `/app` like the other link pages, with no
sign-in. Turning it on twice finds it on (the same token); **a new link** (`…/share/rotate`) ends the old address; `DELETE
…/share` turns it off. A list that is internal answers `409 internal_list`, rotating a list that isn't shared `409 not_shared`.
The page works only while the company is **active**, the list is a joint one and still shared, and its project exists; any
other case is a plain 404, so a made-up token learns nothing.

**What the client sees**: the company's name and logo, the project (number, name, address), the list's number, title and day,
how many items are closed, and for each item its number, title, description, place, due day, whether it is overdue, how it
stands, its **photos** and their own last answer. **What they never see**: who is to fix an item, its priority, whether it is
critical, the item's history (what the team wrote), the participants and notes of the list, or any other list or project.
`SharedSnagDto` is built field by field, not from the team's DTO, and the tests assert the absence of every team-side field.

**What they can do**, item by item, in the name they type (at least two characters):

| Answer | Allowed when | Result |
|---|---|---|
| **It is right** (`ACCEPT`) | the item is *fixed* (`RESOLVED`) | closes it |
| **Still wrong** (`REOPEN`) | it is *fixed*, **or already closed** (a client may take back what they or the team closed) | opens it again, with a **reason that is required** (`note_required`) |

Anything else is `409 invalid_transition` (an item still to do can't be accepted), and an item that is not on that list is a 404.
An accepted or reopened item records, in the issue's history, **who** (the typed name), **how** (`DecidedVia.CLIENT_LINK`) and
**from where** (the first `X-Forwarded-For` address and the device, like the supplier's and the change order's answers); the
team sees all three on the issue, never the client. Each answer also writes `site_issue.status_changed` (actor type `CLIENT`, with
the typed name and `via`), and raises a **bell notification** for the whole team, `site_issue_client`, with the item, the
project, the list and `ACCEPTED` or `REOPENED`; opening it goes to the Issues page. The client's answer shows on the page
**only while it is the last thing that happened to the item**: once the team moves the item on, the page shows its state again.
The page keeps the typed name on the device (local storage) for the next answer.

**Photos**: the page shows every photo of an item on the list. Photos of an issue are *team-only* by default (they never reach
the project's own client page), but an item on a shared list is by definition something the team has chosen to show the client,
so its photos show too; `…/photos/{id}` serves a photo only if its issue is on that list. The share panel and the confirm when
items join a shared list say so in plain words, and so does the issue itself: `IssueDto.walkthroughShared` is true for an item on a
list whose page is on, and then its drawer drops the *Internal* mark from the photos (it would say they are hidden) and adds a line that
the client sees them, and the issue form's photo note follows the list chosen in it.

Turning it on, renewing it and turning it off are recorded as `project.snags_share_changed` on the **project's** timeline (a
history-only event with an `action` of `on`, `rotated` or `off`; the activity log's row says "Shared a snag list with the client",
and so on). Deleting a shared list logs `off`. It is deliberately **not** a new subject type: a subject type has to be wired into
the activity log's openers, the agents' labels and the catalogs, which a share toggle doesn't earn.

## PDF and workbook

`GET /walkthroughs/{id}/pdf` (inline) and `…/xlsx` (a download), in the company's language (`BuildingCopy`, three languages):

- an **internal** list's PDF and workbook are the full record: reference, item, place, **who is to fix it**, priority and a
  *critical* mark, due day, status (and, in the workbook, the kind, the day it was fixed and the day it was closed);
- a **joint** list's are **client-shaped**, the same as the page: reference, item, place, due day and status, with no assignee,
  priority or critical column, and the PDF ends with two signature boxes for the visit. The client's own copy is
  `/app/share/snags/{token}/pdf`, and the team's route for a joint list produces the same document.
- The summary line counts the items by state, and an empty list still exports (the PDF says there is nothing on it, the workbook
  has only its header row).

## API

All under `/app/api/building`, behind `WalkthroughRoutes`:

| Route | |
|---|---|
| `GET /projects/{id}/walkthroughs` | the project's lists, newest visit first, each with its counts; and `criticalOpen`, the critical items not closed |
| `POST /projects/{id}/walkthroughs` | make a list (201): `kind`, `title`, `date`, `participants`, `notes`; answers the detail |
| `GET`, `PATCH`, `DELETE /walkthroughs/{id}` | the detail (the items, the page's token and the client's name and phone for a joint list); edit (a field left out stays, a blank clears it); delete (the items stay) |
| `POST /walkthroughs/{id}/items` | `{issueIds}`: put issues of the project on the list; answers `{moved, walkthrough}` |
| `POST /walkthroughs/{id}/share`, `POST …/share/rotate`, `DELETE …/share` | the client's page: on, a new link, off (all answer the detail) |
| `GET /walkthroughs/{id}/pdf`, `GET …/xlsx` | the exports |

The client's routes are in `SnagShareRoutes`: `GET /app/share/snags/{token}` (the page), `…/data`, `POST …/decision`
(`{issueId, decision: ACCEPT | REOPEN, name, note}`; answers the page as it now stands), `…/photos/{id}?size=thumb`, `…/pdf` and
`…/logo`. A refusal is an `ErrorBody` with a stable code the pages translate: `title_required`, `title_too_long`, `invalid_kind`,
`invalid_date`, `date_required`, `participants_too_long`, `notes_too_long`, `kind_locked`, `internal_list`, `not_shared`,
`issue_not_found`, `no_items`, `too_many_items`; on a link `name_required`, `name_too_long`, `note_required`, `note_too_long`,
`invalid_decision`, `invalid_transition`. A project of another company is a 404 on create (the route looks it up first, the way
the quality route does), not the service's `project_not_found`.

A joint list's detail also carries the project client's name and phone (`clientName`, `clientPhone`, the way a change order's does), so
the share panel can offer WhatsApp straight to them; the list of lists leaves them out.

The tests are `WalkthroughApiTest` (HTTP, 9: access and input, numbering and counts, editing, adding items and deleting, the
share lifecycle and what the page hides, the client's answers with their proof, the photos, the exports) and
`WalkthroughCountsTest` (the counting rules on their own, 5).

## On the page

`app/snags.js` (every name starts `sg`) draws the tab (KPIs: lists, what is left to fix, critical items; the **critical items
not closed** as a worklist; then the table of lists with the kind, "3 of 5 closed" and the state, shared and critical pills),
the list's drawer (counts, the items with the client's last word and a **Validate** button on a fixed one, PDF and Excel, the
client's page panel with copy, WhatsApp to the project's client, a new link and stop sharing), and the new-list, add-existing and
edit forms. `projects.js` adds the tab after Quality and the "New walkthrough" action; `site-issues.js` has the list select, the
critical checkbox, the critical pill on rows and in the drawer, the list link ("opens the list unless the trail already goes
there") and the client's steps in an issue's history; `activity.js` and `notifications.js` have the new verbs and the bell line.

- **Reopening an issue now asks why.** From a *fixed* or *closed* issue the team's "Reopen" opens an inline note (optional) that is
  kept in the history; before, it reopened on a click and the supplier had to guess what was wrong.
- **The client's page** is `share/snags.html` + `share/snags.js` (the same shell as the change-order page, loaded from
  `/app/share/assets/snags.js`): a progress figure and bar, one name field, the items with their photos (a viewer dialog opens
  them), "It is right" and "Still wrong" per item (the reason box appears only for the latter), and a filter for what waits for
  their check. Its strings are `share.snags.*` in the three catalogs, and the page is in the company's language.

## Gotchas found building it

- The domain event log reads **newest first**. A test that expects the order things happened in has it backwards.
- The project record's tab keeps what it fetched, so a count older than the record is possible. The lists come with the record
  (`loadProjectRecord` fetches them and `sgAdopt` stores them), so opening or returning to a project always shows them fresh; only a
  write made while the record stays open needs `sgRefresh`.
- `.tbl__aside` only shows in a phone's stacked card, as a copy of the status. Anything of its own (the *critical* pill) goes in a cell:
  the Priority cell's `.tbl__pills`.
- A `.btn` set `display` and so ignored the `hidden` attribute, which left the client page showing every step of its answer at once.
  `.btn[hidden] { display: none; }` is now in the shared stylesheet.
- A form with two submit buttons ("Save" and "Save and add another") must disable **all** of them while it saves:
  `$('button[type=submit]')` finds only the first. "Add another" resets the same form instead of opening a new one, because a
  form opened from inside the drawer would sit outside the drawer's trail and its Close would go nowhere.
- Until the project's lists have loaded, a new item started from a list's "Add item" must still go on that list: the form sends
  the list it was opened on unless the project was changed meanwhile.
- A fixed critical item still blocks the handover. Treating "resolved" as done would let a handover close over work nobody checked.
- A test of "403 without the module" needs a company with Clients + Projects (no Site issues) and one with Clients + Quotes: any
  company with a building module gets Projects added, so Projects alone proves nothing.

## Not done yet

A Word export, a pin on the drawing plan ("place on the plan" needs the drawing viewer), a specialty field and handing each
trade its own part of the list, photos inside the PDF, emailing the client's link (copy, WhatsApp and open exist; the email
button needs its own kind in the share-email flow), and a signature captured on the page. The handover record and the final
dossier ([building-handover](building-handover.md)) read `criticalOpen`: a critical item not closed stops the signing.
