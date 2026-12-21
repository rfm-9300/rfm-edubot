---
updated: 2026-12-19
---

# Building: a project's drawings and the viewer

The **Drawings** tab of a project record (Planning group) keeps the project's plans, sections, site surveys and building models
with every revision, and shows them in the browser: 2D for a PDF, a picture, a DXF or an IFC model, 3D for a DXF with heights and
an IFC model. It needs only the **Projects** module (`DrawingRoutes`, `DashboardFeature(PROJECTS)`). It is slice K of
[`docs/plan-construction-suite.md`](../docs/plan-construction-suite.md).

## The record

A drawing (`building.drawings`, tenant-scoped) has a `code` (the sheet number, at most 40 characters, optional), a `title`
(required; taken from the first file's name when left blank, extension dropped and `_` read as a space), a `discipline`
(`ARCHITECTURE`, `STRUCTURE`, `MEP`, `SURVEY`, `OTHER`), notes and its **revisions, embedded** in order. The newest is the current
one (`Drawing.current`); the API lists them newest first. The list sorts by specialty, then number, then title.

- **A drawing always has a revision.** It is created with its file (`400 file_required`), and deleting its only revision is
  refused (`409 last_revision`: delete the drawing). A document whose revisions can't be read is skipped, not served half-built.
- **Labels follow on**: the first is `0`; the next increments the last label's trailing number or letter, keeping zero padding
  (`03`→`04`, `B`→`C`, `R2`→`R3`) and otherwise appends `-1`. A typed label (at most 20 characters) is kept as typed; two revisions
  of one drawing can't share a label, case ignored (`409 revision_exists`).
- **Limits**: 500 drawings per project (`too_many_drawings`), 50 revisions per drawing (`too_many_revisions`), 100 MB per file.
- **Edit** (`PATCH`, JSON) changes the code, title, specialty and notes, guarded by `updatedAt` (`409 conflict`). Files never change:
  a new file is a new revision.

## Files

They live on the PDF volume at `<root>/<slug>/building/<projectId>/drawings/<id>.<ext>`, so a project's deletion
(`PhotoStore.deleteProject`) takes them with the rest; deleting a revision or a drawing removes its files too.

- **The format comes from the bytes, never the name** (`DrawingFiles.of`, on the first 64 KB): DWG by `AC1xxx`, IFC by an
  `ISO-10303-21;` header whose `FILE_SCHEMA` names an IFC schema (other STEP files are refused), ASCII DXF by its first group
  being `0`/`SECTION` (comments skipped), then PDF, PNG and JPEG by `DocumentFileType`. A **binary DXF** is refused
  (`415 file_type`): the viewer reads text DXF only, and CAD programs save text by default.
- **Uploads stream to disk.** The form is multipart (`file` plus the fields). A request whose `Content-Length` is over the limit is
  refused before reading (`413`). Ktor 3's `receiveMultipart(formFieldLimit)` caps *every* part, the file included, and its
  default is far below 100 MB, so it is passed explicitly. The file goes to `building/incoming/<id>.part` first, then is
  **moved** into the project's folder only when the service accepts the write; every refusal (validation, a duplicate label,
  a limit) deletes it (`discardingOnRefusal`), so nothing piles up in `incoming/`.
- **Serving**: `GET …/revisions/{id}/file` streams the file (`LocalPathContent`) with `Cache-Control: private, no-store` and
  `nosniff`; PDF and pictures are `inline`, DXF, DWG and IFC an `application/octet-stream` attachment. The page fetches it with the
  dashboard token (`apiBlob`) and hands the bytes to the viewer.

## The viewer (`app/drawing-viewer.js`)

A self-contained module (an IIFE exposing `window.DrawingViewer`, [dashboard-frontend.md](dashboard-frontend.md)) that knows
nothing about projects: `open(host, { format, load, t, alive })` draws the toolbar and the stage and picks an engine.
`app/drawings.js` is the tab, its drawers and the upload form (XHR, for the progress bar).

| Format | 2D | 3D |
|---|---|---|
| PDF | pdf.js, one page at a time, re-rendered for the zoom (capped at 8192 px) | — |
| PNG, JPEG | the picture, pan and zoom | — |
| DXF | dxf-viewer (layers panel, text in the file's code page) | built from the parsed file; "flat" note when it has no heights |
| IFC | the chosen storey seen from above, cut 1.2 m over its floor | web-ifc; one storey or all |
| DWG | not shown: download it | — |

Decisions and gotchas:

- **DWG is stored, not shown.** Reading it needs the ODA's licensed SDK or LibreDWG, which is GPL; neither fits. The hint says to
  save it as DXF (or PDF) from the CAD program.
- **The DXF's 3D is ours.** dxf-viewer draws 2D only, so `retainParsedDxf` keeps its parse and `dxfGeometry()` builds lines, faces
  and points from it: entity OCS through the arbitrary axis algorithm, polylines with bulges, 3D polylines and polyface meshes,
  circles, arcs, ellipses, splines, 3DFACE, SOLID, POINT and block inserts (8 deep, BYBLOCK and layer-0 inheritance). Text isn't
  drawn in 3D. The drawing's origin is subtracted: survey coordinates in the hundreds of thousands lose precision in float32.
- **dxf-viewer styles the element it gets** (inline `display` and `position`), which defeats `hidden`: it gets a `.dview__fill`
  of its own inside the stage's box. Same lesson for the toolbar: the controls a file doesn't use carry `hidden`, and
  `.dview [hidden] { display: none; }` keeps it winning over `display: flex` rules.
- **An IFC storey's floor** is the median of the lowest point of its walls and columns, not the storey's `Elevation`, which
  programs fill inconsistently. Elements reach their storey through `IfcRelContainedInSpatialStructure` or, for parts of a stair or
  roof, `IfcRelAggregates`. Spaces and openings are skipped. Geometry is merged per storey and colour, and edges are drawn unless
  the model has over 1.5 M triangles. The first storey shown is the busiest one.
- **Storey names**: the `Name` ("Piso 0", "00"), with the `LongName` beside it when it adds something; a long name that looks like
  an internal id (some programs write one there) is left out. IFC strings are decoded (`\X2\00E7\X0\` is ç).
- **pdf.js 6**: the document has no `destroy()`; the loading task does, and it is what releases the worker.
- **Colours** come from the theme's `--surface` and `--ink` when the viewer opens; a theme switched while it is open shows after
  reopening it. A PDF page or a picture is paper (`--doc-page`) in either theme.
- **The viewer lets go of its canvases** (WebGL contexts are scarce) when its drawer is closed or replaced: `alive()` is polled
  every second, since the drawers don't announce it.

## The libraries (`/app/vendor/`)

three.js, dxf-viewer, web-ifc (its WASM) and pdf.js are **vendored**, not fetched from a CDN, and **loaded only when a drawing
opens** (dynamic `import()` of ES modules). `scripts/drawing-vendor/` pins their versions and builds them with esbuild into
`src/main/resources/vendor/` (`npm install && npm run build`), writing `THIRD-PARTY-NOTICES.txt` beside them: three.js is MIT,
dxf-viewer and web-ifc MPL-2.0 (used unmodified), pdf.js Apache-2.0, the Noto Sans fonts OFL. **three.js is pinned to the version
dxf-viewer accepts**, or dxf-viewer bundles a second copy (it did: 1.3 MB instead of 750 KB).

`VendorAssets` serves `GET /app/vendor/{asset}` without sign-in (they are public libraries): only `.js`, `.mjs`, `.wasm` and
`.woff`, one path segment, read once into memory with a gzipped copy and a SHA-256 ETag (`Cache-Control: public, no-cache`, `304`
on a match). Sizes before gzip: web-ifc's module about 3.5 MB and its WASM 1.7 MB, pdf.js's worker 1.2 MB, dxf-viewer 750 KB,
three.js 750 KB.

## Not built

Measuring (a calibrated scale, lengths, areas), pins on a drawing (a snag, a non-conformity, a photo), comparing two revisions,
showing drawings on the client's page, events for agents, reading a DWG, and extracting areas, counts or rooms from a file.
