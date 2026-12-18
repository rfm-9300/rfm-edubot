---
updated: 2026-12-18
---

# Building: procurement (packages, price requests, awards, orders)

The **Purchasing** tab of a project (a company with both the Projects and the Suppliers module). A project's budget is
cut into **packages** of lines, several suppliers are asked for a price on each, their offers are set side by side, an
**award** says who supplies which line, the award issues a **purchase order** per supplier, and what arrives and what the
supplier invoices is set against that order. Supplier papers that expire sit beside it
([building-purchasing](building-purchasing.md)); the plan of activities, tasks, quality and the rest of the suite are in
[building-projects](building-projects.md), [building-quality](building-quality.md) and the
[plan](../docs/plan-construction-suite.md).

## The pieces

| | Number | Where it is stored (`wabot`) |
|---|---|---|
| **Package**: a name, a kind (goods and materials, or a subcontract), a date it is needed on site, its lines | `PC-001` | `building.purchase_packages` |
| **Price request**: one supplier asked about one package, and what they answered (an offer, or a refusal with a reason) | none | `building.price_requests` |
| **Purchase order**: one supplier's share of an award, its lines at the offered prices, its stage, deliveries and invoices | `EC-001` | `building.purchase_orders` |
| **The company's rules for buying** (one document per company) | none | `building.procurement_settings` |

Numbers come from `SequenceRepository` per company and are never reused: a deleted package leaves a hole.

A package can also **supply an activity of the project's plan** (`activityId`), which gives it a day to be awarded by
([Linked to the plan](#linked-to-the-plan-purchasedeadlinewatch)).

A package's **lines** (items) have a description, a quantity, a unit and an optional budget price per unit. A line can
remember the contract line it buys (`contractLineId`), and a contract line goes into **one package only**, so what is
left over (**Not in any package yet**, and "Contract covered" as a percentage by value and by lines) is told from what is
covered, never stored. **From the contract** makes a package out of chosen contract lines in one step.

## Where a package or an order stands is told, not stored

`ProcurementRules.status` reads the requests, the award and the orders, so a status can never drift from them:

`TO_CONSULT` (no request) → `CONSULTING` (asked, nothing back) → `OFFERS_IN` (at least one offer) → `IN_APPROVAL` (an award
waits for an admin) → `AWARDED` → `CLOSED` (every live order closed).

`ProcurementRules.state` says the one word for an order: `CANCELLED`, `CLOSED`, `INSTALLED` (an installation day is set),
`DELIVERED` / `PART_DELIVERED` (from the deliveries), otherwise the **stage** a person sets by hand: `ORDERED`,
`DRAWINGS`, `MEASURES_CHECK`, `MANUFACTURING`, `DISPATCHED`. The word and a second pill (`To invoice`, `Matched`, an
overrun) are built by the page from the DTO.

## The flow

1. **Ask suppliers.** A package can ask up to 20 suppliers; the form recommends at least three and says how many are chosen.
   A supplier asked once for a package isn't offered again. The request carries who asked and when.
2. **An offer comes in**, typed by the buyer from what the supplier sent or sent by the supplier from their own link
   ([below](#the-supplier-answers-from-their-own-link)): a price per line, lead time in days, how long it is valid, what is
   excluded, notes. An offer may price only some lines (shown as "priced 1 of 2 lines"; it can't win a line it didn't price).
   **Decline** records that the supplier won't bid, with a reason. Either can be changed while the package is open, and a new
   offer replaces the old whole.
3. **Compare.** The matrix has one row per line and one column per supplier: unit price, the line total, the lowest price of
   each line highlighted, `—` for a line a supplier didn't price, a totals row, and the total if the lowest price of each
   line were taken. Fewer offers than recommended is warned about until the package is awarded.
4. **Award.** The form starts from the lowest price of each line or from one supplier's whole offer, and each line's
   supplier can be changed; the total follows live. Every line needs a received price. One order is issued per supplier
   chosen, **at the offered prices**.
5. **Approve.** The company sets a **limit** (Rules for buying). An award whose total is at or under it, or by an admin, is
   final. Above it, anyone else's award **waits for an admin**: the package is `IN_APPROVAL`, the admins get a bell
   notification (`procurement_approval_needed`) that opens the package, and **Approve** issues the orders while **Send back**
   (a reason is required) reopens the offers and keeps the reason on the package. A limit of zero removes the rule.
6. **Expired papers.** If a chosen supplier has an expired document ([building-purchasing](building-purchasing.md)), the form
   says so and the submit asks once ("Award in spite of an expired document?"); the acknowledgement is kept on the award and
   shown in its panel. A company can turn on **block awards** in its rules, and then it is refused outright
   (`supplier_documents_blocked`; without the acknowledgement, `supplier_documents_expired`).
7. **Orders.** Edit the stage, the expected day, the installation day and notes. Download the order as a **PDF** (the company's
   document template, supplier and contact, lines, total, signature blocks; English, Portuguese and Spanish).
8. **Deliveries.** Record a delivery by line and quantity with a date and the delivery note's reference. A line can never have
   more delivered than ordered (`over_delivery`); a delivery can be removed.
9. **Invoices.** Enter the supplier's invoice number, date and amount. The same number for the same supplier is refused
   (`duplicate_invoice`, naming the order it is on). The page flags `invoice_over_delivered` and `invoice_over_order`
   (beyond a euro of tolerance, because invoices are rounded by hand), `to_invoice` (delivered more than invoiced) and
   `matched` (ordered, delivered and invoiced agree).
10. **Close, reopen, cancel.** Closing needs at least one delivery; a closed order can be reopened. **Cancel** is only for an
    order nothing has arrived of and nobody invoiced; cancelling the last live order of a package withdraws its award, so
    another supplier can be chosen from the offers already in.

A package's items and kind are locked once it is awarded (its name, date and notes can still be corrected). A package with
orders can't be deleted, and a project with packages can't be deleted (`has_purchases`).

## The supplier answers from their own link

The link a supplier already has for their site issues (`/app/share/issues/{token}`, one per supplier, see
[building-projects](building-projects.md)) carries their price requests too. The team makes or finds it from a request:
**Send the link** on the package's suppliers panel opens one panel per supplier with the address to copy, WhatsApp to the
supplier's phone and an email (`share.requests` in `EmailCopy`, so the text asks for prices; the log entry is the issues
link's). Both routes sit under Purchasing's own modules, because the issues ones need Site issues.

What the page shows is what is asked: the package and project, the address, the day it is needed, the day to answer by, and
the lines with quantity and unit. **Never** what the company expects to pay (the budget prices), the team's notes, the other
suppliers or their offers, or who won. A supplier fills a unit price per line (the total follows live), a lead time, a
validity date, what is excluded and notes, types their name, and sends; or says they won't bid, with a reason (two presses:
the first makes room for the reason). They can change either answer until the package is awarded; the page then shows it as
they left it, marked decided, for the same recent days a fixed issue stays in view.

What an answer keeps: the name typed with the supplier's, `via = SUPPLIER_LINK` and `LinkProof` (the address and browser it
came from, as the client's link for a change order keeps them), on the offer or in `declinedBy`, `declinedVia` and
`declinedProof` of the request. The team sees all of it in the suppliers panel and in the offer form ("Sent from their link
by …"). Afterwards it is an ordinary offer: it stands in the comparison and can be awarded; if the team edits it, it becomes
a team offer, and the activity log keeps what was said when.

The team is told in the bell (`procurement_offer_received`, with the total, and `procurement_offer_declined`, for everyone)
and in the activity log (`purchase_package.offer_received` with `via`, and `purchase_package.offer_declined`, both by a
supplier actor).

## API

`ProcurementRoutes` = `DashboardFeature(PROJECTS, SUPPLIERS)`, all under `/app/api/building`. Approving, sending back and
changing the rules are admin-only (`403 not_allowed` for a member).

| Route | |
|---|---|
| `GET /projects/{id}/purchasing` | the tab in one call: package rows, order rows, contract coverage, totals, the rules, the plan's `activities` for the picker, `admin` |
| `POST /projects/{id}/purchasing/packages`, `…/from-contract` | a package typed, or made from contract lines |
| `GET`, `DELETE /purchasing/packages/{packageId}` | a package with its items, requests, comparison, award and orders |
| `PATCH /purchasing/packages/{packageId}` | rename, date, notes, the plan activity it supplies (`activityId`, empty takes it away); items and kind until it is awarded |
| `POST /purchasing/packages/{packageId}/requests` | ask suppliers (a list of supplier ids) |
| `PUT /purchasing/requests/{requestId}/offer`, `POST …/decline`, `DELETE …` | an offer, a refusal, a request withdrawn |
| `POST /purchasing/requests/{requestId}/link`, `GET`/`POST …/link/email` | the supplier's link, made from one of their requests; its email, drafted and sent |
| `POST /purchasing/packages/{packageId}/award`, `/approve`, `/reject` | propose or make the award; admin: approve, send back |
| `GET`, `PATCH /purchasing/orders/{orderId}`, `GET …/pdf` | an order, its stage and days, the PDF |
| `POST /purchasing/orders/{orderId}/deliveries`, `DELETE …/{deliveryId}` | record or remove a delivery |
| `POST /purchasing/orders/{orderId}/invoices`, `DELETE …/{invoiceId}` | enter or remove an invoice |
| `POST /purchasing/orders/{orderId}/close`, `/reopen`, `/cancel` | the order's end |
| `GET`, `PUT /purchasing/settings` | the company's rules (`PUT` is admin-only) |

The supplier's page is outside `/app/api` and so outside the module gate: `GET /app/share/issues/{token}/data` (its `requests`
list is what the supplier is asked) and `POST /app/share/issues/{token}/requests/{requestId}/offer` and `…/decline`. They work
while the company is active, the supplier isn't archived and the link is on; a request addressed to another supplier is `404`,
a decided package `409 already_awarded`, a name under two characters `422 name_required`.

Errors use the shared contract: `409 conflict` for a stale write (every write is compare-and-set), `409 not_awarded` for an
order action on a package that isn't, `422` with a code and a field for invalid input (`activity_not_found` for a plan activity
the project's plan doesn't have).

## Limits

500 packages per project, 300 lines per package, 20 suppliers per package, 200 deliveries and 100 invoices per order, a lead
time up to 3,650 days, an approval limit up to 100,000,000 €.

## Events, notifications and agents

Nineteen events (`purchase_package.created`, `.updated`, `.deleted`, `.consulted`, `.offer_received`, `.offer_declined`,
`.award_proposed`, `.awarded`, `.award_rejected`, `.deadline_near`, `.deadline_passed`; `purchase_order.issued`, `.updated`,
`.delivery_recorded`, `.delivered`, `.late`, `.invoice_added`, `.closed`, `.cancelled`) go to the activity log. Agents can react to
six: **an award is proposed**, **a purchase gets close to its award day**, **a purchase passes its award day**, **an order is
issued**, **an order is delivered** and **an order is late** (`DomainEventTypes.specs`); an agent's run has `purchase` variables
(name, number, project, item count, value, and for a package tied to the plan `activity`, `awardBy`, `daysToAward`,
`awardTiming`) and the subjects `purchase_package` and `purchase_order`, which the bell, the activity log and a run open through
`AGENT_SUBJECT_OPENERS`.

## Late orders (`PurchaseOrderWatch`)

Every hour, on a lease (job `purchase-order-watch`, first look eight minutes after the app starts), the watch looks at the
orders of every active company that has both modules. An order is late by `ProcurementRules.isLate`: open, expected before
today, not delivered in full (a part delivery is still late). The first look at a late order appends `purchase_order.late`
(`daysLate` in its payload, the supplier among its related records, so it shows in the supplier's history too) and rings the
admins' bell (`procurement_order_late`, opening the order). The **expected day it was told for** is kept on the order
(`lateAlertedFor`) and moved by a compare-and-set on the order's status, its expected day and that marker, so it is said once
however often the watch looks, once more if the team gives it a new day that then passes (a new promise), and never twice for
two instances. The marker write leaves `updatedAt` alone, so a person editing the order is not refused because a watch ran.

- **Calendar days, not working days**: goods arrive when the supplier says, Saturdays included. The first look is the day after
  the expected day.
- Left alone: an order with no expected day (an offer without a lead time promises none), delivered in full, closed, cancelled,
  or in a project that is on hold, finished or cancelled (only planned and active projects are looked at, as `TaskWatch` does).
- The bell goes to the admins only. A company that wants the site manager or the buyer told sets up an agent on **a purchase
  order is late**; its run reads `order.daysLate`, `order.expectedOn` and `order.supplierName`.

## What the orders commit (the forecast)

Open orders are what the project's cost forecast calls **committed**: the part of a supplier's orders above their bills
on the project ([building-projects.md](building-projects.md#job-costing)). `CostForecast.expectedCents(order)` reads
`status`, `deliveredCents`, `invoicedCents` and `totalCents`; change those and the forecast moves. An order's invoices are
matching records here, not payments: the forecast only lets a bill in Payments, linked to the project and the supplier, take
money from committed to spent.

## Linked to the plan (`PurchaseDeadlineWatch`)

A package can **supply an activity of the project's plan**, chosen in its form. The plan then says by which day the package has
to be awarded: `ScheduledActivity.awardBy`, the activity's latest start less its lead time (`leadDays`, calendar days; see
[building-projects](building-projects.md)), so the day moves when the plan does and nothing about it is stored.
`ProcurementRules.awardDeadline(pack, activity, today)` reads it and says:

| `awardTiming` | When |
|---|---|
| `DONE` | an award is approved: that ends the question, whatever the day |
| `OK` | ten days or more are left |
| `NEAR` | **fewer than ten days left**, the day itself included (`AWARD_WARNING_DAYS`) |
| `OVERDUE` | the day has passed, or the activity has begun (or finished) and nothing is awarded |
| `NO_DATE` | the activity has no lead time, so the plan has no day for it |

A package that supplies nothing, or whose activity has left the plan, has none of this. An award that waits for an admin is not
an award yet: the package is still looked at.

- **The Purchasing tab** shows it on each row (a sub-line "for 3.2 · Partitions · award by …", the pill `Award in N days` or
  `Award overdue`, an overdue row marked as the late orders are) and in the "To award" KPI ("N due by the plan"). The package's
  record has `Plan activity` and `Award by` fields. The DTOs carry `awardBy`, `awardDays` (negative once past) and
  `awardTiming`, worked out once per project from the plan as of the company's today; the tab also lists the plan's
  activities (`activities`, with the day each has to be awarded by) for the picker.
- **The picker** is a select in the package's form. Chosen, it says what the plan says of that activity: the day, that the
  day has passed, that the work has begun, or that the activity has no lead time (and where to set one). The form sends
  `activityId` only when it changed.
- **The link has to be an activity of the project's plan** when it is made or changed (`422 activity_not_found`). One already
  there may outlive its activity: when the activity is deleted the package keeps what it stored and shows no deadline until
  it is linked again. An edit that doesn't mention `activityId` leaves the link, an empty one takes it away, and the lock after
  an award (`package_locked`) doesn't cover it.
- **The watch.** Every hour, on a lease (job `purchase-deadline-watch`, first look nine minutes after the app starts), it looks
  at the packages with a linked activity and no approved award (`awaitingAward`) in the planned and active projects of every
  active company that has both modules. `NEAR` appends `purchase_package.deadline_near` and rings the admins' bell
  (`procurement_deadline_near`, opening the package); `OVERDUE` appends `purchase_package.deadline_passed` and rings it again
  (`procurement_deadline_passed`). What was told is kept on the package as `deadlineAlert` (`key`: the award day, or `started`
  when the work began with nothing awarded; `level`: 1 near, 2 passed) and moved by a compare-and-set that needs the same
  activity, no approved award and a different key or a lower level: each step is said once however often the watch looks, once
  more when the plan moves the day (a new situation), and never twice for two instances. The write leaves `updatedAt` alone, as
  the late-order marker does, so a person editing the package is not refused because a watch ran.
- **Calendar days**, as the plan's lead times are. A paused, finished or cancelled project is not looked at.
- The bell goes to the admins only. A company that wants the buyer or the site manager told sets up an agent on **a purchase
  gets close to its award day**; its run reads `purchase.awardBy`, `purchase.daysToAward` and `purchase.activity`.

## On the page

`app/procurement.js` (names start `prc`) draws the tab, the package and order records, and the forms; `projects.js` hosts it as
the **Purchasing** tab, whose count is the packages still waiting for a decision (to award, plus in approval). Strings are
under `app.building.procurement` in the three catalogs.

Things the page does that look odd until you know why:

- **Forms replace the drawer's content, they don't open on top of it.** `openFrom(here, open)` pushes a trail entry so the
  form's back arrow returns to its parent. A form opened *from a form* (the decline form from the offer form) opens in place;
  pushing the parent again made the package link to itself.
- **`prcDrawer`** wraps `openDrawer` and scrolls the body to the top, because the drawer keeps its scroll position when its
  content is replaced (an order used to open already scrolled down).
- **A package's drawer reloads on return.** `closeDrawer` pops the trail and calls `open()`, which fetches again, so what a
  nested form saved is already there.
- The award button says **Send for approval** when the chosen total is above the limit and the person isn't an admin (the
  form recomputes it live), so nobody is surprised that the orders weren't issued.
- **Send the link** (`openRequestLinks`) is a drawer in the trail like the forms. A supplier without a link has a button that
  makes it, and one link serves every request of that supplier. `prcViaLinkText` builds the "Sent from their link by … · from
  address · browser" line that the suppliers table and the offer form share.
- Amounts are `fmtEUR` money marks (blurred while the eye toggle hides amounts); live sums in a form use the same helper.

## Gotchas found building it

- A KPI cell's sub-line is `nowrap` with an ellipsis on purpose; the fix for a clipped one is shorter copy, not new CSS.
- `.pill` is a flex box, so two pills in a row stack; `.pill-group` puts them side by side, and `.tbl__pills` is the vertical
  grid for a table cell.
- The shared table styles pad `tbody` cells only. The comparison's totals row needs its own padding (`.compare tfoot td`).
- `.sel:focus` used the `background` shorthand and wiped the select's chevron on focus; it is `background-color` now.
- The dashboard's `api()` wants `body` already as a JSON string.
- **The award days come from the plan, so a plan write makes the Purchasing overview stale.** `schedule.js` keeps a saved plan
  through `planKeep`, which calls `prcPlanChanged`; that fetches the overview again in the background if the tab was ever
  shown, so the tab and the form's picker are right without a reload.
- A date followed by a pill in a record's field is inline text and `.pill` (not `.pill-group`, which is a flex box that would
  put the pill on its own line).
- The team's stamp is a staff member's **email address**, so the supplier's DTO shows `receivedBy` only for an offer the
  supplier sent themselves; an offer the team typed shows "Recorded on …" and no name.
- The `hidden` attribute doesn't hide a `.btn` (the component sets `display`), so the supplier's "we won't bid" is one button
  that renames itself on the first press, not a second, hidden one.
- A thank-you at the top of the supplier's page is out of sight when the page scrolls to the request just answered, so it is
  drawn inside that request.

## Not done yet

- **A file with an offer.** The supplier types the numbers on their page; attaching their own quote (a PDF) isn't built.
- **Photo of the delivery note**, **a budget import from a spreadsheet**, **a rating of suppliers per job** by weighted
  criteria, and **the quantity installed** (only the installation day exists).
- **Commitments per item**: the project's forecast reads these orders as committed cost (above) but takes what is still to
  come as one number per project; the remaining cost per item and a budget per chapter aren't built.
- Approval by **several limits** (for example a site director under one value, the company's direction above another) and
  by role; today one limit and "an admin".
- `purchase_package.award_rejected` is logged but not something an agent can listen to.
- **Reminders**: the watch says each step once to the admins and agents. It doesn't remind a supplier who hasn't answered, nor
  tell a package again every few days while it stays overdue.
