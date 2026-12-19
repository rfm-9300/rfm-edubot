---
updated: 2026-12-19
---

# Building: handover records and the final dossier

The **Handover** tab of a project record is where the company hands the finished work to the client and closes the paperwork.
It has two parts that do not depend on each other: **handover records** (what is reserved, which keys and documents are
delivered, how long the warranty runs, signed on the screen by both sides) and the **final dossier** (the list of papers the
client is owed, with the files kept as they arrive). Both need only the **Projects** module (`DashboardFeature(PROJECTS)`). What a
signing keeps as *pending* and what can stop it are the project's **issues**, which exist with the Site issues module: the
**critical** ones are the [snag lists](building-snag-lists.md)' flag, and without that module nothing is pending and nothing blocks.
The plan this belongs to is [`docs/plan-construction-suite.md`](../docs/plan-construction-suite.md).

## A handover record

A record is a **draft** until it is signed, and **signed** for good after that.

- **Number**: `AR-001`, `AR-002`… per company, from a sequence (`handover_number`), never reused. A project can have at most 20
  (`409 too_many_handovers`): a provisional one, a definitive one and room for a partial one.
- **Fields**: `kind` (`PROVISIONAL`, the default, or `DEFINITIVE`), `date` (defaults to today in the company's zone and is
  required), who receives for the client and their role, who hands over for the company, `reservations` and `delivered` (lists of
  lines: at most 50 lines of 300 characters, blanks dropped), `warrantyMonths` (1 to 600; **0 clears it**) and notes. The end of
  the warranty is the handover's day plus the months (a month end is clamped), computed, never stored. On an edit a field left out
  keeps what is stored and an empty one clears it.
- **Edit and delete** only while it is a draft (`409 signed_locked` after). The edit is guarded by `updatedAt`, so two editors
  cannot overwrite each other (`409 conflict`).
- A project with a **signed** handover **cannot be deleted** (`409 has_handover`; the confirm says so and the way out is to cancel
  it). Drafts and the dossier go with the project, files included.

## Signing

`POST /handovers/{id}/sign` takes both names and two **drawn signatures**:

| Field | Rule |
|---|---|
| `clientName`, `companyName` | required (`client_name_required`, `company_name_required`), at most 160 characters |
| `clientSignature` | **required** (`signature_required`): a PNG as base64 or as the `data:image/png;base64,` address a canvas gives |
| `companySignature` | optional: the company may sign on paper, and the PDF then leaves the box empty |
| `overrideReason` | only an administrator may send one (below) |

A picture is read by `SignatureImages`: at most 200 KB decoded (`signature_too_large`), a real PNG whose header says at most
2000 × 1000 (looked at **before** decoding, so a small file claiming a huge picture is never opened), and at least 30 visibly dark
pixels, so a blank canvas is `signature_empty` (anything else unreadable is `invalid_signature`). The screen's pad
(`hoSigPad`) draws at the device's pixel ratio capped at 2 and at most 1800 pixels wide, and counts a stroke shorter than 24 pixels
as nothing, so a dot or a scratch is not a signature.

**What stands in the way**: any project issue that is `critical` and not `CLOSED` (a *fixed* one still blocks until it is
checked) makes the signing `409 critical_open` with the count in `detail`. An **administrator** (`ctx.isAdmin()`: a company admin
or an operator looking in) can sign anyway by sending `overrideReason` (at most 1,000 characters, `reason_too_long`); anyone else
who sends a non-blank reason gets `403 not_allowed`, and a blank reason counts as none. The reason, who gave it and how many critical
items were open stay on the signature (`CriticalOverride`) and are printed in the PDF.

**What the signature keeps**, all in the one document that replaces the draft (the replace is conditional on the record being a
draft still, so a double click or two people signing at once sign it once; the loser gets `409 conflict`):

- when, who signed in the system (`by`, the staff email, shown in the dashboard and **not printed in the PDF**), and the two names;
- the **pending items agreed**: every issue not closed at that moment, critical first, then by priority and number, copied in (at
  most 300; `openTotal` says how many there were, and the screen and PDF say when some are not listed);
- the proof of where it came from, like an answer from a link: the first `X-Forwarded-For` address and the device
  (`LinkProof`, "Chrome · macOS"). It is request data, **advisory**, and the PDF says so in plain words.

A signed record is never edited again. The signature pictures are not in the JSON: `GET /handovers/{id}/signature/client` and
`…/company` serve the PNG (`private, no-store`, `nosniff`), and the screen fetches them through `apiBlob` with the user's token.
Signing writes `project.handover_signed` (payload `handoverNumber`, `kind`, `override`, `pendingItems`) on the project's timeline.

**An on-screen signature is not a qualified electronic signature** (no certificate, no time stamp from a trusted service). The PDF
and the screen both say so. A client who needs more than a record of who drew what, when and from where signs on paper, which the
record supports (the company's picture is optional, and the PDF can be printed and signed).

## The PDF

`GET /handovers/{id}/pdf` (inline, in the company's language through `BuildingCopy`, three languages): the project, client and site,
the day, both parties, the warranty ("24 months, until …", singular for one month), the reservations, the pending items (paginated
for a long list, with "Pending items not listed here: n" when the 300 cap cut it), what was delivered, the **critical items left
open** box with the reason when there was an override, and two signature boxes with the drawn pictures, the names and the day, then
the proof line and the not-qualified note. A draft prints too, its status line "Draft" and no signature. The signature boxes move to
the next page together when they don't fit.

## The final dossier

The dossier is a **checklist of papers** with the files kept beside it. A paper (`DossierItem`) has a title (required, 160
characters), a **category** (`AS_BUILT`, `TESTS`, `CERTIFICATES`, `DATASHEETS`, `DECLARATIONS`, `MANUALS`, `WARRANTIES`, `PHOTOS`,
`OTHER`), a `required` flag (default on), an optional supplier (who is to give it; it must be one of the company's), a
`receivedOn` day, notes (1,000 characters) and an optional file. At most 300 papers per project (`409 too_many_items`).

- **Received** means `receivedOn` is set. Keeping a file on a paper that has no day sets today; removing the file (`removeFile`)
  keeps the day, because the paper did arrive.
- **Counts** (`DossierCounts`, nothing stored): `total`, `required`, `received`, `requiredReceived`, `missing` (required and not
  received) and `complete` (**something is required and nothing is missing**; a dossier with no required paper is never complete).
  The tab's badge is `missing`.
- **Add the usual papers** (`POST /dossier/usual`) adds one paper for each of the eight usual kinds, in the company's language,
  skipping any title already on the list (case-insensitive); it answers how many it added and stops at the 300 cap.
- **Files**: a PDF, a JPEG or a PNG of at most 8 MB (`SupplierDocumentStore.MAX_BYTES`, the same as a supplier's documents). The kind is
  read from the **first bytes**, never from the name or the declared type (`415 file_type`; `413 file_too_large`). Files live on the PDF
  volume at `<root>/<company slug>/building/<project id>/dossier/<id>.<ext>` (so `PhotoStore.deleteProject` removes them with the
  project), are served inline with `nosniff` and `no-store`, and are deleted with their paper, when replaced, or when removed. A
  failed insert deletes the file it just wrote.
- **The index PDF** (`…/dossier/pdf`) lists the papers by category with their state, day, supplier and file name, and the counts. A
  dossier with no papers still prints. **The ZIP** (`…/dossier/zip`) is `00-index.pdf` plus every file in a folder per category
  (`03-Certificates/01-Fire safety.pdf`, the folder and file names in the company's language and cleaned of separators and
  characters Windows refuses). It is streamed (`respondOutputStream`), each file read when its turn comes, so a large dossier is
  never held in memory.

## API

All under `/app/api/building`:

| Route | |
|---|---|
| `GET`, `POST /projects/{id}/handovers` | the project's records (newest day first) with `criticalOpen` (the critical issues that stand in the way) and `canOverride` (whether the caller may sign over them); make a draft (201) |
| `GET`, `PATCH`, `DELETE /handovers/{id}` | the detail (with the snapshot and proof once signed); edit and delete a draft |
| `POST /handovers/{id}/sign` | sign (answers the signed record) |
| `GET /handovers/{id}/pdf`, `GET …/signature/{client\|company}` | the document, a drawn picture |
| `GET`, `POST /projects/{id}/dossier` | the papers with their counts; add one (multipart: `title`, `category`, `required`, `supplierId`, `receivedOn`, `notes`, `file`) |
| `POST /projects/{id}/dossier/usual` | the usual papers: `{added, dossier}` |
| `PATCH`, `DELETE /dossier/{itemId}` | edit (multipart, with `removeFile`); delete |
| `GET /dossier/{itemId}/file`, `GET /projects/{id}/dossier/pdf`, `…/dossier/zip` | the file, the index, the ZIP |

Refusals are an `ErrorBody` with a stable code the screens translate (`app.building.handover.err.*`, `app.building.dossier.err.*`,
and `has_handover` among the shared project errors): `invalid_kind`, `date_required`, `invalid_date`, `name_too_long`,
`role_too_long`, `notes_too_long`, `too_many_lines`, `line_too_long`, `invalid_warranty`, `too_many_handovers`, `signed_locked`,
`already_signed`, `critical_open`, `reason_too_long`, `not_allowed`, the signature codes above, and for the dossier `title_required`,
`title_too_long`, `invalid_category`, `supplier_not_found`, `too_many_items`, `file_too_large`, `file_type`. Everything is tenant-scoped;
another company's id is a 404.

The tests: `HandoverRulesTest` (the signature picture rules, the device label, the counts, the ZIP's names; 7), `HandoverApiTest`
(HTTP, 8: access and isolation, the draft's life and numbering, what signing checks, the snapshot, proof and immutability, the critical
block and the administrator's override, the project delete rules, the PDF's text, and a long list's pagination) and `DossierApiTest`
(HTTP, 8: access and validation, the papers and their counts, the usual papers and the cap, the file rules, delete with the project,
the index and the ZIP, an empty dossier and a long one's pagination).

## On the page

`app/handover.js` (names start `ho`) draws the tab (KPIs; the critical items as a worklist; the records as a table with the state, the
override pill, the pending count and the warranty), the record's drawer (KPIs, fields, the lists, then once signed the signature
panel with both pictures, the override notice and proof, and the pending items agreed), the form, and the signing form: both names
and two canvas pads (`.sigpad`), the override reason for an administrator when critical items are open (or, for anyone else, a notice
that says it is blocked and the button disabled), a confirm that says the record is locked once signed, and on a missing field a toast
**and** a move to the field. `app/dossier.js` (`dz`) draws the dossier's part of the tab (the head with the three tools and the
progress, a table per category, the form with the file input). `projects.js` loads both (`/handovers` and `/dossier`) with the record
and adds the tab after Snag lists. The classes and the one colour exception (the pad and the pictures stay paper in both themes) are in
`design-system/components.md`.

## Gotchas found building it

- The project record's tabs (up to 17) were **one strip that scrolled sideways**, reachable only by a trackpad, and a render put it back at
  the start. They are now grouped in two rows that wrap (`PROJECT_TAB_GROUPS` in `projects.js`; [dashboard-ui.md](dashboard-ui.md)),
  so nothing scrolls and `keepTabInView` is gone. A new tab goes in a group there, and needs a `PROJECT_TABS` entry for its label and count.
- A new drawer **kept the scroll offset** of the one before it (the drawer's body is one element), so a long record opened part-way down.
  `openDrawer` now resets it and takes focus with `preventScroll`.
- Multiple category tables one under another size their columns independently: `bldPanel`'s `tableClass` and `.tbl--dossier`
  (`table-layout: fixed`) line them up.
- `setPointerCapture` throws for a pointer that is already gone; the pad catches it so the stroke is still drawn.
- A test of the PDF text compares **upper-cased** text: the header upper-cases the status line and the section headings.
- Copy with a count in a sentence ("1 items", "1 months") breaks in three languages. Put the count after a colon ("Pending items not
  listed here: 3") or keep a singular key (`pdf.handoverWarrantyValueOne`).

## Not done yet

A **merged, indexed PDF** of the whole dossier with bookmarks (the ZIP and the index PDF exist, and merging needs a PDF merge
step that handles scanned images), a **public page** where the client signs on their own device (today the team holds the pad: that
page needs the link, proof and rate-limit work of the other share pages), a **qualified signature** through a trusted provider, a
warranty **claims** register after the handover, a **satisfaction survey** and the **economic closure** of the work.
