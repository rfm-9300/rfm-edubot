# Index

One line per page. Read this first, and open a page only when its line matches the task. How the
wiki works, and what must never go in it: [README.md](README.md).

## Product and architecture

- [overview.md](overview.md) — what the product is, the message pipeline, modules and channels, rules that apply everywhere
- [architecture-review.md](architecture-review.md) — the 2026-09-28 review: access policy, webhook replay, conversation lanes, tool-to-module tables, hot spots
- [dashboard-api.md](dashboard-api.md) — how `/app/api` is built: the feature registry, module gates, routes on services on repositories, the error contract, the HTTP tests
- [single-instance.md](single-instance.md) — what lives in one process's memory (queue, lanes, rate limiter, locks, caches) and what would move to shared state to run two instances
- [tenants-and-companies.md](tenants-and-companies.md) — a tenant holding several companies: data scope, users, token switching, soft delete and restore
- [mongo-databases.md](mongo-databases.md) — the three Mongo databases and which collection goes where, the split from one database, backups by database, restoring one company

## Features

- [crm-directories.md](crm-directories.md) — clients, suppliers and employees: record drawer, fields, delete or archive, client finances, per-company client fields, clients sharing a phone, importing into prod
- [record-tags.md](record-tags.md) — free-text tags on clients, suppliers, employees, Serviços, catalog items, quotes, invoices, payments and projects: stored in `record_tags` beside the records, one script and one route helper for every list, column, filter, drawer strip, why not custom fields everywhere
- [catalog-services-bookings.md](catalog-services-bookings.md) — catalog titles and codes, catalog categories, Serviços rows, an employee's services report, the line items editor, bookings as catalog services (and the setting that stops completed ones becoming Serviços rows), clients' items (Catalog tab), Home's Services and Service insights cards
- [billing-and-pdfs.md](billing-and-pdfs.md) — quotes and turning them into an invoice or a service, invoices (ATCUD, installments, cancel and delete), payments (repeating bills, the month filter, Pending vs Scheduled vs Overdue), euro rounding, PDF generation
- [employee-portal-and-time-clock.md](employee-portal-and-time-clock.md) — employee sign-ins, service submissions, the opt-in time clock
- [building-projects.md](building-projects.md) — the opt-in Building category: projects and progress against the plan, site diary, photos, issues, change orders, measurements billing the quote, the client's share page; phase 2's events for agents, change approval by link, retention release, PDFs, job costing, AI client updates, My sites, sending the links by email; the links for third parties (the client's portal and budget, measurements approved by the client, suppliers' issues) and the proof kept of their answers
- [inbox-and-channels.md](inbox-and-channels.md) — Conversations inbox (AI pause, 24-hour window, ticks, templates, media), the Email page (Gmail threads, suggested dashboard actions), website widget, Instagram
- [company-email-addresses.md](company-email-addresses.md) — each company's own address on the platform's mail domain (Amazon SES): why forwarding, SNS signatures, routing and threading, hand forwards, Gmail's confirmation code
- [whatsapp-and-meta.md](whatsapp-and-meta.md) — Embedded Signup, webhook fields, display names, payment methods, App Review, template permissions
- [chatbot-flows.md](chatbot-flows.md) — the fixed, no-AI bot: flows of options, questions, conditions, actions (client, booking, notice) and hand-overs, typed or tapped, with the AI only reading what it can't; the engine, and the Chatbot page's board (cards and lines, places saved once a flow is arranged, the test chat lighting the way, drag gotchas) and its List view (every step as forms, sharing the draft)
- [ai-persona-and-bot.md](ai-persona-and-bot.md) — the customer-facing bot (the AI side): the Persona page (overview, profile, knowledge with business details and Q&A, rules, what the bot can do, channels), prompts, tools, human handoff, chat flows (menus before the AI), start words and the AI per channel
- [ai-assistant.md](ai-assistant.md) — the dashboard AI Assistant: its prompt, checked cards, settings, history
- [agents-automations.md](agents-automations.md) — the opt-in Agents module, domain events, background jobs, Gmail and Google verification, what the engine gained for runs per employee
- [team-briefings.md](team-briefings.md) — daily WhatsApp messages to each employee about their day (shifts, today's services, open issues) and the Briefings page: who gets them (the `no-briefing` tag), one-line template values, send now against the schedule, the team's own cap, approvals that expire with their day, employees' chats kept from the bot
- [activity-log.md](activity-log.md) — who did what: the domain event log as the company's activity, actors (team, clients and suppliers through links, the assistant, agents), history-only events, the Activity page for admins and each record's History
- [backoffice-board.md](backoffice-board.md) — the backoffice's work board: boards and keys, columns, cards, ordering and dragging, the tenant link
- [password-vault.md](password-vault.md) — the backoffice's password manager: encrypted in the browser, the master password, what the server checks, resetting a lost vault
- [auth-and-access.md](auth-and-access.md) — Google sign-in for the backoffice and `/app`, admin emails, where the access rules live
- [dashboard-ui.md](dashboard-ui.md) — why the UI looks as it does: the Clean Ops skin, backoffice records, phones, the column picker and column order, the company logo, the compact shell shared by `/app` and `/backoffice` (folding sidebar, page bar, dense tables), the amounts switch (every amount blurred from the top bar), records opening at the side or as a full page
- [dashboard-frontend.md](dashboard-frontend.md) — how `/app`'s and the backoffice's JavaScript is split: one script per page in one global scope, `admin/common.js`, the self-contained modules, where new code goes

## Mobile

- [mobile.md](mobile.md) — the KMP companion app: its state, gaps against the backend, recent changes
- [kmp-engineering-guide.md](kmp-engineering-guide.md) — **binding** for all work in `mobile/`

## Running it

- [ops-and-deploy.md](ops-and-deploy.md) — production hosting, releases by git tag, backups, platform settings over `.env`, VPS script traps
- [gotchas.md](gotchas.md) — cross-cutting traps: kotlinx defaults, Ktor 3, JUnit, Testcontainers, i18n proxies, dragging and scrolling boxes (pointer capture, clipped boxes, hidden labels), `hidden`, local UI checks, GitNexus
- [cloud-agents.md](cloud-agents.md) — Cursor cloud agents: environment, PR history, how their PRs get merged
