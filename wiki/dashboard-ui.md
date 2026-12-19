---
updated: 2026-12-19
---

# Dashboard UI decisions

Why `/app` and the backoffice look and behave the way they do. The binding rules (tokens, classes, i18n, checklists) are in [`design-system/`](../design-system/AGENTS.md); this page holds the decisions and history behind them.

## Quick find and mobile directories (2026-12-19)

Both dashboards derive Quick find from the current navigation. Filtering its commands and search
destinations by those links keeps the picker in sync with module availability. Searching a directory
opens that page with its own local filter; the picker does not cache records or fetch other lists.
Slash focuses the list filter where available, otherwise opens Quick find. Ctrl/⌘ K opens it directly.
`showModule` replaces the previous content while loading and checks the visit number before repainting
or offering retry, so switching pages during a request does not show the old page under a new title.

Under 920px directory tables keep their original DOM for row actions, selection and export. The
heading labels come from the rendered columns, including custom ones. On narrow phones the theme
switch and sign-out move into the CRM menu to keep the page name and primary action visible.

## CRM styles and Financial Dashboard (2026-12-19)

Settings → Theme offers Financial Dashboard (default), Clean Ops, Swiss Modernism 2.0 and Organic
Biophilic. On `data-surface="crm"` only, `admin/theme.js` restores `ui:crmStyle` before paint,
independently of `uiTheme` (light or dark). Clean Ops removes `data-crm-style` and uses the compact
shell's original palette. Logo and drawer preferences stay in Appearance. On Home,
cash flow and receivables share order 0 so column balancing keeps them first on desktop and they
stack first on phones. Both still respect the finance visibility setting. The cash-flow plot uses
HTML for its scale and focus details so the amount switch masks the figures and accessible labels.

## Dashboard look: one skin, "Clean Ops" (switch removed 2026-09-29, shipped the same day, `166ad0f`; backoffice joined, shipped 2026-10-05, `c0738d0`)

On 2026-09-28 `/app` gained an optional **minimal** CRM skin next to **classic** (pastel + emoji),
chosen per browser from a topbar toggle. On 2026-09-29 Rodrigo asked to keep only the minimal one,
and a customer asked for a stronger identity, so the switch is gone and minimal was
restyled as "Clean Ops": `#F7F8FA` canvas, white cards, `#111318` text, yellow `#F5D90A` only for
actions, selections and small highlights, yellow-soft `#FFF9D6` for the active nav item, icon wells
and selected chips, and a discreet "Powered by The Bots Lab" credit under the tenant's own brand.
Decisions that matter for future work:

- The skin is **fixed in markup**: `/app/index.html` declares `<html data-layout="minimal">`, and
  since 2026-10-04 so does `/backoffice/index.html`, because Rodrigo said the backoffice didn't
  match the rest (shipped 2026-10-05, `c0738d0`, with everything below). `/admin` only redirects,
  so no page shows the classic (violet) layer on its own; it is just the base the skin overrides.
  `admin/theme.js` only handles light/dark (`ui:theme`); an old `localStorage.uiLayout` is ignored.
- Backoffice on the skin: its nav uses `data-view`/`href`, not `data-tab`, so its outline icons are
  keyed on `href`; the tenant drawer's modules are a `.form__checks` grid of `.form__check` (not
  pills) and its channels a `.lines--channels`; setup warnings are `.notice--warn` banners; platform,
  role and user status show catalog labels (`app.channel_*`, `app.accountRole*`,
  `backoffice.userStatus`), never the raw enum. Two shared-CSS gotchas surfaced: `.topbar__search`'s
  `display: flex` beat the `hidden` attribute, so the backoffice search had always shown on Admins,
  Backups and Settings (now `.topbar__search[hidden]`, with `.topbar__actions` pinned to the
  topbar grid's last column); and the sticky `.drawer__foot` covered the last 28px of every drawer
  scrolled to the bottom, `/app`'s too (sticky offsets are measured inside `.drawer__body`'s 28px
  padding, and the foot's -28px margin only helped in flow). Fixed the same day without relying on
  how browsers inset sticky: `.drawer__body:has(.drawer__foot)` drops its bottom padding and the
  foot its negative margin, so the resting layout is unchanged.
- Tenant rows were seven wrapping buttons each, so at Rodrigo's choice a tenant now opens as a
  **record** like an `/app` client: the row keeps only Open dashboard (Restore under Deleted), the
  name is a `.tbl__open` button so keyboards reach it, and the drawer holds the profile card (Edit,
  Suspend/Activate, Delete; Open dashboard, Users, Agents, Reload pipeline), four KPIs and the
  channels. Edit, Users and Agents get `openDrawer({ back })`, a one-level version of `/app`'s
  drawer trail; a new tenant opens its record; Escape closes a confirm without the drawer behind it.
- **Yellow is a fill, never text**: yellow on white is about 1.4:1. Text on tints uses
  `--accent-deep` (dark gold `#735f00` in the light skin) or `--ink`; trend lines use `--accent-deep`.
- **Focus is tokenized** (`--focus-border`, `--focus-ring`): classic resolves to the old
  accent ring; the light skin uses an ink edge plus a yellow halo, because a yellow ring alone is
  invisible on white.
- Minimal is **token overrides + scoped rules** in the one shared stylesheet. The
  `html[data-layout="minimal"][data-theme="dark"]` block must redeclare every color the light block
  sets, or light values leak into dark (equal-specificity tie).
- Gotcha: the skin's `.tbl` / `.panel__head` rules out-rank the compact `.record .tbl` and
  `.panel--card` rules, so the wider list-page spacing is scoped to `.view > .panel` (the directory
  card); drawers and Home cards keep 16px.
- Home is always the dense cockpit (KPI strip with sparklines, needs-you queue, agenda, cash flow,
  aging, pipeline, inbox activity, top clients, feed, tiles) from `GET /app/api/overview?extended=1`
  (`cashFlow`, `activity`, `agenda`, `recent`, `topClients`); blocks for hidden cards are skipped
  server-side. The classic Home code, unreachable since then, was deleted on 2026-10-17 (PR #84,
  [dashboard-frontend.md](dashboard-frontend.md)).
- Reusable pieces added for the other list pages: `statCards` items take an `icon` (yellow-soft
  well), and `crmPanel({ emptyArt })` takes a small inline line illustration (Clientes: a client, a
  spray bottle, sparkles).

## Backoffice on phones (PR #51, shipped 2026-10-06, `5b82fe9`)

A Cursor cloud agent's PR (branch `cursor/backoffice-mobile-layout-14fe`, opened 2026-10-05). Every
backoffice table scrolled sideways on a phone: at 375px the tenant list was twice as wide as its box,
with status and Open dashboard off-screen. Since #51 nothing in the backoffice scrolls sideways from
320px up, and the desktop is unchanged (drawers pixel-identical at 1280px, per the agent).

- **`.tbl--stack` is opt-in:** under 700px each row becomes a card. The row's name heads it, the
  other values sit under their column's label in four columns (two under 560px), and the actions
  close it. Labels come from a `data-label` on each cell that reuses the heading's catalog key, so it
  adds no strings. The backoffice's tenants, admins, backups, dashboard users and agents tables use
  it; `/app` tables don't yet.
- **Shared-stylesheet rules that reach `/app` too:** under 560px `.form__grid` is one column and the
  drawer pads 16px. The full-width drawer now has square corners in the minimal skin, whose radius
  rule had outranked the documented square corners. Toasts wrap at the screen width. On touch screens
  (`@media (pointer: coarse)`) fields are 16px, because iOS Safari zooms into any smaller field.
- **Touch drawers** open with focus on × instead of the first field, so Android doesn't pop the
  keyboard over the drawer; the desktop still focuses the first field.
- **Signed out,** the backoffice shows only the theme switch (no menu, search, Log out or New),
  closes any open drawer, and returns to the view in the address bar after sign-in. Before, the
  menu's Tenants link rendered an empty list over the sign-in card.
- Channel rows take two lines under 560px, so a 15-digit WhatsApp id shows in full. The design-system
  docs gained the breakpoints (560px phone, 700px stacked tables) and a 375px check in the agent
  checklist.

Merging it: it conflicted with `17425b5` in `admin/style.css` and `design-system/components.md`. In
the 560px line-items block, #51's two-line channel rows now sit with that commit's services and
installment rows, and `.form__checks--wide` (the payment form's service ticks) drops to one column on
a phone. `main` was merged into the branch (`9218779`) and checked at 375px with no sideways
scrolling. CI deployed `5b82fe9`, health ok, 0 `ERROR` lines. The agent ran no Kotlin tests because
its VM had no Docker; CI ran them.

Since then `/app`'s Timesheets and Persona tables took `.tbl--stack` too, and #86 (below) moved its
breakpoint from 700px to 920px.

## Backoffice on phones, second pass (PR #86, 2026-10-18)

Rodrigo found the backoffice still not made for phones after #51: nothing scrolled sideways, but it
was the desktop layout squeezed down. Measured in headless Chrome at 320, 375 and 414px with touch
emulation, and at 768 and 1280px, in both themes:

- **One sticky top-bar row.** The bar was two rows that never left the screen (about 140px of an
  812px phone, 180px of a 640px one): menu, crumb, theme, Log out and New, then the search. The
  backoffice's `.topbar--one-row` keeps the search on the first row; under 620px the bar is menu,
  search and New, the search takes the crumb's place (the page title says the same), and the theme
  switch and Log out sit at the end of the menu (`.sidebar__session`; `theme.js` paints and wires
  any `[data-theme-toggle]` and closes the menu on `[data-nav-close]`). `/app` keeps two rows, since
  its bar also holds the bell and the account. Signed out, the crumb is hidden too: it read
  "Tenants" over the sign-in card.
- **Shorter cards.** A tenant card was about 320px tall at 375px, two per screen: status, messages
  and last activity each took half a line under a label, channel pills wrapped into three-line
  blobs in half the width, and Open dashboard took its own line. It is about 230px now: the status
  pill beside the name, the channels across the card (`.tbl__wide`), then messages, last activity
  and Open dashboard on one line. Dashboard users and agents show their status the same way.
  - The status pill is in the markup twice on purpose. CSS can't put a later cell beside the first
    line of the first cell without guessing its width (a fixed corner column, or absolute
    positioning with a padding reserve), so the name cell's `.tbl__title` repeats it as a
    `.tbl__aside`, hidden in the table, and the card hides the column's cell (`.tbl__stack-hide`,
    `display: none`, so a screen reader meets it once).
  - **The flowing line is opt-in (`.tbl--flow`).** Tried first on every `.tbl--stack`, it broke
    `/app`'s Timesheets cards: a shift with a break pushed its values onto other lines than the next
    shift's, so the cards stopped lining up. Tables compared value by value keep the grid.
- **Cards from 920px, not 700px.** At 768px (a tablet held upright) the tenant table was 848px wide in
  a 734px panel: names one word per line, slugs broken at every hyphen, Open dashboard behind a
  sideways scroll. Every `.tbl--stack` now stacks where the sidebar becomes a menu, which also turns
  `/app`'s Timesheets table into cards on tablets (its Status column had scrolled out of view).
- **Platform settings' Save follows the screen.** It sat at the top of a page about seven screens
  long on a phone. It is now a `.savebar` at the end (Save, and Discard behind a confirm), sticky
  while a field has a change, on the desktop too; the hero keeps Reload. Under 860px a key shares
  its line with its pills and a lone Reveal or Clear sits beside the field, about 120px a row
  instead of 200.
- **Shared rules that reach `/app` on phones:** on touch phones (under 560px with `pointer: coarse`)
  `.btn--sm`, `.chip` and toolbar selects are 36px, the drawer's × 40px, `.form__check` 32px; under
  560px a `.notice`'s buttons go under its text; a `.dash-facts` value wraps (a channel's name and
  id ran past a 320px screen and the panel clipped it); the top bar's search input fills its field.
  Checked on `/app`'s Clients, a client record, Agents, Timesheets and Persona: only those controls
  changed.

The desktop at 1280px stayed pixel-identical (only the sidebar clock differed), Platform settings'
Save apart. Still open: with the sidebar showing (920 to about 1200px) the tenant table, 896px
wide, scrolls inside its panel, and the dashboard-users table scrolls inside the 640px desktop
drawer when emails are long. Several pt-PT backoffice strings are English in the catalog ("Channels",
"Platform", "unchanged", "+ Add channel"); some look deliberate ("Os channels são opcionais").

## Directory column picker (shipped 2026-10-07, `b84ef38`)

Rodrigo asked to choose which columns a list shows, now that companies add their own client fields.
His choices: each person picks, kept **in the browser only** (not on the account, not company-wide),
and on all three directories (Clients, Suppliers, Employees).

- A ghost **Columns** button in the directory's `.panel__tools` opens a drawer of `.form__checks`
  (Name ticked and disabled), plus a "Your fields" group on Clients. Boxes apply at once; the foot
  restores the defaults. Front end only, no API (`app/directories.js`; each list's columns are beside
  it, as `clientColumns()` in `clients.js`).
- **Stored as overrides, not lists:** `localStorage` key `tableColumns:<tenantId>:<userId|operator>:<table>`
  holds only the columns someone turned away from their default. The defaults are the columns the lists
  always had, and an own field's default is its company-level "show as a column" (`showInList`), so a
  field added later appears for everyone who never touched it. Removed fields' keys are pruned on the
  next change.
- New optional columns: a client's contact person, postal code, city, email and NIF; an employee's NIF,
  date of birth and address. Suppliers only gained hiding (their DTO has no NIF or email). With City
  shown, the client Address column drops the city.
- **Wide-table gotcha:** a `.tbl` wider than its panel scrolls in `.tbl-wrap`, and auto table layout
  then squeezes every wrappable cell to its longest word (addresses one word per line, phones split at
  their spaces). Fixed with two documented cell helpers in the shared stylesheet: `.nowrap` (phone, NIF,
  postal code, dates, numbers) and `.long` (11em minimum for names, addresses, free-text fields). `.id`
  codes take neither. Even before this, the `/app` directories already scrolled sideways inside their
  panel at 375px; they don't use `.tbl--stack`.

Verified locally with headless Chrome: unchanged default columns, a 9-column choice, reload, reset,
suppliers in dark pt-PT, employees at 375px in Spanish, no page errors; catalogs in parity. CI deployed
`b84ef38` (Mongo not bounced, 0 `ERROR` lines); the app sends no cache headers, so a reload shows it.

## Moving columns (2026-10-20)

Rodrigo asked to drag a list's columns into another order (Clients, Services and the like). The rules
for building such a table are in [`design-system/components.md`](../design-system/components.md#table).

- **Which tables:** every `/app` list: Clients, Suppliers, Employees, Services, Quotes, Invoices,
  Financeiro, Payments, Catalog, the bookings agenda and an employee's My services. Not the week and
  month summaries (aggregates whose columns are the point), the bookings week grid and its "to confirm"
  panel, record tabs, Contacts (its `panelTable` has no head to hold the reset button), Instagram's
  feeds, the self-contained modules (Agents, Timesheets) or the backoffice.
- **Built on column definitions,** as the directories already were: each list's columns sit beside it
  (`serviceColumns()`, `quoteColumns()`…), and `app/columns.js` holds the order, the head and the drag.
  `columnCells(columns, row, ids)` now takes the row before `ids`. The conversion left the markup the
  same in the default order: all 17 list and summary views compared in headless Chrome before and after,
  whitespace between cells aside.
- **Kept in the browser,** like the column picker: `localStorage` key
  `tableColumnOrder:<tenantId>:<userId|operator>:<table>` holds the ids of the columns that were shown
  at the last move. A hidden column, or a company field added since, comes right after the column it
  follows by default. Back in the list's own order (dragged back, or the moved column hidden in the
  picker) the key goes, and with it the **Restore the column order** button, which shows only while
  the order differs. The first version saved every column, hidden ones too: moving Phone and back left
  postal code and city shifted, so the button stayed with nothing visibly changed. The directories'
  **Restore the default columns** puts the order back too.
- **Pinned:** the Services tick box (`pin: 'start'`) and each row's actions (`pin: 'end'`: PDF, mark
  paid, edit and delete, confirm a booking) don't move, and a drop beyond them lands beside them.
- **Pointer Events, not HTML5 drag and drop,** which Android Chrome doesn't fire for touch. A mouse
  drags after 4px. A finger or pen holds the heading 350ms first, so a swipe across the headings still
  scrolls the table; once it drags, a non-passive `touchmove` on the heading row stops the page
  scrolling. Gotcha: Chrome makes touch events uncancelable while a fling runs, so a hold right after a
  swipe can turn into a scroll; holding again works. ← and → move a focused heading, Escape cancels a
  drag, and a table wider than its panel scrolls while the pointer is within 32px of its edge, faster
  nearer the edge. A flat 40px zone at 12px a frame ran a phone's table away from a drop just inside it.
- **Look:** the dragged column takes the `--accent-soft` selection tint and a 2px `--ink` line down
  the table marks where it lands. A first version also floated the heading under the pointer; it hid
  the heading it passed over and left a gap where it had been, so the line alone shows the drop.

Verified locally in headless Chrome: mouse drags on every list, Escape, a plain click, the arrow keys
with the focus kept, reload, both reset buttons, the picker interplay, a saved order with unknown and
missing ids, pinned columns, row actions and record links after a move, auto-scroll on a wide table,
a hold-and-drag and a swipe at 375px with touch emulation, light and dark, pt-PT, English and
Spanish; `DashboardScriptsTest` passes. Shipped as `v1.2.0`.

## Company logo (2026-10-20)

Rodrigo asked for a way for a company to upload its logo. One upload existed, but only inside the
template studio's logo block, for the PDFs. Decisions (he confirmed the first two the same day):

- **One logo per company, for the sidebar and the PDFs alike**, kept where it already was
  (`documentTemplate.logoPath`, a file on the `pdf_data` volume under `<slug>/branding/`), so the two
  never disagree. It takes the brand mark's place in `/app`, and Settings → Appearance manages it, as
  the studio still does; each side follows a change made in the other.
- **Anyone with the Settings module changes it**, as with the document template; it isn't kept to
  admins.
- **Every sign-in of the company sees it**: `GET /app/api/me/logo` needs no module, and employee
  sign-ins reach it (`EmployeePortal.allowsPath`); `/me` says `tenant.hasLogo`. An `<img>` can't send
  the bearer token, so the page fetches the logo into an object URL (`paintBrandLogo` in
  `app/companies.js`).
- **Any image file works.** The server keeps only PNG and JPEG, recognized by the file's first bytes
  rather than its name, up to 2 MB (`logo_type`, `logo_too_large`), because those are what the PDFs
  can draw ([billing-and-pdfs.md](billing-and-pdfs.md)). The browser redraws anything else it can open
  (WebP, SVG, GIF…), and any file over 2 MB, as a PNG at most 1000px on its longest side (an SVG at
  1000px), before uploading. `apiFetch` no longer labels a FormData body as JSON, so uploads use `api()`.
- **On paper white in both themes** (`--doc-page`), since logos are drawn for the page they print on;
  the mark grows to 104px for a wide logo, and the company name beside it truncates (accepted: a
  wordmark usually carries the name).
- Not done: the backoffice can't see or set a tenant's logo, the company switcher doesn't show the
  other companies' logos, and the website widget and emails don't use it.

Verified with route tests (an employee reads the logo, a non-image is refused, the bytes decide) and in
headless Chrome: PNG and SVG uploads, the PDF drawing it, a reload, the studio's upload reaching the
sidebar, Remove through the confirm, light and dark, and a 375px phone.

## The compact shell (2026-10-27)

Rodrigo had a "Tenant Dashboard" design drawn (a Twenty-style CRM: a sidebar on a gray page, one white
main card, a 40px page bar, filter tabs with counts, dense grid tables, drawers floating inset) and
asked for it in `/app`. Decisions:

- **A layer, not a new skin.** `/app/index.html` declares `data-shell="compact"` beside
  `data-layout="minimal"`, and its rules come last in the stylesheet. It changes density, radius and
  layout; colors, the yellow-as-fill rule and the fonts stay. The design used Inter 13px; the design
  system keeps Outfit and Nunito, so the page runs Nunito at 13.5px. The backoffice doesn't carry the
  attribute yet, so it looks as before.
- **The page bar names the page.** The crumb shows the nav icon and the page name, so each page's hero
  heading and description are visually hidden (the `h1` stays for screen readers) and the hero shows
  only its figures, as number cards. The design had no descriptions, so they are gone from view.
- **The design's own content was not invented.** Its bulk-select boxes, Filter/Sort/Options buttons,
  "+ Add New" rows, project kanban and "Edit layout" have no feature behind them, so they were left
  out; pages keep their own content (Home's cards, the inbox, the bookings grid) restyled.
- **The sidebar folds** to a 56px rail of icons on the desktop, remembered per browser
  (`ui:sidebarCollapsed`). The active item is a gray fill, as in the design, instead of the yellow-soft
  bar.
- **Filter tabs show counts** on Quotes and Invoices, where the status is the only filter. Services and
  Payments also filter by client, employee or supplier, so a status count there would not match the
  rows; they have none.

Checked in headless Chrome at 1440px and on a 375px phone with touch emulation, light and dark, with the
sidebar open and folded and a client and quote drawer open.

**Clients, rebuilt to the design (same day).** A re-skin alone left Clients far from the design (stat cards, a
"Directory" heading, Address and Created columns, the big record card), and Rodrigo said so. Now:

- The page bar shows the count; the list's head is only tabs: All clients, Owing, Overdue, Not billed
  (those three with the invoices module) and Archived, each with its count, and Columns and Fields at the end.
- Default columns are the name with initials, Email, Phone, Status, Billed, Owes and Client since; Address and
  Client no. moved to the column picker. Status, Billed and Owes come from the company's invoices, fetched with
  the clients on that page (`clientBalances()`): cancelled invoices don't count, Owes is what is still to
  receive, Overdue means an invoice past due, Not billed means none. The design's Active and Lead statuses
  have no field behind them, so the status is the client's money standing instead.
- The record opens on an Overview tab: a list of fields (status, contact details, own fields, what is owed,
  booked, to invoice, billed and quoted, client since), the notes and what needs attention. The bar above the
  tabs keeps call, WhatsApp, the chat, edit and delete. The other tabs are as before.

**The other lists, the font and picking rows (same day).** Rodrigo asked for the same rebuild on Quotes,
Invoices, Services and Employees, for Inter as in the design (the design system's font rule changed with it:
`/app` runs Inter and JetBrains Mono, the backoffice and the share page keep Outfit and Nunito), and for the
design's select-all boxes.

- Each list shows its count in the page bar, has no figures or heading above it, and its head is status tabs
  with counts, then its selects, views and column reset at the end. Invoices and Services keep their figures
  and titles in the By week and By month wrap-ups, where the figures are the point. New columns: Issued on
  Quotes and Invoices, Paid on Invoices; the client, employee and name cells lead with initials. Services' tab
  counts follow the client and employee picked, so they match the rows. Employees' tabs are All, To approve
  (with the employee portal) and Inactive, and a Status column shows Active, To approve or Inactive; the
  design's email, hours and sign-in columns have no data behind them.
- The tick boxes needed something to do. Every list's bar has Export CSV (the ticked rows, as the columns
  show them) and Clear; Services' Invoice selected moved there from the toolbar and bills the ticked open
  services, which used to be the only rows with a box. Bulk archive, delete or send were not added: each is
  a server change and a confirm of its own, to decide separately.
- With Inter, weights drop by one step from Nunito's (500 for names, nav and buttons, 600 for titles and
  figures), and list tables set numbers, dates and codes in Inter with tabular figures instead of the mono.

**The drawers of Quotes, Invoices, Services and Employees (same day).** Rodrigo saw they still differed from
the design, so they follow the Clients record now:

- Quote, invoice and service drawers carry their kind as the eyebrow (Quote, Invoice, Service), then one list
  of fields: status, the client (a link to the client's record), issued and due or valid dates, total, paid and
  still owed, the tax office code, the project, the service's employee, quantity and booking, notes. Their
  lines are a Lines table with a ruled Total line, and their actions sit in the drawer's foot at the bottom,
  links and removal first, the main step (Convert to invoice, Mark paid, Invoice) last as the primary button.
  The design's Subtotal and VAT lines were not drawn: the documents keep no VAT breakdown. Its Duplicate, Send
  reminder, Reschedule and Mark done buttons have no feature behind them; the drawers keep their own actions.
- The employee record has the client's bar (call, WhatsApp, edit, deactivate) and tabs: Profile (the fields,
  the app sign-in and what needs attention), then Services, Timesheet, Registered services and Payments as the
  company's modules have them. Suppliers keep the record card.
- Gotcha: a `.drawer__foot` only sticks once the drawer scrolls; to keep a short drawer's foot at the bottom,
  a body whose `.form` or `.record` ends in one becomes a flex column with the foot at `margin-top: auto`.

**Catalog items open a record (shipped 2026-11-04 in v2.1.1, `87376c3`).** Rodrigo found that clicking a catalog row did nothing and
its only drawer, the form, didn't look like the others. A row (or Enter on its title, a `.tbl__open`) now
opens the item's drawer: the kind (Service or Material) as the eyebrow, a field list (code, type with the
bookable pill, category, price with its unit, description, how many clients have it), then Delete and Edit
in the foot. Edit goes in the trail, so the form has the way back and saving returns to the item; the form
reloads the catalog before it closes for that reason. Edit takes the focus, since the drawer would
otherwise focus its first button, Delete. The row's pencil and bin stay for a quick edit. The list itself
(hero figures, a titled panel) wasn't rebuilt to the design yet.

**Suppliers and Bookings (same day).** Suppliers got the employee's layout: the list's head is All suppliers /
Archived tabs with the type select and Columns at the end, tick boxes and initials; the record is the bar
(call, WhatsApp, edit, archive or delete) and tabs Profile (type, phone, contact, address, tax ID, what is owed
and paid, what needs attention), Usual services and Payments. No record card is drawn any more.

Bookings follows the design's artboard: no figures above it; the page bar shows the week's range; the head has
Week / List, then the arrows, Services and Opening hours. The week is seven day columns of cards instead of the
hour grid, so a long booking no longer stretches across hours, and an empty day is booked from its + at its
first opening hour (the hour cells were the old way in). The "To confirm" panel above the week went: pending
bookings are the orange cards, the List's Pending tab counts them, and List rows keep a Confirm button. The
List lost its day group rows (When carries the day) and gained tick boxes, status tabs with counts, phone and
duration columns. The booking drawer is a field list with its actions in the foot, Confirm, Mark done or
Invoice last. The design's "Where" and "Assigned to" fields have no data behind them on a booking.

**The rest of the drawers (2026-11-13).** Rodrigo saw that some drawers still had the old look (a name and a
big figure on top, a grid of boxed facts) while the Clients and Services ones were what he wanted. Every
record-like drawer now follows the Services one: the kind as the eyebrow, one `recordFieldsHtml` list
(status first, then the linked client, payee, employee or project through `docClientHtml`, the dates, the money as a
`recordFigureHtml`), the Lines table where there are lines, and the actions in `docFootHtml` with links and removal
first and the step that moves it on as the primary button last.

- Converted: Payments, an employee's registered service, a shift, an email message, a change order, a measurement (its
  totals are a field list too, redrawn as the quantities change), a site diary entry, an issue, a posted update, an
  agent's run, approval and task, the persona version and source, a site photo, and the account (Google) and
  mailbox / Google account drawers.
- `detailHead()`, `detailMeta()` and their `.detail__head` / `.detail__meta` / `.detail__figure` CSS are deleted.
  `dl.dash-facts` stays for Home's cards and for panels inside a record (a project's money rows), not for a
  drawer's top list.
- New strings: `app.eyebrowPayment` and `app.integrations.google.msgStatus`, in all three catalogs.
- Left alone on purpose: forms (their foot is already `.drawer__foot`), the agent builder, the project record's
  tabs and the Gantt, which are not field lists.
- Checked in Chrome on the mock data (Portuguese, 1920px): Payments, a registered service, an issue, a change order,
  a measurement, a diary entry and an email message (a made-up one). Only syntax-checked, since the mock data has no
  rows or the module is off: a shift, an agent's run, approval and task, the persona version and source, the photo
  viewer, the mailbox and Google account drawers, and a draft measurement's live totals. Look at those first when
  one of them is next on screen.

## Backoffice adopts the compact shell (2026-11-13)

The platform backoffice now declares `data-shell="compact"` too: its workspace is the same inset main
card, short page bar, dense table grid and collapsible 56px desktop rail as `/app`. It keeps Outfit +
Nunito (the dashboard alone uses Inter), through `data-surface="backoffice"`. The platform rail has
its own remembered state (`ui:backofficeSidebarCollapsed`), and its page-bar crumb receives the active
view icon from the matching navigation item so the page remains identifiable when the hero heading is
visually hidden.

## Amounts are hidden everywhere in /app, from a switch in the top bar (2026-11-10, 2026-11-12)

Rodrigo asked for Home's values (to receive, collected, pipeline…) to be blurred "like banks do" (2026-11-10),
then for the same on every money value in the dashboard, with a switch at the top of the page next to the
dark/light toggle (2026-11-12). Decisions:

- **One switch for the whole dashboard.** The eye (`#btn-amounts`) sits in the top bar after the theme toggle;
  Home no longer has its own. Amounts load blurred and the choice is kept per browser
  (`localStorage.hideAmounts`, `1` hidden, `0` shown; a first visit is hidden). What people had chosen on
  Home's eye (`homeHideAmounts`) is read when `hideAmounts` isn't set yet, so nobody's choice was lost. The
  state is `<html data-amounts="hidden|shown">` (hidden in the markup, so nothing flashes), and the blur is
  `filter: blur(0.42em)` on `.money` under it (design system: `components.md`); the text can't be selected
  while it applies. Counts, percentages and dates stay readable, only money is blurred. The button's label
  says what a click does ("Show amounts" while hidden), as the theme button's does.
- **Amounts are marked where they are formatted, not found afterwards.** `fmtEUR`, `fmtEURWhole` and
  `fmtEURCompact` (`core.js`) wrap what they return in two private-use characters, so every amount on every
  page is marked without its page knowing, and a new amount only has to come from one of them (or
  `moneyMark`). Nothing matches a currency format against the page, so a new locale or format can't slip
  an amount past it.
- **The page never keeps a mark.** `amounts.js` runs a `MutationObserver` over the document (started by
  `init()`; microtasks, so the spans exist before anything is painted): marked text becomes
  `<span class="money">`, and a marked `title` or `aria-label` (bar tooltips, chart descriptions, a row's
  hint) reads `•••` while hidden and the plain amount when shown, rewritten when the switch moves. Where a
  span can't go (a select's `<option>`, a textarea, a `placeholder` or `value`) the marks are dropped and the
  amount stays plain. Drawers, dialogs and toasts are covered like pages, since the observer watches the
  whole document.
- **Text that leaves the page needs `plainMoney()`.** A marked string put in a message to send, a link or a
  field's `.value` would carry the invisible characters with it. The change-order messages (WhatsApp link,
  copy) wrap their amount in `plainMoney`; do the same for any new text that doesn't go through the DOM.
- **What isn't blurred:** the editable price and amount fields in forms (a number someone is typing), the
  prices inside a dropdown's options (a `<select>` can't hold a span), free text (chat messages, the AI
  Assistant's answers, notes) and the exported CSV of ticked rows, which is a file the person chose to make. Bar heights and chart shapes still show proportions, as on Home before.
- **Home's service insights card** has its body built later (`loadInsights`); the observer covers it with
  the rest.

## Records open at the side or as a page (2026-11-19)

A record or form opened in the drawer on the right (600px, 880px "wide"). Rodrigo asked for the option of
opening it in the whole page of the feature for more room, keeping both, chosen in Settings, for every
feature. Settings → Appearance → **Opening records** has two cards, *Side panel* (the default) and
*Full page*. Decisions:

- **One drawer, two presentations; no router.** Full page is the same `#drawer`, laid over the page area,
  so the trail, Escape, focus handling, the `gen` guards that redraw a record in place and all ~100 call
  sites keep working. A real route per record would have needed per-feature routing; it was not built.
  The browser's Back button follows the drawers' trail instead (see "A project's tabs in groups, and one
  clear way back").
- **The choice is per browser**, in `localStorage` (`ui:drawerMode`: `side` | `page`), like the theme and
  the folded menu. It is not a company or account setting: there is no backend for it.
- **How it is laid out** (`drawer.js`, `.drawer--page` in the compact shell's block of `style.css`): the
  panel is `position: fixed` from the menu's edge (`left: var(--sidebar)`, so it follows the folded menu)
  to the main card's right and bottom edge, and starts at the top bar's bottom, which `placeDrawerPage()`
  measures (the bar sticks to the window and wraps on narrow screens) on opening, resize and scroll. No
  scrim, the root takes no pointer events, `aria-modal` is `false` and Tab isn't trapped, so the menu and
  the top bar stay usable. `z-index` 10, under the phone menu (40, its scrim 35) and the confirm dialog (80).
- **What opens as a page** is decided at each call: `openDrawer(…, { page: true })` on every feature's
  record and its main create / edit form (clients, suppliers, employees, projects, quotes, invoices,
  payments, services, catalog items, bookings, employees' registered services, change orders, site issues,
  measurements, diary entries, My sites, an agent's record, editor and run, shifts and plans).
  `{ page: false }` keeps a drawer at the side whatever is chosen: the account, the bell, the company
  switcher. **Left out, a drawer follows what is on screen**: a quick action opened from a page-style
  record (installments, "turn into a service"…) stays in the page instead of the record vanishing for a
  side panel and coming back; those get `.drawer--page-quick`, which keeps their form to 720px under the
  title. Opened from the list, the same dialog is a side panel. Read at call time, so
  `closeDrawer(); openDrawer(…)` with no flag opens at the side; give such a drawer `page: true`.
- **Where you are (the breadcrumb).** In a page the head's eyebrow is a breadcrumb (`renderDrawerCrumbs()`,
  `.drawer__crumbs`): the list the page opened over with a `←`, which is the way back (it closes the page,
  and reads Home over Home); each record it was opened from (`drawerTrail`), a click going back to that one
  and dropping what was opened after it; then the eyebrow's text (kind and number), plain and
  `aria-current`. The title stays the heading, so the current record isn't said twice. A long name is cut
  with an ellipsis (the title attribute has it whole). Side mode keeps its single `← name` link. Asked for
  "a navigation system" for the page, Rodrigo picked this piece. Real URLs with the browser's Back, and
  previous / next through the list, were offered and stay possible later (a record has no address of its
  own yet).
- **Leaving:** the breadcrumb's first link, ×, Escape, and what stands in for a page: a menu link
  (`setActive()` calls `closePageDrawer()`) and typing in the search box (the list behind it filters, so
  it is shown). `closePageDrawer()` skips restoring focus, which would jump back to a stale row.
- **Escape is heard on the whole document** while a page shows (`pageEscape()`), because the page isn't
  modal: a click on blank space leaves focus on `<body>`, where the drawer's own handler (on `#drawer`)
  never sees it. It stands aside when the event was already used (a tag being typed), a confirmation is
  open (it has no Escape of its own) or the phone menu is.
- **Gotcha: redrawing the eyebrow takes the keyboard with it.** Records call `renderDrawerEyebrow()` again
  once loaded, and a drawer's first focus lands on the first link in the head, now a crumb. Rewriting it
  with `innerHTML` dropped focus to `<body>` and Escape went dead; `renderDrawerCrumbs()` puts focus back
  on the same crumb. Anything new that redraws part of the head must do the same.
- **Wide screens:** the content is a centered column up to 1200px. `--dp-pad` (side padding, 16px until
  the panel is wider than 1200px) uses `cqw`, the panel being a size container, so the head, the body and
  the sticky foot all line up and the foot's negative margins always cancel the body's padding. Don't
  switch that to `%`, which would resolve against a different box in each of the three.
- **Phones:** under 561px nothing changes, every drawer is already full screen. From 561 to 920px (the
  menu slides over the page) the page spans the window under the top bar.
- **A new drawer** that is a feature's record or its main form gets `page: true`; a utility dialog gets
  nothing; a panel opened from the top bar gets `page: false`. The Settings strings are
  `app.drawerMode*` in the three catalogs.
- Checked in headless Chrome against the real files and a stub API: 1440, 1920, 820 and 400px, folded and
  open menu, light and dark, record → form → Escape, menu link, search, trail, quick dialog, and the
  account panel over an open page.

## A project's tabs in groups, and one clear way back (2026-12-19)

Rodrigo found the project record hard to move in: its 17 tabs were one row that scrolled sideways (a trackpad was the only way to
reach the last ones), and from an issue opened out of the Issues tab, the way back to that tab was unclear. Decisions:

- **Two rows of tabs, never a scrolling strip.** `PROJECT_TAB_GROUPS` (`projects.js`) names five groups: Planning (Schedule,
  Activities, Tasks, Meetings), Site progress (Site diary, Photos, Client updates), Quality & handover (Issues, Quality, Snag lists,
  Handover), Contract & costs (Purchasing, Changes, Measurements, Costs, Contract) and History. The first row is the groups
  (`.chip-tabs--groups`, underlined; strings `app.building.tab.group.*`), the second the tabs of the open group
  (`.chip-tabs--sub`, soft pills). Both wrap on a phone. A group left with one tab (a module is off; History) is drawn as that tab, with
  no second row. A group opens on its first tab; the tab ids, `data-record-tab` and `openProjectDrawer(id, tab)` are unchanged, so
  every link into a tab (quotes, measurements, payments…) still works. The old `keepTabInView` went with the scrolling.
  `PROJECT_TABS` holds each tab's label, module gate and count, and `projectTabLabel(id)` serves the trail below.
- **A way back that says where it lands.** A trail entry may carry `sub`: `projectTrailEntry(project, tab)` sets it to the tab's
  label, so a page opened from the Issues tab reads `OB-001 · Issues` in the breadcrumb and in the side panel's `← …` link
  (`trailLabel()` in `drawer.js`), not a bare `OB-001`.
- **In a page, an arrow beside the title** (`.drawer__up`, `renderDrawerUp()`): one step back, to the record the page was opened from
  (its tab and fresh data), or to the list when it was opened from the list; its tooltip and `aria-label` name the target. The
  breadcrumb stays for orientation and for jumping further back. It is made by script and updated in place, so a redraw of the
  eyebrow keeps the keyboard where it was; side mode has its `←` link and no arrow. × and Escape still leave to the list and clear the
  trail.
- **The browser's Back button steps through the drawers** (the last section of `drawer.js`). A record has no address, so the
  history holds one entry per open drawer instead of a route, all with the page's own URL and told apart by `history.state`:
  `{ drawerBase: id }` is the entry the first drawer opened over (level 0) and `{ drawerMarker: id, level: n }` the nth
  drawer's. Back from level n reopens the trail's record n - 1 (its tab, fresh data, no new entry); from the first drawer it
  closes it and shows the list. The ← arrow, a breadcrumb, ×, Escape and a menu link keep the history in step by walking it
  (`history.go(-n)`). A confirmation or the phone menu that is open takes the Back first (the page goes forward again to stay
  where it was). Forward onto an entry whose drawers are gone steps back over it; a reload starts clean. In a menu link (`setViewHash`)
  the first drawer's entry is replaced by the view's, so the history keeps no entry for drawers that are gone.
- **Why it is built this way** (each cost a bug; the gotchas are for anyone touching it):
  1. `history.back()` and `go()` are asynchronous, and a drawer is often closed and opened again in one go (`closeDrawer();
     openDrawer(…)`), so opening and closing never touch the history themselves: they ask for a check
     (`settleDrawerHistory`) that runs after the tick and brings the history in line with the drawers on screen. Taking entries
     off waits `DRAWER_HISTORY_GRACE`, so a drawer closed and reopened after a short await doesn't make the browser travel.
  2. **Add entries only on the click that opens a drawer.** Chrome's history manipulation intervention marks an entry skippable
     when the page adds another without a user action, and after a Back or Forward (ours too) the earlier action no longer
     counts. An entry pushed from a `popstate` handler made the Back button jump over the whole page's entries and leave the
     app. So going back only walks down the stack and reopens the trail's drawer, and a swallowed Back goes forward again
     instead of pushing a marker back. `history.back()` and `go()` are not subject to the intervention, only the browser's own button.
  3. `popstate` also fires for a change of `#view` (and `hashchange` follows it): an entry counts as a drawer's only if its state
     names the live id. An id is new each time a drawer opens over a view, so a stale entry (a reload, Forward after the drawers
     closed) is never taken for a live one. While the drawers' own walk is on (`drawerHist.popping`) `app.js` ignores `hashchange`
     and `setViewHash` doesn't queue a hash the address already has, or the stop on a dead entry would push its own address.
  4. After a reload the entries under the page belong to the old document, so a Back to one is a full load, as it already was for the
     view hashes; a marker found on load is only neutralised, not walked down from.
- Checked in Chrome with real clicks and the browser's Back and Forward (not only `history.back()`): list → record → issue →
  Back ×3, 3 levels deep, the arrow, a breadcrumb, ×, Escape, a menu link to another view and to the same one, an open
  confirmation, the phone menu, and a reload with a drawer open.
