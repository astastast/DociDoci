/*******************************************************************************
 * Copyright (c) 2011 Tran Nam Quang.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *    Tran Nam Quang - initial API and implementation
 *******************************************************************************/

package net.sourceforge.docfetcher.server;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.sun.net.httpserver.HttpExchange;

import net.sourceforge.docfetcher.enums.ProgramConf;
import net.sourceforge.docfetcher.enums.SystemConf;
import net.sourceforge.docfetcher.gui.filter.FilesizeUnit;
import net.sourceforge.docfetcher.model.FileResource;
import net.sourceforge.docfetcher.model.Folder;
import net.sourceforge.docfetcher.model.IndexRegistry;
import net.sourceforge.docfetcher.model.LuceneIndex;
import net.sourceforge.docfetcher.model.MailResource;
import net.sourceforge.docfetcher.model.Path;
import net.sourceforge.docfetcher.model.search.FilenameDate;
import net.sourceforge.docfetcher.model.search.HighlightedString;
import net.sourceforge.docfetcher.model.search.Range;
import net.sourceforge.docfetcher.model.search.ResultDocument;
import net.sourceforge.docfetcher.model.search.SearchException;
import net.sourceforge.docfetcher.model.search.Searcher;
import net.sourceforge.docfetcher.model.search.WebQuery;
import net.sourceforge.docfetcher.model.index.IndexingQueue.Rejection;
import net.sourceforge.docfetcher.model.index.Task.IndexAction;
import net.sourceforge.docfetcher.model.index.file.FileIndex;
import net.sourceforge.docfetcher.model.index.outlook.OutlookIndex;
import net.sourceforge.docfetcher.model.parse.ParseService;
import net.sourceforge.docfetcher.model.parse.Parser;
import net.sourceforge.docfetcher.model.ViewNode;

/**
 * Implements the JSON REST API. Every handler returns a value that
 * {@link WebServer} serializes to JSON, or {@link WebServer#HANDLED} when it has
 * streamed the response itself, or throws {@link WebServer.HttpError} for a
 * specific status code.
 *
 * @author Tran Nam Quang
 */
final class ApiHandlers {

	private final IndexRegistry registry;
	private final IndexingProgressTracker tracker;

	// deepDocCount walks the whole in-memory folder tree; cache the result per
	// index id and drop it when an indexing task for that index finishes.
	private final ConcurrentHashMap<String, Integer> docCounts = new ConcurrentHashMap<String, Integer>();

	ApiHandlers(IndexRegistry registry, IndexingProgressTracker tracker) {
		this.registry = registry;
		this.tracker = tracker;
		tracker.setFinishListener(new IndexingProgressTracker.FinishListener() {
			public void taskFinished(String indexId) {
				docCounts.remove(indexId);
			}
		});
	}

	private int documentCount(LuceneIndex index, String id) {
		Integer cached = docCounts.get(id);
		if (cached != null)
			return cached;
		int count = deepDocCount(index.getRootFolder());
		docCounts.put(id, count);
		return count;
	}

	Object dispatch(String method, String path, Map<String, List<String>> params,
			HttpExchange exchange) throws Exception {
		String[] seg = path.substring("/api".length()).split("/");
		// seg[0] is "" because path starts with "/api/..."
		List<String> parts = new ArrayList<String>();
		for (String s : seg)
			if (!s.isEmpty())
				parts.add(s);

		if (method.equals("GET") && match(parts, "health"))
			return health();
		if (method.equals("GET") && match(parts, "parsers"))
			return parsers();
		if (method.equals("GET") && match(parts, "indexes"))
			return listIndexes();
		if (method.equals("GET") && match(parts, "index-tree"))
			return indexTree(params);
		if (method.equals("POST") && match(parts, "indexes"))
			return createIndex(params);
		if (method.equals("POST") && parts.size() == 3 && parts.get(0).equals("indexes")
				&& parts.get(2).equals("update"))
			return queueAction(parts.get(1), IndexAction.UPDATE);
		if (method.equals("POST") && parts.size() == 3 && parts.get(0).equals("indexes")
				&& parts.get(2).equals("rebuild"))
			return queueAction(parts.get(1), IndexAction.REBUILD);
		if (method.equals("DELETE") && parts.size() == 2 && parts.get(0).equals("indexes"))
			return removeIndex(parts.get(1), params);
		if (method.equals("GET") && match(parts, "indexing", "status"))
			return tracker.snapshot();
		if (method.equals("GET") && match(parts, "indexing", "errors"))
			return tracker.errorsFor(require(params, "id"));
		if (method.equals("GET") && match(parts, "search"))
			return search(params);
		if (method.equals("GET") && match(parts, "preview"))
			return preview(params);
		if (method.equals("GET") && match(parts, "file"))
			return file(params, exchange);

		throw new WebServer.HttpError(404, "No such endpoint: " + method + " " + path);
	}

	// ==================================================================
	// Endpoints
	// ==================================================================

	private Object health() {
		return Json.obj(
			"status", "ok",
			"version", SystemConf.Str.ProgramVersion.get(),
			"indexCount", registry.getIndexes().size());
	}

	private Object parsers() {
		List<Object> list = new ArrayList<Object>();
		for (Parser parser : ParseService.getParsers())
			list.add(Json.obj(
				"name", parser.getClass().getSimpleName(),
				"label", parser.getTypeLabel()));
		return list;
	}

	private Object listIndexes() {
		List<Object> list = new ArrayList<Object>();
		for (LuceneIndex index : registry.getIndexes()) {
			String id = WebServer.indexId(index);
			list.add(Json.obj(
				"id", id,
				"name", index.getRootFolder().getDisplayName(),
				"path", index.getCanonicalRootFile().getPath(),
				"isEmailIndex", index.isEmailIndex(),
				"hasErrors", index.hasErrorsDeep(),
				"created", index.getCreated(),
				"documentCount", documentCount(index, id)));
		}
		return list;
	}

	private Object indexTree(Map<String, List<String>> params) {
		LuceneIndex index = findIndex(require(params, "id"));
		String pathStr = param(params, "path", null);

		Folder<?, ?> folder = index.getRootFolder();
		if (pathStr != null && !pathStr.isEmpty()) {
			folder = findFolder(index.getRootFolder(), pathStr);
			if (folder == null)
				throw new WebServer.HttpError(404, "No folder '" + pathStr + "' in this index");
		}

		List<Folder<?, ?>> subs = new ArrayList<Folder<?, ?>>(folder.getSubFolders());
		subs.sort(new Comparator<Folder<?, ?>>() {
			public int compare(Folder<?, ?> a, Folder<?, ?> b) {
				return a.getDisplayName().compareToIgnoreCase(b.getDisplayName());
			}
		});

		List<Object> children = new ArrayList<Object>();
		for (Folder<?, ?> sub : subs) {
			Path p = sub.getPath();
			children.add(Json.obj(
				"name", sub.getDisplayName(),
				"path", p.getPath(),
				"uid", index.getDocumentType().createUniqueId(p),
				"hasSubFolders", !sub.getSubFolders().isEmpty(),
				"documentCount", sub.getDocumentCount()));
		}
		return Json.obj("path", folder.getPath().getPath(), "folders", children);
	}

	private static Folder<?, ?> findFolder(Folder<?, ?> node, String path) {
		if (node.getPath().getPath().equals(path))
			return node;
		for (Folder<?, ?> sub : node.getSubFolders()) {
			Folder<?, ?> hit = findFolder(sub, path);
			if (hit != null)
				return hit;
		}
		return null;
	}

	private Object createIndex(Map<String, List<String>> params) {
		requireEditing();
		String pathStr = require(params, "path");
		String type = param(params, "type", "file");
		File root = new File(pathStr);
		if (!root.exists())
			throw new WebServer.HttpError(400, "Path does not exist: " + pathStr);

		File indexParentDir = registry.getIndexParentDir();
		LuceneIndex index;
		if (type.equals("outlook"))
			index = new OutlookIndex(indexParentDir, root);
		else
			index = new FileIndex(indexParentDir, root);

		Rejection rejection = registry.getQueue().addTask(index, IndexAction.CREATE);
		if (rejection != null)
			throw new WebServer.HttpError(409, "Indexing request rejected: " + rejection);
		return Json.obj("id", WebServer.indexId(index), "queued", true);
	}

	private Object queueAction(String id, IndexAction action) {
		requireEditing();
		LuceneIndex index = findIndex(id);
		Rejection rejection = registry.getQueue().addTask(index, action);
		if (rejection != null)
			throw new WebServer.HttpError(409, "Indexing request rejected: " + rejection);
		return Json.obj("queued", true, "action", action.name());
	}

	private Object removeIndex(String id, Map<String, List<String>> params) {
		requireEditing();
		LuceneIndex index = findIndex(id);
		boolean deleteFiles = !"false".equals(param(params, "deleteFiles", "true"));
		registry.removeIndexes(Collections.singletonList(index), deleteFiles);
		docCounts.remove(id);
		return Json.obj("removed", true, "deleteFiles", deleteFiles);
	}

	private Object search(Map<String, List<String>> params) throws Exception {
		String queryStr = require(params, "q");
		int page = parseInt(param(params, "page", "0"), 0);

		WebQuery webQuery = new WebQuery(queryStr, page);

		Long minKB = parseLongOrNull(param(params, "minSizeKB", null));
		Long maxKB = parseLongOrNull(param(params, "maxSizeKB", null));
		if (minKB != null)
			webQuery.setMinimumSize(minKB, FilesizeUnit.KB);
		if (maxKB != null)
			webQuery.setMaximumSize(maxKB, FilesizeUnit.KB);

		// Note: an *empty* included-types / included-indexes collection makes the
		// underlying search match nothing, so only apply a filter when at least
		// one value actually resolved. Unknown values are simply ignored.
		List<String> typeNames = csv(param(params, "types", null));
		if (!typeNames.isEmpty()) {
			List<Parser> included = new ArrayList<Parser>();
			for (Parser parser : ParseService.getParsers())
				if (typeNames.contains(parser.getClass().getSimpleName()))
					included.add(parser);
			if (!included.isEmpty())
				webQuery.setIncludedTypes(included);
		}

		List<String> indexIds = csv(param(params, "indexes", null));
		if (!indexIds.isEmpty()) {
			List<LuceneIndex> included = new ArrayList<LuceneIndex>();
			for (LuceneIndex index : registry.getIndexes())
				if (indexIds.contains(WebServer.indexId(index)))
					included.add(index);
			if (!included.isEmpty())
				webQuery.setIncludedIndexes(included);
		}

		// Subfolder scope: repeated "folders" params, each a document unique-id
		// prefix as handed out by /api/index-tree.
		List<String> folderUids = paramList(params, "folders");
		if (!folderUids.isEmpty())
			webQuery.setIncludedFolders(folderUids);

		// Server-side ordering of the full result set (the web UI sorts other
		// columns client-side within the current page)
		String sort = param(params, "sort", "relevance");
		if (sort.equals("filename-date-desc"))
			webQuery.setSort(WebQuery.Sort.FILENAME_DATE_DESC);
		else if (sort.equals("filename-date-asc"))
			webQuery.setSort(WebQuery.Sort.FILENAME_DATE_ASC);

		Searcher.ResultPage resultPage;
		try {
			resultPage = searcher().search(webQuery);
		}
		catch (SearchException e) {
			throw new WebServer.HttpError(400, e.getMessage());
		}

		List<Object> results = new ArrayList<Object>();
		for (ResultDocument doc : resultPage.resultDocuments)
			results.add(resultToJson(doc));

		return Json.obj(
			"query", queryStr,
			"pageIndex", resultPage.pageIndex,
			"pageCount", resultPage.pageCount,
			"hitCount", resultPage.hitCount,
			"results", results);
	}

	private Object preview(Map<String, List<String>> params) throws Exception {
		String uid = require(params, "uid");
		ResultDocument doc = lookup(uid);

		if (doc.isEmail()) {
			MailResource mail = null;
			try {
				mail = doc.getMailResource();
				HighlightedString body = mail.getBody();
				return Json.obj(
					"uid", uid,
					"kind", "email",
					"title", doc.getTitle(),
					"sender", mail.getSender(),
					"recipients", new ArrayList<Object>(mail.getRecipients()),
					"text", body.getString(),
					"ranges", rangesToJson(body));
			}
			finally {
				if (mail != null)
					mail.dispose();
			}
		}

		HighlightedString text;
		try {
			text = doc.getHighlightedText();
		}
		catch (java.io.FileNotFoundException e) {
			throw new WebServer.HttpError(404, "Source file not found for: " + doc.getPathStr());
		}
		return Json.obj(
			"uid", uid,
			"kind", "file",
			"title", doc.getTitle(),
			"path", doc.getPathStr(),
			"text", text.getString(),
			"ranges", rangesToJson(text));
	}

	private Object file(Map<String, List<String>> params, HttpExchange exchange) throws Exception {
		if (!ProgramConf.Bool.WebAllowFileDownload.get())
			throw new WebServer.HttpError(403, "File download is disabled on this server");

		String uid = require(params, "uid");
		ResultDocument doc = lookup(uid);
		if (doc.isEmail())
			throw new WebServer.HttpError(400, "Result is an e-mail, not a file");

		FileResource resource = null;
		try {
			resource = doc.getFileResource();
			File file = resource.getFile();
			if (!file.isFile())
				throw new WebServer.HttpError(404, "Source file not found for: " + doc.getPathStr());

			exchange.getResponseHeaders().set("Content-Disposition",
				contentDisposition(file.getName()));
			WebServer.sendFile(exchange, file);
			return WebServer.HANDLED;
		}
		finally {
			if (resource != null)
				resource.dispose();
		}
	}

	// ==================================================================
	// Helpers
	// ==================================================================

	private ResultDocument lookup(String uid) throws Exception {
		ResultDocument doc = lookupOrNull(uid);
		if (doc == null)
			throw new WebServer.HttpError(404, "No document with uid: " + uid);
		return doc;
	}

	private ResultDocument lookupOrNull(String uid) throws Exception {
		List<ResultDocument> docs = searcher().list(Collections.singleton(uid));
		return docs.isEmpty() ? null : docs.get(0);
	}

	private Searcher searcher() {
		Searcher searcher = registry.getSearcher();
		if (searcher == null)
			throw new WebServer.HttpError(503, "Search index is still loading");
		return searcher;
	}

	/**
	 * Builds an RFC 6266 Content-Disposition value. HTTP header values must be
	 * ASCII, so non-ASCII file names go into the {@code filename*} parameter
	 * (RFC 5987, percent-encoded UTF-8) with an ASCII-only {@code filename}
	 * fallback for old clients.
	 */
	private static String contentDisposition(String name) {
		String ascii = name.replaceAll("[^\\x20-\\x7E]", "_").replace("\"", "'");
		String encoded;
		try {
			encoded = java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20");
		}
		catch (java.io.UnsupportedEncodingException e) {
			encoded = ascii;
		}
		return "attachment; filename=\"" + ascii + "\"; filename*=UTF-8''" + encoded;
	}

	private LuceneIndex findIndex(String id) {
		for (LuceneIndex index : registry.getIndexes())
			if (WebServer.indexId(index).equals(id))
				return index;
		throw new WebServer.HttpError(404, "No index with id: " + id);
	}

	private static void requireEditing() {
		if (!ProgramConf.Bool.WebAllowIndexEditing.get())
			throw new WebServer.HttpError(403, "Index editing is disabled on this server");
	}

	private static Map<String, Object> resultToJson(ResultDocument doc) {
		FilenameDate filenameDate = FilenameDate.parse(doc.getFilename());
		return Json.obj(
			"uid", doc.getUid(),
			"title", doc.getTitle(),
			"filename", doc.getFilename(),
			"path", doc.getPathStr(),
			"score", doc.getScore(),
			"sizeKB", doc.getSizeInKB(),
			"type", doc.getType(),
			"parser", doc.getParserName(),
			"authors", doc.getAuthors(),
			"sender", doc.getSender(),
			"lastModified", doc.getLastModifiedStr(),
			"date", doc.getDateStr(),
			"filenameDate", filenameDate == null ? null : filenameDate.toString(),
			"isEmail", doc.isEmail(),
			"isHtml", doc.isHtmlFile(),
			"isPdf", doc.isPdfFile());
	}

	private static List<Object> rangesToJson(HighlightedString string) {
		List<Object> ranges = new ArrayList<Object>();
		for (Range range : string.getRanges())
			ranges.add(Arrays.asList(range.start, range.length));
		return ranges;
	}

	private static int deepDocCount(ViewNode node) {
		int count = node.getDocumentIds().size();
		for (ViewNode child : node.getChildren())
			count += deepDocCount(child);
		return count;
	}

	private static boolean match(List<String> parts, String... expected) {
		if (parts.size() != expected.length)
			return false;
		for (int i = 0; i < expected.length; i++)
			if (!parts.get(i).equals(expected[i]))
				return false;
		return true;
	}

	private static String param(Map<String, List<String>> params, String name, String fallback) {
		List<String> values = params.get(name);
		return values == null || values.isEmpty() ? fallback : values.get(0);
	}

	private static List<String> paramList(Map<String, List<String>> params, String name) {
		List<String> values = params.get(name);
		List<String> out = new ArrayList<String>();
		if (values != null)
			for (String v : values)
				if (v != null && !v.isEmpty())
					out.add(v);
		return out;
	}

	private static String require(Map<String, List<String>> params, String name) {
		String value = param(params, name, null);
		if (value == null || value.isEmpty())
			throw new WebServer.HttpError(400, "Missing required parameter: " + name);
		return value;
	}

	private static List<String> csv(String value) {
		List<String> list = new ArrayList<String>();
		if (value == null || value.isEmpty())
			return list;
		for (String part : value.split(","))
			if (!part.trim().isEmpty())
				list.add(part.trim());
		return list;
	}

	private static int parseInt(String value, int fallback) {
		try {
			return Integer.parseInt(value.trim());
		}
		catch (Exception e) {
			return fallback;
		}
	}

	private static Long parseLongOrNull(String value) {
		if (value == null || value.isEmpty())
			return null;
		try {
			return Long.valueOf(value.trim());
		}
		catch (Exception e) {
			return null;
		}
	}

}
