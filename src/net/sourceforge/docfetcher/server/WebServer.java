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

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPOutputStream;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import net.sourceforge.docfetcher.model.LuceneIndex;
import net.sourceforge.docfetcher.model.UncaughtErrorHandler;
import net.sourceforge.docfetcher.util.Util;

/**
 * A thin wrapper around the JDK's {@link HttpServer}. It owns the socket and the
 * thread pool, does path-based routing, serves the static web UI and turns
 * uncaught exceptions into JSON error responses. All endpoint logic lives in
 * {@link ApiHandlers}.
 *
 * @author Tran Nam Quang
 */
public final class WebServer {

	/** Returned by a handler that has already written the full response itself. */
	static final Object HANDLED = new Object();

	/** A handler may throw this to produce a specific HTTP status code. */
	static final class HttpError extends RuntimeException {
		final int status;
		HttpError(int status, String message) {
			super(message);
			this.status = status;
		}
	}

	private final String host;
	private final int port;
	private final int threads;
	private final ApiHandlers api;
	private final File webRoot; // may be null -> serve from classpath

	private HttpServer server;
	private ExecutorService executor;

	public WebServer(String host, int port, int threads, ApiHandlers api, File webRoot) {
		this.host = host;
		this.port = port;
		this.threads = Math.max(1, threads);
		this.api = api;
		this.webRoot = webRoot;
	}

	public void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress(host, port), 0);
		executor = Executors.newFixedThreadPool(threads);
		server.setExecutor(executor);
		server.createContext("/", new HttpHandler() {
			public void handle(HttpExchange exchange) throws IOException {
				WebServer.this.dispatch(exchange);
			}
		});
		server.start();
		Util.println("DocFetcher server listening on http://" + host + ":" + port + "/");
	}

	public void stop() {
		if (server != null)
			server.stop(1);
		if (executor != null)
			executor.shutdownNow();
	}

	private void dispatch(HttpExchange exchange) throws IOException {
		String path = exchange.getRequestURI().getPath();
		try {
			if (path.equals("/api") || path.startsWith("/api/")) {
				String method = exchange.getRequestMethod();
				Map<String, List<String>> params = parseParams(exchange);
				Object result = api.dispatch(method, path, params, exchange);
				if (result != HANDLED)
					sendJson(exchange, 200, result);
			}
			else {
				serveStatic(exchange, path);
			}
		}
		catch (HttpError e) {
			sendJson(exchange, e.status, Json.obj("error", String.valueOf(e.getMessage())));
		}
		catch (Exception e) {
			UncaughtErrorHandler.handle(e, null);
			String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
			sendJson(exchange, 500, Json.obj("error", message));
		}
		finally {
			exchange.close();
		}
	}

	// ==================================================================
	// Request parsing
	// ==================================================================

	private Map<String, List<String>> parseParams(HttpExchange exchange) throws IOException {
		Map<String, List<String>> params = new LinkedHashMap<>();
		addQuery(params, exchange.getRequestURI().getRawQuery());
		String method = exchange.getRequestMethod();
		if (method.equals("POST") || method.equals("PUT")) {
			String contentType = firstHeader(exchange, "Content-Type", "");
			byte[] body = readAll(exchange.getRequestBody());
			if (contentType.startsWith("application/x-www-form-urlencoded"))
				addQuery(params, new String(body, StandardCharsets.UTF_8));
		}
		return params;
	}

	private static void addQuery(Map<String, List<String>> params, String query) {
		if (query == null || query.isEmpty())
			return;
		for (String pair : query.split("&")) {
			if (pair.isEmpty())
				continue;
			int eq = pair.indexOf('=');
			String key = eq >= 0 ? pair.substring(0, eq) : pair;
			String value = eq >= 0 ? pair.substring(eq + 1) : "";
			key = urlDecode(key);
			value = urlDecode(value);
			List<String> list = params.get(key);
			if (list == null) {
				list = new ArrayList<>();
				params.put(key, list);
			}
			list.add(value);
		}
	}

	private static String urlDecode(String s) {
		try {
			return URLDecoder.decode(s, StandardCharsets.UTF_8.name());
		}
		catch (Exception e) {
			return s;
		}
	}

	static String firstHeader(HttpExchange exchange, String name, String fallback) {
		List<String> values = exchange.getRequestHeaders().get(name);
		return values == null || values.isEmpty() ? fallback : values.get(0);
	}

	static byte[] readAll(InputStream in) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] buffer = new byte[8192];
		int n;
		while ((n = in.read(buffer)) != -1)
			out.write(buffer, 0, n);
		in.close();
		return out.toByteArray();
	}

	// ==================================================================
	// Response helpers
	// ==================================================================

	static void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
		byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
		exchange.getResponseHeaders().set("Cache-Control", "no-store");
		sendPossiblyCompressed(exchange, status, bytes);
	}

	// Search results and status snapshots can run into tens of KB; gzip them
	// when the client supports it. Not worth it for small bodies (below the
	// gzip header/footer overhead) or for sendBytes/sendFile (downloads and
	// static assets, which are cached with ETags instead - see serveStatic).
	private static final int GZIP_THRESHOLD = 512;

	private static void sendPossiblyCompressed(HttpExchange exchange, int status, byte[] bytes)
			throws IOException {
		String acceptEncoding = firstHeader(exchange, "Accept-Encoding", "");
		if (bytes.length > GZIP_THRESHOLD && acceptEncoding.contains("gzip")) {
			ByteArrayOutputStream buf = new ByteArrayOutputStream(bytes.length / 2);
			GZIPOutputStream gzip = new GZIPOutputStream(buf);
			gzip.write(bytes);
			gzip.close();
			bytes = buf.toByteArray();
			exchange.getResponseHeaders().set("Content-Encoding", "gzip");
		}
		exchange.sendResponseHeaders(status, bytes.length);
		OutputStream out = exchange.getResponseBody();
		out.write(bytes);
		out.close();
	}

	static void sendBytes(HttpExchange exchange, int status, String contentType, byte[] bytes)
			throws IOException {
		exchange.getResponseHeaders().set("Content-Type", contentType);
		exchange.sendResponseHeaders(status, bytes.length);
		OutputStream out = exchange.getResponseBody();
		out.write(bytes);
		out.close();
	}

	static void sendFile(HttpExchange exchange, File file) throws IOException {
		String contentType = Files.probeContentType(file.toPath());
		if (contentType == null)
			contentType = "application/octet-stream";
		exchange.getResponseHeaders().set("Content-Type", contentType);
		exchange.sendResponseHeaders(200, file.length());
		OutputStream out = exchange.getResponseBody();
		try {
			Files.copy(file.toPath(), out);
		}
		finally {
			out.close();
		}
	}

	// ==================================================================
	// Static files
	// ==================================================================

	/** An in-memory copy of one static file, refreshed when its source mtime changes. */
	private static final class CachedAsset {
		final long mtime;
		final byte[] content;
		final String etag;
		final String contentType;

		CachedAsset(long mtime, byte[] content, String etag, String contentType) {
			this.mtime = mtime;
			this.content = content;
			this.etag = etag;
			this.contentType = contentType;
		}
	}

	private final ConcurrentHashMap<String, CachedAsset> assetCache = new ConcurrentHashMap<>();

	private void serveStatic(HttpExchange exchange, String path) throws IOException {
		if (!exchange.getRequestMethod().equals("GET")) {
			sendJson(exchange, 405, Json.obj("error", "Method not allowed"));
			return;
		}
		String relative = path.equals("/") ? "index.html" : path.substring(1);
		if (relative.contains("..")) {
			sendJson(exchange, 400, Json.obj("error", "Bad path"));
			return;
		}

		CachedAsset asset = loadAsset(relative);
		if (asset == null) {
			sendJson(exchange, 404, Json.obj("error", "Not found: " + path));
			return;
		}

		// The files change only when this server restarts (or, in dev, when
		// edited on disk), so a validator-based cache is safe: the browser
		// always revalidates (no-cache), but a matching ETag costs just a 304
		// with no body instead of re-transferring the file.
		exchange.getResponseHeaders().set("Cache-Control", "no-cache");
		exchange.getResponseHeaders().set("ETag", asset.etag);
		if (asset.etag.equals(firstHeader(exchange, "If-None-Match", null))) {
			exchange.sendResponseHeaders(304, -1);
			return;
		}
		sendBytes(exchange, 200, asset.contentType, asset.content);
	}

	private CachedAsset loadAsset(String relative) throws IOException {
		CachedAsset cached = assetCache.get(relative);

		if (webRoot != null) {
			File file = new File(webRoot, relative);
			if (file.isFile() && file.getCanonicalPath().startsWith(webRoot.getCanonicalPath())) {
				long mtime = file.lastModified();
				if (cached != null && cached.mtime == mtime)
					return cached;
				byte[] content = Files.readAllBytes(file.toPath());
				CachedAsset fresh = new CachedAsset(
					mtime, content, weakEtag(mtime, content.length), contentTypeFor(relative));
				assetCache.put(relative, fresh);
				return fresh;
			}
		}

		// Classpath-packaged assets (inside the jar) never change while the
		// server is running, so once loaded they're cached for good.
		if (cached != null)
			return cached;
		InputStream in = WebServer.class.getResourceAsStream("/web/" + relative);
		if (in == null)
			return null;
		byte[] content = readAll(in);
		CachedAsset fresh = new CachedAsset(
			0, content, weakEtag(0, content.length), contentTypeFor(relative));
		assetCache.put(relative, fresh);
		return fresh;
	}

	private static String weakEtag(long mtime, int length) {
		return "W/\"" + Long.toHexString(mtime) + "-" + Integer.toHexString(length) + "\"";
	}

	private static String contentTypeFor(String name) {
		String lower = name.toLowerCase();
		if (lower.endsWith(".html")) return "text/html; charset=utf-8";
		if (lower.endsWith(".css"))  return "text/css; charset=utf-8";
		if (lower.endsWith(".js"))   return "application/javascript; charset=utf-8";
		if (lower.endsWith(".json")) return "application/json; charset=utf-8";
		if (lower.endsWith(".svg"))  return "image/svg+xml";
		if (lower.endsWith(".png"))  return "image/png";
		if (lower.endsWith(".ico"))  return "image/x-icon";
		return "application/octet-stream";
	}

	// ==================================================================
	// Shared: stable, URL-safe identifier for an index
	// ==================================================================

	// Every request that touches the index list (listIndexes, search?indexes=,
	// index-tree, findIndex) resolves an id per index, so cache the SHA-1
	// instead of re-hashing the same canonical path on every call.
	private static final ConcurrentHashMap<String, String> idCache = new ConcurrentHashMap<>();

	static String indexId(LuceneIndex index) {
		String rootPath = index.getCanonicalRootFile().getPath();
		String id = idCache.get(rootPath);
		if (id != null)
			return id;
		id = sha1Hex(rootPath);
		idCache.put(rootPath, id);
		return id;
	}

	private static String sha1Hex(String rootPath) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-1");
			byte[] digest = md.digest(rootPath.getBytes(StandardCharsets.UTF_8));
			StringBuilder sb = new StringBuilder();
			for (int i = 0; i < 8; i++)
				sb.append(String.format("%02x", digest[i] & 0xff));
			return sb.toString();
		}
		catch (Exception e) {
			return Integer.toHexString(rootPath.hashCode());
		}
	}

}
