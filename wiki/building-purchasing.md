---
updated: 2026-12-18
---

# Building: purchasing, starting with supplier documents

The construction suite's purchasing area hangs off the suppliers the company already has ([crm-directories](crm-directories.md)).
This page is the **Documents** tab of a supplier: the papers a supplier gave the company (insurances, licences,
certificates, clearances), each with the last day it is valid, a file when there is one, and an alert to the company's admins
as a document nears its end. Price requests, the comparison of offers, awards, orders, deliveries and invoice matching are in
[building-procurement](building-procurement.md), where an expired paper of a chosen supplier is warned about and, if the company
says so, blocks the award. Everything here needs **both** the Suppliers and the Projects module; a company with only one of them
sees none of it.

## A document

A document belongs to a supplier and has a **kind** (insurance, licence, certificate, tax clearance, social security
clearance, health and safety, contract, other), a title, a reference, who issued it, the day it was issued, **the last day it is
valid** (`expiresOn`, empty for a paper that doesn't end), notes and, optionally, one file. The page lets the title stay
empty and then sends the kind's name as the title; the API insists on one.

- **States** come from today in the company's time zone: `NO_EXPIRY` (no day), `VALID`, `EXPIRING` (60 days or fewer to go,
  and the last valid day itself counts: `daysLeft` is 0 that day) and `EXPIRED` (the day after). `daysLeft` is negative once
  it has ended. The list is sorted by the day it ends, soonest first, papers that never end last, then by title.
- **Limits:** 100 documents per supplier, title and issuer 160 characters, reference 80, notes 1,000, file 8 MB.
  `expiresOn` before `issuedOn` is refused (`expiry_before_issue`); a date that isn't `yyyy-MM-dd` is `invalid_date`.
- **Archive, not delete.** A supplier that has documents can't be hard-deleted: `SupplierRepository.delete` checks
  `building.supplier_documents` as well as the payments (409 `in_use`), so the page offers Archive. The supplier's
  record counts its documents client-side too, so it goes straight to the Archive question.

## The files

PDF, JPEG or PNG only, told apart **by their first bytes** (`DocumentFileType.of`), never by the name or the content type the
browser sent: 415 `file_type` for anything else, 413 `file_too_large` over 8 MB. A PDF may have stray bytes before its
`%PDF-` mark (the first 1,024 are searched). A file lives on the PDF volume, beside the project photos, at
`<root>/<company slug>/suppliers/<supplier id>/<new object id>.<ext>`; each upload gets a name of its own, so replacing a
file writes the new one **before** the old one is deleted, and removing the file or the document takes it from the disk. The
name shown and kept is what the person called it, cleaned (no folders, quotes or control characters, 120 characters at most
with the extension kept, `document.<ext>` when nothing is left).

`GET /supplier-documents/{id}/file` answers with `Content-Disposition: inline`, `Cache-Control: private, no-store` and
`X-Content-Type-Options: nosniff`. The dashboard sends its token in a header, so a link can't open the file: the page fetches
it and shows it in a new tab with `openPdf` (`billing.js`, the way quotes' and invoices' PDFs open), so a PDF or a picture
appears in the browser's own viewer and nothing is downloaded.

## The alerts (`SupplierDocumentWatch`)

Every hour, on a lease (job `supplier-document-watch`, first look seven minutes after the app starts), the watch looks at
the documents of every active company that has both modules, and for each whose supplier isn't archived works out its
**step**: how many of the lines 60, 30 and 15 days it has crossed (0 to 3), or 4 once it has ended (`ExpiryAlerts`). A document
whose step is higher than the `alerted` it carries gets one event and one notification, and `alerted` moves to that step.

- **Each line is said once.** `markAlerted` is a compare-and-set on the document's id, its expiry day and `alerted < step`, so
  two instances or an edit in the middle can't repeat or misplace an announcement.
- **A watch that was off** (or a document found late) says the line the document is at, once, not every line it missed.
- **A day typed in counts as seen.** Creating a document, or saving a new `expiresOn`, sets `alerted` to the step it stands
  at, so the admins are told about the *next* line, not about something the person just looked at; an edit that leaves the
  day alone keeps `alerted`, and one that changes nothing writes nothing. A renewal (a later day) starts the alerts over.
- **An archived supplier's documents are left alone**, and are announced when the supplier comes back (their `alerted`
  hasn't moved).
- **What it writes.** `supplier_document.expiring` (payload `window`, 60, 30 or 15, and `days` left) or
  `supplier_document.expired` (`days` ago), related to the supplier, and a bell notification to the admins
  (`supplier_document_expiring` or `supplier_document_expired`; params title, supplier, days, window; opens the supplier on its
  Documents tab). Both events are ones an agent can listen to; `.added`, `.updated` and `.deleted` are history only.
- **For agents.** The subject type is `supplier_document` (module Suppliers), with the root `document`: id, kind, title,
  reference, issuer, issuedOn, expiresOn, status (the state), `daysLeft`, `isExpired`, and `supplierName`, `supplierPhone`,
  `supplierType`. There is no client.

## API

All under `/app/api/building`, behind `SupplierDocumentRoutes` (`DashboardFeature(SUPPLIERS, PROJECTS)`):

| Route | |
|---|---|
| `GET /suppliers/{id}/documents` | the supplier's documents with `total`, `expiring` and `expired` |
| `POST /suppliers/{id}/documents` | multipart: `kind`, `title`, `reference`, `issuer`, `issuedOn`, `expiresOn`, `notes`, optional `file` |
| `GET /supplier-documents/summary` | one row per supplier that has documents: total, expired, expiring, next expiry (the list's column) |
| `GET`, `PATCH`, `DELETE /supplier-documents/{id}` | a document; `PATCH` is multipart too, a field left out keeps its value, an empty one clears it, `removeFile=true` drops the file |
| `GET /supplier-documents/{id}/file` | the file |

## On the page

`app/supplier-documents.js` (names start with `sdoc`) draws the tab, the form and the list's column; `payees.js` hosts them in
the supplier's record (a **Documents** tab between Usual services and Payments, with the count; the documents that ended or are
about to are in the profile's *Needs attention*; "Add a document" sits in the record's foot beside "Add payment").

- The suppliers' list has a **Documents** column (on by default when the company has the Projects module), fed by the summary
  endpoint, loaded with the list and refreshed after every write (`sdocChanged`): a red "N expired", else an amber "N
  expiring", else a green "N valid", nothing for a supplier without documents.
- The form is multipart `FormData`. Choosing a file un-ticks "Remove the stored file" and ticking it clears the chosen file. A
  file over 8 MB is refused in the page before anything is sent; the server checks again.
- **The record comes back to its tab.** A record opened from a supplier's record returns to the tab it was on when it saves
  (`payeeTrailEntry(kind, p, tab)`; the project record always did). Before, adding a payment from the Payments tab landed
  on Profile.
- The bell, the activity log and an agent's run open a document through `AGENT_SUBJECT_OPENERS.supplier_document`, which opens
  the supplier on its Documents tab (`openSupplierDocumentById`). Status labels for an agent's conditions are in
  `app.building.supplierDoc.status`.

## Gotchas found building it

- "Within the first window" is `daysLeft <= 60`, so 60 days out is already `EXPIRING` and 61 is `VALID`; the first draft of the
  tests had the boundary a day out.
- To see the watch work on a local scratch database, a document has to be due and not yet told: saving one through the API marks
  it as seen, so set `alerted` back to 0 in Mongo (`building.supplier_documents`) and wait for the first look.

## Not done yet

Which kinds of document a company requires of a supplier (per kind of supplier, or per package): awards today look only at a
paper that has *expired*, not at one that is *missing*. The supplier uploading their own documents from a link (a supplier
portal), a reminder to the *supplier* by email or WhatsApp as their paper nears its end, a rating of suppliers, and a preview
inside the page instead of a new tab.
