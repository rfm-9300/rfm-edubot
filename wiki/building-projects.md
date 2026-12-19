---
updated: 2026-12-18
---

# Building: projects and their progress

The opt-in category for construction and renovation companies: **Projects**, **Site diary**,
**Issues**, **Change orders** and **Measurements**, a Projects card on Home, the pages the client and
suppliers open from links, and **My sites** on a site manager's own sign-in. Phase 1 is PR #88
(2026-10-20); phase 2 (events for agents, change approval by link, the retention, PDFs, job costing,
client updates, My sites) is PR #89 (2026-10-21). The third parties' round (2026-11-20) makes the
client's page a portal (what waits for their answer, the changes decided, the budget when the team
shows it), lets the client approve or dispute measurements, gives suppliers a link to their issues,
prints change orders, and keeps where every answer from a link came from; who did what is the
[activity log](activity-log.md). On 2026-12-17 a project gained a **plan of activities** with a critical path, a
baseline and import from a spreadsheet or a project file ([below](#schedule-and-critical-path)), and the same day **tasks** (what each person owes
it, escalated when late) and **meeting minutes** whose decisions become tasks ([below](#tasks-and-meetings)); on 2026-12-18 it gained
**quality checks**, with non-conformities and hidden works that can't be signed off unless they are conform and photographed
([building-quality](building-quality.md)), and **snag lists** (walkthroughs whose items are the project's issues, with a page for
the client on a joint list: [building-snag-lists](building-snag-lists.md)), then **handover records** signed on the screen and the
**final dossier** of papers ([building-handover](building-handover.md)). The plan, with the market research behind it
(Procore, Buildertrend, Fieldwire, JobTread, CompanyCam, Raken, and the Portuguese and Spanish tools
built around autos de medição and certificaciones), is [`docs/plan-building.md`](../docs/plan-building.md);
the structure and diagrams are in [`docs/architecture.md` → Building](../docs/architecture.md#building).

## Modules and where the code is

| Module | Page | Brings |
|---|---|---|
| `projects` | Projects: list, timeline, record with phases, contract, photos and the client's link | — |
| `site-diary` | Site diary | `projects` |
| `site-issues` | Issues | `projects` |
| `change-orders` | Change orders | `projects` |
| `measurements` | Measurements | `projects` |

- All five are opt-in (`DashboardModules.optIn`), so no company gets them with the legacy full
  catalog: a clinic must not find site diaries in its menu. Each page brings `projects`
  (`effectiveFor`), and the route audit's `without()` drops the four pages when it turns `projects` off.
  Measurements don't bring invoices: a company may bill elsewhere, and invoicing a measurement nests
  the `invoices` gate.
- Backend, as [dashboard-api.md](dashboard-api.md) lays out: `building/` holds the models,
  repositories, the progress and measurement math, the drafts and the services (`ProjectService`,
  `SitePhotoService`, `SiteDiaryService`, `SiteIssueService`, `ChangeOrderService`,
  `MeasurementService`, `ProjectCostsService`, `ProjectReportService`, `ScheduleService`, `TaskService`, `MeetingService`, `SupplierDocumentService`, `QualityService` (with `QualityRules`), `WalkthroughService` (with `WalkthroughCounts`), `HandoverService` and `DossierService` (with `DossierZip`), `ProcurementService` (with `ProcurementRules`), `BuildingDocuments`
  over `BuildingPdf`), the events (`BuildingEvents`, `ProjectHealthWatch`, `ScheduleWatch`, `TaskWatch`, `SupplierDocumentWatch`, `PurchaseOrderWatch`, `PurchaseDeadlineWatch`), and imports nothing from Ktor's
  server (`ArchitectureBoundariesTest`). `building/api/` has the requests, DTOs and views;
  `dashboard/building/` the fourteen features (`ProjectReportRoutes` is the sixth, `ScheduleRoutes` the seventh, `TaskRoutes` the eighth, `SupplierDocumentRoutes` the ninth, which is purchasing's: [building-purchasing](building-purchasing.md), `QualityRoutes` the tenth: [building-quality](building-quality.md), `ProcurementRoutes` the eleventh: [building-procurement](building-procurement.md), `WalkthroughRoutes` the twelfth: [building-snag-lists](building-snag-lists.md), and `HandoverRoutes` and `DossierRoutes` the thirteenth and fourteenth: [building-handover](building-handover.md)), the pages opened from
  links (`ProjectShareRoutes`, `ChangeApprovalRoutes`, `MeasurementApprovalRoutes`, `SupplierIssueRoutes`, `SnagShareRoutes`)
  and My sites (`MySitesRoutes`); Home's card is `dashboard/overview/ProjectsOverview.kt`.
- Frontend: `building.js` (what the pages share: labels and pills, the progress bar and the timeline,
  the project picker, shrinking, uploading and viewing photos, the nav counts), `projects.js`, `schedule.js`
  (the Activities tab), `tasks.js` (the Tasks and Meetings tabs), `supplier-documents.js` (a supplier's Documents tab, hosted by `payees.js`), `quality.js` (the Quality tab, `qc` names), `snags.js` (the Snag lists tab, `sg` names), `handover.js` and `dossier.js` (the Handover tab, `ho` and `dz` names), `procurement.js` (the Purchasing tab, `prc` names), `forecast.js` (the forecast panel and form of the Costs tab, helpers start `fc`), `site-diary.js`, `site-issues.js`, `change-orders.js`, `measurements.js`, `my-sites.js`
  ([dashboard-frontend.md](dashboard-frontend.md)); the link pages are `share/index.html` + `share/share.js`
  (the project), `share/change.*`, `share/measurement.*`, `share/snags.*` (a joint snag list's) and `share/issues.*` (the supplier's, which loads
  `admin/common.js` for `shrinkPhoto`). The components are in
  [`design-system/components.md`](../design-system/components.md) → Building.
- Collections, all in the data database with `tenantId`: `building.projects`, `building.site_logs`,
  `building.photos`, `building.issues`, `building.change_orders`, `building.measurements`,
  `building.reports`, `building.supplier_links`, `building.schedules`, `building.tasks`, `building.meetings`, `building.supplier_documents`, `building.quality_templates`, `building.quality_checks`, `building.walkthroughs`, `building.handovers`, `building.dossier_items`. Numbers come from `crm.sequences`:
  projects `OB-001`, issues `OC-001`, change orders `TM-001`, tasks `TF-001`, meeting minutes `AT-001`, quality checks `FV-001`, snag lists `VS-001`, handover records `AR-001`; measurements are numbered per project.

## Progress against the plan (`ProjectProgress`)

- A project's progress is its phases' progress weighted by the weight typed on a phase, else its
  planned days. Without phases it is the percentage typed on the project.
- The plan is read **as of the end of yesterday**: progress is reported at the end of a working day,
  so a phase that starts today isn't behind yet. A phase's plan goes linearly from 0% the day before
  its start to 100% at the end of its last day.
- **Days ahead or behind** are earned schedule: the day the plan reached the progress made, less the
  end of yesterday. Where the plan is flat (before the start, between phases, after the end) the
  nearest day counts, so a project waiting for its start isn't "ahead".
- **Health** of an active project: delayed once its revised end (planned end plus the days approved
  changes add) has passed, or when it is more than the larger of 7 days and 10% of its duration
  behind; at risk past the larger of 2 days and 3%, or when any phase is late (past its end, or 20
  points behind its own plan). A finished project (100%) is on track whatever the dates.
- Changing a project to active stamps its actual start with today, and to completed its actual end,
  unless the form gives the day: a project entered while it already runs keeps the day it really
  started (found in the walkthrough, where every seeded project otherwise started "today").
- The Projects timeline draws each project's plan, planned start to revised end, which progress and
  today are read against; a finished project's bar is the time it took. Mixing the actual start with the
  planned end drew a project that started after its planned end as a sliver.
- These thresholds are product choices, not industry standards: change them in one place and the
  pages, Home and the client's page follow.

## Schedule and critical path

The **Activities** tab of a project holds its plan: activities with a length in working days, the activities each
one follows, a working calendar, a baseline to hold the plan to, progress by activity and by zone, and the
critical path worked out from all of it. It sits beside **Schedule** (the phases): phases are the few big
stages the client sees; activities are the plan the site manager runs, up to 2,000 per project. The two stay
connected: an activity can feed a phase, and the phase's progress then follows its activities.

- **Computed, never stored.** A plan stores what was typed (lengths, links, the calendar, constraints) and what
  was done (progress, actual days, the baseline). Every date, float and critical flag is worked out on read by
  `ScheduleEngine`, and every write answers with the recomputed plan, so the page never holds a stale date.
- **Working days on an axis** (`WorkAxis`): dates map to integers that count only the days worked, so a weekend
  or a holiday inside an activity costs nothing and every link is plain integer arithmetic. A length of 0 is a
  **milestone**: it sits on the day the work before it ends, and a finish-to-start link into one doesn't add the
  day it adds into other work.
- **Links** are finish-to-start, start-to-start, finish-to-finish and start-to-finish with a lag (negative lets
  work overlap), typed as text (`3`, `5SS+2`, `4FF-1`; the Portuguese and Spanish names of the types read too,
  `PredecessorText`). Links that loop are refused with the activities of the loop (`cycle`, 409).
- **Planned versus running.** While a project runs (active or on hold) work that hasn't started can't be placed
  before today: the plan is a forecast. A project still being planned shows its plan as written.
- **Work done is taken as it happened.** A started activity keeps its start; what is left of an in-progress one
  starts no earlier than today and no earlier than what it follows allows (*retained logic*: reporting work
  ahead of its predecessors doesn't pull the end forward, which a first version got wrong); a finished one keeps
  the days it really took. The first report stamps the actual start with today; reaching 100% stamps the finish.
- **Progress by zone** (floor by floor, block by block): the activity's progress is the average of its zones, and
  the plan's progress weighs each activity by its days. Phases fed by activities are updated in the same write.
- **Baseline.** Fixing it copies every activity's dates; it is compared with, never planned from, and the
  variance is shown in working days per activity and for the end. An activity added afterwards has none.
  Clearing or fixing a new one is a separate, confirmed action.
- **Purchase deadline.** An activity with a supplier and a lead time shows the last day to award it: its latest
  start less the lead days, so a delay shows whether there is still time to order. A purchasing package can supply the
  activity ([building-procurement](building-procurement.md#linked-to-the-plan-purchasedeadlinewatch)): the Purchasing tab then
  shows that day on the package and an hourly watch tells the admins when it is fewer than ten days away or has passed.
- **Files.** Import reads a workbook (one activity per row, a header row, columns by name in Portuguese, Spanish
  or English) or an MS Project XML (`.mpp` binaries aren't read: save as XML). *Replace* keeps, by code, what
  the file can't carry: the phase, the people, the baseline, the progress when the file doesn't say, and the
  zones and actual days when the file only repeats the progress they add up to. *Append* refuses a code that is
  taken. A row's error is a language-neutral code (`row_invalid_duration` with the row as detail) that the
  page words. Export writes the same two formats; the XML groups activities under their group's summary task,
  so a round trip reorders the plan by group. The writer was built from the schema and tested only against its
  own reader and hand-written files, not against the application itself.
- **The watch** (`ScheduleWatch`, hourly on a lease, `building-schedule-watch`): for each active project with a
  baseline, critical activities more than 2 working days behind it are announced once as
  `project.critical_delayed` (with the largest delay and the codes). What it announced is kept on the plan
  (`watchedLate`, written without a new version), so the same delay isn't repeated, and one that clears and returns
  is announced again.
- **Code.** `building/model/ScheduleModels.kt` (the plan, activity, link, calendar), `WorkAxis`, `ScheduleEngine`,
  `ScheduleService` (`edit` retries on the plan's `version`, like projects), `ScheduleRepository`
  (`building.schedules`, unique on tenant and project), `ScheduleDrafts`, `ScheduleExchange` over `office/`
  (`Xlsx` and `XmlSupport`: a minimal OOXML and XML reader and writer, nothing from outside the JDK);
  `building/api/ScheduleApi.kt`, `dashboard/building/ScheduleRoutes.kt` under
  `/app/api/building/projects/{id}/schedule`; the page is `schedule.js`, whose names start with `plan`
  because `activity.js` already owns `ACT` and `activity*`.
- **Gotchas found building it.** A form sends a blank code for "automatic": treat blank as absent, not invalid.
  A `type="date"` input fires `change` for every valid intermediate while typing (year 2, 20, 202, 2026), so a
  list built from it must wait for a plausible year. A local `t = key => ...` helper in a script that drops
  `params` shows `{n}` in a title and nobody notices until that path runs. An `Element` extension named
  `localName` is shadowed by the member and silently never called (`elementName`).

## Tasks and meetings

The **Tasks** tab of a project holds what people owe it, and the **Meetings** tab the minutes of its meetings. A task has a
title, notes, an owner (an employee), a due day, a priority (critical, high, normal) and a status (open, done), and is
numbered per company (`TF-001`). Minutes have a date, a place, attendees, the points discussed, decisions and notes
(`AT-001`). A decision becomes a task with one request, and the minutes keep which task it became.

- **Late is two things.** A task is *overdue* from the day after its due day: a pill and a red edge in the list, and
  `daysLate` in calendar days. The **watch** counts *working days*, so a weekend or a holiday inside the delay costs nothing.
- **The watch** (`TaskWatch`, hourly on a lease, `building-task-watch`, first look six minutes after the app starts) looks
  at the open tasks of planning and active projects, with each project's own working calendar (the plan's calendar, else
  Monday to Friday; `WorkAxis`). From **one** working day late it appends `task.overdue`; from **two**
  (`ESCALATE_AFTER_DAYS`) it appends `task.escalated` and notifies the company's admins (`task_escalated` in the bell,
  which opens the project on its Tasks tab). A first look at a task already two days late announces both. The company's
  admins stand in for the director: there is no director role to configure.
- **Each step happens once.** `chased` on the task (0, 1, 2) records how far the watch went, and `markChased` is a
  compare-and-set that also guards the status and the due day, so two instances or a concurrent edit can't repeat or
  misplace an announcement. Completing, reopening and moving the due day reset it: a task that is late again is announced again.
- **Decision to task** (`POST /building/meetings/{id}/decisions/{decisionId}/task`; owner, day, priority and title are
  optional): the title is the decision's words, cut to 160 characters with "…" and then the whole text goes to the notes.
  A decision whose task still exists answers 409 `decision_has_task` (with the task's number); deleting the task frees the
  decision; deleting the minutes keeps their tasks but detaches them. The link is written with a guarded replace on the
  minutes' `updatedAt`, and if the minutes changed meanwhile the task just created is deleted and the answer is 409 `conflict`.
- **Editing minutes keeps tasks** as long as the client sends a decision's `id` back (the page does); rewording one keeps
  its task, and a decision left out of an edit loses its link, not its task. Blank points and decisions are dropped.
  Editing is a guarded replace too (409 `conflict`); an edit that changes nothing writes nothing and appends no event.
- **Events.** `task.created`, `.completed`, `.overdue` and `.escalated` are the ones an agent can listen to (subject
  `project_task`, with the `task` variables (number, title, notes, priority, status, due day, `isOverdue`, `daysLate`, owner
  and the owner's phone, the minutes' number) beside the project's and the client's; a project's variables gained
  `openTasks` and `openTasksOverdue`). `task.updated`, `.reopened` and `.deleted` and `meeting.recorded`, `.updated` and
  `.deleted` are history only, and a meeting isn't an agent subject. They name the project and its client, the owner and the
  minutes as related records, so each shows on their timelines.
- **Limits per project:** 2,000 tasks, 1,000 meetings, 40 attendees, 60 points and 40 decisions per meeting; a title or
  place is 160 characters, a point or decision 1,000, notes 4,000.
- **Code.** `building/model/TaskModels.kt`, `TaskRepository.kt` (`building.tasks` and `building.meetings`, in one file),
  `TaskService`, `MeetingService`, `TaskWatch`, `building/api/TaskApi.kt`, `dashboard/building/TaskRoutes.kt` (under
  `/app/api/building/projects/{id}/tasks`, `.../meetings`, `/tasks/{id}` and `/meetings/{id}`); the page is `tasks.js`,
  whose names start with `ptk` (tasks) and `mtg` (meetings). The lists of the project last looked at live in
  `ptkData`, outside the record, because a form that saves closes the drawer and the trail draws the record again: every
  write fetches both lists before it closes, so the record comes back with the change in it.
- **Gotchas found building it.** The first watch announced a task on a Saturday: zero working days late fell through to the
  lowest level (now `days < 1` is skipped). A destructive action inside a form is a plain `.btn--ghost`, the confirm dialog
  carries the danger: `.btn--ghost.btn--danger` gives dark text on a transparent background in the dark theme (the
  activity form had it too). `data-close` buttons (Cancel, ×) dismiss the whole trail; only a save returns to the record
  behind it. Three KPI cells left a hole in the phone grid, so the last one now spans both columns.

## Site diary

- One entry per project and company-local day (unique index), never for a day still to come. A
  second entry for the same day answers `409 day_taken` with the existing entry's id as `detail`, and
  the page opens that one instead.
- An entry can move phases' progress. It records each phase's change (from → to) and keeps the
  first "from" when it is edited again, so the record says where the phase was before that day.
  Phases moved by an entry start on its day, and end on it when they reach 100%.
- `shared` puts the entry (and its photos) on the client's page; entries are internal by default.

## Photos

- The browser shrinks each photo before uploading it: 1600 px JPEG at 0.82 and a 480 px thumbnail
  at 0.72. The server only checks the JPEG signature and the sizes (4 MB, 512 KB) and never decodes
  an image, so no image library is needed in the server image. A photo small enough is its own
  thumbnail. At most 3 000 per project.
- Files live on the PDF volume beside the company's logo,
  `<PDF_STORAGE_PATH>/<slug>/building/<projectId>/`. **They are not in the Mongo backups**, and
  `restore-tenant.sh` restores a company's documents, not its files: backing up that volume is an
  open point ([ops-and-deploy.md](ops-and-deploy.md)). Deleting a project deletes its folder.
- A photo of the site is shared by default; one of an issue stays inside the team, and so does one of a quality check or of
  one of its points (`checkId`, `checkItemId`), which can't be deleted once its check is signed off
  ([building-quality](building-quality.md#photos-as-evidence)). The team's pages
  show photos through `apiBlob` (the token travels in a header, not the URL).

## Issues and change orders

- Issues keep a history of status changes, with an optional note each. `resolvedAt` and `closedAt`
  follow the status, and reopening clears them. One assignee: an employee or a supplier. Overdue means
  open past its due date. An issue can be **raised from a point of a quality check** (a non-conformity): it keeps `checkId`,
  `checkItemId` and the check's number and title, and its drawer says "Raised from" and opens the check. It can also be **an item of a
  snag list** (`walkthroughId`) and **critical** (`critical`, which blocks the handover until it is closed): see
  [building-snag-lists](building-snag-lists.md). Reopening a fixed or closed issue asks for a note (optional), kept in its history.
- Change orders go draft → sent → approved or rejected; only a draft or a sent one can be edited. An
  approved addition's lines are measured like the contract's (line key `co:<changeId>:<index>`), an
  omission lowers the contract's value, and the days move the revised end. An approved change can go
  back to draft only while no measurement measured its lines (`change_measured`), and can't be
  deleted (`change_approved`).

## Measurements (autos de medição)

- A new measurement starts with every billable line (the contract's, then each approved addition's)
  at the quantities the previous one measured to date. Staff type the **quantities to date**; a
  quantity above the contracted one or below the previous measurement's is refused with the line's
  key as `detail`.
- A line's value to date is its whole total once fully done, else quantity × unit price to the cent,
  so rounding never bills more than the line. The period's value is to date minus the previous one;
  the retention percentage is stamped on each measurement when it is made.
- Only one draft at a time (`measurement_open`, its id as `detail`); only the latest can be reopened
  or deleted, and only before it is invoiced.
- **Invoicing** creates an ordinary CRM invoice through `InvoiceService`, for the project's client:
  one line per line billed this period ("Auto n.º 3 · Paredes", in the company's language,
  `BuildingCopy`), and the retention held as a negative line. The measurement is claimed (status
  `INVOICED`) before the invoice is written, so a double click can't bill it twice. Cancelling or
  deleting the invoice frees the measurement (`InvoicedWork`, below) to be invoiced again.
- **A quote is billed once** ([billing-and-pdfs.md](billing-and-pdfs.md)): the first measurement
  marks the project's quote (`crm.quotes.projectId`), after which the quote can't be invoiced or
  turned into a Serviços row (`already_measured`, also in the assistant and the agents' step). A quote
  invoiced or serviced first can't be measured (`quote_billed`). Deleting a project's last measurement
  clears the mark.
- The contract is locked once a measurement exists (`contract_locked`), except its lines'
  descriptions, and a project with measurements can't be deleted (`in_use`): its invoices point at it.
  A project with live purchase orders can't be deleted either (`has_purchases`), nor one with a **signed handover** (`has_handover`): the
  record is the company's proof of what it handed over and when. Its drafts and its final dossier, files included, go with it
  ([building-handover](building-handover.md)).

## The client's page

- `/app/share/{token}`, under `/app` because the production proxy forwards `/app*` as it is. The token
  is 32 random bytes (base64url) on the project, enabled or not; rotating it makes a new one and the
  old link stops working at once.
- It shows the company's name and logo, the project's progress, the updates the team posted, the plan
  moved by approved changes, and only the diary days and photos marked shared. Never issues, notes or
  the team's names. A phase shows as late only on the team's side.
- **What waits for the client** (2026-11-20) comes first: the changes sent and the measurements sent and
  unanswered, each linking to its own page, where the client answers. One decision path, the one already
  guarded; anyone with the project's link can open them, as anyone with an item's link could.
- Below, the changes decided (who, when, days) and, **only when the team turns it on** (`share.showBudget`,
  the share drawer's "Show the budget to the client", `PATCH /building/projects/{id}/share`), the money: the
  contract, approved changes, the current total, what waits for an answer, measured to date, invoiced and paid
  (`ProjectCostsService` without bills or hours). Off by default: the page showed no money until then, and a
  project link travels further than a change's. Each change's own page always shows its price and effect.
  Renewing the link keeps the switch.
- Answers `404` for an unknown or disabled token and for a company that isn't active; sends
  `X-Robots-Tag: noindex, nofollow` and `Referrer-Policy: no-referrer`, and the data `no-store`.
- The page is plain scripts over the shared stylesheet and catalogs, in the company's language.

## Home

The Projects card counts active, planning, at-risk and delayed projects, open and overdue issues,
diaries written today and active projects without one, changes waiting for the client, and approved
measurements to invoice, with the four projects furthest behind. Its Needs-you rows are delayed
projects, overdue issues (both ranked after pending bookings), measurements to invoice and changes
waiting (after due-soon payments). Issues and changes count on a finished project too: snags after the
handover, an extra still to sign.

## Events, for the agents and the log

- The services append domain events after their writes (`BuildingEvents`): `project.created`,
  `project.status_changed`, `site_log.created`, `site_issue.created` and `.status_changed` (`via` the team or
  the supplier's link), `change_order.sent` and `.decided` (`via` the team or the client's link),
  `measurement.sent`, `.approved` (`via`), `.disputed` and `.invoiced`.
- **History only** (2026-11-20, for the [activity log](activity-log.md), no agent listens): `project.updated`,
  `.deleted`, `.phases_changed`, `.share_changed` (on, off, renewed, budget shown or hidden),
  `.retention_invoiced`; `site_log.updated` and `.deleted`; `site_photo.added`, `.updated` and `.deleted`;
  `site_issue.updated` and `.deleted`; `change_order.created`, `.updated`, `.deleted` and `.reopened`;
  `measurement.created`, `.updated`, `.reopened` and `.deleted`; `report.posted`, `.updated` and `.deleted`;
  `supplier.link_changed`; `change_order.link_emailed`, `measurement.link_emailed`, `project.link_emailed` and
  `supplier.link_emailed` (a link sent by email, with `to`). Each names the project and its client as related records, so the client's timeline shows
  it and an agent's WhatsApp, task or notice has the client.
- Tasks and minutes: `task.*` and `meeting.*` ([above](#tasks-and-meetings)); `task.overdue` and `task.escalated` come from `TaskWatch`.
- Procurement: `purchase_package.*` and `purchase_order.*` are mostly history; an agent can listen to a package's award being proposed and to an order being
  issued or delivered ([building-procurement](building-procurement.md#events-notifications-and-agents)).
- Quality checks: `quality_check.created`, `.updated` and `.deleted` are history only; `.signed_off` and `.corrected` are the ones an agent can
  listen to ([building-quality](building-quality.md#events-activity-and-agents)).
- Snag lists: turning a joint list's page for the client on, renewing it or off is `project.snags_share_changed` (history only, on the project, with an
  `action`); what the client answers from it is an ordinary `site_issue.status_changed` from the actor type `CLIENT` with `via` `CLIENT_LINK`, and a bell
  notification, `site_issue_client` ([building-snag-lists](building-snag-lists.md#the-clients-page-joint-lists-only)).
- Handover records: signing one is `project.handover_signed` on the project's timeline (history only, no agent listens), with the number, the kind,
  whether critical items were left open and how many items were pending ([building-handover](building-handover.md#signing)). Making, editing and
  deleting a draft, and the dossier's papers, write no event: they are drafts and a checklist.
- The plan's writes are history only (`project.schedule_changed`, with an `action`: activity added, changed or
  deleted, progress, calendar, baseline cleared), plus `project.baseline_set` and `project.schedule_imported`.
  `project.critical_delayed` is the one an agent can listen to: see [the watch](#schedule-and-critical-path).
- Health is computed, not stored, so `ProjectHealthWatch` (hourly, on a lease, like the agents'
  scheduler) keeps each running project's last-seen health in `watchedHealth`, written without a new
  version so it can't overwrite an edit, and appends `project.at_risk` or `project.delayed` when it
  turns so. Its first look only stores. Two events rather than one `health_changed`: the Agents page's
  status filter offers a subject's statuses, and a project's statuses aren't its health.
- `AgentContextBuilder` loads each Building subject (`BuildingSubjects`) with its project's figures and
  its client; the Agents catalog offers the events, statuses and variables per subject.

## The client approves a change from a link

- Sending a change gives it its own link, `/app/share/change/{token}` (32 random bytes, a partial
  unique index on `approval.token`). The client reads the change as sent and approves or rejects it in
  the name they type, with an optional note. JSON-only, `noindex`, `no-referrer`, `no-store`, only while
  the company is active.
- One answer, while the change is sent: the decision replaces the change only over the status and
  `updatedAt` it read, so a second answer, or one racing the team's, is `409 already_decided`. Editing a
  sent change takes it back to draft and drops the link, so the client never approves what they didn't
  read; any decision keeps the link so the client can see it.
- The decision records `decidedVia = CLIENT_LINK` and the typed name, appends `change_order.decided`
  with a `CLIENT` actor (a new `ActorType`), and rings every user's bell (`change_order_decided`).
- **The page shows what the change does** (2026-11-20): the contract before it (with the other approved
  changes) and after it, and the planned completion before and after (`changeBudget`); the team's record
  shows the same. A rejected change moves neither. The client downloads its PDF (`/app/share/change/{token}/pdf`).

## Proof of an answer from a link

- A client's or a supplier's answer keeps where it came from (`LinkProof`): the first `X-Forwarded-For`
  address, else the connection's, and the browser's `User-Agent` (300 characters). The proxy in front of the
  app sets the header, and the app's port isn't published in production, so it can't be forged from outside;
  run behind something else, that would need checking.
- On a change (`decisionProof`), a measurement (`approvalProof`, the dispute's `proof`) and each step an issue's
  supplier made (`IssueEvent.proof`). The team's records and the change PDF show it ("Safari · iPhone" from the
  agent, `deviceLabel`); a link page never sends it back. The pages say the address is kept.

## The client approves a measurement

- **Sending a measurement** (`POST /building/measurements/{id}/send`) gives a draft with something measured a
  link, `/app/share/measurement/{token}` (`Measurement.approval`, partial unique index on `approval.token`).
  The statuses stay `DRAFT`, `APPROVED`, `INVOICED`: "sent and unanswered" is `awaitingClient` (a draft with a
  link and no dispute), so every rule that reads `!= DRAFT` (what was measured and billed, `measurement_open`,
  costs) and the mobile app were left as they were.
- The client reads what was measured (lines measured so far, this period, to date, the retention held and the
  net) and **approves** (`APPROVED`, `approvedBy` their name, `approvedVia = CLIENT_LINK`, `measurement.approved`
  for agents as when the team approves) or **disputes** with a note, required (`measurement.disputed`; the draft
  keeps `dispute` for the team until it is sent again). One answer per sending (`already_decided`), the bell rings
  (`measurement_decided`). The team can still approve a draft itself, a paper signature.
- Editing the draft ends its link, like editing a sent change; sending again after a dispute makes a new one;
  reopening an approved measurement drops it. The client downloads the auto's PDF from the page. Home's Projects
  card counts the measurements waiting.

## The supplier's link to their issues and price requests

- One link per supplier (`building.supplier_links`, unique per company and supplier; `SupplierLinkService`
  makes, renews and stops it from the issue drawer, `/building/suppliers/{id}/link`). It shows the issues
  assigned to them across the company's projects, open ones and those fixed or closed in the last 30 days, with
  the project's name and address, the place, due date and the issue's photos. Never money, the client, other
  issues or the team's notes: of an issue's history, only what was said from the link.
- From it the supplier starts an open issue (`IN_PROGRESS`) or says it's fixed (`RESOLVED`), in a name they type,
  with a note (`SiteIssueService.moveBySupplier`, guarded on the status and `updatedAt` it read); closing and
  reopening stay with the team, which checks the work. The step is `via = SUPPLIER_LINK`, stamped "name ·
  supplier", `site_issue.status_changed` with a `SUPPLIER` actor (the supplier is a related record), and the bell
  says so (`site_issue_supplier`).
- Photos of the work go to the issue, inside the team (not shared), shrunk in the browser like the team's.
- Renewing ends the old address at once; turning it off, archiving the supplier or the company not being active
  makes it answer 404.
- The same page carries the **price requests** the company sent the supplier from a project's Purchasing tab: what is
  asked (never the budget prices, the notes or the other suppliers' offers), a form to send a price or say they won't bid,
  and the answer they gave once the package is decided. The routes are `POST /app/share/issues/{token}/requests/{id}/offer`
  and `…/decline` (`ProcurementService.answerFromLink`, `declineFromLink`), `LinkProof` kept as for an issue's step. The
  team makes the link and emails it from a request, under Purchasing's own modules (`POST /building/purchasing/requests/{id}/link`
  and its `/link/email`), so a company without Site issues can still use it. It is one link per supplier whichever way it is
  made. Details in [building-procurement](building-procurement.md#the-supplier-answers-from-their-own-link).
- `share/requests.js` draws the requests (`window.ShareRequests`) and `share/issues.js` hands it the page's helpers, so a
  supplier with only issues, only requests or both sees the matching heading and introduction.

## Sending the links by email

- Each link panel (`linkPanelHtml`, and the project's share drawer) has **Send by email** beside Copy and WhatsApp.
  It opens a small form inside the panel: the recipient (the client's address on record, editable; suppliers have no
  email on record, so it starts empty), the email as it will go, and where it goes out from.
- `ShareEmailRoutes` (`dashboard/building`): `GET|POST /building/changes/{id}/link/email`,
  `/measurements/{id}/link/email`, `/suppliers/{id}/link/email`, `/purchasing/requests/{id}/link/email` (the same supplier
  link, from a price request, with its own wording) and `/projects/{id}/share/email`, each gated by the link's own module
  (change orders, measurements, site issues, purchasing, projects), not by email. `GET` drafts (to, subject,
  text, `from`, `canSend`, and the last send); `POST {to, origin, requestId}` sends. The record must have a live link
  (a sent change, a measurement waiting for its client, a supplier's link, the project's page on), else 409 `link_off`.
- It sends through the same `EmailService` as quotes and invoices: the company's own address on the platform's mail
  domain, else its Google account, with the daily allowance and the one-send-per-key rule (`requestId`).
  A company with no account gets 409 `no_email_account`, and the form says so (and points admins to Settings →
  Channels) instead of failing quietly.
- The text is the platform's (`EmailCopy`, en/pt/es by the company's locale), never typed by the sender, so the
  endpoint can't be used to send arbitrary mail: it names the company, the item and the link, and **no money** (a
  change's page shows its price, the email doesn't). The link is `origin` + the record's own path: `origin` is the
  scheme and host the dashboard is open on (validated, no path), because the server doesn't know its public address.
- A send appends the history-only event above, by the signed-in person (the activity log's "Sent the link by
  email"); the panel shows "Sent by email on {date} to {address} by {who}" from the latest one.

## Releasing the retention

- Once a project is finished and all its measurements are invoiced, the Measurements tab offers one
  invoice to the client of the retention still held: the retention of its invoiced measurements less
  what was released (`MeasurementMath.retentionHeldCents`). Refused while a measurement is a draft or
  to invoice (`measurement_pending`): its retention would be held after the release.
- The project keeps the releases (`retentionReleases`), claimed through the versioned project write
  before the invoice exists, so a second click finds nothing held. Cancelling or deleting that invoice
  pulls the release (and bumps the version) through a second `InvoicedWork` hook.

## PDFs

- `BuildingPdf` writes the measurement (lines, totals, retention, net, signature boxes), the change order
  (2026-11-20: lines, total, days, the effect on the contract and the end, and who decided it, when, how and
  from where, or signature boxes while nobody has) and the diary of a period (at most 92 days, the six first
  photos of each day as thumbnails) over PDFBox, flowing from
  page to page with a running head, repeated column headings and page numbers. It is separate from the
  CRM's `PdfGenerator`, whose page the company designs block by block and which is Portuguese-only.
- Text, numbers and dates follow the company's language through `BuildingCopy` (`1 234,56 €`,
  `€1,234.56`, `1.234,56 €`). Photos and logos PDFBox can't read (a WebP) are left out, not fatal.

## Job costing

- A payment can name the project it was for (`crm.payments.projectId`, like `clientId`); a project has
  an optional cost budget, a labour cost per hour and the time clock's work sites of the job
  (`siteIds`, one project per site, `site_in_use` otherwise). The link sits on the project, not on the
  site, so Building reads the time clock and the time clock knows nothing of Building.
- `ProjectCostsService`: the bills (not cancelled) by payee, the hours clocked at its sites by employee
  (an open shift counts to now) at the project's rate, the budget used, and two margins. **Expected** is
  the current contract less the budget, or less the costs once they pass it; without a budget, less the
  costs so far. **To date** is what was measured less the costs.
- An employee's pay linked to the project and their clocked hours would count twice; the tab says so.
- **The forecast (2026-12-18).** Beside the margins, the Costs tab says what the job is expected to cost in all:
  **spent** (the costs above) + **committed** + **still to come**. `CostForecast` is pure (no database):
  - *Committed* is what a supplier's orders come to above what that supplier **billed on this project**
    (their non-cancelled payments linked to it): an order is committed until the bills catch up with it and
    never on top of them, a supplier who billed more than was ordered (an extra) commits nothing, and a bill
    from someone with no order is spent and commits nothing. So the same money is never counted twice.
    What one order is expected to cost: cancelled, nothing; closed, what arrived (or what was invoiced, if
    more); otherwise what was ordered (or invoiced, if more). The invoices recorded **on an order** are the
    matching records of Purchasing, not payments: only a bill recorded in Payments moves money from committed
    to spent, so an invoice nobody recorded as a bill stays committed (counted once) and nothing drops out.
  - *Still to come* is what the team types (`Project.remainingCostCents`; **zero is an answer**, null takes the
    suggestion) or the suggestion: the cost budget less what is spent and committed, never below zero, and zero
    when there is no budget. Expected margin is the current contract less the expected cost; the deviation is
    the expected cost above (positive) or below the budget.
  - `GET /building/projects/{id}/costs` carries `forecast` (null for a company without Suppliers: Payments
    brings Suppliers with it, so only a Projects-only company lacks it). `PUT /building/projects/{id}/costs/remaining`
    `{remainingCostEur: number|null}` (needs Projects and Suppliers; `invalid_remaining` for a negative, non-finite
    or absurd amount; 404 for another company's project) answers the costs as they now stand and appends
    `project.updated`.
  - Front-end: `forecast.js` draws the panel (the five figures, a pill for the budget, a table of orders against
    bills per supplier) and the "Adjust what is still to come" form; percentages are cut, not rounded, like the
    margins' (`share()` in `BuildingViews.kt`).
  - Not done: a budget per chapter with a deviation per chapter (the budget is one number per project), the
    alert for a final margin below a minimum, and counting an invoice recorded on an order as billed.
- **Time tagged with the project counts in its parts (2026-11-13).** Since the time clock logs jobs
  ([employee-portal-and-time-clock.md](employee-portal-and-time-clock.md#hours-per-job-and-schedules-phase-2-built-2026-11-13)),
  a shift that names any project in its work log counts only its parts on this project, wherever it was
  clocked; a shift that names none still counts whole when clocked at one of the project's sites.
  So a day split between two jobs counts once, and a project without sites gets its tagged hours.
  `ShiftRepository.forProject` reads both kinds in one query.

## Client updates

- The Client updates tab drafts an update for a period (the last 7 days by default) with the company's
  model, in its language, from what the client may read: the diary days shared with them, the phases
  and how they moved, the changes they approved. Never money, the site's problems or anyone's name.
  Within the monthly token budget (`409 token_budget`), counted as `building` usage; `502
  ai_unavailable` when the model doesn't answer; `nothing_to_report` when the period has nothing.
- The team edits and posts it; the client's page shows the posted updates, newest first. The code
  calls them reports (`building.reports`, `/reports`), because the client's page already calls the
  shared diary days updates.

## My sites

- An employee page, `my-sites`, when the company has employees and the diary or the issues: the running
  projects whose site manager the employee is. They write and edit the diary, add photos, and log and
  move issues through `/app/api/portal/sites…` and the team's services, stamped with their name. A
  project someone else runs isn't found; a write the company's modules lack is `page_unavailable`.
- The dashboard reuses the team's diary form (given the site, it posts to the portal), and the shared
  photo helpers read and upload through the portal on an employee's sign-in.

## Gotchas

- **Writes stamp time to the millisecond** (`Stamp`). MongoDB stores dates in milliseconds, and
  `MeasurementRepository.replace` only writes over the stored `updatedAt` it read; an instant with
  microseconds would never match the stored one.
- Project writes go through `ProjectRepository.update`, which retries on the `version` it read, so a
  diary entry moving a phase and someone editing the project at once don't lose either change.
- `InvoicedWork`: `crm/` can't import `building/` (the domains would form a cycle, see
  [`docs/plan-gradle-modules.md`](../docs/plan-gradle-modules.md)), so `InvoiceService` takes the work
  an invoice bills as a list of release hooks, and the dashboard's `TenantCrm` passes two: the
  measurements' and the retention releases'. Only the dashboard's Invoices routes cancel or delete
  invoices today; a new caller that does must pass the same hooks.
- **The PDF fonts are git-ignored** (`src/main/resources/pdf/*`, [gotchas.md](gotchas.md)). Without
  them both generators fall back to Helvetica, which covers Portuguese and Spanish text, `€`, `º` and
  `°`; a PDF test can't tell the two apart.
- **Building depends on the time clock, never the reverse:** costs read `timesheets` repositories, so
  nothing in `timesheets/` may import `building/` (hence the sites on the project).
- `dashboardApiTest` hands its `FakeModel` to tests (`model.answer`, `model.last()`), for a feature
  that calls the AI from a route.

## Not done yet

On mobile: photos, PDFs and creating projects, changes and measurements (the app has the five pages
and My sites since 2026-11-10, [mobile](mobile.md)), and none of the third parties' round (sending a
measurement, supplier links, the budget switch); costs by cost code and per-employee labour rates; the
measurement PDF's look under the company's document template; sending a link by email from the drawer
(WhatsApp and copying only); a supplier sending their own measurement or invoice. Phase 3: drawings with
pins, offline capture, BC3 import (the checklists are the [quality checks](building-quality.md)). For the plan: a PDF export, alerts on late *activities* by owner and by
criticality (tasks have theirs), a daily briefing of what each person does that day, and the activities shown on the
client's page. Purchasing has its own pages, [building-purchasing](building-purchasing.md) (a supplier's documents) and [building-procurement](building-procurement.md) (packages, offers, awards, orders). For tasks and minutes: a PDF of the minutes, a periodic report built from them, sending the minutes to
the attendees, telling a task's owner by WhatsApp or email, and recurring tasks.
