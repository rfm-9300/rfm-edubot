/* The project Drawings viewer (/app → Projects → a project → Drawings → a drawing): shows one drawing's file inside the
   box the page gives it. A PDF or a picture is a sheet to pan and zoom; a DXF is drawn in two dimensions with its text,
   hatches and layers, and in three when it has heights (a site survey); an IFC model is a plan per storey, cut above
   its floor, and a model to turn around. It knows nothing about projects: drawings.js hands it the format, a function
   that fetches the file's bytes, the catalog's words and a way to tell it is still on screen.
   The libraries are large, so they load from /app/vendor/ only when a drawing of their kind opens
   (scripts/drawing-vendor builds them): three.js, dxf-viewer, web-ifc with its WebAssembly, pdf.js. */
(function () {
  const VENDOR = '/app/vendor/';
  const FONTS = [`${VENDOR}noto-sans-latin.woff`, `${VENDOR}noto-sans-latin-ext.woff`];
  /** The views each format has: a DWG has none, the page offers its download instead. */
  const MODES = { PDF: ['2d'], PNG: ['2d'], JPEG: ['2d'], DXF: ['2d', '3d'], IFC: ['2d', '3d'] };
  /** How far above a storey's floor its plan is cut, in metres, as a drawn plan is. */
  const PLAN_CUT = 1.2;
  /** A PDF page's canvas never grows past this many pixels a side, however far it is zoomed. */
  const MAX_CANVAS = 8192;
  /** Blocks inside blocks are followed this deep, and a 3D drawing stops at this many line segments. */
  const MAX_INSERT_DEPTH = 8;
  const MAX_SEGMENTS = 3_000_000;
  /** Above this many triangles a model is drawn without its edges, which would cost more than they show. */
  const MAX_EDGE_TRIANGLES = 1_500_000;
  const MIN_ZOOM = 0.02;
  const MAX_ZOOM = 64;

  const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  const clamp = (v, lo, hi) => Math.min(hi, Math.max(lo, v));
  const nextFrame = () => new Promise(resolve => requestAnimationFrame(() => setTimeout(resolve, 0)));

  /** A colour of the page's theme, as the browser resolves it (`rgb(…)`), for the canvases to match the page. */
  function themeColor(host, token) {
    const probe = document.createElement('span');
    probe.style.color = `var(${token})`;
    probe.hidden = true;
    host.appendChild(probe);
    const value = getComputedStyle(probe).color;
    probe.remove();
    return value;
  }

  // ── Pan and zoom over a flat sheet (a PDF page, a picture) ───────────────────────────────────────

  /**
   * Moves [surface] inside [stage] with a CSS transform: the wheel and a pinch zoom around the pointer, a drag pans, a
   * double click zooms in. [onChange] runs after each move, with the zoom.
   */
  function panZoom(stage, surface, onChange) {
    let k = 1;
    let x = 0;
    let y = 0;
    let w = 1;
    let h = 1;
    const pointers = new Map();
    let last = null;
    const apply = () => {
      surface.style.transform = `translate(${x}px, ${y}px) scale(${k})`;
      onChange?.(k);
    };
    const local = e => {
      const r = stage.getBoundingClientRect();
      return { x: e.clientX - r.left, y: e.clientY - r.top };
    };
    const zoomAt = (factor, px, py) => {
      const next = clamp(k * factor, MIN_ZOOM, MAX_ZOOM);
      x = px - ((px - x) * next) / k;
      y = py - ((py - y) * next) / k;
      k = next;
      apply();
    };
    const fit = () => {
      const r = stage.getBoundingClientRect();
      if (!r.width || !r.height) return;
      k = Math.min(r.width / w, r.height / h) * 0.96;
      x = (r.width - w * k) / 2;
      y = (r.height - h * k) / 2;
      apply();
    };
    const gesture = () => {
      const [a, b] = [...pointers.values()];
      return b ? { cx: (a.x + b.x) / 2, cy: (a.y + b.y) / 2, d: Math.hypot(a.x - b.x, a.y - b.y) } : { cx: a.x, cy: a.y, d: 0 };
    };
    const onWheel = e => {
      e.preventDefault();
      const p = local(e);
      zoomAt(Math.exp(-e.deltaY * (e.deltaMode === 1 ? 0.05 : 0.0015)), p.x, p.y);
    };
    const onDown = e => {
      if (e.button !== 0 && e.pointerType === 'mouse') return;
      stage.setPointerCapture(e.pointerId);
      pointers.set(e.pointerId, local(e));
      last = gesture();
      stage.classList.add('is-grabbing');
    };
    const onMove = e => {
      if (!pointers.has(e.pointerId)) return;
      pointers.set(e.pointerId, local(e));
      const now = gesture();
      x += now.cx - last.cx;
      y += now.cy - last.cy;
      if (now.d && last.d) zoomAt(now.d / last.d, now.cx, now.cy);
      else apply();
      last = now;
    };
    const onUp = e => {
      pointers.delete(e.pointerId);
      last = pointers.size ? gesture() : null;
      if (!pointers.size) stage.classList.remove('is-grabbing');
    };
    const onDouble = e => { const p = local(e); zoomAt(2, p.x, p.y); };
    stage.addEventListener('wheel', onWheel, { passive: false });
    stage.addEventListener('pointerdown', onDown);
    stage.addEventListener('pointermove', onMove);
    stage.addEventListener('pointerup', onUp);
    stage.addEventListener('pointercancel', onUp);
    stage.addEventListener('dblclick', onDouble);
    return {
      size(width, height) { w = width; h = height; },
      fit,
      zoom(factor) { const r = stage.getBoundingClientRect(); zoomAt(factor, r.width / 2, r.height / 2); },
      get zoomLevel() { return k; },
      destroy() {
        stage.removeEventListener('wheel', onWheel);
        stage.removeEventListener('pointerdown', onDown);
        stage.removeEventListener('pointermove', onMove);
        stage.removeEventListener('pointerup', onUp);
        stage.removeEventListener('pointercancel', onUp);
        stage.removeEventListener('dblclick', onDouble);
      },
    };
  }

  // ── A picture ────────────────────────────────────────────────────────────────────────────────────

  async function pictureEngine(view, bytes) {
    const surface = view.surface();
    const url = URL.createObjectURL(new Blob([bytes]));
    const img = new Image();
    img.alt = '';
    img.draggable = false;
    img.src = url;
    await img.decode();
    surface.appendChild(img);
    img.style.width = `${img.naturalWidth}px`;
    img.style.height = `${img.naturalHeight}px`;
    const pz = panZoom(view.stage, surface);
    pz.size(img.naturalWidth, img.naturalHeight);
    pz.fit();
    return {
      fit: pz.fit,
      zoom: f => pz.zoom(f),
      destroy() { pz.destroy(); URL.revokeObjectURL(url); },
    };
  }

  // ── A PDF ────────────────────────────────────────────────────────────────────────────────────────

  async function pdfEngine(view, bytes) {
    const pdfjs = await import(`${VENDOR}pdf.mjs`);
    pdfjs.GlobalWorkerOptions.workerSrc = `${VENDOR}pdf.worker.mjs`;
    // The loading task, not the document, lets go of the worker and the file (pdf.js 6).
    const loading = pdfjs.getDocument({ data: new Uint8Array(bytes), isEvalSupported: false });
    const doc = await loading.promise;
    const surface = view.surface();
    const canvas = document.createElement('canvas');
    surface.appendChild(canvas);
    let page = null;
    let number = 1;
    let rendered = 0;
    let task = null;
    let timer = 0;
    // Draws the page sharp enough for the zoom it is seen at, within MAX_CANVAS.
    const draw = async zoom => {
      if (!page) return;
      const base = page.getViewport({ scale: 1 });
      const scale = Math.min((window.devicePixelRatio || 1) * Math.max(1, zoom), MAX_CANVAS / Math.max(base.width, base.height));
      if (Math.abs(scale - rendered) / scale < 0.25) return;
      rendered = scale;
      task?.cancel();
      const viewport = page.getViewport({ scale });
      const next = document.createElement('canvas');
      next.width = Math.ceil(viewport.width);
      next.height = Math.ceil(viewport.height);
      task = page.render({ canvas: next, canvasContext: next.getContext('2d'), viewport });
      try { await task.promise; } catch { return; }
      canvas.width = next.width;
      canvas.height = next.height;
      canvas.getContext('2d').drawImage(next, 0, 0);
    };
    const pz = panZoom(view.stage, surface, zoom => { clearTimeout(timer); timer = setTimeout(() => draw(zoom), 200); });
    const show = async n => {
      number = clamp(n, 1, doc.numPages);
      page = await doc.getPage(number);
      const base = page.getViewport({ scale: 1 });
      canvas.style.width = `${base.width}px`;
      canvas.style.height = `${base.height}px`;
      rendered = 0;
      pz.size(base.width, base.height);
      pz.fit();
      await draw(pz.zoomLevel);
      view.pages(number, doc.numPages);
    };
    view.onPage(delta => show(number + delta));
    await show(1);
    return {
      fit: pz.fit,
      zoom: f => pz.zoom(f),
      destroy() { clearTimeout(timer); task?.cancel(); pz.destroy(); loading.destroy(); },
    };
  }

  // ── A three.js scene, for a DXF in three dimensions and an IFC model ─────────────────────────────

  /**
   * A canvas with a renderer, the two cameras and their controls, drawn only when something moved. In 2D the camera
   * looks straight down (north up) and a drag pans; in 3D it turns around the model.
   */
  function threeScene(view, THREE, OrbitControls) {
    const box = view.canvasBox();
    const renderer = new THREE.WebGLRenderer({ antialias: true });
    renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
    box.appendChild(renderer.domElement);
    const scene = new THREE.Scene();
    scene.background = new THREE.Color(view.colors.surface);
    scene.add(new THREE.HemisphereLight(0xffffff, 0x8a8f99, 2.2));
    const sun = new THREE.DirectionalLight(0xffffff, 1.6);
    sun.position.set(0.6, 1, 0.4);
    scene.add(sun);
    const persp = new THREE.PerspectiveCamera(45, 1, 0.05, 1e7);
    const ortho = new THREE.OrthographicCamera(-1, 1, 1, -1, -1e7, 1e7);
    let camera = persp;
    let controls = null;
    let mode = '3d';
    let frame = 0;
    const render = () => {
      if (frame) return;
      frame = requestAnimationFrame(() => { frame = 0; renderer.render(scene, camera); });
    };
    const resize = () => {
      const w = box.clientWidth;
      const h = box.clientHeight;
      if (!w || !h) return;
      renderer.setSize(w, h, false);
      persp.aspect = w / h;
      persp.updateProjectionMatrix();
      const half = (ortho.top - ortho.bottom) / 2;
      ortho.left = -half * (w / h);
      ortho.right = half * (w / h);
      ortho.updateProjectionMatrix();
      render();
    };
    const observer = new ResizeObserver(resize);
    observer.observe(box);
    const control = () => {
      controls?.dispose();
      controls = new OrbitControls(camera, renderer.domElement);
      controls.addEventListener('change', render);
      controls.zoomToCursor = true;
      if (mode === '2d') {
        controls.enableRotate = false;
        controls.screenSpacePanning = true;
        controls.mouseButtons = { LEFT: THREE.MOUSE.PAN, MIDDLE: THREE.MOUSE.DOLLY, RIGHT: THREE.MOUSE.PAN };
        controls.touches = { ONE: THREE.TOUCH.PAN, TWO: THREE.TOUCH.DOLLY_PAN };
      }
    };
    /** Frames [bounds] (a Box3) in the current mode. */
    const fit = bounds => {
      if (!bounds || bounds.isEmpty()) return;
      const c = bounds.getCenter(new THREE.Vector3());
      const s = bounds.getSize(new THREE.Vector3());
      const aspect = persp.aspect || 1;
      if (mode === '2d') {
        const half = Math.max(s.z / 2, s.x / 2 / aspect, 0.5) * 1.08;
        Object.assign(ortho, { left: -half * aspect, right: half * aspect, top: half, bottom: -half, zoom: 1 });
        ortho.up.set(0, 0, -1);
        ortho.position.set(c.x, bounds.max.y + Math.max(s.y, 1) * 2 + 10, c.z);
        ortho.lookAt(c.x, c.y, c.z);
        ortho.updateProjectionMatrix();
        controls.target.set(c.x, bounds.min.y, c.z);
      } else {
        const radius = Math.max(s.length() / 2, 0.5);
        const distance = radius / Math.sin((persp.fov * Math.PI) / 360);
        persp.near = distance / 1000;
        persp.far = distance * 100;
        persp.updateProjectionMatrix();
        persp.up.set(0, 1, 0);
        persp.position.copy(c).add(new THREE.Vector3(0.9, 0.7, 1.1).normalize().multiplyScalar(distance));
        controls.target.copy(c);
      }
      controls.update();
      render();
    };
    resize();
    control();
    return {
      THREE,
      scene,
      renderer,
      render,
      fit,
      setMode(next) {
        mode = next;
        camera = next === '2d' ? ortho : persp;
        control();
      },
      zoom(factor) {
        if (mode === '2d') {
          ortho.zoom = clamp(ortho.zoom * factor, MIN_ZOOM, MAX_ZOOM * 100);
          ortho.updateProjectionMatrix();
        } else {
          camera.position.lerp(controls.target, 1 - 1 / factor);
        }
        controls.update();
        render();
      },
      show(on) { box.hidden = !on; if (on) resize(); },
      destroy() {
        cancelAnimationFrame(frame);
        observer.disconnect();
        controls?.dispose();
        scene.traverse(o => {
          o.geometry?.dispose();
          [].concat(o.material || []).forEach(m => m.dispose());
        });
        renderer.dispose();
        renderer.forceContextLoss();
        box.remove();
      },
    };
  }

  // ── A DXF ────────────────────────────────────────────────────────────────────────────────────────

  /** The text encoding of a DXF: before AutoCAD 2007 its strings are in the drawing's code page, since then in UTF-8. */
  function dxfEncoding(bytes) {
    const head = new TextDecoder('latin1').decode(new Uint8Array(bytes, 0, Math.min(bytes.byteLength, 65536)));
    const value = name => head.match(new RegExp(`\\$${name}\\s*\\r?\\n\\s*\\d+\\s*\\r?\\n\\s*([^\\r\\n]+)`))?.[1]?.trim();
    const version = Number((value('ACADVER') || '').replace(/^AC/, '')) || 0;
    if (version >= 1021) return 'utf-8';
    const page = (value('DWGCODEPAGE') || '').match(/(\d{3,4})$/)?.[1];
    return page ? `windows-${page}` : 'windows-1252';
  }

  /** The arbitrary axis algorithm: the matrix that takes an entity's own coordinates (its OCS) to the drawing's. */
  function ocsMatrix(THREE, n) {
    if (!n || (Math.abs(n.x) < 1e-9 && Math.abs(n.y) < 1e-9 && n.z > 0)) return null;
    const z = new THREE.Vector3(n.x, n.y, n.z).normalize();
    const ax = Math.abs(z.x) < 1 / 64 && Math.abs(z.y) < 1 / 64
      ? new THREE.Vector3(0, 1, 0).cross(z).normalize()
      : new THREE.Vector3(0, 0, 1).cross(z).normalize();
    const ay = z.clone().cross(ax).normalize();
    return new THREE.Matrix4().makeBasis(ax, ay, z);
  }

  /**
   * The lines, faces and points of a parsed DXF, in the drawing's coordinates less [origin], one bucket per layer:
   * line segments (with the colour of each), triangles and points. Text, dimensions and hatches are left to the 2D view.
   */
  function dxfGeometry(THREE, dxf, origin) {
    const layers = dxf.tables?.layer?.layers || {};
    const buckets = new Map();
    let segments = 0;
    let minZ = Infinity;
    let maxZ = -Infinity;
    const bucket = layer => {
      let b = buckets.get(layer);
      if (!b) buckets.set(layer, b = { lines: [], lineColors: [], faces: [], faceColors: [], points: [], pointColors: [] });
      return b;
    };
    const v = new THREE.Vector3();
    const rgb = c => [((c >> 16) & 255) / 255, ((c >> 8) & 255) / 255, (c & 255) / 255];
    const put = (arr, colors, m, p, color) => {
      v.set(p.x || 0, p.y || 0, p.z || 0).applyMatrix4(m);
      arr.push(v.x - origin.x, v.y - origin.y, v.z);
      colors.push(...color);
      if (v.z < minZ) minZ = v.z;
      if (v.z > maxZ) maxZ = v.z;
    };
    const segment = (b, m, a, c, color) => {
      if (segments >= MAX_SEGMENTS) return;
      segments += 1;
      put(b.lines, b.lineColors, m, a, color);
      put(b.lines, b.lineColors, m, c, color);
    };
    const path = (b, m, pts, closed, color) => {
      for (let i = 1; i < pts.length; i++) segment(b, m, pts[i - 1], pts[i], color);
      if (closed && pts.length > 2) segment(b, m, pts[pts.length - 1], pts[0], color);
    };
    const arcPoints = (cx, cy, z, r, a0, a1) => {
      let sweep = a1 - a0;
      while (sweep <= 0) sweep += Math.PI * 2;
      const steps = Math.max(8, Math.ceil(sweep / (Math.PI / 32)));
      return Array.from({ length: steps + 1 }, (_, i) => ({ x: cx + r * Math.cos(a0 + (sweep * i) / steps), y: cy + r * Math.sin(a0 + (sweep * i) / steps), z }));
    };
    // A polyline's points, with each bulge (an arc between two vertices) drawn as short segments.
    const bulged = (verts, closed, z) => {
      const out = [];
      const n = verts.length;
      for (let i = 0; i < n; i++) {
        const a = verts[i];
        out.push({ x: a.x, y: a.y, z: a.z ?? z });
        const b = verts[(i + 1) % n];
        if (!a.bulge || (i === n - 1 && !closed)) continue;
        const angle = 4 * Math.atan(a.bulge);
        const chord = Math.hypot(b.x - a.x, b.y - a.y);
        if (!chord) continue;
        const r = chord / (2 * Math.sin(angle / 2));
        const mx = (a.x + b.x) / 2;
        const my = (a.y + b.y) / 2;
        const sagitta = r * Math.cos(angle / 2);
        const nx = -(b.y - a.y) / chord;
        const ny = (b.x - a.x) / chord;
        const cx = mx + nx * sagitta;
        const cy = my + ny * sagitta;
        const a0 = Math.atan2(a.y - cy, a.x - cx);
        const steps = Math.max(4, Math.ceil(Math.abs(angle) / (Math.PI / 32)));
        for (let s = 1; s < steps; s++) {
          const t = a0 + (angle * s) / steps;
          out.push({ x: cx + Math.abs(r) * Math.cos(t), y: cy + Math.abs(r) * Math.sin(t), z: a.z ?? z });
        }
      }
      return out;
    };
    const face = (b, m, pts, color) => {
      const [a, c, d, e] = pts;
      put(b.faces, b.faceColors, m, a, color); put(b.faces, b.faceColors, m, c, color); put(b.faces, b.faceColors, m, d, color);
      if (e && (e.x !== d.x || e.y !== d.y || (e.z || 0) !== (d.z || 0))) {
        put(b.faces, b.faceColors, m, a, color); put(b.faces, b.faceColors, m, d, color); put(b.faces, b.faceColors, m, e, color);
      }
    };
    const walk = (entities, matrix, depth, parentLayer, parentColor) => {
      for (const e of entities || []) {
        const layer = e.layer === '0' && parentLayer ? parentLayer : (e.layer ?? '0');
        const layerColor = layers[layer]?.color ?? 0xffffff;
        const raw = e.colorIndex === 0 ? parentColor : (e.colorIndex === 256 || e.color === undefined ? layerColor : e.color);
        const color = rgb(raw ?? layerColor);
        const b = bucket(layer);
        const ocs = ocsMatrix(THREE, e.extrusionDirection);
        const m = ocs ? matrix.clone().multiply(ocs) : matrix;
        switch (e.type) {
          case 'LINE':
            if (e.vertices?.length === 2) segment(b, matrix, e.vertices[0], e.vertices[1], color);
            break;
          case 'LWPOLYLINE':
            path(b, m, bulged(e.vertices || [], e.shape, e.elevation || 0), e.shape, color);
            break;
          case 'POLYLINE': {
            // A polyface mesh lists its points, then its faces as records that point at them (1-based, negative when an edge is hidden).
            const verts = (e.vertices || []).filter(p => !p.faces);
            if (e.isPolyfaceMesh) {
              const corners = (e.vertices || []).filter(p => p.faces);
              const points = verts;
              corners.forEach(f => {
                const pts = f.faces.filter(i => i).map(i => points[Math.abs(i) - 1]).filter(Boolean);
                if (pts.length >= 3) { face(b, matrix, pts, color); path(b, matrix, pts, true, color); }
              });
            } else {
              path(b, e.is3dPolyline ? matrix : m, e.is3dPolyline ? verts : bulged(verts, e.shape, e.elevation || 0), e.shape, color);
            }
            break;
          }
          case 'CIRCLE':
          case 'ARC': {
            const c = e.center || {};
            const a0 = e.type === 'ARC' ? e.startAngle : 0;
            const a1 = e.type === 'ARC' ? e.endAngle : Math.PI * 2;
            path(b, m, arcPoints(c.x || 0, c.y || 0, c.z || 0, e.radius || 0, a0, a1), false, color);
            break;
          }
          case 'ELLIPSE': {
            const c = e.center || {};
            const major = e.majorAxisEndPoint || { x: 1, y: 0, z: 0 };
            const n = e.extrusionDirection || { x: 0, y: 0, z: 1 };
            const minor = new THREE.Vector3(n.x, n.y, n.z).cross(new THREE.Vector3(major.x, major.y, major.z || 0)).multiplyScalar(e.axisRatio || 1);
            let sweep = (e.endAngle ?? Math.PI * 2) - (e.startAngle || 0);
            while (sweep <= 0) sweep += Math.PI * 2;
            const steps = Math.max(16, Math.ceil(sweep / (Math.PI / 32)));
            const pts = Array.from({ length: steps + 1 }, (_, i) => {
              const t = (e.startAngle || 0) + (sweep * i) / steps;
              return { x: c.x + major.x * Math.cos(t) + minor.x * Math.sin(t), y: c.y + major.y * Math.cos(t) + minor.y * Math.sin(t), z: (c.z || 0) + (major.z || 0) * Math.cos(t) + minor.z * Math.sin(t) };
            });
            path(b, matrix, pts, false, color);
            break;
          }
          case 'SPLINE':
            path(b, matrix, e.fitPoints?.length ? e.fitPoints : (e.controlPoints || []), e.closed, color);
            break;
          case '3DFACE':
            if (e.vertices?.length >= 3) { face(b, matrix, e.vertices, color); path(b, matrix, e.vertices, true, color); }
            break;
          case 'SOLID':
            if (e.points?.length >= 3) face(b, m, [e.points[0], e.points[1], e.points[3] || e.points[2], e.points[2]], color);
            break;
          case 'POINT':
            if (e.position) put(b.points, b.pointColors, matrix, e.position, color);
            break;
          case 'INSERT': {
            const block = dxf.blocks?.[e.name];
            if (!block || depth >= MAX_INSERT_DEPTH) break;
            const p = e.position || {};
            const base = block.position || {};
            const local = new THREE.Matrix4()
              .makeTranslation(p.x || 0, p.y || 0, p.z || 0)
              .multiply(new THREE.Matrix4().makeRotationZ(((e.rotation || 0) * Math.PI) / 180))
              .multiply(new THREE.Matrix4().makeScale(e.xScale ?? 1, e.yScale ?? 1, e.zScale ?? 1))
              .multiply(new THREE.Matrix4().makeTranslation(-(base.x || 0), -(base.y || 0), -(base.z || 0)));
            walk(block.entities, m.clone().multiply(local), depth + 1, layer, raw);
            break;
          }
          default:
            break;
        }
      }
    };
    walk(dxf.entities, new THREE.Matrix4(), 0, null, null);
    return { buckets, flat: !(maxZ - minZ > 1e-6), clipped: segments >= MAX_SEGMENTS };
  }

  async function dxfEngine(view, bytes) {
    const { DxfViewer, Color } = await import(`${VENDOR}dxf.js`);
    const box = view.canvasBox();
    // The library styles the element it is given (display, position), which would undo `hidden`: it gets one of its own inside.
    const inner = document.createElement('div');
    inner.className = 'dview__fill';
    box.appendChild(inner);
    const viewer = new DxfViewer(inner, {
      autoResize: true,
      clearColor: new Color(view.colors.surface),
      colorCorrection: true,
      retainParsedDxf: true,
      fileEncoding: dxfEncoding(bytes),
    });
    const url = URL.createObjectURL(new Blob([bytes]));
    try {
      await viewer.Load({ url, fonts: FONTS, progressCbk: phase => view.status(view.t(phase === 'font' ? 'viewer.fonts' : 'viewer.reading')) });
    } finally {
      URL.revokeObjectURL(url);
    }
    const fit2d = () => {
      const b = viewer.GetBounds();
      const o = viewer.GetOrigin();
      if (b) viewer.FitView(b.minX - o.x, b.maxX - o.x, b.minY - o.y, b.maxY - o.y);
    };
    let three = null;
    let groups = new Map();
    let bounds = null;
    let mode = '2d';
    const hidden = new Set();
    const build3d = async () => {
      view.status(view.t('viewer.building'));
      await nextFrame();
      const lib = await import(`${VENDOR}three.js`);
      const THREE = lib;
      three = threeScene(view, THREE, lib.OrbitControls);
      const geometry = dxfGeometry(THREE, viewer.parsedDxf || {}, viewer.GetOrigin() || { x: 0, y: 0 });
      const root = new THREE.Group();
      // A DXF has Z up; the scene has Y up.
      root.rotation.x = -Math.PI / 2;
      for (const [layer, b] of geometry.buckets) {
        const group = new THREE.Group();
        if (b.lines.length) {
          const g = new THREE.BufferGeometry();
          g.setAttribute('position', new THREE.Float32BufferAttribute(b.lines, 3));
          g.setAttribute('color', new THREE.Float32BufferAttribute(b.lineColors, 3));
          group.add(new THREE.LineSegments(g, new THREE.LineBasicMaterial({ vertexColors: true })));
        }
        if (b.faces.length) {
          const g = new THREE.BufferGeometry();
          g.setAttribute('position', new THREE.Float32BufferAttribute(b.faces, 3));
          g.setAttribute('color', new THREE.Float32BufferAttribute(b.faceColors, 3));
          g.computeVertexNormals();
          group.add(new THREE.Mesh(g, new THREE.MeshLambertMaterial({ vertexColors: true, side: THREE.DoubleSide, polygonOffset: true, polygonOffsetFactor: 1, polygonOffsetUnits: 1 })));
        }
        if (b.points.length) {
          const g = new THREE.BufferGeometry();
          g.setAttribute('position', new THREE.Float32BufferAttribute(b.points, 3));
          g.setAttribute('color', new THREE.Float32BufferAttribute(b.pointColors, 3));
          group.add(new THREE.Points(g, new THREE.PointsMaterial({ vertexColors: true, size: 3, sizeAttenuation: false })));
        }
        group.visible = !hidden.has(layer);
        groups.set(layer, group);
        root.add(group);
      }
      three.scene.add(root);
      root.updateMatrixWorld(true);
      bounds = new THREE.Box3().setFromObject(root);
      three.setMode('3d');
      three.fit(bounds);
      view.status(geometry.flat ? view.t('viewer.flat') : (geometry.clipped ? view.t('viewer.clipped') : ''), !geometry.flat && !geometry.clipped);
    };
    view.layers(viewer.GetLayers(true).map(l => ({ name: l.name, label: l.displayName || l.name, color: l.color })), (name, on) => {
      viewer.ShowLayer(name, on);
      if (on) hidden.delete(name); else hidden.add(name);
      const group = groups.get(name);
      if (group) { group.visible = on; three.render(); }
    });
    return {
      async setMode(next) {
        mode = next;
        box.hidden = next !== '2d';
        if (next === '3d' && !three) await build3d();
        else if (next === '2d') view.status('');
        three?.show(next === '3d');
        if (next === '3d') three.render();
      },
      fit() { if (mode === '2d') fit2d(); else three?.fit(bounds); },
      zoom(f) {
        if (mode === '3d') return three?.zoom(f);
        const camera = viewer.GetCamera();
        camera.zoom = clamp(camera.zoom * f, MIN_ZOOM, MAX_ZOOM * 100);
        camera.updateProjectionMatrix();
        viewer.Render();
      },
      destroy() { three?.destroy(); viewer.Destroy(); groups = new Map(); },
    };
  }

  // ── An IFC model ─────────────────────────────────────────────────────────────────────────────────

  /** An IFC string as written in the file (`\X2\00E7\X0\` for ç), as text. */
  /** A storey's name as people know it: its Name ("Piso 0", "00"), with the long name beside it when that says more.
      Some programs put an internal id in the long name, which is left out. */
  function storeyName(name, long) {
    const looksLikeId = v => /[0-9A-F]{8}-[0-9A-F]{4}-|\d{6,}/i.test(v);
    if (!long || long === name || looksLikeId(long)) return name || (long && !looksLikeId(long) ? long : '');
    return name ? `${name} · ${long}` : long;
  }

  function ifcText(raw) {
    if (typeof raw !== 'string') return '';
    return raw
      .replace(/\\X2\\([0-9A-F]+)\\X0\\/gi, (_, hex) => String.fromCharCode(...hex.match(/.{4}/g).map(h => parseInt(h, 16))))
      .replace(/\\X\\([0-9A-F]{2})/gi, (_, hex) => String.fromCharCode(parseInt(hex, 16)))
      .replace(/\\S\\(.)/g, (_, c) => String.fromCharCode(c.charCodeAt(0) + 128));
  }

  /** A typed array that grows as it is filled. */
  function grower(Type) {
    let data = new Type(1 << 16);
    let length = 0;
    return {
      reserve(n) {
        if (length + n <= data.length) return;
        let size = data.length * 2;
        while (size < length + n) size *= 2;
        const next = new Type(size);
        next.set(data.subarray(0, length));
        data = next;
      },
      push(value) { data[length++] = value; },
      get length() { return length; },
      done() { return data.slice(0, length); },
    };
  }

  async function ifcEngine(view, bytes) {
    const ifc = await import(`${VENDOR}ifc.js`);
    const lib = await import(`${VENDOR}three.js`);
    const THREE = lib;
    view.status(view.t('viewer.reading'));
    await nextFrame();
    const api = new ifc.IfcAPI();
    api.SetWasmPath(VENDOR, true);
    await api.Init(undefined, true);
    const model = api.OpenModel(new Uint8Array(bytes), { COORDINATE_TO_ORIGIN: true });
    const ids = type => { const v = api.GetLineIDsWithType(model, type); return Array.from({ length: v.size() }, (_, i) => v.get(i)); };

    // Which storey each element is on: contained in it, or part of something (a stair, a roof) that is.
    const storeys = ids(ifc.IFCBUILDINGSTOREY).map(id => {
      const line = api.GetLine(model, id);
      return { id, name: storeyName(ifcText(line.Name?.value), ifcText(line.LongName?.value)) || `#${id}`, elevation: line.Elevation?.value ?? null };
    });
    const storeyIds = new Set(storeys.map(s => s.id));
    const parentOf = new Map();
    ids(ifc.IFCRELCONTAINEDINSPATIALSTRUCTURE).forEach(rel => {
      const line = api.GetLine(model, rel);
      (line.RelatedElements || []).forEach(e => parentOf.set(e.value, line.RelatingStructure?.value));
    });
    ids(ifc.IFCRELAGGREGATES).forEach(rel => {
      const line = api.GetLine(model, rel);
      (line.RelatedObjects || []).forEach(e => { if (!parentOf.has(e.value)) parentOf.set(e.value, line.RelatingObject?.value); });
    });
    const storeyOf = id => {
      for (let at = id, hops = 0; at != null && hops < 24; at = parentOf.get(at), hops++) if (storeyIds.has(at)) return at;
      return null;
    };

    view.status(view.t('viewer.building'));
    await nextFrame();
    const skip = new Set([ifc.IFCSPACE, ifc.IFCOPENINGELEMENT]);
    const standing = new Set([ifc.IFCWALL, ifc.IFCWALLSTANDARDCASE, ifc.IFCCOLUMN]);
    const buckets = new Map();
    const floors = new Map();
    let triangles = 0;
    api.StreamAllMeshes(model, mesh => {
      const type = api.GetLineType(model, mesh.expressID);
      if (skip.has(type)) return;
      const storey = storeyOf(mesh.expressID);
      let low = Infinity;
      for (let i = 0; i < mesh.geometries.size(); i++) {
        const placed = mesh.geometries.get(i);
        const geometry = api.GetGeometry(model, placed.geometryExpressID);
        const verts = api.GetVertexArray(geometry.GetVertexData(), geometry.GetVertexDataSize());
        const index = api.GetIndexArray(geometry.GetIndexData(), geometry.GetIndexDataSize());
        const c = placed.color;
        const key = `${storey}|${c.x.toFixed(3)}|${c.y.toFixed(3)}|${c.z.toFixed(3)}|${c.w.toFixed(3)}`;
        let b = buckets.get(key);
        if (!b) buckets.set(key, b = { storey, color: c, pos: grower(Float32Array), nor: grower(Float32Array), idx: grower(Uint32Array) });
        const m = placed.flatTransformation;
        const base = b.pos.length / 3;
        const count = verts.length / 6;
        b.pos.reserve(count * 3);
        b.nor.reserve(count * 3);
        for (let k = 0; k < verts.length; k += 6) {
          const x = verts[k], y = verts[k + 1], z = verts[k + 2];
          const px = m[0] * x + m[4] * y + m[8] * z + m[12];
          const py = m[1] * x + m[5] * y + m[9] * z + m[13];
          const pz = m[2] * x + m[6] * y + m[10] * z + m[14];
          b.pos.push(px); b.pos.push(py); b.pos.push(pz);
          if (py < low) low = py;
          const nx = verts[k + 3], ny = verts[k + 4], nz = verts[k + 5];
          b.nor.push(m[0] * nx + m[4] * ny + m[8] * nz);
          b.nor.push(m[1] * nx + m[5] * ny + m[9] * nz);
          b.nor.push(m[2] * nx + m[6] * ny + m[10] * nz);
        }
        b.idx.reserve(index.length);
        for (let k = 0; k < index.length; k++) b.idx.push(base + index[k]);
        triangles += index.length / 3;
        geometry.delete();
      }
      if (storey != null && Number.isFinite(low)) {
        const f = floors.get(storey) || { standing: [], all: [] };
        (standing.has(type) ? f.standing : f.all).push(low);
        floors.set(storey, f);
      }
    });
    api.CloseModel(model);
    api.Dispose();

    const three = threeScene(view, THREE, lib.OrbitControls);
    const ink = new THREE.Color(view.colors.ink);
    const edges = triangles <= MAX_EDGE_TRIANGLES;
    const groups = new Map();
    const groupOf = storey => {
      let g = groups.get(storey);
      if (!g) { g = new THREE.Group(); groups.set(storey, g); three.scene.add(g); }
      return g;
    };
    for (const b of buckets.values()) {
      if (!b.idx.length) continue;
      const g = new THREE.BufferGeometry();
      g.setAttribute('position', new THREE.BufferAttribute(b.pos.done(), 3));
      g.setAttribute('normal', new THREE.BufferAttribute(b.nor.done(), 3));
      g.setIndex(new THREE.BufferAttribute(b.idx.done(), 1));
      const glass = b.color.w < 0.99;
      const material = new THREE.MeshLambertMaterial({
        color: new THREE.Color(b.color.x, b.color.y, b.color.z),
        transparent: glass,
        opacity: b.color.w,
        depthWrite: !glass,
        side: THREE.DoubleSide,
        polygonOffset: true,
        polygonOffsetFactor: 1,
        polygonOffsetUnits: 1,
      });
      const group = groupOf(b.storey);
      group.add(new THREE.Mesh(g, material));
      if (edges && !glass) group.add(new THREE.LineSegments(new THREE.EdgesGeometry(g, 30), new THREE.LineBasicMaterial({ color: ink, transparent: true, opacity: 0.55 })));
    }
    if (!groups.size) throw Object.assign(new Error('empty'), { code: 'viewer.empty' });

    // A storey's floor: the middle of where its walls and columns start (a footing or a window sill doesn't move it).
    const median = list => { const s = [...list].sort((a, b) => a - b); return s.length ? s[Math.floor(s.length / 2)] : null; };
    const shown = storeys.filter(s => groups.has(s.id)).map(s => {
      const f = floors.get(s.id);
      const box = new THREE.Box3().setFromObject(groups.get(s.id));
      return { ...s, floor: median(f?.standing?.length ? f.standing : (f?.all || [])) ?? box.min.y, box };
    }).sort((a, b) => (a.elevation ?? a.floor) - (b.elevation ?? b.floor));
    const busiest = [...shown].sort((a, b) => groups.get(b.id).children.length - groups.get(a.id).children.length)[0];
    const all = new THREE.Box3();
    groups.forEach(g => all.expandByObject(g));
    let mode = '2d';
    let storey = busiest?.id ?? 'all';
    const apply = () => {
      const one = shown.find(s => s.id === storey);
      groups.forEach((g, id) => { g.visible = !one || id === one.id; });
      three.renderer.clippingPlanes = mode === '2d' && one ? [new THREE.Plane(new THREE.Vector3(0, -1, 0), one.floor + PLAN_CUT)] : [];
      three.setMode(mode);
      three.fit(one ? one.box : all);
    };
    view.storeys(shown.map(s => ({ id: String(s.id), label: s.name })), String(storey), id => {
      storey = id === 'all' ? 'all' : Number(id);
      apply();
    });
    view.status('');
    return {
      setMode(next) { mode = next; apply(); },
      fit() { const one = shown.find(s => s.id === storey); three.fit(one ? one.box : all); },
      zoom: f => three.zoom(f),
      destroy: () => three.destroy(),
    };
  }

  // ── The viewer ───────────────────────────────────────────────────────────────────────────────────

  /**
   * Shows a drawing in [host]. [format] is the file's (PDF, PNG, JPEG, DXF, IFC); [load] resolves with its bytes (an
   * ArrayBuffer); [t] gives the catalog's words (`viewer.*`); [alive] says whether the host is still on screen, and
   * once it isn't the viewer lets its canvases go. Returns { destroy }.
   */
  function open(host, { format, load, t, alive = () => host.isConnected }) {
    const modes = MODES[format] || [];
    host.innerHTML = `<div class="dview">
      <div class="dview__bar" role="toolbar" aria-label="${esc(t('viewer.toolbar'))}">
        <div class="chip-tabs dview__modes" role="tablist" data-dv-modes${modes.length > 1 ? '' : ' hidden'}>
          ${modes.map(m => `<button class="chip" type="button" role="tab" data-dv-mode="${m}">${esc(t(`viewer.mode.${m}`))}</button>`).join('')}
        </div>
        <label class="dview__field" data-dv-storey-wrap hidden><span>${esc(t('viewer.storey'))}</span><select class="sel" data-dv-storey></select></label>
        <div class="dview__pages" data-dv-pages hidden>
          <button class="btn btn--sm btn--ghost" type="button" data-dv-page="-1" aria-label="${esc(t('viewer.prevPage'))}">‹</button>
          <span class="dview__page mono" data-dv-page-label></span>
          <button class="btn btn--sm btn--ghost" type="button" data-dv-page="1" aria-label="${esc(t('viewer.nextPage'))}">›</button>
        </div>
        <button class="btn btn--sm btn--ghost" type="button" data-dv-layers aria-expanded="false" hidden>${esc(t('viewer.layers'))}</button>
        <span class="dview__spacer"></span>
        <button class="btn btn--sm btn--ghost" type="button" data-dv-zoom="0.8" aria-label="${esc(t('viewer.zoomOut'))}">−</button>
        <button class="btn btn--sm btn--ghost" type="button" data-dv-zoom="1.25" aria-label="${esc(t('viewer.zoomIn'))}">+</button>
        <button class="btn btn--sm" type="button" data-dv-fit>${esc(t('viewer.fit'))}</button>
      </div>
      <div class="dview__stage" data-dv-stage>
        <div class="dview__layers" data-dv-layer-list hidden></div>
        <p class="dview__status" data-dv-status role="status">${esc(t('viewer.loading'))}</p>
      </div>
    </div>`;
    const $ = sel => host.querySelector(sel);
    const stage = $('[data-dv-stage]');
    const statusEl = $('[data-dv-status]');
    let engine = null;
    let gone = false;
    let pageHandler = null;
    const view = {
      t,
      stage,
      colors: { surface: themeColor(host, '--surface'), ink: themeColor(host, '--ink') },
      status(text, quiet) {
        statusEl.textContent = text || '';
        statusEl.hidden = !text;
        statusEl.classList.toggle('dview__status--note', !!text && !quiet);
      },
      surface() {
        const el = document.createElement('div');
        el.className = 'dview__surface';
        stage.prepend(el);
        return el;
      },
      canvasBox() {
        const el = document.createElement('div');
        el.className = 'dview__canvas';
        stage.prepend(el);
        return el;
      },
      pages(n, total) {
        $('[data-dv-pages]').hidden = total < 2;
        $('[data-dv-page-label]').textContent = t('viewer.page', { n, total });
        host.querySelector('[data-dv-page="-1"]').disabled = n <= 1;
        host.querySelector('[data-dv-page="1"]').disabled = n >= total;
      },
      onPage(handler) { pageHandler = handler; },
      storeys(list, current, onChange) {
        const select = $('[data-dv-storey]');
        select.innerHTML = `<option value="all">${esc(t('viewer.allStoreys'))}</option>${list.map(s => `<option value="${esc(s.id)}">${esc(s.label)}</option>`).join('')}`;
        select.value = current;
        $('[data-dv-storey-wrap]').hidden = !list.length;
        select.addEventListener('change', () => onChange(select.value));
      },
      layers(list, onToggle) {
        if (list.length < 2) return;
        const button = $('[data-dv-layers]');
        const panel = $('[data-dv-layer-list]');
        button.hidden = false;
        const hex = c => `#${(c ?? 0).toString(16).padStart(6, '0')}`;
        panel.innerHTML = list.map(l => `<label class="dview__layer"><input type="checkbox" checked data-dv-layer="${esc(l.name)}" />
          <span class="dview__swatch" style="background:${hex(l.color)}"></span><span>${esc(l.label)}</span></label>`).join('');
        button.addEventListener('click', () => {
          panel.hidden = !panel.hidden;
          button.setAttribute('aria-expanded', String(!panel.hidden));
        });
        panel.addEventListener('change', e => { const box = e.target.closest('[data-dv-layer]'); if (box) onToggle(box.dataset.dvLayer, box.checked); });
        ['pointerdown', 'wheel', 'dblclick'].forEach(type => panel.addEventListener(type, e => e.stopPropagation(), { passive: true }));
      },
    };
    const setMode = async mode => {
      host.querySelectorAll('[data-dv-mode]').forEach(b => {
        const on = b.dataset.dvMode === mode;
        b.classList.toggle('is-on', on);
        b.setAttribute('aria-selected', String(on));
      });
      try { await engine?.setMode?.(mode); } catch (err) { fail(err); }
    };
    const fail = err => {
      if (gone) return;
      console.warn('drawing viewer', err);
      const webgl = /webgl/i.test(String(err?.message));
      view.status(t(err?.code || (webgl ? 'viewer.noWebgl' : 'viewer.failed')));
    };
    const destroy = () => {
      if (gone) return;
      gone = true;
      clearInterval(watch);
      try { engine?.destroy(); } catch (err) { console.warn('drawing viewer', err); }
      engine = null;
    };
    // The page replaces or hides its drawers without telling: the viewer looks, and lets go of its canvases.
    const watch = setInterval(() => { if (!alive()) destroy(); }, 1000);
    host.querySelectorAll('[data-dv-mode]').forEach(b => b.addEventListener('click', () => setMode(b.dataset.dvMode)));
    host.querySelectorAll('[data-dv-zoom]').forEach(b => b.addEventListener('click', () => engine?.zoom(Number(b.dataset.dvZoom))));
    $('[data-dv-fit]').addEventListener('click', () => engine?.fit());
    host.querySelectorAll('[data-dv-page]').forEach(b => b.addEventListener('click', () => pageHandler?.(Number(b.dataset.dvPage))));

    (async () => {
      try {
        if (!modes.length) throw Object.assign(new Error('format'), { code: 'viewer.cantShow' });
        const bytes = await load();
        if (gone) return;
        view.status(t('viewer.reading'));
        await nextFrame();
        const make = { PDF: pdfEngine, PNG: pictureEngine, JPEG: pictureEngine, DXF: dxfEngine, IFC: ifcEngine }[format];
        const made = await make(view, bytes);
        if (gone) { made.destroy(); return; }
        engine = made;
        if (format !== 'DXF') view.status('');
        await setMode(modes[0]);
      } catch (err) {
        fail(err);
      }
    })();
    return { destroy };
  }

  window.DrawingViewer = { open, modes: format => MODES[format] || [] };
})();
