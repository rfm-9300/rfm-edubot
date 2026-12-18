---
updated: 2026-12-18
---

# Building: quality checks, non-conformities and hidden works

The **Quality** tab of a project record is where the company inspects its own work and keeps the proof: a check is a list of
points, each answered conform, non-conform or not applicable, with a note and photos, and it is **signed off** when the
inspector is done. A point that is not conform becomes an **issue** (a non-conformity) that someone has to fix by a day. Work
that is about to be covered or closed up is a **hidden work** check, which the system will not let anyone sign off unless it is
all conform and photographed. Everything here needs the Projects **and** the Site issues module (the tab only shows with
`hasModule('site-issues')`). The gate is `DashboardFeature(PROJECTS, SITE_ISSUES)`, but remember that
`DashboardModules.effectiveFor` adds Projects to any company that has *any* building module, so a company with only Site issues
still passes the Projects half. A company with only Clients and Projects does not pass the Site issues half.

## Templates and checks

- A **template** is a list of points a company inspects again and again (the reinforcement before a pour, a waterproofing
  test, a room before painting). It has a name, a **kind**, an optional description ("what it is for") and its points. Each point
  is a sentence, and may be marked **photo required**. Templates belong to the company, not to a project
  (`building.quality_templates`, 200 at most, 100 points each).
- A **check** belongs to a project (`building.quality_checks`, 2,000 at most per project) and has a title, a day, a place, a
  schedule phase, an inspector (an employee), notes, the **template it came from**, and its points. It is numbered per company, `FV-001`,
  `FV-002`… from a sequence (`quality_check_number`), so a number is never reused after a delete.
- **A check keeps its own copy of the points.** Creating a check from a template copies the points (new ids, `PENDING`);
  editing or deleting the template afterwards changes nothing already made. A check can also be made with no template, typing
  the points one by one.
- **Kinds.** `CHECKLIST` is a routine inspection. `HIDDEN_WORK` is the last look at work that will be covered: see the rules
  below. A check made from a template starts with the template's kind and name as title (the form can change both, and so can an
  edit while the check is open).
- **Editing an open check** sends the whole form. A point sent back with its id keeps its answer, its issue and its photos; a
  point without a known id is new, and a point left out is dropped.
- Limits: 100 points per template or check, 300 characters per point; the title is required (`title_required`), a template's
  name too (`name_required`), and a check or template with no points is refused (`items_required`).

## Points and answers

A point's result is `PENDING` (new), `CONFORM`, `NON_CONFORM` or `NOT_APPLICABLE`, with a note of up to 1,000 characters. The page
answers a point with one tap on a chip (`PATCH /quality/checks/{id}/items/{itemId}`): pressing the answer that is already
chosen puts the point back to pending. This quick path is for the phone on site, so it **writes no history entry** and sends no
event; the history says that a check was created, edited, signed off, corrected or deleted, not every tap. An answer is allowed
only while the check is open.

## What stands between a check and its signature (`QualityRules.blockers`)

Sign-off (`POST …/sign-off`) is refused with `409 sign_off_blocked` and a `detail` listing every reason that holds, in this
order, as stable codes the page translates:

| Code | Holds when |
|---|---|
| `no_items` | the check has no points |
| `pending_items` | a point is still pending |
| `non_conformity_missing` | a non-conform point has no (live) issue raised from it |
| `photo_missing` | a point marked *photo required* is answered (not N/A, not pending) and has no photo, **or** the check is hidden work and has no photo at all |
| `hidden_work_not_conform` | the check is hidden work and any point is non-conform |

The Quality drawer shows the same list under "Before it can be signed off" and disables **Sign off** (with the reasons in its
title) until it is empty, then says "Every point is answered. This check can be signed off." The server stays the judge: the
page's list is the `blockers` of the `CheckDto` it was sent, and a signed-off check has none.

Two things worth knowing: the **hidden-work photo rule applies from the start**, so an unanswered hidden-work check reports
`pending_items` *and* `photo_missing`; and a *photo required* point that is N/A or pending doesn't count as missing its photo.

## Locked once signed off, changed only by a correction

A signed-off check can't be edited, answered or deleted (`409 signed_off`; delete is `409 signed_off` too: the signature and
the answers are the record). The only change is a **correction** (`POST …/correct`): a reason of up to 500 characters
(`reason_required`, `reason_too_long`), and the points whose answer or note changes (`items`, nothing changes → `nothing_to_correct`,
a target of `PENDING` is refused with `invalid_result`). Every correction is kept on the check: who, when, why, and what changed
(`from` → `to` per point, or "the note changed"), 100 corrections at most (`too_many_corrections`). A corrected check carries a
**Corrected** mark in the list and the drawer.

A correction is re-checked against the rules in `corrected` mode: it can't leave the check breaking the photo rule or the
covered-work rule (a hidden-work check can't be corrected to have a non-conform point: `409 correction_blocked` with the codes in
`detail`), but it **skips** `pending_items` (a correction never allows pending) and `non_conformity_missing` (a point can turn
non-conform before its issue is raised, and the issue is raised straight afterwards, which is allowed on a signed-off check).

## Non-conformities are issues

`POST …/items/{itemId}/issue` raises an **issue** ([building-projects](building-projects.md), the Issues tab) from a non-conform
point, through `SiteIssueService.create(…, from = CheckRef)`; the issue keeps `checkId`, `checkItemId` and the check's number and
title, and the point keeps the issue's id. The request needs:

- an **owner**, an employee or a supplier (`owner_required`: the issue has to have someone who fixes it),
- a **due day** (`due_date_required`),
- optionally a title (the words of the point are used) and a description (the point's note), and a priority (Medium by default).

Refusals: the point isn't non-conform (`409 item_not_non_conform`), it already has a live issue (`409 item_has_issue`). It is
allowed on a **signed-off** check. The issue then lives its own life (start fixing, mark fixed, close, overdue) on the Issues
tab and page; the Quality drawer shows it next to the point as a chip (status, number, owner, due day) that opens it, and the
issue's drawer shows "Raised from FV-001 · title", which opens the check. If the issue is deleted, the point is a non-conformity
without an issue again, and the sign-off rule `non_conformity_missing` holds again for an open check.

## Photos as evidence

A project photo can be attached to a check, or to one of its points (`SitePhoto.checkId`, `checkItemId`; the Quality drawer's
"Add photos" buttons, one under every point and one for the check as a whole). They are **not shared with the client by default**
(`shared=false`, the client page only shows photos the team marked). `CheckDto.photos` is the standard `PhotoDto`, so the
drawer reuses the photo grid and viewer of the project's Photos tab. A photo of a **signed-off** check can't be deleted
(`409 check_signed_off`, "This photo is evidence of a signed-off check and can't be deleted"), because deleting it would
quietly undo the proof the signature rested on. Deleting an **open** check leaves its photos in the project's gallery (they are
detached from the check) and the issues raised from it stay too; deleting the project removes its checks, photos and issues with
it (the cascade in `ProjectService`).

## Events, activity and agents

- History events: `quality_check.created`, `.updated`, `.deleted`. They appear in the Activity page ("Quality check FV-001 ·
  title", verbs Created / Edited / Deleted, the project under it) and open the check.
- Events an agent can listen to: `quality_check.signed_off` (verb "Signed off") and `quality_check.corrected` ("Corrected");
  they are in `DomainEventTypes.specs`, which is what makes an event dispatchable.
- The subject type is `quality_check` (module Site issues, `AGENT_SUBJECT_MODULES`), with the root variable `check`: id,
  number, title, kind, status, day, location, inspector name and phone, counts of points, conform, non-conform, not applicable,
  pending, open non-conformities, who signed off, and the number of corrections. The client of the project is the subject's
  client. Labels for these live in `app.agents.vars`, `.events` and `.entities`.
- No bell notification is raised: the non-conformity's issue is what someone has to follow, and it already shows on the Issues
  page as overdue when it is.

## API

All under `/app/api/building`, behind `QualityRoutes` (`DashboardFeature(PROJECTS, SITE_ISSUES)`):

| Route | |
|---|---|
| `GET`, `POST /quality/templates` | the company's templates; create one |
| `PATCH`, `DELETE /quality/templates/{id}` | change or delete a template (checks made from it keep their points) |
| `GET`, `POST /projects/{id}/quality` | the project's checks with `open`, `signedOff` and `openNonConformities`; create a check (`templateId` optional, copies its points) |
| `GET`, `PATCH`, `DELETE /quality/checks/{id}` | a check; `PATCH` while open (title, kind, day, place, inspector, notes, points); delete while open |
| `PATCH /quality/checks/{id}/items/{itemId}` | answer a point: `result` and/or `note` (the phone's quick path, no history) |
| `POST /quality/checks/{id}/sign-off` | sign off, or `409 sign_off_blocked` with `detail` |
| `POST /quality/checks/{id}/correct` | `reason` and `items`; `409 correction_blocked` with `detail` |
| `POST /quality/checks/{id}/items/{itemId}/issue` | raise a non-conformity (201, answers the check) |

Every check route answers a `CheckDto`: the facts, the points with their `issueId` and the issue's status, number, owner and due
day, the photos, the corrections, and the `blockers` that hold now (empty once signed off). The tests are `QualityApiTest` (HTTP, 10) and `QualityRulesTest`
(the rules on their own, 4).

## On the page

`app/quality.js` (every name starts `qc`/`QC_`) draws the tab (KPIs: open checks, open non-conformities, conformity as the share
of conform among the answered points; then the list), the check drawer, the new-check, correction and non-conformity forms, and
the templates manager. `projects.js` adds the tab after Issues and the "New check" and "Templates" actions; `site-issues.js` shows
"Raised from"; `app.js` opens a check from the activity log or an agent's run (`AGENT_SUBJECT_OPENERS.quality_check`).

- **The list** is a `.tbl--stack` table: Check (title over number · place · inspector), Date (with "Signed …"), **Status** (the
  status, *Hidden work* and *Corrected* pills stacked in `.tbl__pills`), Result ("3 of 5 conform" over "1 non-conform · 1 not
  applicable"). A red left edge marks a check with an open non-conformity, a green one a signed-off check. The status pills are
  in their own cell rather than in a `.tbl__aside`, because there can be three of them and the aside doesn't wrap (see gotchas).
- **The drawer** shows the facts (with the **Number**, which is the only place to read it when the drawer has a trail, as the
  trail replaces the eyebrow), the blockers or the "locked" hint, the points (answer chips `[data-qc-answer]` coloured by
  result, the note saved on change, photos, the non-conformity chip or the "Raise a non-conformity" button) and the corrections
  as a worklist. The foot is Delete / Edit / Sign off while open and Correct once signed. Answers are saved one after another
  through a promise chain so quick taps can't cross.
- **Forms.** The points editor is the shared `.list-editor` (Enter adds the next point, "Photo" toggles *photo required*) and
  always starts with one empty row. The new-check form fills its points, kind and title from a template when one is chosen.

## Gotchas found building it

- `.tbl__aside` is for **one** status pill: it never wraps (`white-space: nowrap`, `flex: none`) and is hidden on desktop. Three
  pills in it squeezed the title to a few pixels on a phone and broke it letter by letter. Several pills go in their own
  labelled cell in `.tbl__pills`.
- A test of "403 without the module" must use a company with Clients + Projects and one with Clients + Quotes: any company
  with a building module gets Projects added, so Projects alone doesn't prove anything.
- JUnit 5 silently skips a test function that returns a value: compare the number of `@Test` with the `tests=` count.
- `photoGridHtml(photos, { flags: false })` hides the "team only" mark: on a check every photo is team-only, so the mark would
  say nothing.

## Not done yet

The five-whys and effectiveness check on a non-conformity, customer complaints, internal audits and the management-system
documents, a PDF of a signed-off check to send to the client, a library of ready-made templates (the company writes its own),
and recurring checks planned by date from the schedule.
