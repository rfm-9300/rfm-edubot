# Plan — A construction and consultancy suite on the Building category

Status: **Slices A to K implemented** (the plan of activities with its critical path; tasks and meeting
minutes; quality checks with non-conformities and hidden works; supplier documents with expiry alerts; procurement from
packages to orders, deliveries and invoices; the supplier answering a price request from their own link, and an hourly
alert for late orders; a package tied to the plan activity it supplies, with the day to award it by and an alert when that
day is near or past; the job's cost forecast: spent, committed with suppliers and still to come; snag lists, internal and joint
with the client, with a page for the client to follow and answer from; handover records signed on the screen, and the final dossier of papers with their files; a project's drawings with their revisions, shown in 2D and in 3D in the browser) · Owner: Rodrigo ·
Last updated: 2026-12-19

A company that builds, supervises works, designs and licenses, sells property and inspects buildings
asked for one system that covers all of it: works and purchasing, the commercial pipeline and quotes,
finance and people, a quality and safety management system, an AI assistant and a phone app. This plan
is the gap between that list and the platform as it stands, cut into slices that each ship whole
(server, tests, page, the three languages, wiki), and the order they go in. The as-built notes of a
slice live in [wiki/building-projects.md](../wiki/building-projects.md); this page says what is left.

It names no customer. Which proposal it came from, and where that file is, is in Rodrigo's private wiki; the
company's wording, prices and dates stay in that file and are not repeated here.

---

## 1. What the platform already covers

| Area the company needs | Where it is today |
|---|---|
| Works: projects, phases with weights, progress against the plan, health | `projects` ([wiki](../wiki/building-projects.md)) |
| Site diary (workers, weather, work done, photos, phase progress, client-visible flag) | `site-diary` |
| Issues with status, history, an owner (employee or supplier), the supplier's own link | `site-issues` |
| Changes to the contract (extras and omissions), approval by the client from a link, proof of the answer | `change-orders` |
| Measurements (autos de medição) from the contract lines, retention, invoicing, client approval | `measurements` |
| Costs of a project: payments that name it, hours clocked at its sites, budget and margins | `projects` → Costs |
| The client's portal: progress, updates, what waits for their answer | the share page |
| Clients, suppliers, employees, quotes, invoices, payments, tags | CRM modules |
| Time clock with sites and locations | `timesheets` |
| Events, an activity log, agents that react to events, an assistant that reads and drafts | `agents`, `domain_events`, the AI Assistant |
| WhatsApp and email channels, notifications, PDFs, three languages | core |

## 2. Gap map

`Done` shipped; `Next` is planned in the order of §3; `Later` waits for a decision or for something the
platform doesn't have; `External` needs infrastructure outside this stack.

| Capability | State | Notes |
|---|---|---|
| **Plan of activities**: durations in working days, links of four kinds with lag, calendars, critical path | **Done** (slice A) | `ScheduleEngine`, the Activities tab |
| Baseline and variance, progress by zone, purchase deadline of an activity | **Done** | |
| Import and export of a plan as a workbook or an MS Project XML | **Done** | binary `.mpp` isn't read; PDF export is `Next` |
| Hourly watch of critical delay (`project.critical_delayed`) | **Done** | agents can react to it |
| Late tasks announced after one working day and escalated to the company's admins after two | **Done** (slice B) | `TaskWatch`; the admins stand in for a director |
| The same for late *activities* of the plan, by owner and by criticality | Next | the plan's watch only announces critical delay today; an activity has no owner to escalate to except by hand |
| Daily briefing (what each person does today) by email or WhatsApp | Next | builds on slices A and B |
| **Tasks and meetings**: minutes with participants, points, decisions; a decision becomes a task with an owner and a due date; overdue escalation | **Done** (slice B) | the Tasks and Meetings tabs |
| The next meeting opening on the last one's open tasks; a PDF of the minutes; minutes drafted from a recording or notes by the assistant; sending the minutes to the attendees | Later | small additions to slice B |
| Periodic reports (daily, weekly, monthly) drafted from the diary, progress and risks, edited, then published to the client | Next | a draft in PDF and an editable document |
| **Quality**: checklists from templates, conform / non-conform / not applicable with a photo, a non-conformity with an owner and a deadline, hidden works that need photos before they are covered, records that can only be corrected with a reason | **Done** (slice C) | the Quality tab; a non-conformity is an issue; a place *on a plan* (a pin on a drawing) is not built; the viewer exists (slice K) |
| Non-conformities with a cause (five whys), an action and a check of effectiveness; complaints; audits and their findings; a PDF of a signed-off check | Later | a quality management system on top of slice C |
| **Supplier documents** with an expiry (insurance, licence, certificates) and a file, alerts to the admins at 60, 30 and 15 days and when one has ended | **Done** (slice D) | the supplier's Documents tab; `SupplierDocumentWatch` |
| An award warns about a chosen supplier's *expired* paper and, if the company says so, is refused | **Done** (slice E) | `blockExpiredDocuments` in the company's rules for buying |
| Which documents a company requires of a supplier (per kind of supplier or package), so that a *missing* paper blocks too | Later | awards look only at a paper that has expired |
| Supplier rating per project by weighted criteria | Later | |
| **Procurement**: packages from the contract or typed, price requests to several suppliers, offers side by side, one approval limit by value, purchase orders as PDF, deliveries by item and quantity, invoices checked against the order and what arrived, duplicate invoice numbers refused | **Done** (slice E) | the project's Purchasing tab ([wiki](../wiki/building-procurement.md)) |
| **The supplier's own link for a price request**: they type price, lead time, validity and exclusions, or say they won't bid; name, date, IP and device kept; the team is told | **Done** (slice F) | the link their site issues use; attaching a file isn't built |
| A photo of the delivery note, a budget import from a spreadsheet, the quantity installed, a rating of suppliers per job by weighted criteria | Next | |
| **Late orders announced hourly**: told once per expected day, to the admins' bell and to agents | **Done** (slice F) | `PurchaseOrderWatch`; the tab and the order already show a late one |
| **A purchase tied to the plan**: a package supplies an activity, so the day its award is due follows the plan; shown on the package, told when fewer than ten days are left and once more when the day passes or the work begins unawarded | **Done** (slice G) | `PurchaseDeadlineWatch`; a late activity makes the package's day move, and the form says whether there is still time |
| Approval by several limits or roles | Next | today one limit and "an admin" |
| Supplier portal beyond issues and price requests: measurements to submit, documents | Later | |
| **Cost commitments and forecast**: orders not yet invoiced as committed, remaining cost per item, final cost and final margin | Done at project level (slice H) | a budget per chapter and the remaining cost per item are not built |
| Subcontractor measurements with retention, limits and advance amortisation | Later | |
| **Snag lists**: internal walk-through, joint walk-through with the client, the supplier's own items, critical items | **Done** (slice I) | `WalkthroughService`, the Snag lists tab, the client's page; a pin on the drawing (the viewer exists, slice K), a Word export and a specialty are not built |
| **Handover and final dossier**: handover record with reservations and a signature, critical items blocking the close, the dossier's documents | **Done** (slice J) | `HandoverService`, `DossierService`, the Handover tab; a merged dossier PDF with bookmarks, a page where the client signs on their own device and a qualified signature are not built |
| A satisfaction survey after the handover, the economic closure of the work, and claims against the warranty a handover states | Later | they start from a signed handover and its warranty end |
| Architecture and licensing: phases and deliverables by specialty, fees against hours, revisions with approved-for-execution, municipal files with deadlines and alerts | Later | |
| Own developments: units and their state, costs and profitability; building file; maintenance manual; after-sales claims with warranty | Later | |
| **Opportunity pipeline**: columns, probability, weighted forecast, conversion by source, a quote below the minimum margin needing approval, win converts to a project | Later | quotes and projects exist; the pipeline doesn't |
| Quotes from a bill of quantities with a cost build-up, a price library with history, versions and scenarios, award freezes the budget into the project | Later | the quote editor exists; the library and build-up don't |
| Property inspections: a property record, templates by building type, a visit mode that works offline, pathologies with a place on the plan, classification and priority, cost and investment plan, report with sign-off | Later | its own product area |
| Maintenance inventory and a ten-year plan | Later | |
| **A project's drawings**: upload a PDF, picture, DXF, DWG or IFC, keep every revision, view it in the browser | **Done** (slice K) | the Drawings tab; 2D for PDF, pictures, DXF and IFC, 3D for DXF and IFC; a DWG is kept to download only |
| **Measuring on drawings**: calibrate and measure on a PDF or image, quantity maps | Later | the viewer exists (slice K); the measuring tools don't |
| Reading vector PDF, DXF, DWG and IFC to extract areas, counts and rooms | External | a separate service in another language and its licences |
| Finance: invoicing and cash receipts, treasury forecast at 30, 60 and 90 days in three scenarios, profitability by project, client, sector and cost centre | Later | part exists as costs and payments |
| Integration with accounting and payroll software, a documented public API with webhooks and keys | External | depends on the company's software |
| People: skills and training, protective equipment with expiry, leave, assignment of people to works and capacity alerts, timesheets by project | Later | the time clock exists |
| Weekly coordination meeting that consolidates each director's summary; dashboards with drill-down; subscribed reports | Later | needs the above to have data to show |
| Management system modules (processes and risks, controlled documents, environment, health and safety, internal audits, a form editor with approval flows) | Later | an editor of forms is the base of most of it |
| AI: chat with search over documents, analysis of tender documents, drafts of minutes and reports, confirmation cards for actions, a monthly budget | Partly there | the assistant exists; document search needs an index |
| Phone app with capture by voice, photo and video, offline | Partly there | the KMP app exists ([mobile](../wiki/mobile.md)) |
| Sign-in with Google and Microsoft, MFA, roles per project and per sensitive field | Later | |
| Microsoft 365 (mail, calendar, files) | External | a tenant-admin consent flow of its own |

## 3. The order, and why

Each slice stands alone and leaves the system better for a company that wants only that slice.

1. **A. The plan of activities** (done). It is the spine: delays, purchase deadlines, the briefing and the
   weekly meeting all read it.
2. **B. Tasks and meetings** (done). A task with an owner, a due date and a source (a decision in minutes, a
   delay, a non-conformity) is what every alert escalates into; minutes are where most tasks start. Slice C's
   non-conformities and the late activities of slice A are meant to create tasks the same way a decision does.
3. **C. Quality** (done). Checklists and non-conformities, because a non-conformity is a task with evidence and
   because the diary and photos already exist to attach. A non-conformity became an *issue* rather than a task: the
   issue already has an owner (an employee or a supplier), a due day, a history and the supplier's link.
4. **D. Supplier documents** (done). Small, self-contained, and the expiry alerts reuse the watch pattern of
   slice A.
5. **E. Procurement** (done), then **the commitments and forecast that read it** (slice H, done at project level), then **snag
   lists** (slice I, done) and **handover** (slice J, done).
6. The commercial pipeline and the quote library; finance and people; the management-system forms.

What is deliberately not planned: a document index for the assistant and the drawing reader (each is
infrastructure with its own cost and licences, to be decided with the company), the integrations that
depend on software the company hasn't named, and anything that needs the company's own rules (the
thresholds, the weights, the checklist templates, the legal requirements per municipality). Those are
configuration the company writes, and the slices leave a place for them rather than guess.

## 4. Slice A, as built

The Activities tab of a project: activities, links, calendar, baseline, progress by zone, import and
export, and the hourly watch. Decisions and gotchas are in
[wiki/building-projects.md → Schedule and critical path](../wiki/building-projects.md#schedule-and-critical-path);
the structure is in [architecture.md → Building](architecture.md#building).

Limits worth knowing: 2,000 activities per project, 20 links per activity, 30 zones per activity, 1,000
holidays. The export to MS Project was written from the file format's schema and has been read back only by
this system, so it should be opened once in the real application before a company relies on it.

## 5. Slice B, as built

The Tasks and Meetings tabs of a project, numbered `TF-001` and `AT-001`, and the hourly `TaskWatch`. A decision in
the minutes becomes a task in one click and the minutes show what it became; a task late by a working day is
announced (`task.overdue`) and by two working days escalated (`task.escalated`, and a bell notification to the
company's admins). Decisions and gotchas are in
[wiki/building-projects.md → Tasks and meetings](../wiki/building-projects.md#tasks-and-meetings).

Limits worth knowing: 2,000 tasks and 1,000 meetings per project, 40 attendees, 60 points and 40 decisions per
meeting. What escalation means is deliberately small: it tells the admins in the dashboard. Telling the task's
owner (WhatsApp, email) and the daily briefing are slice-B follow-ups that reuse the same watch.

## 6. Slice D, as built

The Documents tab of a supplier's record (a company with both the Suppliers and the Projects module), a Documents
column in the suppliers' list, and the hourly `SupplierDocumentWatch`. A document has a kind, a title, a reference, who
issued it, its issue day and the last day it is valid, notes and one PDF, JPEG or PNG; the company's admins get a bell
notification, and agents can react, at 60, 30 and 15 days before a document ends and once it has (`supplier_document.expiring`
and `.expired`). Decisions and gotchas are in [wiki/building-purchasing.md](../wiki/building-purchasing.md); the structure is
in [architecture.md → Building](architecture.md#building).

Limits worth knowing: 100 documents per supplier, 8 MB per file, three file types told apart by their first bytes. The files
are on the PDF volume, so they are outside the Mongo backups. A supplier that has documents can only be archived. Blocking
an award because of a missing or expired paper, and which papers a company requires, wait for the procurement packages.

## 7. Slice C, as built

The Quality tab of a project (a company with the Projects and the Site issues module). The company keeps **templates**, lists
of points with a kind (checklist, or hidden work) and a *photo required* mark per point; a **check** copies a template's points
onto a project, and the inspector answers each one conform, non-conform or not applicable, with a note and photos. A non-conform
point is followed up by an **issue** raised from it, with an owner and a due day both required. A check is **signed off** only
when every point is answered, every non-conform point has its issue, every point that asked for a photo has one, and, for hidden
work, everything is conform and there is at least one photo. Signed off means locked: the only change is a correction with its
reason, kept on the check with what it changed, who did it and when, and a photo of a signed-off check can't be deleted.
Signing off and correcting are events agents can react to. Decisions and gotchas are in
[wiki/building-quality.md](../wiki/building-quality.md); the structure is in
[architecture.md → Building](architecture.md#building).

Limits worth knowing: 200 templates per company, 2,000 checks per project, 100 points per template or check, 100 corrections
per check. The company writes its own templates (none are shipped): the thresholds and the points are its own quality
promise. What a place *on the plan* needs (a pin on a drawing) waits for pins on the drawings (the viewer came with slice K); the five-whys and effectiveness
check on a non-conformity, complaints and audits wait for the management-system forms.

## 8. Slice E, as built

The Purchasing tab of a project (a company with the Projects and the Suppliers module), with packages numbered `PC-001` and orders
`EC-001`. A package is a chapter of the budget (typed, or made from chosen contract lines, a contract line going into one package
only); several suppliers are asked for a price and the buyer enters what each sent, or that they declined; the offers are set side by
side with the lowest price of each line marked; an **award** chooses who supplies each line and issues one order per supplier at the
offered prices. The company sets one **approval limit**: an award above it by anyone but an admin waits for an admin, who approves or
sends it back with a reason, and an award to a supplier with an expired paper is acknowledged once or, if the company turned it on,
refused. An order has a stage, a PDF, deliveries by line (never more than was ordered) and invoices (the same number twice for one
supplier is refused; an invoice above what arrived or above the order, or a delivery not yet invoiced, is flagged). Decisions and
gotchas are in [wiki/building-procurement.md](../wiki/building-procurement.md); the structure is in
[architecture.md → Building](architecture.md#building).

Limits worth knowing: 500 packages per project, 300 lines per package, 20 suppliers per package, 200 deliveries and 100 invoices per
order. Where a package or an order stands is told from what is stored and never kept next to it. The order's PDF (header, supplier, lines,
total, signature blocks) takes the company's document template and language, like a measurement's and a change order's.

What this slice deliberately leaves: the photo of a delivery note, importing a budget from a spreadsheet, the quantity installed (only
the day it was installed), rating suppliers, telling anyone that an order is late, and approval by several limits. The commitments and
the forecast read these orders and are slice H, below. The supplier typing their own offer is slice F, below.

## 9. Slice F, as built

The supplier answers a price request from the personal link they already have for their site issues (`/app/share/issues/{token}`,
no account). The page lists what is asked of them (the package and project, the address, the day it is needed and the day to answer
by, and each line with its quantity and unit) and never the budget prices, the team's notes or what anyone else offered. A supplier
enters a unit price per line, a lead time, how long the offer is valid, what is excluded and notes, types their name and sends it,
or says they won't bid with a reason. They can change their answer until the package is awarded; then the page shows it as they
left it, marked decided. Each answer keeps the name typed with the supplier's, that it came from the link, and the address and
browser it came from (`LinkProof`, as the client's link for a change order does); the team sees that in the suppliers panel, is told
in the bell (`procurement_offer_received` with the total, `procurement_offer_declined`) and finds it in the activity log. From the
package, **Send the link** gives the team one panel per supplier to copy, send by WhatsApp or email; those routes are under
Purchasing's own modules, so a company that buys without tracking site issues can use them. Decisions and gotchas are in
[wiki/building-procurement.md](../wiki/building-procurement.md#the-supplier-answers-from-their-own-link).

The slice also adds the hourly `PurchaseOrderWatch`: an open order not delivered in full the day after its expected day is told once
(`purchase_order.late`, agents can react, and the admins' bell), and told again only if the team gives it a new expected day that then
passes. It looks at planned and active projects only and counts calendar days.

What this slice deliberately leaves: a file with an offer (the supplier's own PDF quote), a supplier portal beyond issues and price
requests (measurements to submit, documents), and a reminder to suppliers who haven't answered by the day asked.

## 10. Slice G, as built

A package can supply one activity of the project's plan (`PurchasePackage.activityId`, a picker in its form). The plan already works
out the day a purchase for an activity has to be awarded by (its latest start less its lead time), so the package shows that day
instead of storing one, and it moves when the plan does: an activity that slips shows at once whether the award is still in time.
`ProcurementRules.awardDeadline` says `DONE` (an award is approved), `OK`, `NEAR` (fewer than ten days left), `OVERDUE` (the day
passed, or the work began with nothing awarded) or `NO_DATE` (the activity has no lead time). The Purchasing tab shows a sub-line and
a pill on the package, a count in its "To award" KPI and, on the package's record, the activity and the day.

The hourly `PurchaseDeadlineWatch` tells the admins' bell and agents once when a package gets near its day
(`purchase_package.deadline_near`) and once more when it passes (`.deadline_passed`); what was told is kept on the package
(`deadlineAlert`) and moved by a compare-and-set that leaves `updatedAt` alone, so it is said once however often it looks, again
when the plan moves the day, and never twice for two instances. A link has to be an activity of the plan when it is made; one that
outlives its activity just shows no deadline. Decisions and gotchas are in
[wiki/building-procurement.md](../wiki/building-procurement.md#linked-to-the-plan-purchasedeadlinewatch).

What this slice deliberately leaves: a reminder to the supplier, telling the same package again every few days while it stays
overdue, a link to a *group* of activities (a package supplies one), and the plan's own list of everything still to be bought
(it is the Purchasing tab that carries the day today).

## 11. Slice H, as built

The Costs tab of a project gains a **forecast**: what the job is expected to cost in all and what margin that leaves. It adds what
is **spent** (the bills linked to the project and the hours clocked on it, as before), what is **committed** (the orders placed with
suppliers, above what each supplier has already billed on the project) and what the team says is **still to come**, which they
type, or which the page suggests as the cost budget less what is spent and committed. `CostForecast` is pure arithmetic over the
project's orders and the suppliers' bills; it never counts one euro twice, because an order is committed only until the supplier's
bills catch up with it, and a bill from someone with no order is spent and commits nothing. Cancelled orders commit nothing and a
closed order commits what arrived.

`GET /building/projects/{id}/costs` carries it (for a company with Purchasing) and `PUT /building/projects/{id}/costs/remaining`
sets what is still to come. The page shows the five figures, a pill saying how far over or under budget the job is expected to end,
and a table of orders against bills per supplier. Decisions and gotchas are in
[wiki/building-projects.md](../wiki/building-projects.md#job-costing).

What this slice deliberately leaves: a cost budget per chapter with a deviation per chapter (the budget is one number per project),
the remaining cost per item, the alert for a final margin below a minimum, and counting an invoice recorded on an order as billed
before a bill is recorded in Payments.

## 12. Slice I, as built

A project gains a **Snag lists** tab: walkthroughs of the finished work that list what is left to fix. A walkthrough is **internal**
(the team's own, never shown to the client) or **joint** (agreed with the client on a visit made together), and its kind never
changes. Its items are the project's **issues**, so each keeps its number, owner, due day, photos and history and a supplier fixes
theirs from the link they already have; an issue gained the list it is on (`walkthroughId`, one list each) and a **critical** flag,
and a critical item that is not *closed* blocks the handover, even once it is said to be fixed. Nothing of a list's progress is
stored: `WalkthroughCounts` derives it from the items, so a list is done when it has items and every one is closed.

A joint list can be shared: a secret link opens **the client's page**, with no account, showing what was agreed, how it stands and
the photos, never who fixes an item, its priority or what the team wrote. There the client says, in the name they type, that a
fixed item is right (it closes) or that an item, fixed or already closed, is still wrong (it opens again, with a reason that is
required). The name, the time and where it came from are kept in the issue's history like the supplier's and the change order's
answers, the team is told on the bell and in the activity log, and the page ends when the list is turned off, renewed or deleted or
the company is not active. Both kinds export as a PDF and a workbook; a joint list's are shaped for the client, and its PDF has
signature boxes for the visit. Reopening a fixed or closed issue from the team's side now asks why (an optional note in its
history). Decisions, rules and gotchas are in [wiki/building-snag-lists.md](../wiki/building-snag-lists.md).

What this slice deliberately leaves: a Word export, a pin on the drawing plan (the viewer came with slice K; pins are not built), a specialty field and
handing each trade its own part of the list, photos inside the PDF, emailing the client's link (copy and WhatsApp exist) and a
signature captured on the page. The handover record and the final dossier are slice J and read the critical items this slice keeps.

## 13. Slice J, as built

A project gains a **Handover** tab with two parts. **Handover records** (`AR-001`, provisional or definitive) are drafts that say what
the client reserves, which keys and documents are delivered and how long the warranty runs, and that both sides then **sign on the
screen**: two drawn pictures, two names, and, kept with them, the day, the device and the address it came from (advisory, like an
answer from a link) and **the pending items the client agreed to**, copied from the project's open issues at that moment. A critical
item not closed stops the signing; **an administrator** can hand the work over anyway by saying why, and the reason and the count
stay on the record and in its PDF. A signed record never changes and **a project with one can't be deleted**. The **final dossier**
is a checklist of papers (as-built drawings, test reports, certificates, datasheets, declarations of performance, manuals,
warranties, photographs) with a required flag, the supplier who gives each, the day it arrived and its file (a PDF, a JPEG or a PNG
of up to 8 MB); "Add the usual papers" starts the list in the company's language, and the dossier is **complete** when something is
required and nothing required is missing. It exports as an index PDF and as a streamed ZIP with a folder per kind of paper.
Decisions, rules and gotchas are in [wiki/building-handover.md](../wiki/building-handover.md).

Two shared fixes came with it, found by looking at the tab in a browser: a drawer opens at the top instead of as far down as the one
before it was scrolled (and takes focus without scrolling), and the record's strip of tabs keeps the open tab and its count in view.

What this slice deliberately leaves: a **merged, indexed PDF** of the whole dossier with bookmarks (the index and the ZIP exist),
a **public page** where the client signs on their own device (the team holds the pad today), a **qualified signature** through a trusted
provider (an on-screen one is a record of who drew what, when and from where, and the PDF says it is not qualified), the warranty
**claims** register, the **satisfaction survey** and the **economic closure** of the work.

## 14. Slice K, as built

A project gains a **Drawings** tab, in the Planning group. A drawing has a number, a title, a specialty (architecture, structure,
building services, site survey, other), notes and its **revisions**: each one a file of up to 100 MB (PDF, PNG, JPEG, DXF, DWG or
IFC, told apart by its bytes, not its name), a label that follows on from the last one (0→1, A→B, R2→R3) unless typed, and a note
of what changed. The newest revision is the current one; the older ones stay to view and download. The files live on the PDF
volume beside the project's other files and go with the drawing or the project.

The browser shows them without a plugin: a PDF page or a picture with zoom and pan; a **DXF in 2D** with its layers, and **in 3D**
when it has heights (a site survey's contour lines, a 3D model); an **IFC model in 3D**, and **in 2D** as a plan of one storey cut
at 1.2 m above its floor. A **DWG** is kept and downloaded: reading it needs a licensed library (or a GPL one), and saving it as DXF
from the CAD program shows it here. The libraries (three.js, dxf-viewer, web-ifc, pdf.js) are vendored, pinned and loaded only
when a drawing opens. Decisions, rules and gotchas are in [wiki/building-drawings.md](../wiki/building-drawings.md).

What this slice deliberately leaves: **measuring** (calibrating a scale, lengths and areas), **pins** on a drawing (a snag, a
non-conformity, a photo where it was taken), **comparing** two revisions, sending a drawing to the client's page, reading a DWG,
and the drawing reader (areas, counts and rooms from the file), which stays External.
