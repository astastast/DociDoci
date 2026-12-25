"use strict";

/* ---------- tiny helpers ---------- */
const $ = (sel, root = document) => root.querySelector(sel);
const $$ = (sel, root = document) => Array.from(root.querySelectorAll(sel));
const el = (tag, props = {}, ...kids) => {
	const node = Object.assign(document.createElement(tag), props);
	for (const k of kids) if (k != null) node.append(k);
	return node;
};

async function api(path, opts) {
	const res = await fetch("api/" + path, opts);
	const text = await res.text();
	const data = text ? JSON.parse(text) : null;
	if (!res.ok) throw new Error(data && data.error ? data.error : "HTTP " + res.status);
	return data;
}
function form(params) {
	return {
		method: "POST",
		headers: { "Content-Type": "application/x-www-form-urlencoded" },
		body: new URLSearchParams(params).toString()
	};
}
function escapeHtml(s) {
	return String(s).replace(/[&<>"]/g, c =>
		({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]));
}
function store(key, value) {
	try {
		if (value === undefined) return localStorage.getItem(key);
		localStorage.setItem(key, value);
	} catch (e) { /* storage unavailable */ }
	return null;
}

/* ---------- toasts + confirm dialog (replace alert/confirm) ---------- */
function toast(msg, kind = "error", ms = 6000) {
	const close = el("button", { type: "button", textContent: "×", title: "Dismiss" });
	const t = el("div", { className: "toast is-" + kind },
		el("span", { className: "msg", textContent: String(msg) }), close);
	close.onclick = () => t.remove();
	$("#toasts").append(t);
	setTimeout(() => t.remove(), ms);
}

function confirmDialog(text, okLabel) {
	const dlg = $("#confirm-dialog");
	$("#confirm-text").textContent = text;
	$("#confirm-ok").textContent = okLabel || "OK";
	dlg.returnValue = "";
	return new Promise(resolve => {
		dlg.addEventListener("close", () => resolve(dlg.returnValue === "ok"), { once: true });
		dlg.showModal();
	});
}

/* ---------- theme (auto | light | dark) ---------- */
const THEMES = ["auto", "light", "dark"];
const THEME_ICON = { auto: "🖥", light: "☀", dark: "🌙" };
let theme = store("df-theme");
if (!THEMES.includes(theme)) theme = "auto";
function applyTheme() {
	if (theme === "auto") delete document.documentElement.dataset.theme;
	else document.documentElement.dataset.theme = theme;
	const b = $("#theme-toggle");
	b.textContent = THEME_ICON[theme];
	b.title = "Theme: " + theme + " (click to change)";
}
applyTheme();
$("#theme-toggle").onclick = () => {
	theme = THEMES[(THEMES.indexOf(theme) + 1) % THEMES.length];
	store("df-theme", theme);
	applyTheme();
};

/* ---------- view switching ---------- */
const views = { search: $("#view-search"), indexes: $("#view-indexes") };
function showView(name) {
	for (const [k, v] of Object.entries(views)) v.hidden = k !== name;
	for (const [k, id] of [["search", "#tab-search"], ["indexes", "#tab-indexes"]]) {
		$(id).classList.toggle("is-active", name === k);
		$(id).setAttribute("aria-selected", String(name === k));
	}
	if (name === "indexes") refreshIndexes();
}
$("#tab-search").onclick = () => showView("search");
$("#tab-indexes").onclick = () => showView("indexes");

/* ---------- keyboard shortcuts ---------- */
document.addEventListener("keydown", e => {
	const tag = (e.target.tagName || "").toLowerCase();
	const typing = tag === "input" || tag === "textarea" || tag === "select" || e.target.isContentEditable;
	const ctrlK = (e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "k";
	if ((e.key === "/" && !typing) || ctrlK) {
		e.preventDefault();
		showView("search");
		$("#q").focus();
		$("#q").select();
	}
	else if (e.key === "Escape" && !typing && !$("#preview").hidden
			&& !document.querySelector("dialog[open]")) {
		closePreview();
	}
});

/* ---------- boot ---------- */
(async function boot() {
	try {
		const health = await api("health");
		$("#server-info").textContent =
			"v" + health.version + "  ·  " + health.indexCount + " index" +
			(health.indexCount === 1 ? "" : "es");
	} catch (e) { $("#server-info").textContent = String(e); }
	await loadFilters();
	const saved = readUrlState();
	if (saved) {
		applyUrlState(saved);
		runSearch(saved.page);
	}
})();

/* ---------- query mode (text | regex) ---------- */
{
	const saved = store("df-mode");
	if (saved) $("#mode").value = saved;
}
applyMode();
$("#mode").addEventListener("change", () => {
	store("df-mode", $("#mode").value);
	applyMode();
});
function applyMode() {
	const regex = $("#mode").value === "regex";
	$("#mode-hint").hidden = !regex;
	$("#q").placeholder = regex
		? "Regex pattern (e.g. [0-9]{4}-[a-z]+)…"
		: "Search your documents…  (press / to focus)";
}

/* Turn the raw field value into a query string for /api/search. */
function buildQuery(raw, mode) {
	if (mode !== "regex") return raw;
	let p = raw.trim();
	if (!p || /^\/.*\/$/.test(p)) return p;      // empty, or already /wrapped/
	p = p.replace(/\\?\//g, "\\/");              // escape slashes for Lucene
	return "/" + p + "/";
}

/* ---------- URL state (shareable / reload-safe searches) ---------- */
function saveUrlState(page) {
	const p = new URLSearchParams();
	p.set("q", $("#q").value.trim());
	if ($("#mode").value !== "text") p.set("mode", $("#mode").value);
	if (page > 0) p.set("page", page);
	if ($("#sort").value !== "relevance") p.set("sort", $("#sort").value);
	if ($("#minSizeKB").value) p.set("min", $("#minSizeKB").value);
	if ($("#maxSizeKB").value) p.set("max", $("#maxSizeKB").value);
	const types = selectedTypes();
	if (!types.all) p.set("types", types.names.join(","));
	const scope = selectedScope();
	if (!scope.all && scope.indexes.length) p.set("indexes", scope.indexes.join(","));
	try { history.replaceState(null, "", "?" + p.toString()); } catch (e) { /* ignore */ }
}

function readUrlState() {
	const p = new URLSearchParams(location.search);
	const q = p.get("q");
	if (!q) return null;
	return {
		q, page: parseInt(p.get("page") || "0", 10) || 0,
		mode: p.get("mode") || "text",
		sort: p.get("sort") || "",
		min: p.get("min") || "", max: p.get("max") || "",
		types: (p.get("types") || "").split(",").filter(Boolean),
		indexes: (p.get("indexes") || "").split(",").filter(Boolean)
	};
}

function applyUrlState(s) {
	$("#q").value = s.q;
	$("#mode").value = s.mode === "regex" ? "regex" : "text";
	applyMode();
	if (s.sort && $("#sort").querySelector('option[value="' + CSS.escape(s.sort) + '"]'))
		$("#sort").value = s.sort;
	$("#minSizeKB").value = s.min;
	$("#maxSizeKB").value = s.max;
	// Without (known) names in the URL there is no filter, i.e. everything is checked
	const types = $$(".type-cb");
	const anyType = types.some(c => s.types.includes(c.value));
	types.forEach(c => (c.checked = !anyType || s.types.includes(c.value)));
	const roots = scopeRoots();
	const anyIndex = roots.some(n => s.indexes.includes(scopeCb(n).dataset.id));
	roots.forEach(n => setScope(n, !anyIndex || s.indexes.includes(scopeCb(n).dataset.id)));
	syncAllBoxes();
}

/* ---------- filters ----------
   A checked box means "is searched". Everything is checked by default. */
let parsersPromise = null;
let typesBuilt = false;
function getParsers() {
	if (!parsersPromise)
		parsersPromise = api("parsers").catch(e => { parsersPromise = null; throw e; });
	return parsersPromise;
}

async function loadFilters() {
	try {
		// The parser list never changes while the server runs: fetch and build it once,
		// so re-loading filters after an indexing task doesn't reset the checked types.
		const [parsers, indexes] = await Promise.all([getParsers(), api("indexes")]);
		if (!typesBuilt) {
			$("#type-filters").replaceChildren(
				allRow("All types", on => $$(".type-cb").forEach(c => (c.checked = on))),
				...parsers.map(p =>
					el("label", {},
						el("input", { type: "checkbox", value: p.name, className: "type-cb",
							checked: true, onchange: syncAllBoxes }),
						el("span", { textContent: p.label }))));
			typesBuilt = true;
		}
		// Keep the selection. Partially selected indexes keep their whole node.
		const old = new Map(scopeRoots().map(n => [scopeCb(n).dataset.id, n]));
		const tree = el("div", { className: "tree" });
		tree.append(...indexes.map(i => {
			const prev = old.get(i.id);
			if (prev && scopeCb(prev).indeterminate) return prev;
			return scopeNode({
				kind: "index", indexId: i.id, name: i.name, expandable: true, depth: 0,
				checked: !prev || scopeCb(prev).checked
			});
		}));
		$("#index-filters").replaceChildren(tree);
		if (indexes.length > 1)
			tree.before(allRow("All indexes", on => scopeRoots().forEach(n => setScope(n, on))));
		syncAllBoxes();
	} catch (e) { console.warn(e); }
}

/* The box above a list that checks or unchecks all of it. */
function allRow(text, setAll) {
	const cb = el("input", { type: "checkbox", className: "all-cb" });
	cb.onchange = () => { setAll(cb.checked); syncAllBoxes(); };
	return el("label", { className: "all-row" }, cb, el("span", { textContent: text }));
}
function syncAllBoxes() {
	for (const [box, cbs] of [["#type-filters", $$(".type-cb")], ["#index-filters", scopeRoots().map(scopeCb)]]) {
		const cb = $(box + " .all-cb");
		if (cb) setFromChildren(cb, cbs);
	}
}
function setFromChildren(cb, cbs) {
	cb.checked = cbs.every(c => c.checked);
	cb.indeterminate = !cb.checked && cbs.some(c => c.checked || c.indeterminate);
}

function selectedTypes() {
	const cbs = $$(".type-cb"), names = cbs.filter(c => c.checked).map(c => c.value);
	return { names, all: names.length === cbs.length };
}

/* Helpers for the nodes of the search-scope tree */
const scopeRoots = () => $$("#index-filters .tree > .tnode");
const scopeCb = node => $(":scope > .trow .scope-cb", node);
const scopeKids = node => $$(":scope > .tchildren > .tnode", node);

function setScope(node, on) {
	for (const c of $$(".scope-cb", node)) { c.checked = on; c.indeterminate = false; }
}
function onScopeChange(node) {
	setScope(node, scopeCb(node).checked);
	for (let p = node.parentElement.closest(".tnode"); p; p = p.parentElement.closest(".tnode"))
		setFromChildren(scopeCb(p), scopeKids(p).map(scopeCb));
	syncAllBoxes();
}

/* The topmost fully checked nodes. Files lying directly in a partially checked
   folder are not included. */
function selectedScope() {
	const indexes = [], folders = [], roots = scopeRoots();
	const visit = node => {
		const cb = scopeCb(node);
		if (cb.indeterminate) scopeKids(node).forEach(visit);
		else if (cb.checked && cb.dataset.kind === "index") indexes.push(cb.dataset.id);
		else if (cb.checked) folders.push(cb.dataset.uid);
	};
	roots.forEach(visit);
	return { indexes, folders, all: indexes.length === roots.length };
}

/* One node (an index or a folder) in the search-scope tree. */
function scopeNode({ kind, indexId, uid, path, name, expandable, depth, checked }) {
	const cb = el("input", { type: "checkbox", className: "scope-cb", checked });
	Object.assign(cb.dataset, { kind, id: indexId });
	if (uid) cb.dataset.uid = uid;
	if (path) cb.dataset.path = path;

	const twisty = el("button", {
		type: "button",
		className: "twisty" + (expandable ? "" : " leaf"),
		textContent: expandable ? "▸" : ""
	});
	const row = el("div", { className: "trow" },
		twisty,
		el("label", { title: path || name },
			cb, el("span", { className: "tname", textContent: name })));
	row.style.paddingLeft = (depth * 15 + 2) + "px";

	const childrenEl = el("div", { className: "tchildren", hidden: true });
	if (expandable)
		twisty.onclick = () => toggleScopeNode(twisty, childrenEl, indexId, path, depth + 1);
	const node = el("div", { className: "tnode" }, row, childrenEl);
	cb.onchange = () => onScopeChange(node);
	return node;
}

async function toggleScopeNode(twisty, childrenEl, indexId, path, childDepth) {
	if (!childrenEl.dataset.loaded) {
		twisty.textContent = "…";
		try {
			const qs = "index-tree?id=" + encodeURIComponent(indexId) +
				(path ? "&path=" + encodeURIComponent(path) : "");
			const data = await api(qs);
			if (!data.folders.length)
				childrenEl.replaceChildren(el("div", { className: "tempty", textContent: "(no subfolders)" }));
			else
				childrenEl.replaceChildren(...data.folders.map(f => scopeNode({
					kind: "folder", indexId, uid: f.uid, path: f.path, name: f.name,
					expandable: f.hasSubFolders, depth: childDepth,
					checked: scopeCb(childrenEl.parentElement).checked
				})));
			childrenEl.dataset.loaded = "1";
		} catch (e) {
			childrenEl.replaceChildren(el("div", { className: "tempty", textContent: String(e) }));
			childrenEl.dataset.loaded = "1";
		}
	}
	childrenEl.hidden = !childrenEl.hidden;
	twisty.textContent = childrenEl.hidden ? "▸" : "▾";
}

$("#clear-filters").onclick = () => {
	$("#minSizeKB").value = "";
	$("#maxSizeKB").value = "";
	$$(".type-cb").forEach(c => (c.checked = true));
	scopeRoots().forEach(n => setScope(n, true));
	syncAllBoxes();
};

/* ---------- search ---------- */
const state = { data: null, filtersActive: false, activeUid: null };

$("#search-form").addEventListener("submit", e => {
	e.preventDefault();
	runSearch(0);
});
/* Sort modes the server applies to the whole result set before paging;
   every other mode only reorders the current page client-side. */
const SERVER_SORTS = ["relevance", "filename-date-desc", "filename-date-asc"];
let lastServerSort = "relevance";
const serverSort = () => SERVER_SORTS.includes($("#sort").value) ? $("#sort").value : "relevance";
$("#sort").addEventListener("change", () => {
	// Leaving or entering a server-side ordering needs a fresh first page
	if (state.data && serverSort() !== lastServerSort) runSearch(0);
	else renderList();
});

function showSkeleton() {
	$("#results").replaceChildren(
		...Array.from({ length: 5 }, () => el("li", { className: "skeleton" })));
}

async function runSearch(page) {
	const raw = $("#q").value.trim();
	if (!raw) return;
	const q = buildQuery(raw, $("#mode").value);

	const types = selectedTypes(), scope = selectedScope();
	if ((!types.all && !types.names.length)
			|| (!scope.all && !scope.indexes.length && !scope.folders.length)) {
		toast(types.names.length ? "Check at least one index or folder to search in"
			: "Check at least one file type", "error", 4000);
		return;
	}

	const params = new URLSearchParams({ q, page });
	const sort = serverSort();
	if (sort !== "relevance") params.set("sort", sort);
	const min = $("#minSizeKB").value, max = $("#maxSizeKB").value;
	if (min) params.set("minSizeKB", min);
	if (max) params.set("maxSizeKB", max);
	if (!types.all) params.set("types", types.names.join(","));
	if (!scope.all) {
		if (scope.indexes.length) params.set("indexes", scope.indexes.join(","));
		for (const u of scope.folders) params.append("folders", u);
	}
	state.filtersActive = !!(min || max || !types.all || !scope.all);

	$("#results-spinner").hidden = false;
	$("#search-btn").disabled = true;
	$("#results-meta").textContent = "Searching…";
	showSkeleton();
	try {
		state.data = await api("search?" + params.toString());
		lastServerSort = sort;
		renderResults();
		saveUrlState(state.data.pageIndex);
	} catch (e) {
		state.data = null;
		$("#results").replaceChildren(
			el("li", { className: "empty" },
				el("span", { className: "big", textContent: "⚠️" }),
				el("span", { textContent: String(e) })));
		$("#results-meta").textContent = "";
		$("#pager").replaceChildren();
	} finally {
		$("#results-spinner").hidden = true;
		$("#search-btn").disabled = false;
	}
}

function renderResults() {
	const d = state.data;
	let meta = d.hitCount.toLocaleString() + " hit" + (d.hitCount === 1 ? "" : "s") +
		"  ·  page " + (d.pageIndex + 1) + " / " + Math.max(1, d.pageCount);
	if (d.hitCount === 0 && state.filtersActive)
		meta += "  —  filters are active; clear them to broaden the search";
	$("#results-meta").textContent = meta;
	renderList();
	renderPager();
}

/* ---------- client-side sort of the current page ---------- */
function sortedResults() {
	const rows = state.data.results.slice();
	const mode = $("#sort").value;
	const txt = (s) => (s || "").toString();
	const cmpText = (a, b) => txt(a).localeCompare(txt(b), undefined, { numeric: true, sensitivity: "base" });
	const cmp = {
		"relevance":     null,
		"filename-date-desc": null, // already ordered by the server
		"filename-date-asc":  null,
		"name-asc":      (a, b) => cmpText(a.filename, b.filename),
		"name-desc":     (a, b) => cmpText(b.filename, a.filename),
		"location-asc":  (a, b) => cmpText(a.path, b.path) || cmpText(a.filename, b.filename),
		"location-desc": (a, b) => cmpText(b.path, a.path) || cmpText(b.filename, a.filename),
		"date-desc":     (a, b) => txt(b.lastModified).localeCompare(txt(a.lastModified)),
		"date-asc":      (a, b) => txt(a.lastModified).localeCompare(txt(b.lastModified)),
		"size-desc":     (a, b) => b.sizeKB - a.sizeKB,
		"size-asc":      (a, b) => a.sizeKB - b.sizeKB
	}[mode];
	return cmp ? rows.sort(cmp) : rows;
}

function renderList() {
	if (!state.data) return;
	const rows = sortedResults();
	if (!rows.length) {
		$("#results").replaceChildren(
			el("li", { className: "empty" },
				el("span", { className: "big", textContent: "📭" }),
				el("span", { textContent: "No matching documents." })));
		return;
	}
	const maxScore = Math.max(1, ...rows.map(r => r.score || 0));
	$("#results").replaceChildren(...rows.map(r => {
		const barPct = Math.round(100 * (r.score || 0) / maxScore);
		const li = el("li", {},
			el("div", { className: "r-row1" },
				r.type ? el("span", { className: "r-badge", textContent: String(r.type).toUpperCase() }) : null,
				el("span", { className: "r-title", textContent: r.title || r.filename }),
				el("span", { className: "r-score", title: "Relevance score" },
					el("span", { className: "bar" }, el("i", { style: "width:" + barPct + "%" })),
					el("span", { textContent: r.score }))),
			el("div", { className: "r-path", textContent: r.path }),
			el("div", {
				className: "r-meta",
				textContent: [
					fmtSize(r.sizeKB),
					fmtDate(r.lastModified),
					r.filenameDate ? "📅 " + r.filenameDate : "",
					r.authors
				].filter(Boolean).join("   ·   ")
			}));
		if (r.uid === state.activeUid) li.classList.add("is-active");
		li.onclick = () => openPreview(r, li);
		return li;
	}));
}

function renderPager() {
	const d = state.data;
	const pager = $("#pager");
	pager.replaceChildren();
	if (d.pageCount <= 1) return;
	const mk = (label, page, opts = {}) => {
		const b = el("button", { textContent: label, ...opts });
		if (!opts.disabled) b.onclick = () => runSearch(page);
		return b;
	};
	pager.append(mk("‹ Prev", d.pageIndex - 1, { disabled: d.pageIndex === 0 }));
	const from = Math.max(0, d.pageIndex - 4), to = Math.min(d.pageCount, from + 9);
	for (let p = from; p < to; p++)
		pager.append(mk(String(p + 1), p, { className: p === d.pageIndex ? "current" : "" }));
	pager.append(mk("Next ›", d.pageIndex + 1, { disabled: d.pageIndex >= d.pageCount - 1 }));
}

function fmtSize(kb) {
	if (kb == null) return "";
	if (kb < 1024) return kb + " KB";
	return (kb / 1024).toFixed(kb < 10240 ? 1 : 0) + " MB";
}
function fmtDate(s) {
	// server format: yyyyMMdd-HHmmss
	const m = /^(\d{4})(\d{2})(\d{2})/.exec(s || "");
	return m ? `${m[1]}-${m[2]}-${m[3]}` : (s || "");
}
function relTime(ms) {
	if (!ms) return "";
	const s = Math.max(0, (Date.now() - ms) / 1000);
	for (const [name, sec] of [["year", 31536000], ["month", 2592000], ["day", 86400],
			["hour", 3600], ["minute", 60]]) {
		if (s >= sec) {
			const v = Math.floor(s / sec);
			return v + " " + name + (v > 1 ? "s" : "") + " ago";
		}
	}
	return "just now";
}

/* ---------- preview + jump-to-match ---------- */
const preview = {
	marks: [],
	idx: -1
};

async function openPreview(r, liEl) {
	state.activeUid = r.uid;
	$$("#results li").forEach(x => x.classList.toggle("is-active", x === liEl));

	const box = $("#preview");
	box.hidden = false;
	$(".layout").classList.add("has-preview");
	$("#preview-title").textContent = r.title || r.filename;
	$("#match-nav").hidden = true;
	$("#preview-body").textContent = "Loading…";
	const dl = $("#preview-download");
	dl.hidden = !!r.isEmail;
	dl.href = "api/file?uid=" + encodeURIComponent(r.uid);

	try {
		const data = await api("preview?uid=" + encodeURIComponent(r.uid));
		// Prefer the server's highlight ranges; fall back to matching the query
		// terms in the text ourselves so highlighting always works.
		let ranges = data.ranges;
		if (!ranges || !ranges.length)
			ranges = previewRanges(data.text, $("#q").value, $("#mode").value);
		$("#preview-body").innerHTML = highlight(data.text, ranges);
		setupMatches();
	} catch (e) {
		$("#preview-body").innerHTML = '<span class="err">' + escapeHtml(String(e)) + "</span>";
	}
}

/* Highlight ranges for the preview, honouring the query mode. */
function previewRanges(text, rawQuery, mode) {
	if (mode === "regex") {
		try {
			const pat = rawQuery.trim().replace(/^\/(.*)\/$/, "$1");
			return matchRanges(text, new RegExp(pat, "giu"));
		} catch (e) { return []; }
	}
	return clientRanges(text, queryTerms(rawQuery));
}

/* Extract literal search terms from a DocFetcher query string. */
function queryTerms(raw) {
	const terms = [];
	raw = String(raw || "").replace(/"([^"]+)"/g, (_, p) => { terms.push(p.trim()); return " "; });
	for (let w of raw.split(/\s+/)) {
		if (w.includes(":")) w = w.slice(w.indexOf(":") + 1);      // drop field prefix
		w = w.replace(/[*?~]/g, "").replace(/^[-+!(]+/, "").replace(/[)^]+$/, "");
		if (w.length >= 2 && !/^(AND|OR|NOT)$/i.test(w)) terms.push(w);
	}
	return [...new Set(terms)].filter(Boolean);
}

function clientRanges(text, terms) {
	if (!terms.length) return [];
	const re = new RegExp(
		terms.map(t => t.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")).join("|"), "giu");
	return matchRanges(text, re);
}

function matchRanges(text, re) {
	const out = [];
	let m;
	while ((m = re.exec(text))) {
		if (!m[0].length) { re.lastIndex++; continue; }
		out.push([m.index, m[0].length]);
	}
	return out;
}

function closePreview() {
	$("#preview").hidden = true;
	$(".layout").classList.remove("has-preview");
	state.activeUid = null;
	$$("#results li").forEach(x => x.classList.remove("is-active"));
}
$("#preview-close").onclick = closePreview;

function highlight(text, ranges) {
	if (!ranges || !ranges.length) return escapeHtml(text);
	ranges = ranges.slice().sort((a, b) => a[0] - b[0]);
	let out = "", pos = 0;
	for (const [start, len] of ranges) {
		if (start < pos) continue;
		out += escapeHtml(text.slice(pos, start));
		out += "<mark>" + escapeHtml(text.slice(start, start + len)) + "</mark>";
		pos = start + len;
	}
	return out + escapeHtml(text.slice(pos));
}

function setupMatches() {
	preview.marks = $$("#preview-body mark");
	preview.idx = -1;
	const nav = $("#match-nav");
	if (!preview.marks.length) { nav.hidden = true; return; }
	nav.hidden = false;
	preview.marks.forEach((m, i) => (m.onclick = () => gotoMatch(i)));
	gotoMatch(0);
}

function gotoMatch(i) {
	const n = preview.marks.length;
	if (!n) return;
	i = ((i % n) + n) % n; // wrap
	if (preview.idx >= 0 && preview.marks[preview.idx])
		preview.marks[preview.idx].classList.remove("is-current");
	preview.idx = i;
	const m = preview.marks[i];
	m.classList.add("is-current");
	// Scroll only the preview pane. scrollIntoView() would also scroll every
	// scrollable ancestor (the page), which moved the results list.
	const body = $("#preview-body");
	const delta = m.getBoundingClientRect().top - body.getBoundingClientRect().top;
	body.scrollTo({
		top: Math.max(0, body.scrollTop + delta - body.clientHeight / 2 + m.offsetHeight / 2),
		behavior: "smooth"
	});
	$("#match-count").textContent = (i + 1) + " / " + n;
}
$("#match-prev").onclick = () => gotoMatch(preview.idx - 1);
$("#match-next").onclick = () => gotoMatch(preview.idx + 1);
$("#preview-body").addEventListener("keydown", e => {
	if (e.key === "F3" || (e.key === "Enter" && preview.marks.length)) {
		e.preventDefault();
		gotoMatch(preview.idx + (e.shiftKey ? -1 : 1));
	}
});

/* ---------- indexes view ---------- */
$("#add-index-form").addEventListener("submit", async e => {
	e.preventDefault();
	const path = $("#new-index-path").value.trim();
	if (!path) return;
	const btn = $("#add-index-form button");
	btn.disabled = true;
	try {
		await api("indexes", form({ path, type: $("#new-index-type").value }));
		$("#new-index-path").value = "";
		toast("Indexing started for " + path, "ok", 3500);
		// The index is only registered once its create task finishes; pollProgress
		// watches for that and refreshes the table/filters then.
		renderIndexTable();
		pollProgress(true);
	} catch (err) { toast(err.message || err); }
	finally { btn.disabled = false; }
});

function refreshIndexes() {
	renderIndexTable();
	pollProgress(true);
}

let lastIndexes = [];
const idxSort = { key: "name", dir: 1 };

$$("#index-table th.sortable").forEach(th => {
	th.addEventListener("click", () => {
		const key = th.dataset.sort;
		if (idxSort.key === key) idxSort.dir = -idxSort.dir;
		else { idxSort.key = key; idxSort.dir = 1; }
		paintIndexTable();
	});
});

async function renderIndexTable() {
	try {
		lastIndexes = await api("indexes");
		paintIndexTable();
	} catch (e) { console.warn(e); }
}

function paintIndexTable() {
	$$("#index-table th.sortable").forEach(th => {
		th.classList.remove("asc", "desc");
		if (th.dataset.sort === idxSort.key) th.classList.add(idxSort.dir > 0 ? "asc" : "desc");
	});
	const tbody = $("#index-table tbody");
	if (!lastIndexes.length) {
		tbody.replaceChildren(el("tr", {},
			el("td", { colSpan: 5, className: "empty", textContent: "No indexes yet. Add one above." })));
		return;
	}
	const k = idxSort.key, dir = idxSort.dir;
	const rows = lastIndexes.slice().sort((a, b) => {
		const x = a[k], y = b[k];
		if (typeof x === "number" && typeof y === "number") return (x - y) * dir;
		return String(x || "").localeCompare(String(y || ""), undefined,
			{ numeric: true, sensitivity: "base" }) * dir;
	});
	tbody.replaceChildren(...rows.map(i => {
		const actions = el("td", { className: "actions" });
		for (const [label, verb] of [["Update", "update"], ["Rebuild", "rebuild"]]) {
			const b = el("button", { textContent: label });
			b.onclick = () => indexAction(i.id, verb);
			actions.append(b);
		}
		const del = el("button", { textContent: "Remove", className: "danger" });
		del.onclick = () => removeIndex(i.id, i.name);
		actions.append(del);
		return el("tr", {},
			el("td", { textContent: i.name }),
			el("td", {}, el("div", { className: "path", textContent: i.path })),
			el("td", { className: "num", textContent: Number(i.documentCount).toLocaleString() }),
			el("td", { className: "rel", textContent: relTime(i.created),
				title: i.created ? new Date(i.created).toLocaleString() : "" }),
			actions);
	}));
}

async function indexAction(id, verb) {
	try {
		await api("indexes/" + id + "/" + verb, form({}));
		toast(verb === "update" ? "Update queued" : "Rebuild queued", "ok", 2500);
		pollProgress(true);
	}
	catch (e) { toast(e.message || e); }
}
async function removeIndex(id, name) {
	if (!(await confirmDialog('Remove index "' + name + '" and delete its index files?', "Remove")))
		return;
	try {
		await api("indexes/" + id, { method: "DELETE" });
		toast('Removed "' + name + '"', "ok", 3000);
		renderIndexTable();
		loadFilters();
	} catch (e) { toast(e.message || e); }
}

let progressTimer = null;
let pollSeq = 0;
let lastProgressJson = "";
const handledTasks = new Set();      // "<indexId>:<endTime>" of finished tasks already reflected in the table

async function pollProgress(force) {
	clearTimeout(progressTimer);
	const seq = ++pollSeq;
	let items = [];
	try { items = await api("indexing/status"); } catch (e) { return; }
	if (seq !== pollSeq) return;          // a newer poll superseded this one

	// Only touch the DOM when something changed, so expanded error lists
	// aren't collapsed by every poll.
	const json = JSON.stringify(items);
	if (json !== lastProgressJson) {
		lastProgressJson = json;
		paintProgress(items);
	}

	// When a task reaches a terminal phase, the index list has changed
	// (new index registered, or doc counts updated) -> refresh the table + filters.
	let changed = false;
	for (const t of items) {
		const terminal = t.phase === "DONE" || t.phase === "DONE_WITH_ERRORS" || t.phase === "CANCELLED";
		const key = t.indexId + ":" + t.endTime;
		if (terminal && !handledTasks.has(key)) { handledTasks.add(key); changed = true; }
	}
	if (handledTasks.size > 100) handledTasks.clear();
	if (changed) { renderIndexTable(); loadFilters(); }

	const active = items.some(t => t.phase === "RUNNING" || t.phase === "QUEUED");
	if ((active || force) && !views.indexes.hidden) {
		const delay = document.hidden ? 5000 : (active ? 1200 : 2500);
		progressTimer = setTimeout(pollProgress, delay);
	}
}

function paintProgress(items) {
	const box = $("#progress");
	if (!items.length) {
		box.replaceChildren(el("div", { className: "empty", textContent: "No indexing tasks." }));
		return;
	}
	box.replaceChildren(...items.map(t => {
		const running = t.phase === "RUNNING" || t.phase === "QUEUED";
		const row = el("div", { className: "progress-row" },
			el("div", { className: "title" },
				el("span", { textContent: t.indexName }),
				el("span", { className: "phase-pill " + t.phase.toLowerCase(), textContent: t.phase }),
				el("span", { className: "sub", textContent: t.action + " · " + t.filesProcessed + " files" })));
		if (t.currentFile) row.append(el("div", { className: "sub", textContent: t.currentFile }));
		if (running) row.append(el("div", { className: "bar" }, el("i")));
		if (t.errorCount) row.append(renderErrors(t));
		return row;
	}));
}

/* ---------- indexing errors (compact list; details loaded on demand) ---------- */
const errOpen = new Map();           // details element key -> user-chosen open state
const errDetailCache = {};           // indexId -> { key, promise }

function errorDetails(indexId, key) {
	const c = errDetailCache[indexId];
	if (c && c.key === key) return c.promise;
	const promise = api("indexing/errors?id=" + encodeURIComponent(indexId));
	errDetailCache[indexId] = { key, promise };
	promise.catch(() => { delete errDetailCache[indexId]; });
	return promise;
}

function renderErrors(t) {
	const errs = Array.isArray(t.errors) ? t.errors : [];
	const listKey = "list:" + t.indexId;
	const wrap = el("details", { className: "err-list" });
	wrap.open = errOpen.has(listKey) ? errOpen.get(listKey) : errs.length <= 3;
	wrap.addEventListener("toggle", () => errOpen.set(listKey, wrap.open));

	const shown = errs.length;
	const more = t.errorCount > shown ? "  (showing first " + shown + " of " + t.errorCount + ")" : "";
	wrap.append(el("summary", { className: "err-summary" },
		el("span", { className: "err-count", textContent: t.errorCount }),
		el("span", { textContent: (t.errorCount === 1 ? "error" : "errors") + " during indexing" + more })));

	for (const e of errs) {
		const itemKey = "item:" + t.indexId + "|" + e.path + "|" + e.time;
		const item = el("details", { className: "err-item" });
		item.append(el("summary", {},
			el("span", { className: "err-type", textContent: e.type || "ERROR" }),
			el("span", { className: "err-name", textContent: e.name || e.path || "?" }),
			el("span", { className: "err-msg", textContent: e.message || "" })));

		const detail = el("div", { className: "err-detail" });
		if (e.path) detail.append(field("File", e.path));
		if (e.message) detail.append(field("Message", e.message));
		if (e.time) detail.append(field("Time", new Date(e.time).toLocaleTimeString()));
		item.append(detail);

		item.open = errOpen.get(itemKey) === true;
		item.addEventListener("toggle", () => {
			errOpen.set(itemKey, item.open);
			if (item.open) fillErrorDetail(detail, t, e);
		});
		if (item.open) fillErrorDetail(detail, t, e);
		wrap.append(item);
	}
	return wrap;
}

async function fillErrorDetail(detail, t, e) {
	if (!e.hasDetail || detail.dataset.filled) return;
	detail.dataset.filled = "1";
	const loading = el("div", { className: "err-loading", textContent: "Loading details…" });
	detail.append(loading);
	try {
		const list = await errorDetails(t.indexId, t.errorCount + "|" + t.endTime);
		const full = list.find(x => x.path === e.path && x.time === e.time);
		loading.remove();
		if (!full) return;
		if (full.exception) detail.append(field("Exception", full.exception));
		if (full.cause) detail.append(field("Caused by", full.cause));
		if (Array.isArray(full.trace) && full.trace.length)
			detail.append(el("pre", { className: "err-trace", textContent: full.trace.join("\n") }));
	} catch (err) {
		loading.textContent = "Could not load details: " + (err.message || err);
		delete detail.dataset.filled;
	}
}

function field(label, value) {
	return el("div", { className: "err-field" },
		el("span", { className: "err-k", textContent: label }),
		el("span", { className: "err-v", textContent: value }));
}
