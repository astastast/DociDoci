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
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import net.sourceforge.docfetcher.enums.Msg;
import net.sourceforge.docfetcher.enums.ProgramConf;
import net.sourceforge.docfetcher.enums.SystemConf;
import net.sourceforge.docfetcher.model.Cancelable;
import net.sourceforge.docfetcher.model.IndexLoadingProblems;
import net.sourceforge.docfetcher.model.IndexLoadingProblems.CorruptedIndex;
import net.sourceforge.docfetcher.model.IndexLoadingProblems.OverflowIndex;
import net.sourceforge.docfetcher.model.IndexRegistry;
import net.sourceforge.docfetcher.model.UncaughtErrorHandler;
import net.sourceforge.docfetcher.model.index.IndexingQueue;
import net.sourceforge.docfetcher.model.index.Task.CancelAction;
import net.sourceforge.docfetcher.model.index.Task.CancelHandler;
import net.sourceforge.docfetcher.model.search.Searcher;
import net.sourceforge.docfetcher.util.AppUtil;
import net.sourceforge.docfetcher.util.CharsetDetectorHelper;
import net.sourceforge.docfetcher.util.ConfLoader;
import net.sourceforge.docfetcher.util.Event;
import net.sourceforge.docfetcher.util.Util;

/**
 * Headless entrypoint for the DocFetcher server edition. It performs the same
 * bootstrap as {@link net.sourceforge.docfetcher.gui.Application} but without
 * creating an SWT {@code Display}, loads the index registry and then starts an
 * HTTP server ({@link WebServer}) that serves the web UI and JSON API.
 *
 * @author Tran Nam Quang
 */
public final class Main {

	// Must stay below the stop timeout in docker-compose.yml (30 s)
	private static final int SHUTDOWN_TIMEOUT_SECONDS = 25;

	private Main() {
	}

	public static void main(String[] args) throws Exception {
		System.setProperty("java.util.Arrays.useLegacyMergeSort", "true");

		// --- Load system constants (jar resource, or file when run from the IDE) ---
		boolean loaded = ConfLoader.loadFromStreamOrFile(
			net.sourceforge.docfetcher.Main.class, SystemConf.class,
			"system-conf.txt", "dev/system-conf.txt");
		if (!loaded) {
			Util.printErr("Couldn't find resource: system-conf.txt");
			System.exit(1);
		}

		AppUtil.Const.PROGRAM_NAME.set(SystemConf.Str.ProgramName.get());
		AppUtil.Const.PROGRAM_VERSION.set(SystemConf.Str.ProgramVersion.get());
		AppUtil.Const.PROGRAM_BUILD_DATE.set(SystemConf.Str.BuildDate.get());
		AppUtil.Const.USER_DIR_PATH.set(Util.USER_DIR_PATH);
		AppUtil.Const.IS_PORTABLE.set(SystemConf.Bool.IsPortable.get());
		AppUtil.Const.IS_DEVELOPMENT_VERSION.set(SystemConf.Bool.IsDevelopmentVersion.get());

		Msg.loadFromDisk();
		Msg.setCheckEnabled(false);
		AppUtil.Messages.system_error.set(Msg.system_error.get());
		AppUtil.Messages.confirm_operation.set(Msg.confirm_operation.get());
		AppUtil.Messages.invalid_operation.set(Msg.invalid_operation.get());
		AppUtil.Messages.program_died_stacktrace_written.set(Msg.report_bug.get());
		AppUtil.Messages.program_running_launch_another.set(Msg.program_running_launch_another.get());
		AppUtil.Messages.ok.set(Msg.ok.get());
		AppUtil.Messages.cancel.set(Msg.cancel.get());
		Msg.setCheckEnabled(true);
		AppUtil.Messages.checkInitialized();

		// --- Errors from the model layer just get logged; there is no GUI ---
		UncaughtErrorHandler.setHandler(new UncaughtErrorHandler.Handler() {
			public void handle(Throwable throwable, File file) {
				if (file != null)
					Util.printErr("Error while processing file: " + file);
				Util.printErr(throwable);
			}
		});

		// --- Program configuration (advanced settings file) ---
		loadProgramConf();

		// Log the effective charsets. sun.jnu.encoding must be UTF-8, otherwise
		// files/folders with non-ASCII names are silently skipped when indexing.
		Util.println("Charsets: file.encoding=" + System.getProperty("file.encoding")
			+ " sun.jnu.encoding=" + System.getProperty("sun.jnu.encoding")
			+ " default=" + java.nio.charset.Charset.defaultCharset());

		// --- Locate the index directory ---
		File indexParentDir = resolveIndexParentDir();
		Util.println("Using index directory: " + Util.getSystemAbsPath(indexParentDir));

		final IndexRegistry indexRegistry = new IndexRegistry(
			indexParentDir,
			ProgramConf.Int.UnpackCacheCapacity.get(),
			ProgramConf.Int.MaxLinesInProgressPanel.get());

		IndexLoadingProblems problems = indexRegistry.load(Cancelable.nullCancelable);
		reportLoadingProblems(problems);
		Util.println("Loaded " + indexRegistry.getIndexes().size() + " index(es).");

		final IndexingQueue queue = indexRegistry.getQueue();
		IndexingProgressTracker tracker = new IndexingProgressTracker();
		tracker.attachTo(queue);

		// --- Start the HTTP server ---
		final WebServer server = new WebServer(
			ProgramConf.Str.WebServerHost.get(),
			ProgramConf.Int.WebServerPort.get(),
			ProgramConf.Int.WebServerThreads.get(),
			new ApiHandlers(indexRegistry, tracker),
			resolveWebRoot());
		server.start();

		// --- Keep the folders given by the environment indexed ---
		final AutoIndexer autoIndexer = new AutoIndexer(
			indexRegistry,
			AutoIndexer.parseFolders(System.getenv(AutoIndexer.ENV_FOLDERS)),
			AutoIndexer.parseInterval(System.getenv(AutoIndexer.ENV_INTERVAL)));
		autoIndexer.start();

		Runtime.getRuntime().addShutdownHook(new Thread("docfetcher-server-shutdown") {
			public void run() {
				Util.println("Shutting down...");
				autoIndexer.stop();
				server.stop();

				/*
				 * Cancel the running indexing task and wait until the worker
				 * thread has saved what was indexed so far. Without waiting,
				 * the JVM would exit first and all progress on a new index
				 * would be lost. The searcher is needed for saving, so it must
				 * be shut down last.
				 */
				final CountDownLatch workerDone = new CountDownLatch(1);
				queue.evtWorkerThreadTerminated.add(new Event.Listener<Void>() {
					public void update(Void eventData) {
						workerDone.countDown();
					}
				});
				queue.shutdown(new CancelHandler() {
					public CancelAction cancel() {
						return CancelAction.KEEP;
					}
				});
				try {
					if (!workerDone.await(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS))
						Util.printErr("Indexing did not stop in time, its progress may be lost.");
					Searcher searcher = indexRegistry.getSearcher();
					if (searcher != null)
						searcher.shutdown();
				}
				catch (Exception e) {
					Util.printErr(e);
				}
			}
		});

		// Keep the JVM alive; the shutdown hook does the cleanup.
		new CountDownLatch(1).await();
	}

	private static void loadProgramConf() {
		// 1) Base configuration. In dev mode that is dist/program-conf.txt;
		//    otherwise the desktop app's shared file if present, else the
		//    full-defaults copy shipped with the server distribution.
		File base = null;
		if (SystemConf.Bool.IsDevelopmentVersion.get()) {
			base = new File("dist/program-conf.txt");
		}
		else {
			File[] candidates = {
				new File(AppUtil.getAppDataDir(), "conf/program-conf.txt"),
				new File("program-conf.txt")
			};
			for (File f : candidates)
				if (f.isFile()) { base = f; break; }
		}
		if (base != null)
			tryLoadConf(base);

		// 2) Server-only overrides (WebServerHost, WebServerPort, ...) applied on
		//    top of the base, so an operator can change just those without
		//    touching the shared configuration.
		File override = new File("server-conf.txt");
		if (override.isFile())
			tryLoadConf(override);
	}

	private static void tryLoadConf(File confFile) {
		try {
			ConfLoader.load(confFile, ProgramConf.class, false);
			Util.println("Loaded configuration: " + Util.getSystemAbsPath(confFile));
		}
		catch (Exception e) {
			Util.printErr("Could not load " + confFile + ": " + e.getMessage());
		}
	}

	private static File resolveIndexParentDir() {
		// 1) Explicit system property (handy for containers)
		String sysProp = System.getProperty("docfetcher.indexParentDir");
		if (sysProp != null && !sysProp.trim().isEmpty()) {
			File dir = new File(sysProp.trim());
			dir.mkdirs();
			return dir;
		}

		// 2) 'indexes' entry in misc/paths.txt (same mechanism as the desktop app)
		try {
			File pathsFile = new File("misc", "paths.txt");
			if (pathsFile.isFile()) {
				Properties props = CharsetDetectorHelper.load(pathsFile);
				String value = props.getProperty("indexes");
				if (value != null && !value.trim().isEmpty()) {
					File dir = new File(value.trim());
					dir.mkdirs();
					IndexRegistry.indexPathOverride = dir;
					return dir;
				}
			}
		}
		catch (Exception e) {
			// ignore
		}

		// 3) Default: the application data directory (or its 'indexes' subfolder
		//    for portable installations), exactly like the desktop app.
		File appDataDir = AppUtil.getAppDataDir();
		File dir = SystemConf.Bool.IsPortable.get()
			? new File(appDataDir, "indexes") : appDataDir;
		dir.mkdirs();
		return dir;
	}

	private static File resolveWebRoot() {
		for (String candidate : new String[] { "web", "dist/web" }) {
			File dir = new File(candidate);
			if (dir.isDirectory())
				return dir;
		}
		return null; // fall back to serving from the classpath (/web/**)
	}

	private static void reportLoadingProblems(IndexLoadingProblems problems) {
		for (CorruptedIndex ci : problems.getCorruptedIndexes())
			Util.printErr("Corrupted index skipped: "
				+ ci.index.getRootFolder().getDisplayName() + " - " + ci.ioException);
		for (OverflowIndex oi : problems.getOverflowIndexes())
			Util.printErr("Index skipped (folder hierarchy too deep): " + oi.file.getName());
	}

}
