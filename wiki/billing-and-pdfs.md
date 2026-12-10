---
updated: 2026-12-10
---

# Quotes, invoices, payments and PDFs

Documents and money: quotes and invoices, installments and cancelling, payments to suppliers and employees (also repeating ones, and the month filter), and the generated PDFs. The Serviços rows that invoices bill are in [catalog-services-bookings.md](catalog-services-bookings.md).

## Repeating payments and the month filter (2026-11-18)

Rodrigo asked for a month filter on Payments and for payments that repeat. Decisions:

- **A repeating bill is N ordinary payments made at once**, not a rule that makes the next one later. The form's
  Repeat (weekly, monthly, every 3 months, yearly) and a count (2 to 24, the installments' cap) become
  `repeatEvery` and `repeatTimes` on `POST /crm/payments`; `PaymentRepository.createRepeating` numbers each
  `PAG-…`, writes them with `insertMany` and appends a `payment.created` per payment. Why upfront: nothing runs
  in the background, and the next months show in the list and the month filter right away. The cost is that
  a bill with no end can't be made (pick 24 and make more later) and that agents' `payment.created` triggers
  fire once per payment. The answer is the first payment, so a caller expecting one payment still gets one.
- **Each payment keeps its own life.** They share a `series` (`seriesId`, position, size, how often; flat
  fields on the document, absent on older payments) that only labels them: paying, cancelling, deleting or
  changing one touches no other. Nothing stops a series as a whole yet ("cancel the rest" was left out
  because it wasn't asked for).
- **Dates count from the first, not from the one before** (`PaymentRecurrence.dueDates`, with
  `addMonthsKey` and `paymentDueDates` in the browser as its twins), so a bill due on the 31st falls on the
  28th of February and goes back to the 31st in March. `PaymentRecurrenceTest` pins it.
- **The month filter is client-side**, like the page's other filters: a `.sel` of All months and the months
  payments fall due in (this month always there), ‹ › through that list, a This month chip, and the three
  stats follow it. The list endpoint still caps at 200 payments, oldest due date first, so a company past
  200 would not see its newest in the month filter either; raise or page it before that is a real case.
- **Pending means due by the end of next month (2026-12-10).** Rodrigo found Pending full of a repeating
  bill's later months, and payments past due showing as Pending. The list now shows a status of its own,
  `paymentListStatus` in `app/payments.js`: past due is Overdue (nothing on the server flips a payment to
  `OVERDUE`, so the list's Overdue chip used to find nothing), still to pay and due after next month is
  Scheduled, and the rest is the stored status. Chips, pills, row colours, search, the count and four
  stats (Paid, Scheduled, To pay, Overdue) all use it, and so does the payment detail. Scheduled is the
  list's only: the API, Home and the assistant don't know it.

## Construction projects (2026-10-21)

What Building ([building-projects.md](building-projects.md)) adds to the CRM's documents:

- **A payment can name the project it was for** (`projectId`, like `clientId`: on create, or `PATCH
  /crm/payments/{id}/project`), with the projects module; the project's costs count it, and deleting
  the project leaves the payment for no project.
- **Invoices carry a `projectId`** when Building made them: a measurement's (with its
  `measurementId`) and the retention's release. Cancelling or deleting either frees the work through an
  `InvoicedWork` hook, so `crm/` never imports `building/`.
- **Building writes its own PDFs** (`building/BuildingPdf`, measurements and the diary) in the
  company's language; `PdfGenerator` below stays the quotes' and invoices', Portuguese-only.

## A quote becomes an invoice or a service, once (2026-10-20)

Rodrigo asked that a quote can also be converted to a service, besides an invoice. Decisions:

- **One Serviços row with all the quote's lines** (`crm.client_services.quoteId`), named after them like a
  service typed without a name ("Limpeza + Vidros", the part of each line before " - ",
  `QuoteServicing.nameFrom`, the twin of `serviceNameFrom` in `app/services.js`). The quote detail's
  form asks for the work date (today by default; the API dates it today in the company's timezone when
  none is sent) and an optional name. The quote turns accepted, as when it becomes an invoice (Rodrigo
  confirmed this), and the row is invoiced later with the client's other open work (Serviços → Invoice).
- **A quote is billed once.** `QuoteInvoicing.billedBy` refuses a conversion while the quote has an
  invoice that isn't cancelled (`already_invoiced`) or a row made from it that isn't cancelled
  (`already_serviced`). The dashboard routes, the assistant's `convert_quote_to_invoice` (also before
  its confirmation card) and the agents' invoice-from-quote step (which skips with `quote_serviced`)
  all apply it. Cancelling or deleting the row frees the quote, and reopening a cancelled row whose
  quote has been billed since answers `409 quote_billed`.
- **Or by a project's measurements** (Building, 2026-10-20, [building-projects.md](building-projects.md)).
  The first measurement of a project made from the quote sets `crm.quotes.projectId`; `billedBy` then
  answers `already_measured` (409 on the routes, a message in the assistant, `quote_measured` in the
  agents' step), and the quote detail says the project bills it. A quote invoiced or serviced first
  can't be measured (`quote_billed`). Measurement invoices carry `projectId` and `measurementId`
  (the invoice record links back to the project) and no `quoteId`.
- **A quote can be deleted** (`DELETE /app/api/crm/quotes/{id}`, `QuoteService.delete`, 2026-10-22, from the
  board card TES-3): for good, with no event, and its number (`ORC-…`) isn't reused. It is refused while
  the quote is billed, by the same `billedBy` as a conversion, so the answers are the same
  `409 already_invoiced` / `already_serviced` / `already_measured`; cancelling or deleting the invoice or
  the Serviços row frees it. The quote detail only offers Delete when it finds none of them. What is left
  pointing at a deleted quote: a cancelled invoice or Serviços row (`quoteId`) and a project made from it
  (a project copies the quote's lines as its own contract). Every reader already treats a missing quote as
  "no number", and the invoice and project drawers show their "open the quote" button only when
  `quoteNumber` is set.
- The invoice that bills the row carries no `quoteId` (it bills services), so the quote detail finds it
  through the row's `invoiceId` and shows both, and the row shows "From quote …" or opens the quote.
- API: `POST /app/api/crm/quotes/{id}/service` (`performedAt`, `name`, both optional; needs the Quotes
  and Serviços modules), `GET /app/api/crm/services?quoteId=`, `quoteId` on the row's DTO, and the
  `service.created` event's payload and related records.
- Not done: the dashboard assistant has no tool to turn a quote into a service. The mobile app turns
  an accepted quote into a service from its record and names `already_serviced` since 2026-11-10.

Verified with route, assistant and agent tests and in headless Chrome (pt-PT), both conversions
included.

**The company's logo on PDFs** is the one Settings → Appearance and the template studio upload
([dashboard-ui.md](dashboard-ui.md)). Uploads used to be accepted by file name, WebP included, which
PDFBox can't read: such a logo made every quote and invoice PDF of that company fail to generate. The
server now takes only PNG and JPEG, by the file's first bytes, and `drawLogo` falls back to the
company-name card when a stored logo can't be read.

## Supplier services, invoice tax code, installments, cancel and delete (shipped 2026-10-06, `17425b5`)

Rodrigo asked for four things: usual services per supplier, offered when registering a bill (he
first wrote "invoice/fatura" and confirmed he meant Pagamentos); a field on client invoices for the
code the tax office gives them; cancelling or deleting an invoice; and paying an invoice in parts
("400 €, half now and half later"), then the same cancel and delete for payments. Checked locally
(590 tests green, headless Chrome in light, dark, pt-PT and 390px, the PDF rendered) and shipped the
same day once he asked for it. Decisions that matter later, taken without asking him apart from the
Pagamentos question:

- **A supplier's services are their own list** (`crm.suppliers.services`: description, unit, a usual
  price or none when it varies; at most 50), not links into the catalog. The catalog holds sale prices
  and feeds the customer-facing bot's price answers (`list_standard_items`), so supplier costs stay out
  of it. The payment form shows the picked supplier's services as ticks: a tick fills the first empty
  line or adds one tagged `data-from-service`, unticking removes it, removing the line unticks it, and
  switching supplier drops the tagged lines. Nothing on the payment points back at the service. `PATCH`
  keeps them when omitted, replaces them on a list and clears them on `[]`.
- **The tax office code is taken to be the ATCUD** (`Invoice.taxOfficeCode`, at most 80 characters,
  labelled "Código AT (ATCUD)"). It is optional on create and added or changed later from the invoice
  detail, because it usually arrives after the invoice. The PDF prints it on the number line as
  `ATCUD:<code>` without doubling a typed `ATCUD:`. This is an assumption Rodrigo hasn't confirmed.
- **With installments, `dueDate` is the next open part's date** (the last part's once all are
  received). Agents' due-date sweeps, overdue flags, Home and the bot's tools therefore follow the plan
  without knowing about it. Money is counted part by part. The API always sends `paidEur` and
  `outstandingEur`. Home's outstanding subtracts received parts. Overdue, aging and due-soon count each
  open part by its own date. Collected and the cash-flow chart count each part in the month it came in
  (`Invoice.receipts()`, a Document twin in `OverviewService`, and `paidPartExpression()` for
  aggregations).
- **The installment rules are pure, in `InvoiceInstallments`.** Parts must add up to what is owed,
  at most 24 in all, and received parts are frozen. One part with nothing received removes the plan.
  `InvoiceRepository.change` writes only while the stored status and `installments` array still equal
  what was read, retrying three times. That works on mock data too, because Mongo compares numbers by
  value inside embedded documents (mongosh's Int32 matches the app's Long).
- **Mark paid** now receives every open part. It is idempotent (a second call used to move `paidAt`)
  and does nothing on a cancelled invoice. The last part received appends `invoice.paid`; a single part
  writes no event.
- **Agents get `invoice.amountDue`**: the open parts due by today or the due date, or everything owed
  without a plan. The three reminder templates print it instead of `invoice.total`. The text is
  unchanged for invoices without a plan, and existing agents keep their stored copy.
- **Cancel and delete differ.** Cancel keeps the invoice and its number as `CANCELLED`, and only
  works when nothing was received (`409 invoice_paid` / `installments_paid`). Delete removes any
  invoice. Both reopen the Serviços rows the invoice billed (`reopenInvoiced`). A cancelled invoice
  no longer blocks converting its quote again, in the dashboard route, the agents' convert action and
  the quote detail. Neither writes a domain event.
- **Payments got the same pair** the same day, at Rodrigo's request: cancel only while unpaid
  (`409 payment_paid` / `payment_cancelled`), delete in any state, both from the payment detail.
  `PaymentRepository.markPaid` now leaves a paid or cancelled payment as it is (it used to move
  `paidAt` and would re-pay a cancelled one). Cancelled payments already fell out of every money
  total, because Home, Financeiro and the records count only pending and paid ones.

`create-mocks` now seeds services on both suppliers, ATCUDs on FAT-001 and FAT-002, and FAT-002 in two
installments with the first one received.

Production rollout (2026-10-06): backup `mongo-20261006T130350Z.archive.gz` (also in GCS) right
before. The commit was rebased onto the mobile overhaul's merge (`977c2d3`, PR #44), which had moved
`main` since the session started. CI tested, built and deployed `17425b5`, Mongo was not bounced, and
there were 0 `ERROR` lines. No data migration: existing invoices read as paid in one go and existing
suppliers as having no services until someone edits them.

## Euro amounts round to cents (since `b6448f9`, 2026-10-01)

- **Euro-to-cents truncated everywhere** until this change: `lineItem()` and the services routes did
  `(eur * 100).toLong()`, so 4.35 € was stored as 4.34 € (1.15 → 1.14, 0.29 → 0.28) on quote, invoice,
  payment and service lines. `eurToCents` now rounds, as bookings already did; stored documents keep
  their cents.

## Quote and invoice PDFs: redesign (shipped 2026-09-29, `1d9b44e`)

Rodrigo asked to improve the generated PDFs. Production then had five active tenants: three on the
untouched default page, one on classic with its own layout and a red accent (most quotes), one on
band with teal (most invoices); both customized tenants fill in only the company name. So the redesign
keeps every style, preset and saved block position, and has to look right with sparse data.
Decisions that matter later:

- **One default page.** An empty `layout` prints `DocumentLayouts.DEFAULT` instead of a separate
  hardcoded page. DEFAULT's items block moved from y=290 to 312 (the old frame overlapped the client
  block by 14pt and the table header covered the client's address line); payment and terms moved to
  x=42. `DocumentLayoutsTest` now checks every preset, classic included, for overlapping frames.
- **Shared rules** for all styles: amounts `1 234,56 €`; accent text darkened to 4.5:1 on white (a
  yellow accent reads as dark gold) and text on accent fills chosen by contrast; issue date plus
  validity or due date on the title line; badges only for paid, overdue, cancelled and accepted;
  footer and "Página X de Y" on every page; real letter-spacing (PDF `Tc`), so labels copy as words;
  payment terms up to 6 lines and conditions up to 8 (they were cut at 4 and 2).
- **Classic** keeps its accent header bar, rounded rows and total pill, but rows are compact (a
  five-line quote used to spill onto a second page), the service/description split no longer repeats
  the description, and quantity × unit price prints under the amount when the quantity isn't 1.
- **Gotchas.** PDFBox throws `No glyph for U+…` on any character Montserrat lacks (emoji the AI may
  write into an item), so all text passes through a glyph filter. One `PdfGenerator` instance is shared
  and keeps per-document fonts and theme in fields, so `buildDocument` is `@Synchronized`. Labels are
  still Portuguese-only; the tenant's locale is not used.
- The studio preview mirrors these rules (`--doc-brand-text` and `--doc-brand-ink`, computed in
  `doc-template.js` with the generator's formulas). Downloads regenerate PDFs, so existing documents
  get the new look on their next download; files already sent keep the old one.

**PDF default terms (fixed in `9efdbbb`).** The old default payment terms were a construction
milestone schedule ("15% na adjudicação, 70% a meio da execução da obra…") left over from the first
customer, printed on every quote and invoice whose tenant left Settings → Documentos → "Condições de
pagamento" empty. That was every production tenant (34 invoices by 2026-09-29), and invoices also got
the quote line "válido por 30 dias". Nobody noticed because the template studio never showed it: its
`defaults` DTO had only default-valued fields, and with `encodeDefaults` off it serialized as `{}`.
Now invoices default to "Pagamento até à data de vencimento." with no terms section, and quotes get no
payment section and the 30-day line only without their own validity date. Empty sections are skipped,
and the studio receives the defaults and previews the same. Downloads regenerate the PDF on each
request, so old invoices download with the new text. Only files already sent (for example over
WhatsApp) keep the old wording. Gotcha for any DTO that must always carry its values: don't give its
properties default values.
