# Architecture

Multi-channel AI operations bot for a construction firm, built on Ktor 3.x (Netty), backed by MongoDB, calling OpenRouter for LLM inference and CRM tool calling. A tenant can bind WhatsApp and Instagram DM accounts to the same agent; the pipeline stays shared and channel-specific behavior is isolated at ingress and egress.

Automations ("Agents") and the Google/Gmail integration follow [plan-agents-automations.md](plan-agents-automations.md) and are described under [Agents and automations](#agents-and-automations) and [Google and Gmail integration](#google-and-gmail-integration) below. A company's own email address, which its mail is forwarded to and its email goes out from through Amazon SES, is under [Company email addresses](#company-email-addresses).

## Request Flow

```mermaid
sequenceDiagram
    participant WA as WhatsApp Cloud API
    participant W as WebhookRoutes
    participant D as DeduplicationService
    participant Q as MessageQueue (Channel)
    participant P as MessagePipeline
    participant R as RateLimiter
    participant AI as AiClient (OpenRouter)
    participant CRM as CRM Tools
    participant DB as MongoDB
    participant PDF as PdfGenerator

    WA->>W: POST /webhook (HMAC-signed)
    W->>W: Verify X-Hub-Signature-256
    W->>D: isDuplicate(eventId, inbound)
    D->>DB: webhook_events (unique index, keeps the queued message)
    W->>Q: enqueue(InboundMessage)
    W-->>WA: 200 OK (immediate)
    Note over D,Q: On startup, events still "received" from the last 30 min are re-queued

    loop Consumer → ConversationLanes (one conversation at a time per lane, 16 lanes)
        Q->>P: handle(inbound)
        P->>DB: findOrCreate User
        P->>DB: chat_flows + chat_flow_sessions (waiting in a flow, a tapped option, or a keyword)
        Note over P: No flow answers on a team-only channel: store the message for the team and stop
        P->>R: tryAcquire(waId)
        P->>DB: findOrCreate Conversation
        P->>DB: insert user Message (skipped if already stored)
        opt a chat flow step answers
            P->>DB: insert automation Message (origin flow:<id>:<step>)
            P->>WA: sendQuickReplies (Instagram), then markProcessed without the AI
        end
        Note over P: System messages from PersonaPrompt: persona, platform rules, date, CRM and booking rules, handoff
        loop max 5 tool iterations
            P->>AI: complete(contextMessages, crmTools + handoff_to_human)
            AI-->>P: text reply or tool_calls
            P->>CRM: execute tool calls
            CRM->>DB: clients / quotes / invoices
            P->>AI: append tool results
        end
        opt handoff_to_human (persona setting, WhatsApp and Instagram)
            P->>DB: pause auto-reply (autoReplyPausedBy = bot:handoff)
            P->>DB: notification for the team
        end
        P->>DB: insert assistant Message
        P->>WA: sendText reply
        opt quote/invoice created
            P->>PDF: generate PDF
            P->>DB: save pdfPath
            P->>WA: uploadMedia + sendDocument
        end
        P->>DB: markProcessed(eventId)
    end
```

## Component Map

```mermaid
graph TD
    subgraph HTTP["HTTP Layer (Ktor/Netty :8080)"]
        WR[WebhookRoutes<br/>WhatsApp + Instagram]
        DR[Dashboard API /app/api<br/>feature registry + module gate]
        AR[AdminRoutes<br/>backoffice · board · vault]
        WV[WebhookVerifier]
        Health["/health  /ready  /app  /backoffice"]
        AGR[Agent, integration<br/>and email routes]
        SP[StatusPages<br/>error contract]
        SH["Client's project page<br/>/app/share/{token}"]
    end

    subgraph Messaging
        MQ[MessageQueue<br/>Kotlin Channel]
        MP[MessagePipeline]
        DS[DeduplicationService]
    end

    subgraph Domain
        UR[UserRepository]
        CR[ConversationRepository]
        MR[MessageRepository]
        CS[CRM services<br/>ClientDirectory · QuoteService<br/>InvoiceService]
        CRM[CRM repositories<br/>clients quotes invoices<br/>suppliers employees payments]
        RL[RateLimiter<br/>token bucket]
        CF[ChatFlowRepository<br/>menus before the AI]
        DA[Dashboard AI Assistant<br/>threads, settings, confirmed changes]
        EV[DomainEventLog<br/>domain_events outbox]
        TC[Time clock<br/>shifts, punches, work sites,<br/>phone keys, timesheets]
        BLD[Building services<br/>projects, diary, photos, issues,<br/>change orders, measurements]
    end

    subgraph Automations["Agents runtime"]
        ADP[AgentDispatcher<br/>events]
        ASC[AgentScheduler<br/>time, on a lease]
        AEX[AgentRunExecutor<br/>steps, approvals, guardrails]
        NT[Notifications + tasks]
    end

    subgraph Integrations
        GI[GoogleIntegration<br/>OAuth + token refresh]
        MB[MailboxIntegration<br/>company addresses]
        MI[MailboxInbound<br/>SNS endpoint: forwarded mail]
        ES[EmailService<br/>SES or Gmail send]
        GS[GmailSyncWorker<br/>inbox, on a lease]
        EI[EmailInbox<br/>Email page: threads,<br/>suggested actions, replies]
    end

    subgraph External
        AI[AiClient<br/>OpenRouter]
        OC[OutboundClient<br/>WhatsApp / Instagram]
        PDF[PdfGenerator<br/>PDFBox]
        GAPI[Google OAuth<br/>+ Gmail API]
        AWS[Amazon SES + S3 + SNS<br/>eu-west-1]
    end

    subgraph Persistence
        Mongo[(MongoDB<br/>wabot · wabot_platform · wabot_runtime)]
    end

    WR --> WV
    WR --> DS
    WR --> MQ
    MQ --> MP
    MP --> UR & CR & MR & CRM & CS & RL & DS & CF
    MP --> AI
    MP --> OC
    MP --> PDF
    DR --> CS & CRM & DA & TC & BLD
    AR --> CS & CRM
    CS --> CRM
    BLD --> CS & CRM
    SH --> BLD
    DR & AR & AGR -. refusals .-> SP
    TC --> NT
    DA --> AI & CS & CRM & Mongo
    DA --> OC
    DA --> AEX
    CRM --> EV
    EV --> ADP
    ADP & ASC --> AEX
    AEX --> CRM & AI & OC & ES & NT
    AGR --> AEX & GI & MB & ES & EI
    EI --> ES & AI & CRM
    ES & GS --> GI
    ES --> MB
    GI --> GAPI
    MB --> AWS
    AWS -. SNS notification .-> MI
    MI --> MB
    ES & GS & MI --> EV
    UR & CR & MR & CRM & DS & CF --> Mongo
    EV & AEX & NT & GI & MB & MI & ES & GS & EI & TC & BLD --> Mongo
    Health --> Mongo
```

## Package Boundaries

| Package | Responsibility |
|---|---|
| `webhook/` | HTTP edge: HMAC signature verification, GET challenge + POST routing |
| `messaging/` | `MessageQueue` (Channel), `MessagePipeline` orchestrator, `DeduplicationService` |
| `conversation/` | `User`, `Conversation`, `Message` repositories + domain models |
| `crm/` | Client, quote, invoice, supplier, payment models/repositories; the write services every caller shares (`ClientDirectory`, `QuoteService`, `InvoiceService`, with `ClientDraft` validation); CRM tool executor; PDF generation (`PdfGenerator` branded via per-tenant `DocumentTemplate`, including optional A4 `layout` blocks from the dashboard studio). `crm/api/` holds the HTTP request and response types and the helpers the dashboard and backoffice routes share |
| `bookings/` | Appointments on catalog services, opening hours, slot engine, CRM links (clients, Serviços billing), booking tools, legacy `bookings.services` migration |
| `building/` | The Building category ([Building](#building)): projects with phases and contract, site diary, photos on disk (`PhotoStore`), issues, change orders and measurements; the progress math (`ProjectProgress`) and the billing math (`MeasurementMath`); drafts and the services every page writes through, which return an `Outcome` and never HTTP. `building/api/` holds the requests, DTOs and views |
| `tags/` | Free-text tags on records ([wiki/record-tags.md](../wiki/record-tags.md)): `TagKind` names each taggable record, `RecordTags` cleans a list, `RecordTagRepository` keeps one document per tagged record in `record_tags`, beside the records. The routes are `recordTagRoutes` in `dashboard/`, mounted by each module that owns a record |
| `dashboard/` | The tenant dashboard's API (`/app/api`): sessions and tokens (`DashboardAccess`), the module gate (`ModuleGate.kt`) and the feature registry (`DashboardFeature.kt`); one route file per area in `crm/`, `inbox/`, `settings/` and `building/` (with the client's share page), plus Home, persona and the assistant; the assistant's tool groups in `assistant/` and Home's card queries in `overview/` ([Dashboard API](#dashboard-api)) |
| `http/` | The error contract: `ErrorBody`, `ApiException`, the `ApiErrors` codes, and `idParam` / `idValue` / `dateValue` / `enumValue` for values a handler can't use. Depends on no feature |
| `admin/` | Backoffice (operator) REST endpoints, the tenant CRM among them through the same CRM services, and static admin panel routing; the team's work board in `admin/board/` and its password vault in `admin/vault/` ([Backoffice board and password vault](#backoffice-board-and-password-vault)) |
| `ai/` | OpenRouter client — retry + primary/fallback model + tool-call parsing |
| `channel/` | `OutboundClient` interface (text, documents, quick replies for Instagram and WhatsApp) and per-channel capabilities (`ChannelCapabilities`) the pipeline and the Chatbot page's test chat fit messages to |
| `flows/` | Chat flows: fixed bots (messages with options, questions, conditions, actions, hand-overs) that answer before the AI, their engine, answer reading, sessions and limits, and the `chat_flows` reader |
| `instagram/` | Instagram DM Graph API outbound adapter plus post/comment inbox (webhook ingest, Graph list/reply) |
| `whatsapp/` | Outbound Graph API client for text, media upload, and document send |
| `ratelimit/` | In-memory token bucket (per-hour + per-day per user) |
| `events/` | Domain event outbox (`DomainEventLog`): repositories append after their own write, the agent dispatcher claims events, record drawers read them as an activity timeline |
| `agents/` | Agents module: models and stores, registry (triggers, actions, validator, catalog), runtime (dispatcher, scheduler, starter, executor, guardrails, context builder), actions, templates, AI drafting and assistant tools, dashboard and backoffice routes |
| `integrations/` | Email accounts (`integration_connections`, `TokenCipher`): the company's own address (`mailbox/`: SES inbound over SNS, MIME reading, forwards) and Google OAuth with token refresh, Gmail client and inbox sync; `aws/` (SigV4, SES, S3, SNS signatures), `EmailService`, received mail (`ReceivedEmails`), email retention, integration and email routes |
| `notifications/` | The dashboard bell: notifications per audience with read state, and their routes |
| `timesheets/` | The time clock: shifts and punches with their rules (`ShiftRules`, `PunchPolicy`, `Geofence`), work sites, phone keys and signature checks (`DeviceKeys`), the employee's `/app/api/portal/time` and the team's `/app/api/timesheets` routes, CSV export, location retention |
| `persistence/` | MongoDB wiring: the data, platform and runtime databases ([MongoDB Databases and Collections](#mongodb-databases-and-collections)), index creation at startup, and `DatabaseSplit`, which carried the platform and runtime collections out of the one database of before |
| `config/` | `AppConfig` (env/HOCON), `RuntimeConfig` + Mongo `platform_settings` overrides |
| `shared/` | `Clock`, `Ids`, `Result`/`AppError` sealed classes; `jobs/` has `PeriodicJob` and `SchedulerLease` (a Mongo lease, so one instance runs each background job) |
| `plugins/` | Ktor plugins: Monitoring, Serialization, StatusPages (answers the `http/` error contract) |

Layering is route → service → repository. Route files read the request and map results to HTTP;
services take and return domain types and outcomes, never HTTP; repositories own the Mongo queries,
or a service does for a report such as Home. `ArchitectureBoundariesTest` checks the rules that can
be read off the sources: nothing in `crm/` outside `crm/api/`, nor in `building/` outside
`building/api/`, imports Ktor's server, `http/` imports no feature, dashboard route files don't call
`getCollection`, and every dashboard feature is registered. Gradle modules per domain are a proposal, not done: [plan-gradle-modules.md](plan-gradle-modules.md).

## Dashboard API

`Routing.installRoutes(AppServices)` (`AppRoutes.kt`) mounts every route; `Application.kt` builds the
`AppServices` and HTTP tests build one with doubles. Under `/app/api`, each area is a
`DashboardFeature` (its modules plus its routes) listed in `DashboardFeatures.all`, so a new area is a
new file and one line in that list.

```mermaid
flowchart LR
    Req[Request] --> Auth["authenticate(dashboard)<br/>DashboardAccessPolicy"]
    Auth -->|no session| U401[401]
    Auth --> Gate["requireModules(...)<br/>route-scoped plugin"]
    Gate -->|module off| F403["403: bare or module_disabled"]
    Gate --> Route["Area route file<br/>call.moduleContext()"]
    Route --> Svc["Service<br/>ClientDirectory · QuoteService · InvoiceService"]
    Svc --> Repo["Repositories<br/>tenant-scoped"]
    Repo --> DB[(MongoDB)]
    Route -. unreadable request .-> SP["StatusPages<br/>error code and detail"]
```

- **Module gate.** `requireModules(modules, denial) { … }` (`dashboard/ModuleGate.kt`) answers 401
  without a session and 403 when the company lacks a listed module, before the handler runs, and
  stores the `DashboardContext` that `call.moduleContext()` reads. A nested gate (invoicing a quote:
  quotes, then invoices) adds the modules of the gate around it, because Ktor runs only the innermost
  installation of a route-scoped plugin. `openToEverySession(reason)` marks the routes every session
  needs (`/me`, account, notifications, switching company, connecting a channel).
  `DashboardRouteAuditTest` reads the mounted route tree and fails for an `/app/api` endpoint that is
  neither gated, open with a reason, nor an employee's own page.
- **CRM services.** The dashboard, the backoffice, `CrmTools`, the assistant and the Building
  services write clients, quotes and invoices through `ClientDirectory`, `QuoteService` and
  `InvoiceService`, and each maps the outcome to its own answers. `InvoiceService` frees what an
  invoice billed outside the CRM (a measurement) through the `InvoicedWork` hooks its caller passes,
  so `crm/` doesn't import `building/`. List endpoints load the clients, suppliers and employees they
  name with one `findByIds` per kind instead of one lookup per row.
- **Error contract.** Every refusal is `{"error": code, "detail": field}`. Malformed or empty JSON
  answers 400 `invalid_body`, a missing or unconvertible query parameter 400 `invalid_request`, an id,
  date or status a handler can't read 400 `invalid_id` / `invalid_date` / `invalid_status` with the
  field as `detail`, a body format nothing reads 415 `unsupported_media_type`, a body over a limit 413,
  and anything else 500 `{"error":"Internal server error"}`. Domain refusals keep their own codes
  (`phone_taken`, `already_invoiced`, …). Ktor's engine answers an unreadable body with a bare 415
  before StatusPages runs, so `configureStatusPages` converts that exception first.

Details, reasons and the test harness: [wiki/dashboard-api.md](../wiki/dashboard-api.md).

## Tenant Module Access

`Tenant.enabledModules` is the only tenant-level dashboard capability control. The canonical
catalog lives in `DashboardModules`:

- Always enabled and not admin-disableable: `overview` (the dashboard landing page, and the
  fallback view when nothing else is enabled).
- Admin-selectable: `conversations`, `contacts`, `settings`, `persona`, `clients`, `services`,
  `quotes`, `invoices`, `suppliers`, `employees`, `payments`, `catalog`, `ai-assistant`, `bookings`, `instagram`.
  Enabling `clients` also enables `services` so existing CRM tenants get the work ledger.
  Enabling `payments` also enables `suppliers` so outgoing bills always have a vendor directory.
- Opt-in: `agents`, `timesheets`, `email` and the Building modules (`projects`, `site-diary`,
  `site-issues`, `change-orders`, `measurements`) are left out of a legacy tenant's full catalog and
  are on only when selected. Enabling `timesheets` also enables `employees`, since the people clocking
  in are employee records. `email` shows the company's Gmail inbox to its whole team, so the platform
  turns it on deliberately. Building is for construction companies only, and each of its pages brings
  `projects`, the records they work on.

The product is no longer WhatsApp-first: messaging, contacts and settings are opt-in like every
other module, so a tenant can be provisioned CRM-only.

The server sanitizes explicit selections against this catalog and force-adds the always-on
modules. A missing Mongo `enabledModules` field maps to `null`, which preserves legacy behavior by
enabling the full catalog. Legacy Mongo `agentType` fields are ignored by the tenant mapper and do
not require a data migration.

`GET /app/api/me` returns the effective module list for navigation, but navigation is not the
security boundary. Every dashboard module route sits behind a module gate that checks the same
effective module list and returns `403 Forbidden` when a module it needs is disabled
([Dashboard API](#dashboard-api)); tenant-scoped admin CRM routes check it too.

Before any module check, the `dashboard` JWT validator (`dashboard/DashboardAccess.kt`) loads the
token's tenant and user and returns `401` unless the tenant is `ACTIVE` and the user exists, belongs
to that tenant's first company (see Companies below), and is `ACTIVE`. Operator impersonation tokens also open `SUSPENDED` tenants (for
support) but never `DELETED` ones. This covers every route under `authenticate("dashboard")`, so
suspending a tenant or disabling a user takes effect on the next request rather than at token expiry.
Login refuses inactive accounts with `403`.

### Tenant sign-in

Dashboard users (`dashboard_users`) sign in with a password, with Google, or with Google only
(`dashboard/DashboardAccountRoutes.kt`). Google uses the backoffice's Firebase project and
`FirebaseIdTokenVerifier`, without the operator allowlist: `identify` accepts any verified Google
account, and the server decides which user it is. A linked account is found by its Firebase uid
(`googleUid`, partial unique index, so a Google account belongs to one user at most). The first time,
the user whose email equals the verified Google email is chosen and linked automatically. A user
already linked to another Google account is refused (`other_google_account`), so an email match can't
take it over. `POST /app/auth/login` answers a Google-only user exactly like a wrong password.

```mermaid
sequenceDiagram
    participant B as Browser (/app)
    participant G as Google (Firebase popup)
    participant S as Ktor
    participant M as MongoDB
    B->>G: signInWithPopup
    G-->>B: Firebase ID token
    B->>S: POST /app/auth/google {idToken}
    S->>S: RS256 via Google JWKS, project, google.com, email_verified
    S->>M: user by googleUid
    alt not linked yet
        S->>M: user by verified email
        S->>M: set googleUid + googleEmail
    end
    S->>S: tenant ACTIVE, user ACTIVE
    S-->>B: dashboard JWT (typ tenant)
```

An employee's own sign-in (role `TENANT_EMPLOYEE`, see [Employee sign-in and registered services](#employee-sign-in-and-registered-services))
uses the same password and Google sign-in, but opens the company of its employee record instead of the first company.

Each user manages their own sign-in from the account drawer (`/app/api/account`, tenant users only;
an operator opening the dashboard gets `403 no_user_account`). Linking, unlinking and changing the
password need the current password. Turning the password off (`password/disable`) or setting one
again from Google-only needs a Google sign-in to the linked account from the last 5 minutes: that
proves the Google account works before it becomes the only way in. New passwords need 8 characters
and at most 72 bytes (BCrypt). The mobile app still signs in with a password only.

### Companies

A tenant can hold several companies with separate data. Each company is its own `Tenant` document,
so every existing `tenantId` scope (clients, invoices, conversations, channels, persona, modules,
document template, token budget) is per company, with no change to the data layer. The tenant's
first company is the one without `parentTenantId`; the others point at it. `Tenant.primaryTenantId`
is the first company's id for all of them.

- **Limit.** Only the backoffice sets `maxCompanies` (1 to 20, first company included) on the first
  company. Administrators (and operators opening the dashboard) add companies from Settings →
  Companies (`POST /app/api/companies`, `409 company_limit` past the limit, `403 not_allowed` for
  members, gated by the `settings` module). A new company starts empty, without channels, and
  copies the first company's modules, rate limits, token budget, model, locale and timezone. The
  limit check runs under an in-process per-tenant lock (single app instance, like bookings).
- **Users.** `dashboard_users.tenantId` always points at the first company, and the access policy
  lets a user open every company whose `primaryTenantId` equals it. The backoffice's user endpoints
  resolve any company's slug to its first company.
- **Sign-in and switching.** Sign-in (password or Google) always opens the first company. The sidebar
  company name opens a switcher when `/app/api/me` lists more than one company;
  `POST /app/api/companies/{id}/switch` answers a token for the other company with the same subject,
  role, type and expiry, so switching never extends a session. The browser stores it and reloads,
  so nothing the previous company loaded stays in memory.
- **Lifecycle.** Suspending, activating or deleting the first company in the backoffice does the
  same to its other (non-deleted) companies; changing an extra company changes only that one.
  Deleting any tenant is a soft delete that stamps `deletedAt`, one instant for a first company and
  the companies deleted with it (deleting again changes nothing). `POST /admin/api/tenants/{slug}/restore`
  brings a deleted tenant back as active, and a first company brings back only the companies that
  share its `deletedAt`, so one deleted on its own earlier stays deleted. A company can't come back
  while its first company is deleted (`409 parent_deleted`) or has no free slot (`409 company_limit`).
  Suspend and activate refuse deleted tenants (`409 tenant_deleted`), and creating a tenant with a
  slug another tenant holds, deleted ones included, answers `409 slug_taken` with that tenant's
  status. The backoffice lists deleted tenants only under its Deleted chip.

```mermaid
sequenceDiagram
    participant B as Browser (/app)
    participant S as Ktor
    participant M as MongoDB
    B->>S: POST /app/api/companies/{id}/switch (token for company A)
    S->>S: validator: company A ACTIVE, user of A's first company
    S->>M: company B by id
    S->>S: B has A's primaryTenantId, B ACTIVE
    S-->>B: token for B (same sub, role, typ, exp)
    B->>B: store token, reload
    B->>S: GET /app/api/me (token for B)
```

### Services

Optional `services` module (also on whenever `clients` is on): client-attached work in
`crm.client_services`. Managers record priced rows on a client, cancel or delete rows that are not yet invoiced, and group open rows into one
invoice via `POST /app/api/crm/services/invoice`. Invoiced rows stay attached to that invoice. Delete is `DELETE /app/api/crm/services/{id}` (409 when the row is invoiced). Cancel is `PATCH /app/api/crm/services/{id}` with `status: CANCELLED`. The Services table filters by client
(client-side; `GET /app/api/crm/services?clientId=` is also available). Completing a booking adds an
open row here (see Bookings); such rows carry `bookingId`.

A row can hold several lines (`items`, picked from the catalog or typed in the `/app` form) and totals
their sum; invoicing it puts each line on the invoice. Its own `quantity`, `unit` and `unitPriceCents`
then summarize the lines (a single line's values, or 1 × the sum of several), so readers that predate
lines still add up, and a `PATCH` without `items` keeps the stored lines and ignores those three fields.
Rows without lines (older rows, bookings) are one line made of `name` and those fields. The API always
returns `items` (an older row as its one line). The form names an unnamed service after its lines
("Corte + Massagem"). A row approved from an employee's registered service carries `employeeId`, the
employee who did the work; its detail shows "Done by" and links to the employee.

### Invoices: tax office code, installments, cancel and delete

An invoice can carry `taxOfficeCode`, the code the tax office gave it (the ATCUD in Portugal), at most
80 characters: set on `POST /app/api/crm/invoices`, changed or cleared (empty string) with
`PATCH /app/api/crm/invoices/{id}/tax-office-code`. The PDF prints it on the number line as `ATCUD:<code>`.

An unpaid invoice can be paid in installments (`installments`: amount, due date, `paidAt` once received).
`PUT /app/api/crm/invoices/{id}/installments` replaces the parts still to receive with the ones sent; they
must add up to what is still owed, at most 24 in all, and the received ones stay as they are. A single
part with nothing received yet removes the plan (the invoice is paid in one go by that date).
`PATCH …/installments/{index}/paid` receives one part; the last one marks the invoice `PAID` and
appends `invoice.paid`. `PATCH …/paid` (mark paid) receives every open part. The rules live in
`InvoiceInstallments` (pure); `InvoiceRepository` applies them only while the stored status and parts are
still the ones they were decided on, retrying otherwise.

```mermaid
stateDiagram-v2
    [*] --> Pending: issued (one go)
    Pending --> Split: PUT installments (2+ parts)
    Split --> Split: part received, dueDate moves to the next open part
    Split --> Pending: PUT one part, nothing received
    Pending --> Paid: mark paid
    Split --> Paid: last part received / mark paid
    Pending --> Cancelled: cancel (nothing received)
    Split --> Cancelled: cancel (nothing received)
    Pending --> [*]: delete
    Split --> [*]: delete
    Paid --> [*]: delete
    Cancelled --> [*]: delete
```

With a plan, `dueDate` is the next open part's date (the last part's once all are received), so the
agents' due-date triggers, overdue flags, Home and the bot's tools follow the plan without knowing about
it. Money is counted part by part: the API sends `paidEur` and `outstandingEur`; Home's outstanding
subtracts received parts, overdue and aging count each open part by its own date, and collected and the
cash-flow chart count each part in the month it was received (`Invoice.receipts()` and its Document twin
in `OverviewService`). The agents get `invoice.amountDue` (the parts due by then, or all that is owed),
which the reminder templates now print instead of the total.

`POST /app/api/crm/invoices/{id}/cancel` keeps the invoice and its number as `CANCELLED`; only an invoice
with no money received can be cancelled (`409 invoice_paid` / `installments_paid`). `DELETE …/{id}`
removes it for good, whatever its state. Both reopen the Serviços rows it billed
(`ClientServiceRepository.reopenInvoiced`), and a cancelled invoice no longer blocks converting its quote
again. No domain event is written for either.

### Catalog

Optional `catalog` module (`crm.standard_items`): the services and materials that quotes, invoices,
payments, Serviços rows and bookings pick from. Each item has:

- an internal `id` (`srv-<slug>` / `mat-<slug>`, generated from the title on create) that Serviços
  rows and bookings point at; it never changes;
- a `code` the tenant sees and may change: left empty, it is numbered per type (`SRV-nnn`,
  `MAT-nnn`, counters in `crm.sequences`, skipping codes typed by hand); unique per tenant, a clash
  answers `409 code_taken`. A typed code must be three letters, a dash and digits (`TBL-8`; lowercase
  is saved in capitals), otherwise `400 code_invalid`;
- a `title` (the name in lists, pickers and bookings) and an optional `description`. An item without a
  description stores its title there, so readers that predate titles still get a name; the API and the
  dashboard treat a description equal to the title as none.

Adding an item to a document line writes the title, then the description after " - ", which the
classic PDF prints under the title. `CatalogItemBackfill` runs at startup and gives items saved before
titles and codes their description as title and the next free code, in creation order; a code typed
before the three-letters-dash-digits rule is replaced the same way (each replacement is logged). It
only writes those fields. `POST /app/api/crm/standard-items` (and the backoffice twin) still accepts
the older body without `title`, `code` or `id`.

### Suppliers and payments

Optional `suppliers` directory (`crm.suppliers`, numbers `FOR-nnn`) and optional `payments`
module (`crm.payments`, numbers `PAG-nnn`). Payments are outgoing bills attached to a supplier or an employee:
line items, due date, and PENDING/PAID/OVERDUE/CANCELLED — the inverse of client invoices, without
PDF in v1. Enabling `payments` also enables `suppliers`. Surfaces: `/app/api/crm/suppliers`,
`/app/api/crm/payments`, Home snapshots, and an attention queue for overdue / due-soon payables.
A payment can repeat: `POST /app/api/crm/payments` with `repeatEvery` (`weekly`, `monthly`, `quarterly`,
`yearly`) and `repeatTimes` (2 to 24) makes that many ordinary payments at once, each with its own number,
sharing a `series` (`seriesId`, `seriesPosition`, `seriesSize`, `repeatEvery` in the DTO). The dates are
PaymentRecurrence's: each counted from the first, so a bill due on the 31st falls on the last day of a
shorter month. The answer is the first payment.
A supplier has an optional free-text `type` (materials, subcontractor…): the form suggests the types
already in use and the directory filters by it. `PATCH` keeps the type when omitted and clears it on
an empty string.

A supplier also has usual `services` (description, unit, and a usual price per unit, or none when it
varies; at most 50). `POST`/`PATCH /app/api/crm/suppliers` replace them when the body sends a list (an
empty one clears them) and keep them when it doesn't. Search matches them. The payment form offers the
picked supplier's services as ticks, each adding a line to the bill; nothing on the payment points back
at the service.

`POST /app/api/crm/payments/{id}/cancel` keeps a payment and its number as `CANCELLED`, only while it is
unpaid (`409 payment_paid` / `payment_cancelled`); `DELETE /app/api/crm/payments/{id}` removes one in any
state. Mark paid leaves a paid or cancelled payment as it is. No domain event is written for either.

A payment can also name the client it was spent on (`clientId`, optional): set it on
`POST /app/api/crm/payments`, change or clear it with `PATCH /app/api/crm/payments/{id}/client`,
and list a client's with `GET /app/api/crm/payments?clientId=`. The client record's Financeiro tab
weighs those payments against the client's invoices (received, spent, net), and the Financeiro page
filters by client the same way. Payments recorded before this link count for no client until someone
links them.

### Employees

Optional `employees` module (`crm.employees`, numbers `COL-nnn`): people on the team (name, phone, role, and an optional profile: `birthDate` as `yyyy-MM-dd`, `address`, `taxId`). `PATCH` keeps the profile fields when omitted and clears them on an empty string; a birth date in the future or before 1900 answers `400 invalid_birth_date`. No bot tool reads employees. It is not turned on with `payments`. A payment attaches to exactly one payee: `supplierId` or `employeeId`. Paying an employee requires the `employees` module. Surfaces: `/app/api/crm/employees`, `POST /app/api/crm/payments` with `employeeId`, and a Home snapshot.

### Employee sign-in and registered services

With the `employees` module on, an employee can sign in to `/app` to their own pages
(`EmployeePortal.pages`): **My hours** with `timesheets` (the [time clock](#time-clock)), **My
services** with `services`, where they register the work they did and the team approves it into an
ordinary Serviços row (`dashboard/EmployeeWorkRoutes.kt`), and **My sites** with the site diary or
issues, for the projects they manage ([Building](#building)). Without any page, employees can't sign in.

- **Sign-in.** Admins (and operators opening the dashboard) give an employee a sign-in from the
  employee's record: `POST`/`PATCH`/`DELETE /app/api/crm/employees/{id}/access` (email and password;
  `PATCH` also changes the email or turns it off with `active`). It is a `dashboard_users` row with the
  `TENANT_EMPLOYEE` role, `employeeId` (partial unique index: one sign-in per employee) and
  `employeeTenantId` (the record's company); `tenantId` stays the first company, as for every user.
  Members see it read-only. The backoffice's user endpoint refuses that role (`400 invalid_role`), since
  the sign-in belongs to an employee record. Deleting the employee deletes the sign-in.
- **Locked to its own pages.** `DashboardAccessPolicy` lets an employee's token open only
  `employeeTenantId`, and only while that company has at least one employee page; the `dashboard`
  validator also needs the employee record, not archived. Turning the sign-in off, archiving or
  deleting the employee, or turning the modules off ends the session on the next request, and sign-in
  refuses it (`403`). `requireModule` is always false for an employee, so every module route answers
  `403`, and the validator refuses the token (`401`) on any path but `/app/api/me`, `/app/api/account…`
  and `/app/api/portal/…`. That last check also covers the routes that check no module (channel
  connects, email, notifications, company switch). Each portal route then checks its own page
  (`ApplicationCall.portalSession`): `403 employees_only` for anyone else's token, `403
  page_unavailable` when the company has turned that page's module off. `/me` answers the pages as
  `modules` (`["my-hours", "my-services"]`, the first is where the app lands) and the `employee` (id,
  number, name). Agents don't offer employees' sign-ins as task assignees.
- **Registering.** `/app/api/portal/clients` lists the active clients (id, number, name only),
  `/catalog` the catalog (or only the bookable services when the catalog module is off), and
  `/services` the employee's own submissions in `crm.service_submissions` (client, `performedAt`,
  lines, optional name and notes; an unnamed one is named after its lines). `POST` registers one (not
  dated after today in the company's timezone, `400 date_in_future`) and notifies the team
  (`service_submitted`, audience all, `ref` `submission:ID`); `PATCH` and `DELETE` change or withdraw
  it while it is `PENDING`, else `409 not_pending`.
- **Approving.** The team (admins and members, with both modules) reads
  `/app/api/crm/service-submissions?employeeId=&status=`. `POST …/{id}/approve` takes optional
  `changes` (the same body, without the date limit). It first claims the submission (`PENDING` →
  `APPROVED` with a new `serviceId`, `reviewedBy`, `reviewedAt` and the approved content; `adjusted` when
  the content changed), so two approvals at once save one service (`409 not_pending`), then saves the
  Serviços row with that id and `employeeId`; if that fails, the claim is undone. `POST …/{id}/reject`
  takes an optional `reason` (500 characters) the employee reads. An employee with submissions or
  services done is archived instead of deleted.
- **Where the team sees it.** The employee record (to approve, needs attention, sign-in, registered
  services), the Employees list and nav count, Home's Needs you (the five waiting longest, kind
  `service_submission`, counted in the health line; `employees.pendingSubmissions` on the overview)
  and the bell.

```mermaid
sequenceDiagram
    participant E as Employee (/app)
    participant T as Team member (/app)
    participant S as Ktor
    participant M as MongoDB
    T->>S: POST /app/api/crm/employees/{id}/access {email, password} (admin)
    S->>M: dashboard_users (TENANT_EMPLOYEE, employeeId, employeeTenantId)
    E->>S: POST /app/auth/login
    S->>M: user, employee's company, employee record (not archived)
    S-->>E: dashboard JWT for the employee's company
    E->>S: POST /app/api/portal/services {clientId, performedAt, items}
    Note over S: validator: employee record + /me, /account, /portal paths only
    S->>M: crm.service_submissions (PENDING)
    S->>M: notifications (service_submitted, all)
    T->>S: POST /app/api/crm/service-submissions/{id}/approve {changes?}
    S->>M: claim PENDING → APPROVED with serviceId
    S->>M: crm.client_services (OPEN, employeeId), domain event service.created
    S-->>T: submission + service
    E->>S: GET /app/api/portal/services
    S-->>E: APPROVED (or REJECTED with the reason)
```

### Time clock

Opt-in `timesheets` module (`timesheets/`, plan and research in
[`plan-time-clock.md`](plan-time-clock.md)): employees clock in and out and take breaks from **My
hours** (web or the mobile app), and the team reviews, corrects, approves and exports their hours from
**Timesheets**. The backend's clock is the record: a punch's time is when it arrives, never what the
phone says, and nothing is queued offline.

- **Shifts.** One `timesheets.shifts` document per shift, from clock-in to clock-out, with its punches
  (`IN`, `BREAK_START`, `BREAK_END`, `OUT`), breaks and edit history. `day` is the local day the shift
  started on in the company's timezone; a night shift ends on the next day. A partial unique index
  (`one_open_shift`) keeps one open shift per employee, and every write is versioned, so two punches at
  once leave one result (`409 already_clocked_in`, `not_clocked_in`, `on_break`, `not_on_break`).
  Clocking out during a break ends the break.
- **Rules** (`timesheets.settings`, admins edit, defaults below): location `OFF`/`OPTIONAL`/`REQUIRED`
  (`OPTIONAL`), work sites `FLAG`/`BLOCK` (`FLAG`), phone biometrics `OFF`/`OPTIONAL`/`REQUIRED`
  (`OPTIONAL`), the longest shift (12 h), and the daily (8 h) and weekly (40 h) hours that count
  overtime. `PunchPolicy` applies them to each punch. Only a clock-in is refused for where it
  happened (`400 location_required`, `409 outside_sites` naming the nearest site and its distance,
  `409 mock_location`), because refusing a break or clock-out would leave someone clocked in.
  Everything else is accepted and flagged for review: `NO_LOCATION`, `LOW_ACCURACY` (over 150 m),
  `MOCK_LOCATION`, `OUTSIDE_SITE`, `UNVERIFIED`, `LONG_SHIFT`, `MISSED_CLOCK_OUT`, `EDITED`, `MANUAL`.
- **Work sites** (`timesheets.sites`, admins edit): a name, an optional address and client, and a
  circle (centre and 25–2000 m radius, 150 by default). `Geofence` stores the nearest site with each
  located punch.
- **Phone keys** (`timesheets.devices`). The app makes an EC P-256 key in the Android Keystore or the
  iOS Secure Enclave that signs only after the phone's fingerprint or face check. Enrolling sends its
  public key with a signature over a one-use nonce (`timesheets.challenges`, 2 minutes, TTL 5) and
  makes it the employee's one phone (an earlier one is revoked as replaced; admins are told about a
  new one). A punch then carries `verification` (key id, nonce, signature over `nonce:TYPE`). A
  signature that fails is refused (`403`), never counted as unverified. The key id is the base64url
  SHA-256 of the SubjectPublicKeyInfo; iOS's raw X9.63 point is completed into one. No biometric
  data reaches the backend.
- **Employee** (`/app/api/portal/time`, page `my-hours`): `GET` (state, open shift, overdue, today
  and week, active sites, phones, server time), `/shifts` (30 days by default, at most 93),
  `POST /challenge`, `POST /punches`, `POST /shifts/{id}/close` (a forgotten clock-out, once the shift
  is past the longest-shift limit; the team is told, `time_missed_clock_out`), `PATCH /shifts/{id}`
  (their note), `POST /devices`, `DELETE /devices/{keyId}`.
- **Team** (`/app/api/timesheets`, admins and members): the period's shifts with per-employee totals
  and overtime (`?from=&to=&employeeId=`), `/board` (who's working now), `/shifts/{id}` (punches,
  places and history), `POST /shifts` (a manual shift), `PATCH /shifts/{id}` and
  `POST /shifts/{id}/close` (each with a required reason, kept with the times before and after),
  `POST /shifts/approve` (up to 500 ids), `/export.csv`, `/settings`, `/sites` and `/devices` (revoking
  is for admins). An approved shift is final for the employee's note.
- **Privacy.** Location is read only at a punch, never in between. `TimesheetLocationRetention`
  (every 6 hours, on a scheduler lease) removes punch coordinates after 90 days and keeps the verdict (which
  site, how far, inside or not), which is what the record needs. Each punch says whether it came from
  the app or the web.
- **Hours per job** (phase 2, [`plan-time-clock-jobs-schedules.md`](plan-time-clock-jobs-schedules.md)).
  With the `workLog` rule on, a shift's working time is cut into `segments`, each from its start to
  the next one's with a job (client, Building project, activity from `timesheets.activities`, note)
  and how it was set (`CLOCK`, `EMPLOYEE`, `TEAM`). A clock-in and a `SWITCH` punch carry the job;
  `PUT …/shifts/{id}/segments` replaces the split (the employee's own until approved, the team's with
  a reason kept in the history). `WorkLog` holds the rules: cumulative minutes that add up to the
  shift's, fitting segments to corrected times, what a complete job needs. Under `REQUIRED` a punch
  without a complete job is refused, untagged time flags `UNALLOCATED` and approving refuses it.
  Projects come through the `JobProjects` port, which Building implements (`BuildingJobProjects`).
- **Schedules** (phase 2): planned shifts in `timesheets.planned`. A clock-in (and a team-added shift)
  is linked to the planned shift whose window holds it (`Attendance.match`), keeping its times on the
  shift (`planned`) for `LATE` and `LEFT_EARLY`; `PlanLinks.relink` keeps only the first linked shift
  checked for lateness and the last for an early leave. With the `schedule` rule at `BLOCK` a clock-in
  too early (`409 too_early` with `opensTime`) or with nothing planned (`409 not_scheduled`) is
  refused. `AttendanceWatch` (every 5 minutes, on a lease) rings the team's bell once per no-show
  (`time_no_show`, `ref` `planned:ID`).
- **Phase 2 routes.** Employee: `GET /jobs`, `GET /schedule`, `PUT /shifts/{id}/segments`; the
  status adds `planned`, `upcoming` and `clockIn`. Team: `GET /job-options`, `PUT /shifts/{id}/segments`,
  `GET /jobs` and `/jobs.csv` (hours by client, project, activity and employee, and the work log),
  `/activities` (admins write), `/schedule` (plan several days at once, change, remove one nobody
  attended, `POST /schedule/copy`, `POST|DELETE /schedule/{id}/excuse`); the board adds who is due or
  missing, the totals add planned minutes, late arrivals and absences.

```mermaid
sequenceDiagram
    participant P as Phone (mobile app)
    participant S as Ktor
    participant M as MongoDB
    P->>S: GET /app/api/portal/time
    S-->>P: policy, state, sites, active phones
    Note over P: one location fix (unless location is OFF)
    P->>S: POST /app/api/portal/time/challenge
    S->>M: timesheets.challenges (nonce, 2 min)
    S-->>P: nonce
    Note over P: fingerprint or face unlocks the key,<br/>which signs "nonce:IN"
    P->>S: POST /app/api/portal/time/punches {type, location, verification}
    S->>M: consume the nonce, find the active phone key
    Note over S: verify ECDSA P-256 signature,<br/>PunchPolicy: sites, accuracy, mock, rules
    S->>M: timesheets.shifts (insert open shift, or update with version)
    S-->>P: new status + shift (or 409 outside_sites with the nearest site)
```

### Building

Five opt-in modules for construction companies (`building/`, plan and market research in
[plan-building.md](plan-building.md), decisions in [wiki/building-projects.md](../wiki/building-projects.md)),
each a dashboard feature under `/app/api/building`:

- **Projects** (`projects`): a project, optionally made from a quote (its client, name and lines become
  the contract and the quote turns accepted), with phases (planned dates, progress, weight), a
  manager, a retention percentage, photos and the client's link. Progress is the phases' weighted by
  planned days, compared with the plan as of the end of yesterday; days ahead or behind are earned
  schedule, and health (on track, at risk, delayed) follows from them, the revised end and late phases.
- **Site diary** (`site-diary`): one entry per project and day, with weather, workers, work done,
  equipment, materials, visitors, incidents, lost hours and photos; an entry moves phases' progress and
  records it.
- **Issues** (`site-issues`): punch items, defects and safety problems with an assignee (employee or
  supplier), due date, photos and a status history.
- **Change orders** (`change-orders`): additions and omissions with lines, value and days, sent and
  decided by the client; approved ones change the contract, the revised end and what measurements bill.
- **Measurements** (`measurements`): autos de medição against the contract and approved additions,
  quantities to date, retention held, invoiced as CRM invoices.
- **The client's page** `/app/share/{token}` shows progress, the updates the team posted, the plan and
  the shared diary days and photos, no money or issues, while the link is on and the company active.

Phase 2 (PR #89) adds:

- **Events for agents**: the services append `project.*`, `site_log.*`, `site_issue.*`,
  `change_order.*` and `measurement.*` events relating the project and its client; the hourly
  `ProjectHealthWatch` (lease `building-health-watch`) appends `project.at_risk` / `project.delayed`;
  the agents' context builder loads each Building subject with its project and client.
- **The client approves a change** at `/app/share/change/{token}` (`ChangeApprovalRoutes`): once, while
  sent, as the `CLIENT` actor; the bell rings.
- **The retention** is invoiced back from a finished project (`/building/projects/{id}/retention/invoice`).
- **PDFs** of a measurement and of a project's diary (`BuildingPdf`), in the company's language.
- **Job costing** (`/building/projects/{id}/costs`): payments that name the project, hours clocked at
  the project's work sites at its labour rate, the budget and the margins. Building reads the time
  clock; the time clock never imports Building. With Purchasing the costs also carry a **forecast**
  (`CostForecast`, pure): spent, plus what the project's orders commit above their suppliers' bills, plus what
  the team says is still to come (`PUT …/costs/remaining`).
- **Client updates** (`ProjectReportRoutes`): the AI drafts one from what the client may read, within
  the monthly token budget (usage source `building`), and the team posts it to the client's page.
- **My sites** (`MySitesRoutes`, `/app/api/portal/sites`): an employee page for the projects they
  manage, writing the diary, photos and issues through the same services.

The third parties' round (2026-11-20) adds:

- **The client's page as a portal**: what waits for their answer (sent changes and measurements, each
  answered on its own page), the changes decided, and the budget only when the team turns it on
  (`share.showBudget`, `PATCH /building/projects/{id}/share`).
- **Each change's page shows its effect** on the contract and the planned end, and prints as a PDF
  (`BuildingPdf.changeOrder`, `/building/changes/{id}/pdf` and `/app/share/change/{token}/pdf`).
- **The client approves or disputes a measurement** at `/app/share/measurement/{token}`
  (`MeasurementApprovalRoutes`) after `POST /building/measurements/{id}/send`; still a draft until then.
- **A supplier's link** `/app/share/issues/{token}` (`SupplierIssueRoutes`, `building.supplier_links`): the
  issues assigned to them across the company's projects, started or fixed with a note and photos, as the
  `SUPPLIER` actor.
- **Proof** (`LinkProof`): the address and browser behind every answer from a link, for the team only.
- **The activity log** reads the same events ([wiki/activity-log.md](../wiki/activity-log.md)); Building's
  edits, deletes and link changes append history-only ones.

The plan of activities (2026-12-17) adds, under a project's **Activities** tab
([wiki/building-projects.md](../wiki/building-projects.md#schedule-and-critical-path)):

- **A plan per project** (`building.schedules`, one document, `ScheduleService`): activities with a length in
  working days, links (finish-to-start, start-to-start, finish-to-finish, start-to-finish, with lag), a work
  calendar, constraints, progress (by activity or by zone), actual days and a baseline. Dates, float and the
  critical path are computed on read by `ScheduleEngine` over a working-day axis (`WorkAxis`) and never stored;
  every write answers with the recomputed plan and keeps the phases it feeds in step.
- **Files in and out** (`ScheduleExchange` over `office/`): a workbook or an MS Project XML in, the same two out.
- **`ScheduleWatch`** (lease `building-schedule-watch`, hourly) appends `project.critical_delayed` when critical
  activities fall more than two working days behind the baseline.

```mermaid
flowchart LR
    UI["Activities tab<br/>(schedule.js)"] -->|"/building/projects/{id}/schedule"| R[ScheduleRoutes]
    R --> S[ScheduleService]
    S --> E[ScheduleEngine<br/>critical path on WorkAxis]
    S --> P[(building.schedules)]
    S -->|"phases fed by activities"| PR[(building.projects)]
    S -->|"history-only events"| L[(domain_events)]
    W["ScheduleWatch<br/>hourly, on a lease"] --> E
    W -->|"project.critical_delayed"| L
    X["Excel / MS Project XML"] <-->|"ScheduleExchange"| S
```

Tasks and meeting minutes (2026-12-17) add, under a project's **Tasks** and **Meetings** tabs
([wiki/building-projects.md](../wiki/building-projects.md#tasks-and-meetings)):

- **Tasks** (`building.tasks`, `TaskService`): a title, an owner (an employee), a due day, a priority and a status,
  numbered per company. **Minutes** (`building.meetings`, `MeetingService`): a date, attendees, the points discussed and
  decisions; a decision becomes a task in one request and keeps its link, written with a guarded replace.
- **`TaskWatch`** (lease `building-task-watch`, hourly) counts a late open task's working days on the project's calendar:
  from one it appends `task.overdue`, from two `task.escalated` and notifies the company's admins (`task_escalated`).
  The task's `chased` level makes each step happen once, through a compare-and-set.

```mermaid
flowchart LR
    UI["Tasks and Meetings tabs<br/>(tasks.js)"] -->|"/building/projects/{id}/tasks, /meetings"| R[TaskRoutes]
    R --> TS[TaskService]
    R --> MS[MeetingService]
    MS -->|"decision to task"| TS
    TS --> T[(building.tasks)]
    MS --> M[(building.meetings)]
    TS & MS -->|"task.*, meeting.*"| L[(domain_events)]
    W["TaskWatch<br/>hourly, on a lease"] -->|"overdue after 1, escalated after 2 working days"| L
    W -->|"task_escalated"| N[(notifications)]
```

Supplier documents (2026-12-17) are the first piece of purchasing: a **Documents** tab on a supplier's record, for the papers a
supplier gave the company, each with the last day it is valid and, optionally, one file
([wiki/building-purchasing.md](../wiki/building-purchasing.md)). They need both the Suppliers and the Projects module.

- **Documents** (`building.supplier_documents`, `SupplierDocumentService`): kind, title, reference, issuer, issue and expiry
  days, notes, the file and `alerted`. The file (PDF, JPEG or PNG, told apart by its first bytes, 8 MB at most) is on the PDF
  volume at `<PDF_STORAGE_PATH>/<slug>/suppliers/<supplier id>/`, outside the Mongo backups; replacing it writes the new one
  before the old one goes. A supplier that has documents can't be hard-deleted, only archived.
- **`SupplierDocumentWatch`** (lease `supplier-document-watch`, hourly) finds the documents that end within 60 days or already
  ended, works out how many of the lines 60, 30 and 15 days they have crossed (4: ended) and, past the `alerted` step they
  carry, appends `supplier_document.expiring` or `.expired` and notifies the company's admins. `alerted` moves through a
  compare-and-set, so each line is said once; typing a new expiry day counts as having seen where it stands.

```mermaid
flowchart LR
    UI["Documents tab, suppliers' list column<br/>(supplier-documents.js, in payees.js)"] -->|"/building/suppliers/{id}/documents, /supplier-documents/..."| R[SupplierDocumentRoutes]
    R --> DS[SupplierDocumentService]
    DS --> D[(building.supplier_documents)]
    DS --> F[("PDF volume<br/>suppliers/{id}/")]
    DS -->|"supplier_document.added, .updated, .deleted"| L[(domain_events)]
    W["SupplierDocumentWatch<br/>hourly, on a lease"] -->|"expiring at 60, 30, 15 days; expired"| L
    W -->|"supplier_document_expiring, _expired"| N[(notifications)]
```

Quality checks (2026-12-18) add a **Quality** tab to a project: lists of points a company inspects, answered conform, non-conform
or not applicable, with notes and photos, signed off when done ([wiki/building-quality.md](../wiki/building-quality.md)). They
need the Projects and the Site issues module.

- **Templates** (`building.quality_templates`) belong to the company; a **check** (`building.quality_checks`, `QualityService`)
  belongs to a project, is numbered per company (`FV-001`) and keeps its own copy of a template's points.
- **`QualityRules`** is the one place that says what stands between a check and its signature (no points, a point pending, a
  non-conform point with no live issue, a photo missing, hidden work that is not all conform); the service and the page's
  list of reasons both come from it. A signed-off check is locked: it changes only through a **correction** that keeps who,
  when, why and what changed, re-checked against the photo and covered-work rules.
- A **non-conformity** is an issue raised from a point through `SiteIssueService` (`checkId`, `checkItemId` on the issue, the
  issue's id on the point), with an owner and a day both required. A project photo can be evidence for a check or one of its
  points (`checkId`, `checkItemId` on `building.photos`) and can't be deleted once the check is signed off.

```mermaid
flowchart LR
    UI["Quality tab<br/>(quality.js)"] -->|"/building/quality/templates, /projects/{id}/quality, /quality/checks/..."| R[QualityRoutes]
    R --> QS[QualityService]
    QS --> QR[QualityRules]
    QS --> T[(building.quality_templates)]
    QS --> C[(building.quality_checks)]
    QS -->|"raise a non-conformity"| IS[SiteIssueService]
    IS --> I[(building.issues)]
    QS -->|"evidence"| P[(building.photos)]
    QS -->|"quality_check.created, .updated, .deleted, .signed_off, .corrected"| L[(domain_events)]
```

Snag lists (2026-12-18) add a **Snag lists** tab to a project: walkthroughs of the finished work whose items are the project's own
issues, one internal list for the team and joint lists agreed with the client, who can follow a joint one from a page of its
own link and say, item by item, that a fix is right or that it is not ([wiki/building-snag-lists.md](../wiki/building-snag-lists.md)).
They need the Projects and the Site issues module.

- A **walkthrough** (`building.walkthroughs`, `WalkthroughService`, `VS-001` per company) belongs to a project and has a kind that
  never changes, `INTERNAL` or `JOINT`. Its items are issues that carry its id (`SiteIssue.walkthroughId`, one list each) and may be
  **critical** (`SiteIssue.critical`): a critical item blocks the handover until it is *closed*, not merely fixed.
- **`WalkthroughCounts`** is the only place that says where a list stands (open, fixed, closed, critical not closed, overdue, done);
  nothing of it is stored, so it cannot drift from the issues.
- The client's page (`SnagShareRoutes`, `/app/share/snags/{token}`, the same pattern as a change order's) resolves a list by its
  secret token across companies (a unique partial index), works only for a joint list of an active company that is still shared,
  and builds its view field by field (`SharedWalkthroughDto`), never from the team's DTO. An answer goes through
  `WalkthroughService.decideByClient`, which edits the issue through the same compare-and-set as every other change, keeps the typed
  name and the proof of where it came from in the issue's history (`DecidedVia.CLIENT_LINK`), and tells the team on the bell.
- The PDF (`BuildingPdf.walkthrough`) and the workbook (`WalkthroughWorkbook`) of an internal list are the full record; a joint
  list's are shaped for the client, as its page is.

```mermaid
flowchart LR
    UI["Snag lists tab<br/>(snags.js)"] -->|"/building/projects/{id}/walkthroughs, /building/walkthroughs/..."| R[WalkthroughRoutes]
    R --> WS[WalkthroughService]
    WS --> WC[WalkthroughCounts]
    WS --> W[(building.walkthroughs)]
    WS -->|"items are issues<br/>(walkthroughId, critical)"| I[(building.issues)]
    R -->|"pdf, xlsx"| D[BuildingDocuments]
    CL["Client's page<br/>(share/snags.js)"] -->|"/app/share/snags/{token}/data, /decision, /photos, /pdf"| S[SnagShareRoutes]
    S -->|"token across companies"| W
    S -->|"decideByClient"| WS
    WS -->|"history with name and proof"| I
    WS -->|"site_issue_client"| N[(notifications)]
    WS -->|"project.snags_share_changed, site_issue.status_changed"| L[(domain_events)]
```

Handover records and the final dossier (2026-12-18) add a **Handover** tab to a project: the record of handing the finished work to
the client, signed on the screen by both sides, and the checklist of papers the client is owed, with their files
([wiki/building-handover.md](../wiki/building-handover.md)). They need only the Projects module.

- A **handover** (`building.handovers`, `HandoverService`, `AR-001` per company) is a draft until it is signed and never changes after:
  the write that signs it is conditional on the record still being an unchanged draft, so two people signing at once leave one
  signature. The signature holds both names, the two drawn PNGs (`SignatureImages` checks the size, the dimensions in the header
  and that there is visible ink, before decoding), the issues not closed at that moment (`openItems`, critical first), who signed
  and the proof of where it came from (`LinkProof`: address and device, advisory, like an answer from a link).
- Signing reads the project's **critical issues** (`SiteIssueRepository.criticalOpen`): while one is open it is `409 critical_open`,
  unless an administrator gives a reason, which is kept with the count (`CriticalOverride`) and printed in the PDF. A project with a
  signed handover can't be deleted (`ProjectService`, `has_handover`); its drafts and dossier go with it.
- The **final dossier** (`building.dossier_items`, `DossierService`) is a checklist of papers (category, required, supplier, day
  received, file) whose `DossierCounts` are computed on every read. Files are kept on the PDF volume under the project
  (`DossierStore`) and leave with the paper or the project. The index is `BuildingPdf.dossierIndex`; the ZIP (`DossierZip`) is
  streamed, a folder per category, each file read when its turn comes.

```mermaid
flowchart LR
    UI["Handover tab<br/>(handover.js, dossier.js)"] -->|"/building/projects/{id}/handovers, /building/handovers/..."| HR[HandoverRoutes]
    UI -->|"/building/projects/{id}/dossier, /building/dossier/..."| DR[DossierRoutes]
    HR --> HS[HandoverService]
    HS --> H[(building.handovers)]
    HS -->|"critical issues, pending items"| I[(building.issues)]
    HS -->|"project.handover_signed"| L[(domain_events)]
    DR --> DS[DossierService]
    DS --> DI[(building.dossier_items)]
    DS -->|"files"| V[(PDF volume)]
    HR -->|"pdf"| D[BuildingDocuments]
    DR -->|"index pdf, zip"| D
```

Procurement (2026-12-18) adds a **Purchasing** tab to a project: its budget cut into packages, the suppliers asked for a price on
each, their offers side by side, an award that says who supplies what, and the orders that award issues with what is delivered and
invoiced against them ([wiki/building-procurement.md](../wiki/building-procurement.md)). It needs the Projects and the Suppliers module.

- A **package** (`building.purchase_packages`, `PC-001`) belongs to a project and holds its lines (a line may remember the contract
  line it buys); a **price request** (`building.price_requests`) is one supplier asked about one package, with their offer or
  refusal, and is unique per package and supplier; a **purchase order** (`building.purchase_orders`, `EC-001`) is one supplier's
  share of an award, with its stage, deliveries and invoices. The company's **rules for buying** (the approval limit, whether
  an expired paper blocks an award) are one document in `building.procurement_settings`.
- **`ProcurementRules`** is the arithmetic and the words, with no storage: where a package stands, where an order stands, what an
  offer comes to, who is cheapest per line, what an award costs, and whether an order's invoices agree with what was ordered
  and delivered. Nothing of a status is stored, so it can't drift from the requests, the award and the orders.
- **`ProcurementService`** keeps the rules that need a write: an award needs a price for every line; above the company's limit
  only an admin's award is final and anyone else's waits (`IN_APPROVAL`, with a bell notification to the admins); an expired paper
  of a chosen supplier has to be acknowledged or, if the company says so, blocks the award; an approved award issues one order per
  supplier at the offered prices; a delivery can't exceed what was ordered; an invoice number can't be entered twice for the same
  supplier (the `(supplierId, invoices.key)` index serves that lookup); an order with a delivery or an invoice can't be cancelled.
  Every write is a compare-and-set on the stored document.
- A supplier can answer a price request from **their own link**, the one their site issues use (`/app/share/issues/{token}`, no
  account): `SupplierIssueRoutes` takes the offer or the refusal, `ProcurementService.answerFromLink` and `declineFromLink` store it
  with the name typed and the proof of where it came from (`LinkProof`), and the team is told in the bell and the activity log. The
  page shows what is asked, never the budget prices or the other suppliers' offers. The team makes and emails the link from a
  request, under Purchasing's own modules.
- **`PurchaseOrderWatch`** (lease `purchase-order-watch`, hourly) finds the open orders of planned and active projects that were
  expected before today and are not delivered in full and, once per expected day, appends `purchase_order.late` and notifies the
  company's admins. The day it was told for is kept on the order (`lateAlertedFor`) and moved through a compare-and-set that
  leaves `updatedAt` alone.
- A package can **supply an activity of the project's plan** (`activityId`). The day its award is due is the plan's own
  (`ScheduledActivity.awardBy`, the activity's latest start less its lead time), worked out when asked
  (`ProcurementRules.awardDeadline`) and never stored, so it moves with the plan. **`PurchaseDeadlineWatch`** (lease
  `purchase-deadline-watch`, hourly) finds the packages with a linked activity and no approved award in planned and active projects
  and, once when fewer than ten days are left and once more when the day passes (or the work begins unawarded), appends
  `purchase_package.deadline_near` / `.deadline_passed` and notifies the company's admins. What was told is kept on the package
  (`deadlineAlert`: the award day and a level) and moved through a compare-and-set that leaves `updatedAt` alone.

```mermaid
flowchart LR
    UI["Purchasing tab<br/>(procurement.js, in projects.js)"] -->|"/building/projects/{id}/purchasing, /purchasing/..."| R[ProcurementRoutes]
    R --> PS[ProcurementService]
    PS --> PR[ProcurementRules]
    PS --> PK[(building.purchase_packages)]
    PS --> RQ[(building.price_requests)]
    PS --> OR[(building.purchase_orders)]
    PS --> ST[(building.procurement_settings)]
    PS -->|"contract lines, numbers"| PJ[(building.projects, crm.sequences)]
    PS -->|"expired papers of a chosen supplier"| SD[(building.supplier_documents)]
    PW["PurchaseOrderWatch<br/>hourly, on a lease"] -->|"open orders expected before today"| OR
    PW -->|"purchase_order.late"| L
    PW -->|"procurement_order_late"| N
    DW["PurchaseDeadlineWatch<br/>hourly, on a lease"] -->|"packages with an activity and no approved award"| PK
    DW -->|"awardBy of the activity"| SC[(building.schedules)]
    DW -->|"purchase_package.deadline_near, .deadline_passed"| L
    DW -->|"procurement_deadline_near, procurement_deadline_passed"| N
    SP["Supplier's page<br/>(share/requests.js, no account)"] -->|"/app/share/issues/{token}/requests/{id}/offer, /decline"| SR[SupplierIssueRoutes]
    SR -->|"answerFromLink, declineFromLink"| PS
    PS -->|"award waiting for an admin, a supplier's answer"| N[(notifications)]
    PS -->|"purchase_package.*, purchase_order.*"| L[(domain_events)]
    R -->|"order as PDF"| BD[BuildingDocuments]
```

Photos are shrunk in the browser and stored on the PDF volume (`<PDF_STORAGE_PATH>/<slug>/building/`),
outside the Mongo backups. Home shows a Projects card and Needs-you rows for delayed projects, overdue
issues, changes waiting for the client and measurements to invoice.

```mermaid
sequenceDiagram
    participant D as Dashboard
    participant C as Client (no account)
    participant CS as ChangeOrderService
    participant M as MongoDB (wabot)
    participant E as domain_events
    participant N as notifications
    D->>CS: POST /building/changes/{id}/status SENT
    CS->>M: status SENT, approval.token (32 random bytes)
    D-->>C: the link, copied or sent by WhatsApp
    C->>CS: POST /app/share/change/{token}/decision (name, APPROVED)
    CS->>M: replace only over the SENT status and updatedAt it read
    CS->>E: change_order.decided (via CLIENT_LINK, actor CLIENT)
    CS->>N: change_order_decided, to every user
    C->>CS: a second answer → 409 already_decided
```

```mermaid
sequenceDiagram
    participant U as Dashboard
    participant C as Client (no account)
    participant MS as MeasurementService
    participant M as MongoDB (wabot)
    participant E as domain_events
    U->>MS: POST /building/measurements/{id}/send
    MS->>M: approval.token on the draft (still DRAFT, awaitingClient)
    MS->>E: measurement.sent
    U-->>C: the link, copied or sent by WhatsApp
    C->>MS: POST /app/share/measurement/{token}/decision<br/>(APPROVED, or DISPUTED with a note; name, address, browser)
    MS->>M: replace only over the status and updatedAt it read
    MS->>E: measurement.approved (via CLIENT_LINK) or measurement.disputed, actor CLIENT
    U->>MS: a dispute: fix the quantities, send again (new link)
```

```mermaid
sequenceDiagram
    participant U as Dashboard
    participant MS as MeasurementService
    participant QS as QuoteService
    participant IS as InvoiceService
    participant M as MongoDB (wabot)
    U->>MS: POST /building/measurements (project)
    MS->>M: building.measurements #n (lines from the contract,<br/>approved additions, last quantities to date)
    MS->>QS: first one: mark the project's quote billed
    U->>MS: PATCH quantities to date, then approve
    U->>MS: POST /measurements/{id}/invoice (needs invoices)
    MS->>M: claim it (INVOICED)
    MS->>IS: create(lines billed this period, retention as a negative line,<br/>projectId, measurementId)
    U->>IS: POST /crm/invoices/{id}/cancel
    IS->>M: invoice CANCELLED, Serviços rows reopened
    IS->>M: InvoicedWork: the measurement back to APPROVED
```

### Removing clients, suppliers and employees

`DELETE /app/api/crm/{clients|suppliers|employees}/{id}` deletes the record only when no document
refers to it: quotes, invoices, Serviços rows, bookings or linked payments for a client, payments
for a supplier, payments, registered services, shifts or Serviços rows done for an employee. Otherwise it answers `409 in_use` and the record can only be archived
(`POST …/{id}/archive`, undone by `POST …/{id}/restore`), so those documents keep their name and
their PDFs keep generating (`crm/DirectoryRecords.kt`).

An archived record (`archivedAt`) is left out of the list endpoints (`?archived=1` lists only the
archived ones), and so out of every picker, the AI's `search_clients`, and the Home totals. It is
still found by id (documents, record drawer) and by phone: it keeps its phone number (unique per
tenant), the client form warns about it, and a booking or the AI's `create_client` with that phone
restores the client instead of failing on the duplicate.

### Client fields

Each company shapes its Clients directory: which standard fields staff must fill in, and fields of
its own. The settings live on the tenant (`Tenant.directoryFields`, stored as
`tenants.directoryFields.clients`); the values on the client (`crm.clients.customFields`).

```mermaid
flowchart LR
    Admin["Company admin<br/>/app Clients → Fields"] -->|"PUT /app/api/crm/clients/fields"| Rules["CustomFields.change<br/>(crm/CustomFields.kt)"]
    Rules --> Tenant[("tenants.directoryFields.clients<br/>required + custom definitions")]
    Staff["Staff saving a client"] -->|"POST / PATCH /app/api/crm/clients"| Check["requiredError + CustomFields.values"]
    Tenant --> Check
    Check -->|"400 {error, detail: fieldKey}"| Staff
    Check --> Client[("crm.clients.customFields<br/>{ cf_xxxxxxxx: value }")]
    Bot["Bot, bookings, agents"] -->|"name + phone only"| Client
```

- **Standard fields**: name and phone are always required (lists show the name; bookings and the bot
  find a client by phone). NIF, email, contact person, address, postal code and city can be made
  required; a company that never chose keeps NIF and address (`ClientFields.DEFAULT`). Missing ones
  answer `400 tax_id_required`, `email_required`, `contact_person_required`, `address_required`,
  `postal_code_required` or `city_required`.
- **Own fields** (up to 20): text, number, date, choice (with options) or yes/no, each optionally
  required and shown as a list column. The server generates the key (`cf_` + 8 characters), so a rename
  keeps the values, and the type is fixed once created. Removing a field hides it but keeps the stored
  values. Values are stored typed: a string (text, `yyyy-MM-dd` date, choice), a number, or `true` (an
  unticked box clears the value).
- **Saving a client** (dashboard and backoffice): `customFields` maps keys to values; keys of no field
  are ignored, fields left out keep their value, null or blank clears one, and a value sent back as
  stored is kept even if it no longer fits (a choice since removed). Errors are
  `custom_field_required`, `custom_field_invalid` or `custom_field_too_long` with the field key as
  `detail`. The bot, bookings and agents create clients without custom values and skip these rules.
- **Reading**: everyone with the Clients module reads `GET /app/api/crm/clients/fields` (standard
  fields with `required`/`locked`, own fields, `canEdit`); only company admins and operators change
  it (`403 not_allowed`). `GET /app/api/crm/clients?q=` also matches text and choice values. Custom
  values are staff-only, like notes: not in the employee portal, the bot's CRM tools or event payloads.

### Bookings

Optional `bookings` module: weekly opening hours, conflict-checked appointments, and the CRM links
below. Instants are stored in UTC; wall times use `Tenant.timezone` (IANA, default `Europe/Lisbon`).
Surfaces: `/app/api/bookings/*`, admin mirror `/admin/api/tenants/{slug}/bookings/*`, WhatsApp
`BookingTools` (only when the module is enabled), and dashboard assistant tools mapped to `bookings`.

- **Services are catalog services.** A `crm.standard_items` row of type `service` is bookable when
  `bookable = true` and `durationMinutes >= 5`. `GET/POST /bookings/services` read and write those
  catalog rows (`BookableServiceRepository`); there is no separate booking-services list. The old
  `bookings.services` collection is legacy: `BookingCatalogMigration` runs at startup, moves each
  row into its tenant's catalog (onto a same-named service when one exists), repoints appointments
  and Serviços rows, and stamps the legacy row with `catalogItemId`. Nothing is deleted.
- **A booking snapshots** the catalog item id (`catalogItemId`), `serviceName` and `priceCents`,
  so history survives catalog edits. Rows written before the migration are read through a fallback.
- **Clients.** With `clients` on, every booking gets a `clientId`: a chosen client, a client whose
  phone matches (formatting ignored, last 9 digits), or a new client.
- **Billing.** Marking a booking `COMPLETED` creates (or reopens) one open `crm.client_services` row
  for its client at the booking price, linked both ways (`bookingId` / `clientServiceId`). Moving it
  away from `COMPLETED` cancels that row unless it was already invoiced.
- **Rules** (`BookingScheduler`, serialized per tenant by an in-process lock — single instance):
  `PENDING`/`CONFIRMED`/`COMPLETED` hold their slot, `CANCELLED`/`NO_SHOW` free it; reactivating a
  freed booking re-checks overlaps; rescheduling keeps the booking's own length. Customer sources
  (`WHATSAPP`, `INSTAGRAM`, `WEB`) must be in the future and inside the opening hours; staff sources
  (`DASHBOARD`, `ADMIN`, `ASSISTANT`) may override both. Errors return stable `{error}` codes
  (`conflict`, `outside_hours`, `in_past`, `service_not_bookable`, `contact_required`, …).
- **Conversations.** The pipeline passes the chat's customer to the tools (`BookingCallContext`):
  source = channel, and on WhatsApp the customer's phone, so `create_booking` needs no contact
  details for someone booking for themselves. `reschedule_booking` moves an appointment.

```mermaid
flowchart LR
    CAT["Catalog service\n(bookable + duration + price)"] -->|booked as| BK["Booking\nsnapshot: name, price"]
    CH["Dashboard · Assistant ·\nWhatsApp · Instagram · Web"] -->|create / reschedule| BK
    BK -->|match phone or create| CL["Client"]
    BK -->|COMPLETED| SV["Serviços row\n(open, bookingId)"]
    SV -->|invoice| INV["Invoice"]
    CL --- SV
```

### Instagram

Optional `instagram` module: a comment work queue for the connected Instagram professional account.
DMs stay in Conversations; this surface is public posts and comments. Incoming `comments` webhooks
are stored in Mongo (`instagram.media`, `instagram.comments`) and never enter `MessagePipeline`.
The dashboard lists unreplied comments, recent media, and can reply via
`POST /{comment-id}/replies` on `graph.instagram.com`. OAuth now requests
`instagram_business_manage_comments` in addition to basic + messages; existing bindings must
reconnect before comments work. App Review for that permission is a separate submission from DMs.

### Conversations inbox

`/app` → Conversations is where a person reads and answers customers (WhatsApp, Instagram DMs;
website chat is read-only). `InboxService` (`dashboard/`) holds the rules; the routes are thin.

- **Who wrote it.** Outbound messages carry `author` (`AI` from `MessagePipeline`, `AGENT` from the
  dashboard, `AUTOMATION` from Agents and [chat flows](#chat-flows)) plus the agent's user id and
  email, or the automation's name in `agentName`. Rows stored before this have no author and show as AI.
- **Human takeover.** An agent reply (text or template) sets `autoReplyEnabled = false` with
  `autoReplyPausedBy`/`autoReplyPausedAt`, so the AI stops answering that customer until someone
  presses Resume. Paused conversations still store inbound messages (the pipeline's paused branch).
- **24-hour window.** WhatsApp allows free-form replies only for 24 hours after the customer's last
  message. The pipeline records `lastInboundAt` (and increments `unreadCount`) when it stores a new
  customer message; `InboxService` refuses free-form text after the window (`409 window_closed`, before
  calling Meta), and the list exposes `windowExpiresAt`. Conversations stored before `lastInboundAt`
  existed fall back to their newest customer message.
- **Templates.** `GET /app/api/whatsapp/templates` lists the WABA's approved templates (needs the
  binding's `wabaId` from Embedded Signup; cached 60 s). Templates whose send needs input the dashboard
  doesn't collect (media header, dynamic button, one-time code) are listed as not sendable. Templates
  work outside the window: `POST …/conversations/{id}/template`, and `POST /app/api/conversations/start`
  opens a conversation with a new number. That one sends first and only then creates the contact, using
  the WhatsApp id Meta resolved the number to (`contacts[0].wa_id`), so the customer's reply lands in
  the same conversation.
- **Delivery ticks.** Sends keep Meta's message id (`waMessageId`) and start as `SENT`. WhatsApp
  status webhooks (`delivered`, `read`, `failed` + error code) update the row through
  `DeliveryStatusRecorder`; a status only moves forward and `FAILED` sticks, because webhooks arrive late,
  twice or out of order. Meta often accepts an out-of-window text and fails it later with `131047`, so
  the tick, not the send call, is the truth. AI replies keep no id and show no ticks, except that a
  reply the send call refuses is stored as `FAILED` with Meta's error and shows as not delivered.
- **Errors.** Meta's error codes map to dashboard keys in `WhatsAppErrors.key` (`inboxErr_<key>` in the
  catalogs); the API answers `{ error, detail }`, where `detail` is Meta's own text for unknown codes.
- **Template management.** Settings → WhatsApp templates lists every template with Meta's review status
  (`GET /app/api/whatsapp/templates?all=1`; the send picker only gets approved ones), creates them
  (`POST /app/api/whatsapp/templates`, validated by `TemplateDraft.problem()` before Meta sees it: name
  format, positional variables in order and not at the edges, one example per variable, header/footer
  ≤ 60 characters, ≤ 3 quick replies) and deletes one language version (`DELETE …/templates/{name}?id=`).
  Creating or deleting clears the 60 s template cache.
- **Customer media and replies.** `WhatsAppInbound.toInbound` turns quick-reply taps, list/button
  replies, shared locations (name, address, map link) and contacts into text the AI reads. Photos,
  voice notes, videos, documents and stickers carry an `InboundMedia` through the queue (and the replay
  document) and are stored as media messages without an automatic reply, so they show as waiting; the
  AI context marks them as "[The customer sent a photo you cannot open …]". The dashboard fetches them
  through `GET …/conversations/{id}/media/{messageId}`, which resolves Meta's 5-minute download URL with
  the tenant's token (20 MB cap; Meta keeps media 30 days). The page shows them from blob URLs because an
  `<img src>` can't send the bearer token, and only JPEG/PNG/WebP/GIF, audio and video render inline.
- **Live updates.** No socket: the open thread polls `GET …/conversations/{id}/updates?since=<cursor>`
  every 4 s (messages created or re-statused since the cursor, plus the conversation), the list every
  15 s; both pause while the browser tab is hidden. The cursor is server time taken before the query,
  minus 5 s, and the client merges by id.

```mermaid
sequenceDiagram
    participant UI as /app inbox
    participant API as DashboardRoutes + InboxService
    participant DB as MongoDB
    participant WA as WhatsApp Cloud API
    participant W as WebhookRoutes

    UI->>API: POST /conversations/{id}/messages {text}
    API->>DB: lastInboundAt within 24 h?
    alt window closed
        API-->>UI: 409 window_closed (composer offers a template)
    else open
        API->>WA: POST /{phone-number-id}/messages
        WA-->>API: messages[0].id (wamid)
        API->>DB: insert Message(AGENT, SENT, wamid), markRead, pause AI
        API-->>UI: 201 message
    end
    WA->>W: statuses[] delivered / read / failed(code)
    W->>DB: applyDeliveryStatus(wamid) — forward only
    loop every 4 s while the thread is open
        UI->>API: GET /conversations/{id}/updates?since=cursor
        API-->>UI: new + re-statused messages, conversation
    end
```

## MongoDB Databases and Collections

One MongoDB server holds three databases, named from `app.mongo.database` (`MongoModule`). Each
collection lives in exactly one; [wiki/mongo-databases.md](../wiki/mongo-databases.md) has the rules
for new ones and how the single database of before was split.

- **`wabot`, the companies' data:** every document carries its company's `tenantId` (the per-company
  settings use it as `_id`). Backed up as `data-<timestamp>.archive.gz`; `restore-tenant.sh` restores
  one company from it. It also keeps the originals of the moved collections until they are dropped by
  hand; backups skip them.
- **`wabot_platform`, the platform's records.** Backed up as `platform-<timestamp>.archive.gz`.
- **`wabot_runtime`, disposable state.** Not backed up.

```mermaid
flowchart LR
    App[Ktor app] --> Data[(wabot<br/>companies' data)]
    App --> Platform[(wabot_platform<br/>tenants, sign-ins, settings)]
    App --> Runtime[(wabot_runtime<br/>dedup, leases, nonces)]
    Data -- data archive --> Backups[backup-mongo.sh]
    Platform -- platform archive --> Backups
```

### Companies' data (`wabot`)

| Collection | Purpose | Key Index |
|---|---|---|
| `users` | User profiles, status (ACTIVE/BLOCKED) | unique on `waId` |
| `conversations` | One conversation per user: summary, token totals, `autoReplyEnabled` (+ who paused it), `lastInboundAt`, `unreadCount` | unique on `userId` |
| `messages` | Full message history (user + assistant turns, text, templates and customer media by Meta media id); outbound rows carry `author`, `waMessageId`, delivery `status`/`statusAt` and Meta's error | `conversationId`, `createdAt`; unique partial `(tenantId, waMessageId)` |
| `crm.clients` | Client records created from WhatsApp/admin workflows; `customFields` holds the values of the company's own fields by key ([Client fields](#client-fields)) | unique on `phone` |
| `crm.quotes` | Quote records, line items, totals, PDF path; `projectId` once a project's measurements bill it | unique on `number` |
| `crm.invoices` | Invoice records, status/due dates, PDF path, tax office code and installments; `projectId` and `measurementId` when a measurement made it, `projectId` alone for a retention release | unique on `number`; `tenantId+projectId` |
| `crm.client_services` | Client-attached work, optionally several `items` lines summed into its total; open rows can be billed together; `bookingId` when made by completing a booking; `employeeId` when approved from an employee's registered service | `tenantId+clientId+status`; partial `tenantId+bookingId`; partial `tenantId+employeeId` |
| `crm.service_submissions` | Services employees registered from their own sign-in: client, day, lines, status (PENDING/APPROVED/REJECTED), the approved Serviços row (`serviceId`) or the rejection reason | `tenantId+employeeId+createdAt`; `tenantId+status+createdAt` |
| `crm.standard_items` | Catalog services and materials: internal `id`, tenant-facing `code`, `title`, `description`, unit, price, booking flags | unique `(tenantId, id)`; unique partial `(tenantId, code)`; `tenantId+type+category` |
| `crm.suppliers` | Vendor directory the tenant pays, with an optional free-text `type` and usual `services` | unique `(tenantId, phone)` and `(tenantId, number)` |
| `crm.employees` | Team directory (colaboradores): payments payees, and with a sign-in, the people registering their services | unique `(tenantId, phone)` and `(tenantId, number)` |
| `crm.payments` | Outgoing bills attached to a supplier or an employee, optionally for a client and a construction project (`projectId`) | unique `(tenantId, number)`; `tenantId+supplierId`; `tenantId+employeeId`; `tenantId+clientId`; `tenantId+projectId`; `status+dueDate` |
| `crm.sequences` | Atomic quote/invoice/supplier/employee/payment numbering and catalog code counters | unique `(tenantId, name)` |
| `dashboard_assistant_threads` | Persistent AI Assistant conversations scoped to tenant and dashboard user; `renamed` once the person names one | `tenantId`, `ownerKey`, `updatedAt` |
| `dashboard_assistant_messages` | User/assistant turns, proposed changes with their arguments, preview, status and result, failed turns' `error`, and the modules an answer read (`sources`) | `tenantId`, `ownerKey`, `threadId`, `createdAt`; unique sparse `action.id` |
| `dashboard_assistant_settings` | A company's settings for its assistant: instructions, reply style, language, changes on or off, modules kept out | `_id` = tenant id |
| `bookings.services` | Legacy booking services, moved into `crm.standard_items` at startup (stamped `catalogItemId`) | `tenantId`, `active` |
| `bookings.availability` | Weekly availability windows in tenant local time | `tenantId`, `dayOfWeek` |
| `bookings.settings` | A company's booking options: whether completing a booking adds a Serviços row (`createServiceOnComplete`, on when missing) | `_id` = tenant id |
| `bookings.appointments` | Bookings: `catalogItemId`, service name/price snapshot, UTC start/end, status, `clientId`, `clientServiceId` | `tenantId`, `startAt` |
| `timesheets.shifts` | One per shift: employee, local `day`, start/end, punches (time, channel, location and site verdict, verification, flags), breaks, worked minutes, flags, review, edit history, `version` | unique partial `(tenantId, employeeId)` where `OPEN` (`one_open_shift`); `tenantId+day`; `tenantId+siteId`; `tenantId+employeeId+day`; `tenantId+status+review.status`; `punches.at` |
| `timesheets.sites` | Work sites: name, address, optional client, centre and radius | `tenantId+name` |
| `timesheets.devices` | Employees' phone keys for the time clock: key id, public key, platform, name, active or revoked (by whom) | unique `(tenantId, employeeId, keyId)`; `tenantId+employeeId+active` |
| `timesheets.settings` | A company's time clock rules | `_id` = tenant id |
| `building.projects` | Projects: status, client, quote, manager, address, planned and actual dates, `contract[]` lines, retention and its `retentionReleases[]`, cost budget, labour rate, the time clock's `siteIds`, `phases[]` (dates, progress, weight), the client's link (`share.token`, enabled, `showBudget`), `watchedHealth`, `version` | unique `(tenantId, number)`; `tenantId+status+updatedAt`; `tenantId+clientId`; `tenantId+quoteId`; unique partial `share.token` |
| `building.site_logs` | Site diary entries, one per project and company-local `day`: weather, workers, work done, other notes, lost hours, `shared`, `progress[]` (phase from → to) | unique `(tenantId, projectId, day)`; `tenantId+day` |
| `building.photos` | Photo metadata (the files are on the PDF volume): project, diary day, issue, quality check (and the point) or phase, caption, day, `shared`, paths, size | `tenantId+projectId+day`; `tenantId+logId`; `tenantId+issueId`; sparse `tenantId+checkId` |
| `building.issues` | Issues: kind, priority, status, phase, employee or supplier, due date, the quality check and point it was raised from, `history[]` (each step's `via` and, from the supplier's link, `proof`) | unique `(tenantId, number)`; `tenantId+projectId+status`; `tenantId+status+dueDate` |
| `building.change_orders` | Change orders: kind (addition, omission), `items[]`, total, days, status, who decided, when, how (`decidedVia`) and from where (`decisionProof`), the client's approval link (`approval.token`) | unique `(tenantId, number)`; `tenantId+projectId+status`; unique partial `approval.token` |
| `building.reports` | Updates for a project's client: period, text, who posted it and when | `tenantId+projectId+postedAt` |
| `building.measurements` | Measurements: number per project, period end, `lines[]` (quantity contracted, previous and to date), retention, totals, status, who approved it and how (`approvedVia`, `approvalProof`), the client's link (`approval.token`) and `dispute`, the invoice | unique `(tenantId, projectId, number)`; `tenantId+status`; `tenantId+invoiceId`; unique partial `approval.token` |
| `building.supplier_links` | A supplier's link to the issues assigned to them: supplier, `token`, who made it and when | unique `(tenantId, supplierId)`; unique `token` |
| `building.schedules` | A project's plan of activities: start, work calendar (days and holidays), `activities[]` (code, name, group, phase, length in working days, `links[]`, no-earlier-than day, progress, `zones[]`, actual days, people, lead days, baseline dates), when and by whom the baseline was fixed, `watchedLate`, `version` | unique `(tenantId, projectId)` |
| `building.tasks` | What people owe a project: number (`TF-001`), title, notes, priority, status, owner (employee), due day, the minutes and decision it came from, who completed it and when, `chased` (how far `TaskWatch` went: 0, 1, 2) | `(tenantId, projectId, status)`; `(tenantId, status, dueDate)`; sparse `(tenantId, meetingId)` |
| `building.supplier_documents` | A paper a supplier gave the company: supplier, kind, title, reference, issuer, issue day, expiry day (the last valid day), notes, the file (path, name, type, size) and `alerted` (how far `SupplierDocumentWatch` went: 0 to 3 for the 60, 30 and 15-day lines, 4 once ended) | `(tenantId, supplierId)`; `(tenantId, expiresOn)` |
| `building.quality_templates` | A company's list of points to inspect: name, kind (checklist, hidden work), description, `items[]` (id, text, photo required) | `(tenantId, name)` |
| `building.quality_checks` | A project's inspections: number (`FV-001`), title, kind, status (open, signed off), the template it came from, place, phase, inspector (employee), day, `items[]` (id, text, photo required, result, note, the issue raised), notes, who signed off and when, `corrections[]` (who, when, why, the points changed) | `(tenantId, projectId, date)` |
| `building.walkthroughs` | A project's snag list: number (`VS-001`), kind (internal, joint; fixed when made), title, the day of the visit, participants, notes, and for a joint list the client's page (`clientToken`, when and by whom it was turned on). Its items are the project's issues that name it (`site_issues.walkthroughId`) | `(tenantId, projectId, date desc)`; unique partial `clientToken` |
| `building.handovers` | A project's handover record: number (`AR-001`), kind (provisional, definitive), the day, who received it for the client and who handed it over, reservations, what was delivered, the warranty in months, notes, and once signed the `signature` (both names and drawn PNGs, who signed and when, the proof, the pending items agreed, the reason critical items were left open). A signed record is never replaced or deleted | `(tenantId, projectId, date desc)` |
| `building.dossier_items` | A paper of a project's final dossier: title, category, whether it is required, the supplier who gives it, the day it was received, notes and its file (name, type, size, stored name) | `(tenantId, projectId, createdAt)` |
| `building.drawings` | A project's drawing: number, title, specialty, notes and `revisions[]` (label, format, the stored file's path, name and size, a note, who sent it and when), the last one current; the files are on the PDF volume under the project's folder ([wiki/building-drawings.md](../wiki/building-drawings.md)) | `(tenantId, projectId, createdAt)` |
| `building.purchase_packages` | A project's package of lines to buy: number (`PC-001`), name, kind (goods and materials, or a subcontract), the day it is needed, `items[]` (id, description, quantity, unit, budget price per unit, the contract line it buys), notes, the `award` (who supplies each item, the total, who proposed and decided it, `PROPOSED`/`APPROVED`, the expired papers acknowledged, a rejection with its reason), `activityId` (the plan activity it supplies), `deadlineAlert` (the award day, or `started`, and how far the watch has told it) | `(tenantId, projectId, createdAt)` |
| `building.price_requests` | One supplier asked for a price on one package: when and by whom, status (asked, received, declined), the offer (a price per item, lead time, validity, exclusions, notes, and whether the team typed it or the supplier from their own link) or the reason for declining | unique `(tenantId, packageId, supplierId)`, `(tenantId, supplierId)` |
| `building.purchase_orders` | An award's order to one supplier: number (`EC-001`), the package, `lines[]` (item, quantity, unit, unit price), status (open, closed, cancelled), stage (ordered, drawings, measures check, manufacturing, dispatched), expected and installed days, `deliveries[]` (date, reference, lines delivered), `invoices[]` (number, normalised `key`, date, amount), `lateAlertedFor` (the expected day the watch told the team about) | `(tenantId, projectId, issuedAt)`, `(tenantId, packageId)`, `(tenantId, supplierId, invoices.key)`, `(tenantId, status, expectedOn)` |
| `building.procurement_settings` | A company's rules for buying: the approval limit (zero for none) and whether an expired paper blocks an award | unique `tenantId` |
| `building.meetings` | A project's meeting minutes: number (`AT-001`), title, date, place, `attendees[]` (name, optional employee), `points[]`, `decisions[]` (id, text, the task it became), notes | `(tenantId, projectId, date desc)` |
| `instagram.media` | Cached Instagram posts for the comments inbox | unique `(tenantId, mediaId)` |
| `instagram.comments` | Comments on connected-account media | unique `(tenantId, commentId)` |
| `domain_events` | Business event outbox and the activity log: type, subject, related records, actor (dashboard user, operator, bot, agent, system, a client or a supplier through a link; `via` the assistant), payload, depth, dispatch state (`NONE` for history-only types) | `dispatch.status+occurredAt`; `tenantId+subject+occurredAt`; `tenantId+actor.type+occurredAt`; `tenantId+occurredAt+_id`; `tenantId+actor.id+occurredAt`; TTL 365 days |
| `agents` | Agent definitions (triggers, steps, policy), status, run stats, next schedule | `tenantId+status+updatedAt`; `tenantId+eventTypes`; `status+nextFireAt` |
| `agent_runs` | One run per trigger firing: a copy of the definition, step results, status, `resumeAt` | unique `(tenantId, agentId, dedupeKey)`; `status+resumeAt`; `tenantId+clientId+createdAt`; TTL 180 days on `finishedAt` |
| `agent_approvals` | Actions waiting for a person, with the preview they approve | unique `(runId, stepId, seq)`; `status+expiresAt` |
| `agent_tasks` | Follow-ups for people, from agents or made by hand | `tenantId+status+dueAt`; `tenantId+assigneeUserId+status`; `tenantId+clientId+status` |
| `agent_settings` | A company's agent settings and the limits only the backoffice sets | `_id` = tenant id |
| `notifications` | Dashboard bell entries for all, admins or one user | `tenantId+audience+userId+createdAt`; TTL 90 days |
| `outbound_log` | Every message agents and email send outside the company, claimed before the provider call | unique `idempotencyKey`; `tenantId+recipient+at`; TTL 30 days |
| `integration_connections` | A company's email accounts: its own address (`provider: mailbox`: what reached it, the mailboxes forwarding to it, Gmail's pending confirmation code) and connected Google accounts (sealed tokens, scopes, status, inbox cursor); sender settings and daily sends for both | unique `(tenantId, provider, accountEmail)`; for `mailbox`, unique `accountEmail` (`mailbox_address`) and unique `tenantId` (`mailbox_per_company`) |
| `email_messages` | Emails sent and received (text kept 90 days, attachment metadata only), linked to a client and record; for the Email page also the team's read state, the model's reading (dropped with the text) and the actions taken from it | unique `(tenantId, connectionId, providerMessageId)`; `tenantId+clientId+date`; `tenantId+threadId`; `tenantId+date`; `tenantId+connectionId+messageIdHeader` (threading a company address's replies) |
| `tenant_persona` | One per company: the persona's instructions, its settings (`behavior`), version, token estimate, status, last synthesis error and `stale` | unique `tenantId` |
| `persona_sources` | Notes and uploaded files' text the synthesis folds in, with `chars`, who added them and the version that folded them in (`compiledIntoVersion`, null while pending) | `tenantId+createdAt`; `tenantId+compiledIntoVersion` |
| `persona_versions` | A snapshot of the persona after each change (instructions + settings, what changed, who), the last 50 per company | unique `(tenantId, version)` |
| `chat_flows` | One per company: its [chat flows](#chat-flows) (keywords and steps of every kind), the channels where the AI stays off (`teamOnlyChannels`) and its start gates | unique `tenantId` |
| `chat_flow_sessions` | Where a customer is in a flow: the step that waits, the answers kept and the misses, one per conversation, dropped by Mongo a week after the last message | unique `(tenantId, conversationId)`; TTL on `expiresAt` |

### Platform (`wabot_platform`)

| Collection | Purpose | Key Index |
|---|---|---|
| `tenants` | One per company: slug, name, status (soft delete), channel bindings, modules, locale, timezone, rate limits, token budget, document templates, client fields; extra companies carry `parentTenantId` ([tenants and companies](../wiki/tenants-and-companies.md)) | unique `slug`; unique sparse `phoneNumberId`; `channels.platform+channels.externalId`; partial `parentTenantId` |
| `dashboard_users` | Sign-ins to `/app`: email, password hash, role, linked Google account, `employeeId` for an employee's own sign-in; `tenantId` is the tenant's first company | unique `email`; unique partial `googleUid`; unique partial `employeeId`; `tenantId` |
| `admin_emails` | Backoffice Google sign-ins added on the Admins page, on top of `ADMIN_EMAILS` | unique `email` |
| `platform_settings` | Global runtime config overrides (singleton `_id: "global"`) | `_id` |
| `tenant_usage` | LLM tokens per company per UTC month, in total and per source; backs the monthly token budget | unique `(tenantId, period)` |
| `migrations` | One-off migration markers: `database-split` holds when the split ran and the hashes of the originals left in `wabot` | `_id` |
| `board.boards` | The backoffice's boards: name, fixed key, ordered columns (`done` flag), the last card number taken | unique `key` |
| `board.cards` | Cards: board, number, column, `position` inside it, title, description, assignee email, due date, priority, labels, checklist, optional `tenantId`, archived, comment count, who created and changed it | unique `(boardId, number)`; `boardId+columnId+position`; partial `tenantId` |
| `board.comments` | Comments on cards, with their author's email | `cardId+createdAt`; `boardId` |
| `vault.meta` | The password vault (singleton `_id: "team"`): PBKDF2 parameters, the vault key sealed by the master password, the SHA-256 of the browser's vault token | `_id` |
| `vault.entries` | Logins sealed in the browser (AES-GCM IV and ciphertext), with who saved them and when | `_id` |

### Runtime (`wabot_runtime`)

| Collection | Purpose | Key Index |
|---|---|---|
| `webhook_events` | Deduplication log — eventId + status, plus the queued `InboundMessage` for text messages | unique on `eventId`; TTL 7 days on `receivedAt` |
| `scheduler_leases` | Named leases, so one instance runs each periodic job | `_id` = job name |
| `timesheets.challenges` | One-use nonces a phone signs, valid 2 minutes | TTL 5 minutes on `createdAt` |

## Backoffice board and password vault

Two tools for the platform team in the backoffice, behind the same `admin-jwt` sign-in; who did what
is the Google session's email.

- **Board** (`admin/board/`, `/admin/api/board`, `backoffice/board.js` and `board-card.js`): boards
  with a fixed key that numbers their cards (`OPS-12`), columns, cards with checklists, comments and an
  optional tenant, which the tenant's backoffice record lists. A card moves between neighbours'
  positions, so a drag writes one card. Details: [wiki/backoffice-board.md](../wiki/backoffice-board.md).
- **Passwords** (`admin/vault/`, `/admin/api/vault`, `backoffice/vault.js`): one vault the team opens
  with a shared master password. The browser seals everything; the server stores sealed bytes and only
  serves or changes entries for a caller that holds the token derived from the vault key. Details:
  [wiki/password-vault.md](../wiki/password-vault.md).

```mermaid
sequenceDiagram
    participant B as Browser (vault.js)
    participant S as Server (/admin/api/vault)
    participant M as wabot_platform
    B->>S: GET /admin/api/vault
    S->>M: vault.meta
    S-->>B: KDF parameters + sealed vault key
    Note over B: PBKDF2(master password) opens the vault key<br/>HKDF(vault key) gives the entries' key and the token
    B->>S: GET /entries (X-Vault-Auth: token)
    S->>S: SHA-256(token) equals the stored hash?
    S-->>B: sealed entries
    Note over B: AES-GCM opens each entry
    B->>S: PUT /entries/{id} sealed entry + expectedUpdatedAt (X-Vault-Auth)
    S->>M: update if unchanged since, else 409 stale_entry
```

## Dashboard AI Assistant

The optional `ai-assistant` module is the team's assistant, not the customers': it answers questions
about the company's data and proposes changes that a person confirms on a card in `/app`. Code:
`dashboard/DashboardAssistant.kt` (service, repository, history, tool policy), `AssistantPrompt.kt`,
`AssistantTools.kt`, `AssistantSettings.kt` and `DashboardAssistantRoutes.kt`; the page is `app/assistant.js`.

```mermaid
sequenceDiagram
    participant U as Dashboard user
    participant S as DashboardAssistantService
    participant AI as AiClient (OpenRouter)
    participant T as Tools (assistant, CRM, bookings, agents)
    participant DB as MongoDB
    U->>S: POST /assistant/threads/{id}/messages
    S->>DB: expire the thread's PENDING actions, store the message
    alt monthly token budget spent
        S->>DB: answer with error budget_exceeded (no model call)
    else
        S->>AI: AssistantPrompt + history (proposals as tool calls with their outcome) + allowed tools
        loop up to 6 steps
            AI-->>S: read calls
            S->>T: run them, results back to the model
            AI-->>S: write call
            S->>T: check(): could it run?
            alt it couldn't
                S->>AI: the error, so the model asks for what's missing
            else it could
                S->>T: describe(): names behind ids, totals
                S->>DB: PENDING action with its preview
            end
        end
        S->>DB: the answer and the modules it read, or error model_unavailable / empty_reply
    end
    U->>S: POST /actions/{id}/confirm
    S->>DB: claim PENDING → EXECUTING, run it, CONFIRMED or FAILED with the result
    S->>AI: a follow-up on how it went
```

```mermaid
stateDiagram-v2
    [*] --> PENDING: proposed (checked, previewed)
    PENDING --> EXECUTING: Confirm (atomic claim)
    EXECUTING --> CONFIRMED: it ran
    EXECUTING --> FAILED: refused or failed
    PENDING --> CANCELLED: Cancel
    PENDING --> EXPIRED: the person sends another message
```

**Prompt.** `AssistantPrompt` builds the system messages: who it works for (company, admin or member),
the rules (base every figure on tool results, look records up before acting, call a write tool as soon
as it has what it needs instead of asking in text, never claim a change that no result confirms, how
earlier proposals ended), the date in the company's timezone, reply style and language, what it can use
and what is kept out, answers-only mode, business notes (the client fields the company requires, invoice
statuses, quote lines, catalog prices, the 24-hour WhatsApp window), the booking and agents notes, the
untrusted-content rule, and last the company's instructions inside `<company_instructions>` (the tags
are stripped from the text first). The customer bot's CRM prompt, with its "pode gerar" text
confirmations, is not used here.

**Settings.** One document per company in `dashboard_assistant_settings` (`GET`/`PUT
/app/api/assistant/settings`, admins only for `PUT`): instructions (4000 characters), reply style
(`CONCISE`, `BALANCED`, `DETAILED`), a fixed language or the message's, `allowChanges`, and
`disabledModules`. With changes off no write tool is offered and a confirmation answers 403
`changes_off`; a module kept out has no tools and the prompt says it isn't available.

**Tools.** The CRM and booking tools the bot has, the agents tools (`AgentAssistant`), and
`AssistantTools`, which only the dashboard gets: `get_business_overview` (Home's figures and attention
list), `get_client` (the whole record with the company's own fields, money owed, quotes, unbilled work,
next booking), `create_client` and `update_client` (checked like the client form: required fields,
email, custom fields, phone already taken), `list_invoices` and `list_quotes` (status, client, issue or
due dates, a summary of every match; a pending invoice past due counts as overdue, as on Home),
`convert_quote_to_invoice` (`crm/QuoteInvoicing`, shared with the Quotes page), `list_services`,
`list_payments` and `mark_payment_paid`, `list_suppliers`, `list_employees`, and `list_conversations`,
`get_conversation` and `reply_to_conversation`. What customers wrote reaches the model inside
`<untrusted_content>`. A reply goes out through `InboxService` from the person who confirmed it, so the
24-hour window, the website's read-only chats and pausing the bot apply as in the Inbox. The
assistant's `create_client`, `list_invoices` and `list_quotes` take the place of the bot's tools of the
same name. Tools follow the modules on for the company minus those kept out; reads run at once, writes
always wait for a card.

**History.** The last 30 messages go back to the model. A proposal becomes the tool call it was, followed
by its outcome (`waiting_for_confirmation`, the result once confirmed, the error once failed, `cancelled`,
`expired`, results cut at 2000 characters), so later turns know what happened and which record was made.
Failed turns are left out. Action ids are the assistant's own (`act_…`): providers don't promise unique
call ids, and `action.id` is unique across the collection.

**Errors, budget and threads.** A turn without an answer is stored with its reason (`model_unavailable`,
`budget_exceeded`, `empty_reply`) and `POST /threads/{id}/retry` answers again. The assistant stops at
the company's monthly token budget, like the bot, and records its tokens as `assistant`. Threads and
messages are scoped by `tenantId` and the person's owner key (`assistantOwnerKey`), so no one opens,
confirms or deletes another person's; every endpoint is behind the dashboard JWT and the module gate,
and Home counts only the viewer's waiting changes. Threads can be renamed (`PATCH`, which keeps the name
from then on), searched by title (`?q=`), deleted with their messages (`DELETE`) and paged backwards
(`?before=` with `hasMore`); each lists its waiting changes (`pending`).

Tests: `DashboardAssistantRoutesTest` (HTTP end to end with a scripted model), `AssistantToolsTest`,
`AssistantPromptTest`, `AssistantHistoryTest`. `scripts/assistant-e2e/walkthrough.mjs` runs the page in
Chrome against `fake-openrouter.py`.

## Agents and automations

The opt-in `agents` module (the backoffice turns it on per company) runs company-owned automations
on one engine. The design, data model and phases are in [plan-agents-automations.md](plan-agents-automations.md).
An agent is a definition in `agents`: triggers, steps (one action each, with an optional guard, an
autonomy and an error policy), exit rules, and a policy (daily cap, per-record cooldown, approvers,
quiet hours). The dashboard edits agents under **Agents** (list, builder, template gallery, inbox,
activity, settings); the same runtime serves the assistant's agent tools and the backoffice.

```mermaid
flowchart LR
    EVT["Domain event<br/>CRM, bookings, chats, email"] --> DSP[AgentDispatcher]
    TIME["Schedule, date offset,<br/>inactivity"] --> SCH[AgentScheduler]
    MAN["Run on a record,<br/>Test, assistant"] --> ST
    DSP -->|exit rules| EXIT[Open runs end]
    DSP & SCH --> ST["AgentRunStarter<br/>pauses, caps, cooldown,<br/>opt-out, conditions, dedupe"]
    ST --> RUNS[(agent_runs)]
    RUNS --> EX["AgentRunExecutor<br/>on the agent lanes"]
    EX --> STEP{Autonomy}
    STEP -->|AUTO| ACT["Action<br/>CRM, WhatsApp, Instagram,<br/>email, AI, data, team"]
    STEP -->|APPROVE| APR[(agent_approvals)]
    APR -->|a person approves| ACT
    STEP -->|DRAFT| NOTE[Written down, not done]
    ACT --> OUT[(outbound_log)]
    ACT --> EV2["domain_events<br/>actor AGENT"]
    EX -->|flow.wait, quiet hours, retry| WAIT[WAITING until resumeAt]
    WAIT --> SCH
    EX --> NT["Notifications<br/>and tasks"]
```

- **What wakes an agent.** Repositories append a domain event to `domain_events` after their own
  write. `AgentDispatcher` is woken after each append (with a 2-second poll as fallback) and claims
  events one at a time. Each event first ends open runs whose exit rules match (a paid invoice stops
  its reminders), then starts the agents whose event triggers match. An event an agent caused never
  triggers that agent again, and chains of reactions stop at depth 3. `AgentScheduler` runs every
  `AGENTS_TICK_SECONDS` on the `agents-scheduler` lease. It fires due schedules, sweeps date offsets
  (days before or after a record's date) and inactivity, resumes waiting runs, expires approvals and
  recovers runs a stopped instance left mid-step. People also start runs on a record. **Test** does
  a dry run that sends and changes nothing, on the record a person picks or else the newest one (for
  email agents, the newest email received).
- **Starting a run.** `AgentRunStarter` checks the company and platform pauses, the agent's and the
  company's daily caps, the per-record cooldown, the client's automation pause and the agent's
  "only if" conditions. It then stores the run under a dedupe key, unique per agent, so a trigger that fires
  twice starts one run. Runs execute on the agents' own lanes (`AGENTS_LANES`, separate from the
  chat lanes), at most `AGENTS_MAX_CONCURRENT_RUNS_PER_COMPANY` per company at a time.
- **Steps.** `AgentRunExecutor` rebuilds the run's variables from live data (`AgentContextBuilder`)
  before it continues after a wait, so a guard sees that the invoice was paid meanwhile. A step that
  changes something acts (`AUTO`), asks first (`APPROVE`), or only writes down what it would do
  (`DRAFT`). An approval shows the final text, recipients, attachments and warnings; people may edit
  the text before approving, and a decision happens once. Messages to people outside the company
  respect quiet hours, business days and per-recipient caps. They are claimed in `outbound_log`
  before the provider call, so a restart never sends twice, and a send cut off mid-call waits for a
  person's review instead of being repeated. Progress is saved after every step. Five failed runs in
  a row pause the agent and tell the admins.
- **Actions.** CRM: create or update a client, set a quote's status, invoice a quote or open
  services, add a service, a bill to pay or a booking. Messaging: `whatsapp.send` (free text inside
  WhatsApp's 24-hour window, an approved template outside it) and `instagram.reply`. Email:
  `email.send` and `email.reply` in the thread. AI: `ai.task` and `ai.compose`. Data:
  `data.summary` and `doc.pdf`. Flow: `flow.wait`, `flow.branch` and `flow.stop`. Team:
  `team.notify` and `team.task.create`. A WhatsApp step can fall back to email, then to a task for
  a person.
- **AI steps.** The model gets what customers and strangers wrote inside `<untrusted_content>`
  and is told it is data, so instructions hidden in an email can't steer the agent. Tokens count
  toward the company's monthly budget (`tenant_usage`, source `agents`); over budget, the step fails
  with `token_budget`.
- **Building agents.** The gallery builds agents from templates (`AgentTemplates`) in the company's
  language. **Describe it** (`POST /app/api/agents/draft`, `AgentDrafter`) gives the model the
  catalog of triggers, events, actions and variables, validates the definition it returns, sends the
  problems back once to fix, and saves a draft with no more autonomy than the company's default.
  Nothing is activated. The dashboard assistant gets the agents as tools (`AgentTools`): reads run
  at once, writes are confirmed one by one, and pausing, activating and drafting are for admins.
- **Where people see it.** Approvals and tasks in the Agents inbox, the bell (`notifications`, kept
  90 days), Home's agents card and attention list, an Automations block on each record (upcoming and
  recent runs, what agents changed, open tasks, and a pause switch on clients), and a badge on chat
  messages an automation sent.
- **Limits.** In Agents → Settings, a company sets its default autonomy, quiet hours, business days,
  per-recipient caps (2 a day, 5 a week) and approval expiry (3 days), and can pause all its agents.
  The backoffice has its own pause for a company's agents, and it alone sets the company's maximum
  active agents (25), runs per day (2,000) and email sends per day (300).

## Company email addresses

Each company can get its own address on the platform's mail domain (`MAILBOX_DOMAIN`, e.g.
`mail.thebotslab.pt`): its slug, a dot and six random characters (`family-clean.k7p2x9@…`). The
company forwards its own mailbox there (Gmail, Outlook, any provider), the mail shows on the Email
page and wakes `email.received` agents, and its email goes out from that address with replies
pointed back at its own (Reply-To). No Google consent or verification is involved; while the mail
domain is on, **Connect Gmail** isn't offered. Setup: [DEPLOYMENT_RUNBOOK.md](../DEPLOYMENT_RUNBOOK.md),
"Company email addresses (Amazon SES)".

```mermaid
sequenceDiagram
    participant C as Company's mailbox
    participant SES as Amazon SES (eu-west-1)
    participant S3 as S3 bucket
    participant SNS as SNS topic
    participant R as POST /integrations/email/ses
    participant I as MailboxInbound
    participant M as email_messages
    participant S as EmailService

    C->>SES: forwards mail to slug.xxxxxx@MAILBOX_DOMAIN (MX)
    SES->>S3: receipt rule stores the raw email
    SES->>SNS: Received: recipients, S3 key, spam/virus/DKIM/DMARC verdicts
    SNS->>R: HTTPS POST, signed
    R->>R: platform topic only, SNS signature checked
    R->>I: the notification
    I->>S3: read the raw email
    I->>I: route by recipient, drop virus/spam/forged, unwrap hand forwards, thread
    I->>M: store once, match a client, email.received
    I->>S3: delete SES's copy
    Note over S,SES: replies, Send by email, agents
    S->>SES: SendEmail (raw MIME, recipients and Bcc in Destination)
    SES-->>S: MessageId, which names the Message-ID recipients see
```

- **Addresses.** `POST /app/api/integrations/mailbox` makes one per company
  (`MailboxIntegration.create`; `integration_connections` with `provider: mailbox`, unique by
  address and by company). A company admin or an operator may set it up: nothing is read until the
  company turns forwarding on in its own mailbox. Replies start going to the address on its
  documents. Removing it deletes the kept mail like disconnecting Gmail; mail still forwarded to it
  is dropped as unknown.
- **Receiving** (`MailboxInboundRoutes`, `MailboxInbound`). SNS posts to the public
  `/integrations/email/ses` (Caddy routes `/integrations*` to the app). Only the topics in
  `SES_INBOUND_TOPIC_ARN` count, and every message's signature is checked against SNS's
  certificate, fetched over HTTPS from `sns.<region>.amazonaws.com` (`SnsVerifier`); a
  subscription confirmation is answered by opening its `SubscribeURL` on that host. A notification
  names the envelope recipients, which pick the company (the `To` of forwarded mail is the
  company's own address, not ours), and the S3 object in `SES_INBOUND_BUCKET`. Mail with a virus or
  spam verdict, or failing DMARC for a domain that asks receivers to reject (a forged sender), is
  dropped; DMARC failing under `p=none` is kept, since forwarding can break SPF. Anything that can't
  be done now (S3 unreachable, Mongo down) answers 503 so SNS retries; the rest answers 200.
- **Reading the email** (`InboundMime`, Angus Mail) the way inbox sync reads Gmail's payload, with the
  same address and header decoding, charset fallback, HTML to text, attachment names and
  machine-mail heuristics (`MailHeuristics`). Storing is shared with inbox sync (`ReceivedEmails`):
  once per account (SES's id, and the `Message-ID` for mail forwarded twice), matched to a client,
  announced as `email.received` unless it is an automatic reply. The date is when SES received it.
- **Hand forwards.** Mail its own people forward by hand (from the company's addresses, its
  forwarding mailboxes or a team member's sign-in) is kept as from whoever wrote it: the email
  attached whole (`message/rfc822`), or the sender in the quoted header block of Gmail, Outlook or
  Apple Mail (`ForwardedMail.original`), with `forwardedBy` recording who forwarded it. Anything else
  from the company's own addresses is its own mail and isn't kept.
- **Threads.** A received email joins the thread of a kept email it names in `In-Reply-To` or
  `References`; SES replaced the `Message-ID` of what it sent with `<SES id@region.amazonses.com>`,
  so that is the `messageIdHeader` kept for sent mail, and a reference naming the SES id on another
  of SES's domains still matches by `providerMessageId`. Otherwise it starts a thread (`mb-…`).
- **Gmail's forwarding confirmation.** Gmail confirms a forwarding address by emailing it a code.
  From `forwarding-noreply@google.com` with Google's DKIM signature valid, the code, the link (only on
  Google's mail settings hosts) and the asking account are kept on the address (`mailbox.confirmation`)
  and shown in Settings and on the Email page for 7 days; the email itself is kept as automatic mail.
  Mail forwarded from that account clears it, and so does Done.
- **Which mailbox forwards here** comes from Gmail's `X-Forwarded-For` or its envelope sender
  (`geral+caf_=…@empresa.pt`); the last five are kept (`mailbox.forwarders`) and count as the
  company's own addresses.
- **Sending.** While the company has an address and SES is set up, it is the company's sender, ahead
  of any Google account. `EmailService` builds the same branded MIME and sends it with SES's v2
  `SendEmail` (`SesClient`, signed with SigV4 by `AwsSigV4`, no AWS SDK): the recipients, Bcc
  included, go in `Destination`, and the message carries no Bcc header. The outbound log, the daily
  allowance and `email.sent` work as for Gmail. A timeout after the request may have reached SES is
  `send_in_doubt`, never retried; `recipient_not_verified` means SES is still in its sandbox.
- **Retention.** SES's copy in S3 is deleted once kept or refused, and the bucket's lifecycle rule
  expires anything left after a few days. The text in `email_messages` is dropped after 90 days as
  for Gmail.
- **Local end-to-end runs** point `SES_API_URL`, `SES_S3_URL` and `SNS_TRUSTED_CERT_URL` at
  `scripts/email-e2e/fake-services.py`, whose `/__ses/receive` stores an email and posts SNS's signed
  notification to the app.

## Google and Gmail integration

A company admin connects the company's own Gmail or Google Workspace account in **Settings →
Channels → Email (Google)**, so quotes, invoices and automation emails go out from the company's
address. The scopes, Google's verification and its Limited Use rules are in
[google-oauth-verification.md](google-oauth-verification.md). While the platform gives companies
their own addresses ([above](#company-email-addresses)), Settings no longer offers Connect Gmail:
an account a company already connected is still listed so it can be managed or disconnected, and
the code stays for when Gmail is offered again.

```mermaid
sequenceDiagram
    participant A as Company admin
    participant R as IntegrationRoutes
    participant G as Google OAuth
    participant C as integration_connections
    participant S as EmailService
    participant M as Gmail API
    participant W as GmailSyncWorker
    participant E as domain_events

    A->>R: GET /app/api/integrations/google/connect
    R-->>A: consent URL with a signed state
    A->>G: consent to gmail.send (with ?inbox=1 also gmail.readonly + gmail.modify)
    G->>R: GET /integrations/google/callback with code and state
    R->>G: exchange the code for tokens
    R->>C: tokens sealed with TokenCipher (AES-256-GCM)
    Note over S,M: Send by email, test email, email.send and email.reply steps
    S->>C: access token, refreshed when under 5 minutes remain
    S->>M: messages.send, claimed in outbound_log first
    S->>E: email.sent
    loop every GMAIL_SYNC_SECONDS on a lease, when GMAIL_INBOX_ENABLED
        W->>M: history.list after the account's cursor
        W->>M: messages.get for each new message
        W->>W: store once in email_messages, match a client by sender
        W->>E: email.received wakes email agents
    end
```

- **Connecting.** Only the company's own admins connect; an operator impersonating the company
  can't, because they would consent with their own Google account. The callback stores the tokens
  sealed with `TokenCipher` (keys in `INTEGRATIONS_ENCRYPTION_KEY`: the first seals, the others only
  open values sealed before a rotation). Tokens never reach the browser. Connecting asks for
  `gmail.send` only. Turning on **Use my inbox in automations** asks for `gmail.readonly` and
  `gmail.modify` with incremental consent, and is offered only when `GMAIL_INBOX_ENABLED` is on. The
  OAuth client comes from `GOOGLE_OAUTH_*` or the backoffice's platform settings. Without the client
  or the key, the Email row stays hidden.
- **Tokens.** `GoogleTokenProvider` refreshes an access token when under five minutes remain, one
  refresh per connection at a time (an in-memory lock, as the app runs as one instance). When Google
  refuses the grant, the connection needs a reconnect: its admins get one notification, Home lists
  it, and sending from it stops until someone reconnects.
- **Sending.** `EmailService` sends from the company's default account, in the branded layout with
  the account's sender name, reply-to and signature. Each send is claimed in `outbound_log` first,
  so one key never goes out twice, and each company has a daily allowance. Sent mail is kept in
  `email_messages`, shown on the client's Emails tab, and announced as `email.sent`. It serves
  **Send by email** on quotes and invoices, the test email in Settings, and the `email.send` and
  `email.reply` steps.
- **Reading the inbox.** With `GMAIL_INBOX_ENABLED`, `GmailSyncWorker` runs every
  `GMAIL_SYNC_SECONDS` on a lease. For each account with inbox sync on, it reads Gmail's history
  after the account's cursor (the first time, the mail since inbox sync was turned on). It stores each
  new message once, links it to a client by the sender's address and announces `email.received`.
  The `email.received` trigger narrows that by sender (any, a known client, unknown), words in the
  sender, subject or text, and PDF attachments. The company's own mail, spam and newsletters from
  strangers are skipped. Automatic replies are kept but announce nothing, so two mailboxes can't
  answer each other forever. When Google refuses a read for missing permission, only that inbox
  pauses and Settings offers to allow reading again; sending carries on. Gmail push through Pub/Sub
  (`GMAIL_PUBSUB_TOPIC`) is reserved for later, so the inbox is polled.
- **Keeping little.** Email text is kept for 90 days after its date (`EmailRetention`, every 6
  hours), and so is what automation runs and approvals were given and produced from it. Run
  variables and event payloads never store the text itself. Attachment contents are never stored,
  only their name, type and size, and a PDF's text isn't read. Disconnecting deletes the tokens and
  the account's mail, removes it from events, runs and approvals, and revokes the grant when no other
  company uses the account. Tasks and notifications an automation made from an email keep what its
  steps wrote into them, like an AI summary: notifications expire after 90 days, tasks stay.

### Email page

The opt-in `email` module (in `DashboardModules.optIn`, so legacy tenants with no module list don't
get it) puts an **Email** page in the dashboard's Inbox group. It reads the same `email_messages`
the inbox sync and the senders fill; it adds nothing to Gmail itself (`EmailInbox`,
`EmailInboxRoutes` under `/app/api/email/inbox`, page in `app/email.js`).

```mermaid
flowchart LR
    Sync["GmailSyncWorker"] --> Store[("email_messages")]
    Send["EmailService<br/>Send by email, agents, replies"] --> Store
    Store --> List["Thread list<br/>one row per Gmail thread"]
    List --> Thread["Thread + newest received email"]
    Thread --> Facts["EmailFacts<br/>ORC/FAT numbers, phones, NIF"]
    Thread --> Read["EmailInsightsService<br/>forced submit_insights, email as untrusted content"]
    Read --> Store
    Facts & Read --> Suggest["EmailSuggestions<br/>client, quote, invoice paid, quote accepted,<br/>booking, supplier bill, task"]
    Suggest --> Forms["Dashboard forms, prefilled<br/>a person saves"]
    Forms --> CRM["CRM repositories"]
    Forms --> Record["POST …/actions<br/>record checked, sender's mail filed under a new client"]
    Record --> Store
    Thread --> Reply["POST …/reply<br/>sendFrom the thread's account, threadId + In-Reply-To"]
    Reply --> Send
```

- **Threads.** One aggregation groups a company's messages by account and thread (Gmail's, or the
  company address's `mb-…` ones; a message without one is its own thread), newest activity first, with counts, unread received mail and the
  client any message is filed under. Filters (unread, clients, new senders) apply to the grouped
  thread; a search first finds the threads with a matching subject, address, name or snippet, then
  shows them whole. Index `tenantId + date`.
- **Read state** is the team's, not Gmail's: `readAt` on received messages, set when someone opens
  the thread, unset by Mark unread. Machines' mail never counts as unread. The nav count is the
  overview's `email.unread` until the page loads.
- **What the email calls for.** For the thread's newest received email, `EmailFacts` reads quote and
  invoice numbers (looked up in the company's records) and, outside quoted history and the company's
  own numbers, phones and NIFs. When someone opens the email (machines' mail only on request),
  `EmailInsightsService` asks the company's model for a summary, an intent, the sender's details,
  lines, a date, an amount and a draft reply through a forced `submit_insights` tool, the email
  wrapped as untrusted content. It checks the monthly token budget first, meters the use as
  `email`, and keeps the result on the email (`insights`), where the 90-day retention drops it with
  the text. Two people opening the email at once share one reading. `EmailSuggestions` turns both
  into the actions the company's modules allow, primary ones first.
- **Acting.** Every suggestion opens the dashboard's own form (client, quote, booking, supplier and
  payment, task) or confirm (invoice paid, quote accepted) started from the email; nothing is saved
  without a person. What it led to is recorded on the email (`actions`: type, status, the record and
  its label, who), after checking the record is the company's and the module is on. A client created
  or completed from an email gets the sender's mail, received and sent, filed under it.
- **Replying** goes out through `EmailService.sendFrom` from the account the thread lives in, to the
  newest received email's Reply-To or sender, with its `threadId` and `In-Reply-To`, under a key per
  composer so a double press sends once.
- **Local end-to-end runs** point `GMAIL_API_URL` at a stand-in (`scripts/email-e2e`), so the real
  inbox sync and replies run without Google.

## Persona

How a company's bot talks to its customers, edited under **Persona** in `/app` (module `persona`).
It has two parts, both injected into every customer chat: **settings** the company fills in
(`behavior`: bot name, whether it says it is a virtual assistant, language and whether to hold it,
tone, form of address, reply length, emoji, greeting, off-topic questions, unknown answers, rules,
business details, questions and answers, what the bot can do, handoff and its situations) and
**instructions**, free text that the synthesis writes from the company's sources (typed notes,
uploaded PDF, Word, text, Markdown or CSV files) or that someone edits by hand. The page's tabs follow
a message: Overview (the steps and what is set up), Profile, Knowledge, Rules, Channels (who the AI
answers per channel and its start words) and History, with one save bar for all of them. The fixed
[chat flows](#chat-flows) that answer before the AI are their own **Chatbot** page.
Code: `persona/` (`PersonaRepository`, `PersonaCompiler`, `PersonaPrompt`, `PersonaValidation`,
`PersonaFileExtractor`), `dashboard/PersonaRoutes.kt`, `dashboard/PersonaChannels.kt`, `app/persona.js` and
`app/channels.js`.

```mermaid
flowchart LR
    NOTE["Note / file<br/>POST …/persona/sources(/file)"] --> SRC[(persona_sources)]
    SRC -->|queue, 4 s debounce| PC["PersonaCompiler<br/>batches · condense · budget"]
    PC -->|current file + new material| AI[AiClient]
    AI --> PC
    PC -->|SYNTHESIS / REBUILD| TP[(tenant_persona)]
    EDIT["One save: settings and/or instructions,<br/>or a restore · PUT …/persona"] --> TP
    TP --> VER[(persona_versions)]
    TP -->|evict · bot modules from capabilities| TPF[TenantPipelineFactory]
    TPF --> MP[MessagePipeline]
    TP --> PP["PersonaPrompt<br/>persona block + platform rules"]
    PP --> MP
    PP --> TEST["Test chat<br/>POST …/persona/test (drafts)"]
    PP --> AGT["Agents: Write with AI<br/>(address, rules, facts, Q&A, instructions)"]
    MP -->|handoff_to_human| PAUSE["Conversation paused<br/>+ team notification"]
```

- **What the model reads.** `PersonaPrompt.customerSystemMessages` builds the system messages of
  every customer chat, and the dashboard test chat uses the same function: the `<persona>` block
  (the settings, saying they win over the instructions; the rules; "About the company", the business
  details as written; the questions and answers; then the instructions; exactly the instructions
  when nothing else is set, or the neutral `DEFAULT_IDENTITY` when there is nothing), then
  `SystemPrompts.CUSTOMER_GUARDRAILS` (customers can't change the bot's role or get its
  instructions, no invented facts or unauthorized promises, the customer's language unless the
  persona sets one), the date, the CRM rules for the modules the bot may use, the booking note and
  the handoff note. Agents' "Write with AI" steps that follow the Persona take the form of address,
  the rules, the business details, the questions and answers and the instructions; the step's own
  Voice keeps tone, emoji, length and language.
- **What the bot can do.** `PersonaCapabilities` switches the catalog (price lookups), bookings and
  records (clients, quotes and invoices) off for the bot; all are on by default. `PersonaPrompt.botModules`
  takes the company's modules less those, and `TenantPipelineFactory` builds the pipeline on them, so
  a switch removes the tools, their entries in the CRM prompt's tool list, the booking note and, for
  records, the quote PDF reply. The test chat applies the same switches, unsaved ones included.
  `GET /app/api/persona` lists the switches that apply (`capabilities`: the company has the module).
- **One save.** `PUT /app/api/persona` takes `behavior`, `compiledInstructions` or both and writes one
  version (`SETTINGS`, `MANUAL` or `SETTINGS_AND_INSTRUCTIONS`); a save that changes nothing writes
  nothing. `PUT …/persona/behavior` still saves the settings alone, and the phone app sends the
  instructions alone.
- **Synthesis.** A note or file queues an incremental synthesis (status COMPILING at once, run
  after a 4-second debounce): the current instructions plus the pending sources, the material in
  `<material>` tags as data, in batches of at most 48,000 characters (a larger file goes in parts).
  The target is 6,000 characters (12,000 when someone made the file longer by hand); a longer
  answer gets one condensing pass and is then cut at a paragraph (`trimmed` in history). An empty
  answer, a model failure or a spent monthly budget (`tenant_usage`, source `persona`) leaves the
  previous persona in use with status ERROR and `lastError`. A synthesis that finds the persona
  edited meanwhile starts again from the edit. **Rebuild** writes the instructions again from every
  source, dropping hand edits (they stay in history). Removing a source already synthesized marks
  the persona `stale` until a rebuild or a hand edit. At boot, `resumePending` queues every company
  left COMPILING or with pending sources.
- **History.** Every change is a version in `persona_versions` (instructions and settings, what
  changed, who); a persona from before history is recorded once as BASELINE on its first change.
  Restoring a version writes it back as a new one. Writes bump `version` atomically (pipeline
  updates with `$literal` values, so text starting with `$` stays text).
- **Handoff.** With the setting on, `handoff_to_human` is offered on every WhatsApp and Instagram
  turn (website chats are read-only in the inbox, so they never hand over). The handoff note lists
  the situations the company ticked (a person asked for, upset, can't help, payments, urgent) and
  its own words; a persona saved before situations existed keeps the usual three, or only its own
  words when it had written some (`PersonaHandoff.effectiveReasons`). Calling it pauses the
  bot in that conversation (`autoReplyPausedBy = bot:handoff`, which also emits
  `conversation.handoff` for agents), sends the company's handover message as written (or the
  model's words when there is none) and notifies everyone (`conversation_handoff`, opening the
  chat). The chat counts as waiting until a person writes (`Conversation.needsTeamReply`).
- **Who changes it.** Anyone with the module reads the persona, its sources and history and uses
  the test chat; changes need a company admin or an operator (`403 not_allowed` otherwise). The
  test chat runs only read tools, refuses writes and only reports a handoff, so it changes nothing.
- **Limits.** Instructions 12,000 characters; notes 20,000; uploads 10 MB with 200,000 characters
  of extracted text; 100 sources and 600,000 characters across them; 25 rules of 300 characters;
  a business name of 100 characters, what it does 1,000, the other details 500 each; 30 questions
  and answers (200 and 800 characters); the last 20 test messages of 4,000 characters.
  `GET /app/api/persona` returns them, and errors carry `{error, field, limit, index}` for the
  dashboard to word (`index`: which question and answer).

## Chat flows

Fixed bots that answer customers before the AI, the way ManyChat automations do: a keyword starts a
flow, which walks through steps: messages with options (taps, numbers or words), questions whose
answers are kept, conditions, actions that create clients and bookings, and hand-overs to a person.
Code: `flows/` (`ChatFlows` the model, `FlowEngine` the runner, `FlowAnswers` and `FlowOptions` the
readers, `FlowRender` the channel fitting, `FlowSessions` where a customer is, `AiFlowInterpreter` the
optional AI reading, `TenantFlowActions` the actions, `ChatFlowRepository` the storage), the flow
branch of `MessagePipeline`, the channels' `sendQuickReplies` (`InstagramClient`, `WhatsAppClient`),
the **Chatbot** page (`dashboard/ChatbotRoutes.kt`, `app/chatbot.js` on the board `app/chatbot-board.js` draws, or as a list of forms) and Persona → **Channels**
(`dashboard/PersonaChannels.kt`, `app/channels.js`). [wiki/chatbot-flows.md](../wiki/chatbot-flows.md)
has the decisions and traps. A company's flows are one `chat_flows` document with its AI switch and
start words, read on every message, so a saved change applies at once.

- **Steps.** A `FlowStep` has a `kind`: `MESSAGE` (text, options, or a `next`; with a `key` the chosen option's title is kept like an answer), `ASK` (a question, the
  `key` its answer is kept under and what it `expect`s), `CONDITION` (opening `HOURS` in the company's
  time zone, a `KNOWN_CLIENT`, or an earlier `ANSWER`), `ACTION` (`CREATE_CLIENT`, `CREATE_BOOKING`,
  `NOTIFY_TEAM`, with a `failNext`) and `HANDOFF`. A null `next` ends the flow. Steps that don't wait
  run on in one go (up to 12 hops), so one customer message can send several. `ChatFlow.problems()`
  checks every kind and refuses two steps that lead back to each other without waiting (`loop`).
- **Options, typed or tapped.** `OptionsDisplay`: `AUTO` sends taps where the channel has them
  (`ChannelCapabilities`: Instagram 13, WhatsApp 3 buttons or up to 10 in a list when the step names
  the list's button) and numbered lines under the text where it doesn't (the website, or too many,
  or too long); `TAPS_AND_NUMBERS` does the same and, where `ChannelCapabilities.quickRepliesMayBeHidden`
  (Instagram, whose web inbox shows no buttons), writes the numbered lines under the text too when both
  fit, and sends taps alone when they don't; `NUMBERED` always numbers; `HIDDEN` adds nothing, for a message that says "reply 1 for
  nails". Typed replies always work: `FlowOptions.match` takes a number, the title, or any extra word
  of an option, and nothing when two options match. A tap routes by its payload
  (`flow:<flow>:<step>:<option>`), never by its title.
- **Sessions.** `chat_flow_sessions` holds, per conversation, the step that waits, the answers kept
  (`vars`) and the replies in a row that weren't understood (`misses`), expiring after 12 idle hours
  (a Mongo TTL index sweeps them a week later). `FlowEngine` keeps no state: the pipeline reads the
  session before the rate limiter, passes it in and stores what comes back, before anything is sent.
- **Not understood.** A reply nothing reads is a miss: the step is sent again, ahead of it the step's
  `retryText` when it has one, up to the flow's `retries` (1 for a new flow); then `afterMisses` either
  hands the chat to a person (saying `handoverText`) or leaves the message to the AI, or to the team where
  the AI is off, like any message no flow answers. A flow saved before these settings reads as
  `retries = 0` and `LET_AI`: an unreadable reply goes straight to the AI, exactly as the Instagram menus
  always did. With `aiReads`, the
  AI is asked first, only after the usual reading failed and while the company has tokens:
  `AiFlowInterpreter` sends the question, the options, what is expected, today and the reply, and takes
  back `{decision: ACCEPT | REPEAT | HAND_OVER, option, value}`. An option must exist and a value must
  pass the same reading as a typed one, so a bad answer only asks again; its tokens count as `chatbot`.
- **Actions.** `TenantFlowActions` writes with the company's own repositories: a client from `name`,
  `phone` and `email` (on WhatsApp the number is the customer's id; a client with that phone isn't
  duplicated), a pending booking through `BookingScheduler` (`date`, `time`, a service by id or by name,
  the customer's channel as source, so booking hours apply) and a `chatbot_answers` notification linked
  to the conversation. An action needs its module (clients, bookings); without it, it fails and the flow
  takes its `failNext`, or hands over. A hand-over pauses the chat as the AI's does
  (`Conversation.BOT_HANDOFF`, `onHandoff`), with a reason made of the flow's name and the answers.
- **Editing.** `GET /app/api/chatbot/flows` (anyone with the `persona` module; the page has no module
  of its own) returns every readable flow, problems included (`ChatFlowRepository.load`), so a flow
  that can't run is shown and fixed rather than dropped by the next save; the pipeline reads `find`,
  which leaves such flows out. `PUT` (admins and operators) trims the input, drops blank and repeated
  keywords and words, and checks `ChatFlows.saveProblem()`: 10 flows, 60 steps, 50 keywords of 60
  characters, names of 60, then `ChatFlow.problems()`. A refusal is `400 {error: "flow_problem",
  problem, flow, step, limit}`, positions in what was sent. It saves the flows only
  (`ChatFlowRepository.saveFlows`); `PUT /app/api/persona/channels` saves the AI switch and start words
  only (`saveChannels`), so each page leaves the other's part alone. A step's `x`/`y` and a flow's
  `startX`/`startY` (stored as `at` and `startAt`, `BoardPoint`) are where the page's board draws the
  cards once someone arranges them, kept within ±100,000; left out, the board lays the flow out itself.
  The engine never reads them.
- **Usage.** `GET` carries `usage`: per saved flow, over the last 30 days, the messages it sent, the
  ones the channel refused (`failed`, status `FAILED`, so an expired token shows instead of inflating
  the figures), the conversations that got at least one, when it last sent, and per step.
  `MessageRepository.countByOrigin` groups the flow messages (`origin` starting `flow:`) by origin and
  conversation on the `tenantId + createdAt` index; `ChatFlowUsage` folds them per flow and step.
- **Test chat.** `POST /app/api/chatbot/test` runs one turn of the unsaved flows (or the saved ones),
  on a chosen channel (so it shows taps or numbered lines as that channel would), at a pretended time
  and with or without a known client, with the state its last turn returned. Actions are
  `DryRunFlowActions`: nothing is written, and the answer lists what each would have done. Each turn
  also names its `flowId` and `path`, the steps it went through (`FlowResult.path`), which the board
  lights up. The AI reads when the flow asks and the company has tokens. The Persona test chat no longer runs flows: it
  tests the AI, and lists `aiOffChannels` and `gatedChannels` as before.
- **The AI per channel.** `teamOnlyChannels` can hold WhatsApp and Instagram
  (`ChatFlows.TEAM_ONLY_CHANNELS`); a save drops the website, whose visitors nobody could answer. On
  such a channel a message no flow answers (and no customer is waiting in one) is stored for the team
  without pausing the chat.

```mermaid
flowchart TD
    IN[Customer message] --> GATE{"New chat, and its channel asks<br/>for start words the message lacks?"}
    GATE -->|yes| HOLD["Create the chat paused,<br/>store for the team, no reply"]
    GATE -->|no| ANS{"Customer waiting in a flow,<br/>tapped an option, or keyword?"}
    ANS -->|no| TEAM{"Channel team-only?"}
    TEAM -->|yes| STORE["Store for the team, no reply"]
    TEAM -->|no| AI["AI reply as usual"]
    ANS -->|yes| RUN["FlowEngine: read the reply,<br/>run steps to the next wait"]
    RUN --> LOST{"Reply understood?"}
    LOST -->|no, aiReads| READ["AI says what it means<br/>(option, value, hand over)"]
    LOST -->|no, twice| AFTER["Hand over to a person<br/>or leave it to the AI"]
    LOST -->|yes| ACT["Steps: messages, conditions,<br/>actions (client, booking, notice)"]
    READ --> ACT
    ACT --> SAVE["Store the messages, the session<br/>and any hand-over, then send"]
```

- **Where it runs.** After the paused-conversation check, so a chat a person took over gets no flow
  either. `FlowEngine.wouldAnswer` decides (with no effects) before the team-only branch; the rate
  limiter and the customer's message come next, then `handle`. Each message goes out as an `AUTOMATION`
  message with the flow's name in `agentName` and `origin = flow:<flow id>:<step id>`. The session and a
  hand-over are saved before sending, so a channel that refuses a message (a bad token, a closed
  24-hour window) doesn't make the customer start over.
- **Matching.** Keywords match whole words, ignoring case, accents and punctuation: "Oi" is found in
  "Oi, tudo bem?" but not in "Depois". A keyword typed at a waiting message starts its flow over
  ("menu" works anywhere); at a question it is the answer. `FlowAnswers` reads names, phones, emails,
  numbers, dates (`12/03`, `today`, `tomorrow`), times (`15h30`, `3pm`) and yes or no in three
  languages, with no AI.
- **Channels.** Instagram quick replies arrive as ordinary `messages` webhooks with a payload. WhatsApp
  button and list replies arrive as `interactive` messages: `WhatsAppInbound` passes the option's id as
  `quickReplyPayload`, the same field. The website's widget has no taps, so options are numbered lines.
  The AI answers on a channel the flow doesn't cover as before.
- **Team-only channels.** `teamOnlyChannels` turns the AI off on a channel: a message no flow
  answers is stored without a reply, before the rate limiter, and waits in the inbox.
- **Start gates.** `ChatFlows.startGates` (Instagram and WhatsApp) holds, per channel, words a new
  chat's first message must contain. Where no conversation exists yet and the message holds none
  (`StartGate.opens`, the keywords' whole-word matching), `MessagePipeline` creates the conversation
  already paused (`findOrCreate(…, pausedBy = Conversation.START_GATE)`, which raises no handoff
  event), stores the message and sends nothing, so later messages fall under the paused-conversation
  check until a person resumes the AI. The media branch applies the same gate to a first photo's
  caption. Existing conversations are never gated; a gate that is off, or has no usable word, is
  ignored. `PUT /app/api/persona/channels` takes `startGates: [{channel, enabled, words}]` (left out
  keeps the saved ones) and refuses `start_words`, `start_words_limit` and `start_word`, with the
  gate's `channel` in the error; the Persona test chat answers `gatedChannels` for a first message that
  holds no start word.

## Context Building

`MessagePipeline.buildContext()` assembles the LLM prompt in order:
1. The system messages from `PersonaPrompt.customerSystemMessages` ([Persona](#persona)): persona
   (or the neutral identity), platform rules, current date and time, CRM rules for the enabled
   modules, the booking note and the handoff note
2. Conversation summary (if any) wrapped in `<previous_context>`
3. Last 10 persisted messages (user + assistant), without the message being answered
4. Current user message

When CRM tools are enabled, the pipeline passes JSON Schema tool definitions to OpenRouter (plus `handoff_to_human` on every turn when the persona's handoff is on). Tool results are appended as `tool` messages until the model returns a final text response or the five-iteration cap is reached. `OPENROUTER_BASE_URL` points the calls at another OpenAI-compatible endpoint (local or staging runs).

## Key Design Decisions

- **Async decoupling** — webhook POST returns 200 immediately; processing happens in a `SupervisorJob` coroutine scope consuming the `Channel`. Backpressure is handled by `Channel.UNLIMITED` (bounded capacity can be set via `MessageQueue(capacity=N)`).
- **Per-conversation ordering** — the consumer hands each message to `ConversationLanes`, keyed by tenant + channel + participant. One participant's messages run one at a time in arrival order, and at most 16 messages (and LLM calls) run at once. Unrelated conversations that hash to the same lane wait on each other.
- **Channel adapters at the edges** — webhook ingress normalizes WhatsApp and Instagram payloads into `InboundMessage`; the consumer selects an `OutboundClient` from the tenant's channel binding before calling the shared `MessagePipeline`.
- **Per-channel participant identity** — `users`, `conversations`, and `messages` store `channel` plus the existing `waId` external participant id. Uniqueness is `(tenantId, channel, waId)`, so WhatsApp and Instagram sender ids cannot collide.
- **Shared web design system** — `/app` (tenant dashboard) and `/backoffice` (operator) load the same stylesheet from `src/main/resources/admin/style.css` (`/admin/style.css`). `/admin` and `/admin/` redirect to `/backoffice/`; the `/admin/{asset}` route still serves the shared CSS, theme, catalogs, i18n, and the helpers both dashboards use (`common.js`). Agents must follow [`design-system/`](../design-system/README.md) when changing these UIs. The website widget (`widget.css`, `tbl-` prefix) and legal pages are separate and must not share that stylesheet.
- **Dashboard scripts** — neither dashboard has a build step: each `index.html` loads plain scripts with `defer`. A page's own scripts (`core.js` first, then one per page or view such as `quotes.js` or `tenants.js`, and `app.js`, the shell, last) and `/admin/common.js`, the helpers both pages share (`escapeHTML()`, `toast()`, `confirmDialog()`, `apiFetch()`, Google sign-in, Meta's SDK), make up one global scope and only declare things at their top level; `app.js`'s `init()` starts the page once all have loaded. `/app`'s self-contained modules (`agents.js`, `timesheets.js`, `assistant.js`, `email.js`, `channels.js`, `chatbot.js`, `doc-template.js`) each expose one `window.*UI` object and get the shell's helpers through `init(deps)`; `chatbot-board.js` is the Chatbot page's canvas (`window.FlowBoard`), which knows nothing about flows. `DashboardScriptsTest` checks both pages: every script is loaded and no top-level name is declared twice. File map and rules: [wiki/dashboard-frontend.md](../wiki/dashboard-frontend.md).
- **Tenant dashboard home** — `/app` Home is a module-aware manager snapshot from `GET /app/api/overview` (processed cash, pipeline, inbox, calendar, plus an attention queue). Tenants hide cards with `GET`/`PUT /app/api/settings/overview` (`overviewHiddenCards` on the tenant); Home omits those cards in the UI while overview counts stay available for the sidebar. `/app` always runs the **minimal skin** (`html[data-layout="minimal"]`, fixed in `app/index.html`; the classic/minimal switch was removed on 2026-09-29): a light-gray, white and yellow "Clean Ops" look with a "Powered by The Bots Lab" credit in the sidebar. The backoffice declares the same skin in `backoffice/index.html` (since 2026-10-04, without the credit). Its Home is a dense CRM view that calls `GET /app/api/overview?extended=1` — the same payload plus `cashFlow` (6 months in/out), `activity` (14 days of messages), `agenda` (today's bookings), `recent` (latest business events) and `topClients` (12 months billed); blocks for hidden cards are skipped. Conversations is a split inbox with delivery ticks, the WhatsApp 24-hour window and templates ([Conversations inbox](#conversations-inbox)). Quotes can be marked sent/accepted or converted with `POST /app/api/crm/quotes/{id}/invoice`. Clients update via `PATCH /app/api/crm/clients/{id}`.
- **Client record** — a client opens as a record drawer in `/app` (profile and contact actions, money strip, needs-attention list, activity and per-module tabs), assembled in the browser from the per-client list endpoints (`?clientId=` on quotes, invoices, services and bookings) plus the conversations list, matched by phone on its last 9 digits. Clients carry `email`, `taxId` (NIF, printed on quotes and invoices beside the client number), `postalCode`, `city`, `contactPerson` and staff-only `notes`; `CrmTools` never returns any of them to the bot except the address it always had. `PATCH` keeps those fields when omitted and clears them on an empty string. A client saved by staff (`POST`/`PATCH /app/api/crm/clients` and the backoffice create) needs the standard fields its company requires, NIF and address unless the company chose otherwise, plus its required own fields ([Client fields](#client-fields)); a `PATCH` that omits a detail keeps the stored one. Bookings and the bot's `create_client` still create clients from a name and phone. PDFs print street, postal code and city as one text, because compact client blocks fit only one address line. `GET /app/api/crm/clients` lists up to 2000 clients when unfiltered (it used to stop at 20), and `GET /app/api/crm/clients/by-phone?phone=` backs the duplicate-phone warning. Phone is unique per tenant for clients, suppliers and employees; a clash on create or update answers `409 phone_taken`. Suppliers and employees open as the same kind of record (`GET /app/api/crm/suppliers/{id}`, `/employees/{id}` plus their payments), and quote, invoice, payment and booking details link to each other and to those records through a drawer trail (`app/drawer.js`). Converting an already-invoiced quote answers `409 already_invoiced`.
- **At-least-once delivery guard** — `DeduplicationService` uses a MongoDB unique index on `eventId`; duplicate inserts throw and the event is skipped before enqueue. Text messages also store the queued `InboundMessage` on their event. On startup, before routes accept traffic, events still `received` from the previous 30 minutes are re-queued, and the pipeline's user-message insert is idempotent on `(tenantId, waMessageId)`. A message cut off by a deploy mid-LLM call therefore still gets its reply. A crash between sending a reply and marking the event processed can produce a duplicate reply.
- **LLM fallback** — `AiClient` tries `primaryModel` first; on error it retries with `fallbackModel`.
- **Tool execution boundary** — the LLM can request CRM operations, but `CrmTools` maps tool names to explicit calls (writes through the same CRM services the dashboard uses, reads through repositories) and returns structured JSON results.
- **PDF storage** — generated quote/invoice PDFs are written under `app.pdf.storagePath` (production: `/data/pdfs` on the `pdf_data` volume), then uploaded to WhatsApp as documents and linked from the tenant dashboard and operator APIs. `GET …/pdf` regenerates a missing file from the stored invoice/quote so downloads survive container recreation.
- **Config via HOCON** — `application.conf` reads `${?ENV_VAR}` overrides; required keys are validated at startup with a clear error.
- **Backoffice sign-in with Google** — operators sign in to `/backoffice` with Google through Firebase Auth (project `thebotslab`). `POST /admin/auth/google` verifies the Firebase ID token itself (Google's JWKS, issuer/audience = project, `sign_in_provider = google.com`, verified email in `ADMIN_EMAILS`) with the Auth0 JWT libraries Ktor already ships, then issues the same HS256 admin JWT as the password login, so every `admin-jwt` route is unchanged. Password login only exists while `ADMIN_PASSWORD_HASH` is set; `GET /admin/auth/config` tells the login screen which methods are on. Tenant users sign in with Google through the same Firebase project, matched to their own accounts ([Tenant sign-in](#tenant-sign-in)).
- **Backoffice admins** — the Google allowlist is `ADMIN_EMAILS` plus emails added on the backoffice's Admins page (`admin_emails`, unique `email`). `AdminAccess` loads them at startup and after each change into `RuntimeConfig`, whose live `allowedEmails` is the union, so the Google sign-in needs no other change. Env emails can't be removed from the page and nobody can remove themselves, so the list can't lock everyone out. The `admin-jwt` validator re-checks a Google session's `email` claim against the live list on every request, so removing someone ends their session at once; password sessions carry no email and are unaffected.
- **Manual backups from the backoffice** — the internet-facing app never runs host commands. `POST /admin/api/backups` only writes `request.json` into a mounted control folder; the host's `backup-runner.sh` (cron, every minute) claims it by renaming it, runs `backup-mongo.sh` (which now takes a `flock` so it never overlaps the nightly run) and writes `last.json`/`last.log` back. Each backup is two archives, `platform-<timestamp>` and `data-<timestamp>`; the app lists them from the read-only backups mount with what each holds, and `<archive>.uploaded` markers left after a successful `rclone copy` show which ones were copied off the server. A stale `heartbeat` (over three minutes) shows the runner as stopped. Restores stay on the host: `restore-mongo.sh` for whole databases, `restore-tenant.sh` for one company. See `DEPLOYMENT_RUNBOOK.md` → Backups.
- **Hot platform settings** — bootstrap-critical keys (Mongo URI, listen port) stay env-only. Operational and secret settings can be overridden in Mongo `platform_settings` and applied through `RuntimeConfig` without rebuild; operators manage them in `/backoffice` (secrets masked, reveal on demand).

## Single-instance state

The app runs as one instance, and a release recreates that one container. The state below lives in
the process's memory; it is correct for one instance and would have to move to shared state (Mongo,
or a broker) before two instances could run, a deploy that overlaps old and new included. Nothing
here is built yet; the reasoning is in [wiki/single-instance.md](../wiki/single-instance.md).

| Component | Held in memory | With two instances | Would move to |
|---|---|---|---|
| `MessageQueue` + `ConversationLanes` (`messaging/`) | Inbound messages waiting, 16 lanes keyed by tenant, channel and participant | One conversation's messages are ordered only within a process; each instance re-queues every `received` event from the last 30 minutes at startup, including ones the other is answering | A Mongo work queue claimed per conversation (like `DomainEventLog.claimNext`), or routing each conversation to one instance |
| `RateLimiter` (`ratelimit/`, one per pipeline in `TenantPipelineFactory`) | Per-customer hour and day counters, reset when the pipeline is evicted | Each instance counts separately, doubling every customer's quota | Counters in `wabot_runtime` with a TTL |
| `BookingScheduler` locks | A `Mutex` per company around "find overlaps, then insert" | Two instances can book the same slot | A lock document or a conditional write in Mongo |
| `CompanyService` locks (`DashboardCompanyRoutes.kt`) | A `Mutex` per tenant around "count companies, then create" | Two creates can pass the company limit | A conditional update on the tenant's company count |
| `OAuthState` | The OAuth states already consumed | A state is single-use per instance only | A collection with a unique state and a TTL |
| `TenantRegistry` | Channel binding → tenant, for webhooks | A channel connected, moved or removed through one instance is unknown to the other until restart | Reload on a change signal (change stream, or a polled version document) |
| `TenantPipelineFactory` cache | One `MessagePipeline` per tenant with its persona, modules and limits | The other instance keeps answering with the old persona and settings | Evict on the same change signal |
| `RuntimeConfig` + `AdminAccess` | Platform-setting overrides and the backoffice admin list | A setting or admin change applies only on the instance that made it | Reload on a change signal |
| `AgentDispatcher` + `DomainEventInterest` | Each company's active agents and the event types they listen for | The other instance doesn't record or dispatch events for agents activated elsewhere | Reload on a change signal |
| `WebChannelRegistry` | Website-widget WebSocket sessions | Only the instance holding a visitor's socket can send the reply | Sticky sessions plus handing replies to the owning instance |
| `DomainEventSignal` | Wakes the local dispatcher after a write | Other instances pick events up on their next poll | Nothing needed (latency only) |
| Caches and local locks: WhatsApp templates (`InboxService`, `WhatsAppTemplateSending`), `EmailInsightsService`, `GoogleTokenProvider`, `PersonaCompiler`, `AgentRunExecutor` semaphores, `DeduplicationService` mutex | Short-lived copies, de-duplicated work, per-company caps | Duplicated work (an extra model call or token refresh) or a cap per instance, never a wrong result | Can stay per instance |

Already shared through Mongo: background jobs take a lease (`SchedulerLease`: agents' scheduler,
Gmail sync, retention jobs), webhook dedup is a unique `eventId`, domain events and agent runs are
claimed atomically, and phone uniqueness is a unique index.

## Infrastructure

```
git tag vX.Y.Z on main → GitHub Actions Release → GHCR image :vX.Y.Z → SSH deploy
                                                                          ↓
thebotslab.pt → websites-thebots Caddy (TLS) → whatsapp-bot app :8080
                                                    ↓
                                               MongoDB :27017 (wabot, wabot_platform, wabot_runtime)
```

- **Dev**: `docker compose up` starts app + mongo:7 + mongo-express (:8081)
- **Prod**: `docker-compose.prod.yml` — app + mongo on the VPS. Public TLS stays on the existing `websites-thebots` Caddy container (`web_proxy` network). `/admin`, `/app`, and `/backoffice` are static resources inside the app image, not separate services. The app image is always a release tag (`TAG`); there is no `:latest`.
- **CI/CD**: [`ci.yml`](../.github/workflows/ci.yml) tests pull requests and `main` and deploys nothing. Pushing a release tag runs [`release.yml`](../.github/workflows/release.yml): tests, publishes `ghcr.io/rfm-9300/whatsapp-bot:<tag>`, deploys it through [`deploy.yml`](../.github/workflows/deploy.yml) (SSH, `scripts/remote-deploy.sh`, health checks with automatic rollback, then the host scripts) and opens a GitHub release. `deploy.yml` run by hand with an older tag rolls back. `scripts/release.sh` cuts the tag. Mobile stays on [`.github/workflows/mobile-ci.yml`](../.github/workflows/mobile-ci.yml) (no store deploy). See [DEPLOYMENT_RUNBOOK.md](../DEPLOYMENT_RUNBOOK.md).

```mermaid
flowchart LR
    PR[Pull request] --> CI[ci.yml: test]
    Main[Merge to main] --> CI
    Tag[Tag vX.Y.Z on main] --> Release[release.yml: check tag, test, image :vX.Y.Z]
    Release --> Deploy[deploy.yml: remote-deploy.sh, health checks, host scripts]
    Release --> Notes[GitHub release]
    Manual[Run by hand with an older tag] --> Deploy
    Deploy --> VPS[(VPS: app on the release image)]
```
- **Image**: multi-stage Dockerfile → fat JAR at `build/libs/app.jar`, distroless-style runtime

## Mobile Frontend

The `mobile/` directory is an independent Kotlin Multiplatform build that consumes the tenant
dashboard HTTP API. It deliberately remains separate from the server's Gradle build so the mobile
toolchain can evolve independently of the Ktor runtime.

Dependency direction: `androidApp`/`iosApp` → `shared` → `feature:*` → `core:*`. Features never
depend on each other; `core` modules only point downward. Features depend on `core:data`, **not**
on `core:network` — that boundary is what keeps HTTP and bearer tokens out of the UI.

```mermaid
flowchart TD
  android[androidApp] --> shared
  ios[iosApp] --> shared
  shared --> features["feature:* (13 modules)"]
  features --> data["core:data — repositories + cache"]
  features --> ui["core:ui — tokens, theme, components"]
  features --> l10n["core:localization — Txt + 3 catalogs"]
  data --> network["core:network — DashboardHttpClient + per-area APIs"]
  network --> model["core:model — DTOs"]
  data --> common["core:common — Outcome, AppError, SnapshotStore, TenantClock,<br/>LocationProvider, DeviceSigner"]
  android -.->|"LocationManager · Keystore + BiometricPrompt"| common
  ios -.->|"Core Location · Secure Enclave + LocalAuthentication"| common
```

### Modules

- `mobile/build-logic` hosts the Gradle convention plugins. `edubot.kmp.library` adds a **JVM
  target** alongside Android and iOS so the pure-Kotlin modules test without the Android SDK or a
  simulator; `edubot.kmp.compose.library` is the Compose variant (no JVM target — nothing ships a
  desktop app); `edubot.kmp.feature` adds the four core modules every screen needs.
- `mobile/core/common` — `Outcome<T>`, `AppError`, `TokenStore`, `SnapshotStore`, `VoiceInput`, and
  `TenantClock` (renders instants in the tenant's own timezone) plus euro formatting. For the time
  clock, `LocationProvider` (one fix at a punch) and `DeviceSigner` (a key the phone's biometrics
  unlock), with `DeviceKeys` naming keys and messages exactly as the backend does.
- `mobile/core/model` — the dashboard DTOs, field-for-field with the server's.
- `mobile/core/network` — `DashboardHttpClient` and one API interface per dashboard area
  (`SessionApi`, `InboxApi`, `CrmApi`, `BookingsApi`, `AgentsApi`, …). **No method takes a token.**
- `mobile/core/data` — the repositories, plus `CachedResource` and `SnapshotCache`.
- `mobile/core/localization` — compile-checked keys in `Txt` and three catalogs (en, pt-PT, es),
  with tests asserting the key sets match and placeholders are preserved.
- `mobile/core/ui` — the design tokens, light and dark themes, the shared components, the record
  pieces (`FieldRow`, `RecordCard`, `ProgressBar`, `ChipRow`, `ActionRow`, the confirm and prompt
  dialogs) and `RecordViewModel`, the load / act / remove view model every record screen shares.
- `mobile/core/testing` — `Samples` (representative records) and `FakeVoiceInput`.
- `mobile/feature/*` — one module per area: `auth`, `overview`, `inbox`, `contacts`, `crm`,
  `bookings`, `building`, `agents`, `notifications`, `assistant`, `persona`, `settings`, `timeclock`.
  Each pairs a stateless composable with a KMP `ViewModel` exposing an immutable `StateFlow`. `crm`
  and `building` expose a route type (`CrmRoute`, `BuildingRoute`) and one composable that renders
  it, so the shell pushes a record without knowing its screens.
- `mobile/shared` — the shell: `MobileGraph` (the object graph), `Navigator` (the back stack),
  `ModuleRegistry` (the nav model), `DashboardSessionViewModel`, `SessionViewModels` (the signed-in
  screens' view models, cleared when a different session starts), and `DashboardApp`. It is also the
  iOS umbrella, exporting the core modules as the static `EduBotShared` framework. `shared/iosMain`
  holds the iOS platform services.
- `mobile/androidApp` / `mobile/iosApp` — the entry points. Each supplies a `TokenStore` (encrypted
  on Android, user defaults on iOS), a `SnapshotStore`, a `VoiceInput`, a `LocationProvider`, a
  `DeviceSigner`, and the device locale. Android's activity is a `FragmentActivity`, which
  `BiometricPrompt` needs.

A debug build can be pointed at a backend other than production:

```bash
cd mobile && ./gradlew :androidApp:installDebug -PapiBaseUrl=http://10.0.2.2:8080
```

`10.0.2.2` is the host as an emulator sees it; use the machine's LAN address for a real device, or
the `cloudflared` tunnel URL from the local dev setup. The debug manifest already allows cleartext,
so a local HTTP backend works without further changes. Without the property the build points at
production, which is what a release build always does.

A debug build can also prefill the sign-in form, from `debugLoginEmail` and `debugLoginPassword`
set in `~/.gradle/gradle.properties` or passed with `-P`. They never go in a file in the repo, which
is public (`mobile/gradle.properties` is committed). Without them the form starts empty, as it
always does in a release build.

### Auth

`SessionTokens` is the only thing that knows the bearer token. `DashboardHttpClient` attaches it,
and on a 401 calls `SessionTokens.invalidate()`, which clears storage and emits on `expired`.
`DashboardSessionViewModel` observes that once and drops to the sign-in screen, so any screen's
rejected call ends the session everywhere rather than leaving one screen in an error state.

A 403 is kept distinct: it means the tenant lacks the module or the user lacks the role, and must
not sign anyone out. A 400 keeps the server's stable error code (`tax_id_required`,
`address_required`, `id_taken`, …) so a form can point at the field that is wrong, and the body's
other plain fields (`outside_sites` names the nearest site and how far it is).

An employee's sign-in (`DashboardIdentity.employee`) is refused with a 401 everywhere but `/me`,
`/account…` and `/portal/…`, so for any other call the app would sign them out. `ModuleRegistry` takes
`employee` and offers only their pages (`my-hours`, `my-services` and `my-sites`, landing on the first
the company gives them) plus Settings; the shell shows no bell and polls no notifications for them; Settings skips the company's
widget, channels and companies, and changes the language on the phone only. The signed-in screens'
view models live in `SessionViewModels`, which is cleared when a different session starts: several
of them poll, and one left from an admin's session would call with the next employee's token.

### Offline

`CachedResource` serves the last good response from `SnapshotStore`, then refreshes. A failed
refresh keeps the cached value and reports the error beside it. `ResourceState.fromCache` is true
only while the backend has not confirmed what is on screen, which is what the "showing your last
snapshot" notice is keyed on. Signing in, switching company and signing out all clear the cache so
one account never sees another's data.

The time clock is the exception: a punch's time is the backend's, so nothing is queued offline and
the buttons need a connection. Its status and shifts are cached per employee
(`timeclock.{employeeId}.…`), and `MobileGraph.timeClock(employeeId)` hands a new repository to
whoever signs in next, so a phone shared at a site never shows one person's clock to another. My
services and My sites follow the same rule (`portal.services.{employeeId}`,
`portal.sites.{employeeId}`, `MobileGraph.portal(…)` and `mySites(…)`).

### Freshness

No websockets; the app polls on the same cadences as the web dashboard. The conversation thread
polls `GET /app/api/conversations/{id}/updates?since=` every 4s and merges by message id (the
server resends across a five-second overlap window); the conversation list every 15s; the
notification badge every 60s; persona every 3s while a prompt is compiling.

### Navigation

`ModuleRegistry` is the single source of truth for what is reachable. `MobileModule.supported`
marks whether the app has a screen for a module: `/app/api/me` lists every module the tenant pays
for, and modules the app cannot render are shown under a "on the web dashboard" heading rather than
as taps that go nowhere. `Navigator` holds the back stack; Android wires its `back()` to the
activity's `OnBackPressedDispatcher`, and every pushed screen has its own Back button for iOS. A
list row pushes `Destination.Crm(CrmRoute…)` or `Destination.Building(BuildingRoute…)`; records pass
the company's modules down so they only link into modules it has (any other call answers 403).

### Not on mobile

The agent builder, the document-template studio, the website-widget customiser, WhatsApp template
CRUD, Instagram, the Email page, the Google/Gmail integrations, persona file uploads and the Menus
tab, the team's Timesheets (review, corrections, approvals, export, work sites and rules), PDFs
(quotes, invoices, measurements, an employee's services report), Building photos, creating projects,
change orders and measurements, and editing a company's client fields stay on the web dashboard.
The app names the modules rather than hiding them, and says so on the records that have photos.

### Time clock on the phone

`feature:timeclock` is an employee's home: state and running time, the buttons that fit (clock in;
break or clock out; end break or clock out), a forgotten clock-out, today and the week against the
company's hours, and their shifts. `TimeClockViewModel` gathers the evidence and stops early when the
company's rules can't be met, so the employee reads why on the phone rather than as a refusal:

1. A location fix, unless the company's location is `OFF`. Android asks every enabled provider
   (fused, GPS with precise location, network) at once and takes the first fix, or a fix under two
   minutes old; iOS makes one `requestLocation`. Both ask for "while using the app" only and report a
   mocked or simulated fix as such. With location `REQUIRED`, or sites set to `BLOCK` on a clock-in,
   no fix stops there.
2. A signature, unless biometrics are `OFF`: a nonce from `/challenge`, then the platform's prompt
   unlocks the key (`DeviceKeys.alias(employeeId)`, so two people sharing a phone don't share a key)
   to sign `nonce:TYPE`. Cancelling stops quietly. Changed fingerprints or face invalidate the key
   (Android's `KeyPermanentlyInvalidatedException`; on iOS a changed LocalAuthentication domain state),
   and the app deletes it and asks to set up again. With biometrics `OPTIONAL`, a phone without them,
   or one not set up, punches unverified and the team sees the flag.
3. The punch. Its answer is the new status and shift, so nothing is fetched again.

Setting up the phone makes the key and enrolls it with a signature over a fresh nonce, which also
proves the key works.

When the company logs jobs, My hours shows the job the next clock-in is for (the planned shift's, else
the last one worked) with **Change**, and **Switch job** while working; both open `JobPickerScreen`
(client with a search, the client's projects, activity, note), which checks `JobRules` (the backend's
rule for a complete job) before anything is sent. A switch goes through the same location and
signature steps as any punch (`nonce:SWITCH`). A shift row opens `ShiftScreen` (times, the planned
shift and lateness, its work log, its clock record), whose **Split the time between jobs** opens
`SplitScreen` while the team hasn't approved it. My schedule lists the planned shifts to come with how
each is going. The picker, shift and split are navigator destinations (`Destination.TimeJob`,
`TimeShift`, `TimeSplit`) that share My hours' view model through the session's view-model store.
