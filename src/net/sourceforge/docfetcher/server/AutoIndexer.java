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
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import net.sourceforge.docfetcher.model.IndexRegistry;
import net.sourceforge.docfetcher.model.LuceneIndex;
import net.sourceforge.docfetcher.model.index.IndexingQueue.Rejection;
import net.sourceforge.docfetcher.model.index.Task.IndexAction;
import net.sourceforge.docfetcher.model.index.file.FileIndex;
import net.sourceforge.docfetcher.util.Util;
import net.sourceforge.docfetcher.util.annotations.NotNull;
import net.sourceforge.docfetcher.util.annotations.Nullable;

/**
 * Creates and updates indexes without user interaction. It is configured with
 * two environment variables:
 * <ul>
 * <li>{@code DOCFETCHER_AUTO_INDEX}: folders to index automatically, separated
 * by ':'. The indexes are created if they don't exist yet.</li>
 * <li>{@code DOCFETCHER_UPDATE_INTERVAL}: minutes between two updates, default
 * {@value #DEFAULT_INTERVAL}. 0 means: only update when the server starts. If
 * this variable is set, all existing indexes are updated, including those
 * created in the web interface, otherwise only those of the folders above.</li>
 * </ul>
 * Polling is used instead of file system events because the latter don't work
 * for network mounts (NFS, SMB), which are common for this kind of setup.
 *
 * @author Tran Nam Quang
 */
final class AutoIndexer {

	static final String ENV_FOLDERS = "DOCFETCHER_AUTO_INDEX";
	static final String ENV_INTERVAL = "DOCFETCHER_UPDATE_INTERVAL";
	static final int DEFAULT_INTERVAL = 60;

	private final IndexRegistry registry;
	private final List<File> folders;
	private final boolean updateAll;
	private final int intervalMinutes;

	private final ScheduledExecutorService executor =
		Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
			public Thread newThread(Runnable r) {
				Thread thread = new Thread(r, "docfetcher-auto-indexer");
				thread.setDaemon(true);
				return thread;
			}
		});

	/**
	 * The last two parameters are the values of the environment variables, null
	 * if not set.
	 */
	AutoIndexer(@NotNull IndexRegistry registry, @Nullable String folders, @Nullable String interval) {
		this.registry = registry;
		this.folders = parseFolders(folders);
		this.updateAll = interval != null && !interval.trim().isEmpty();
		this.intervalMinutes = parseInterval(interval);
	}

	void start() {
		if (folders.isEmpty() && !updateAll)
			return;
		if (!folders.isEmpty())
			Util.println("Auto-indexing " + folders);
		Util.println("Updating " + (updateAll ? "all" : "auto-created") + " indexes "
			+ (intervalMinutes > 0 ? "every " + intervalMinutes + " min" : "on startup only"));
		Runnable task = new Runnable() {
			public void run() {
				// An exception must not escape, it would silently cancel all
				// future runs.
				try {
					List<LuceneIndex> indexes = registry.getIndexes();
					for (File folder : folders) {
						LuceneIndex index = findIndex(indexes, folder);
						if (index == null)
							create(folder);
						else if (!updateAll)
							update(index);
					}
					if (updateAll)
						for (LuceneIndex index : indexes)
							update(index);
				}
				catch (Exception e) {
					Util.printErr("Auto-indexing failed");
					Util.printErr(e);
				}
			}
		};
		if (intervalMinutes > 0)
			executor.scheduleWithFixedDelay(task, 0, intervalMinutes, TimeUnit.MINUTES);
		else
			executor.execute(task);
	}

	void stop() {
		executor.shutdownNow();
	}

	private void create(@NotNull File folder) {
		if (!isAvailable(folder))
			return;
		Rejection rejection = registry.getQueue().addTask(
			new FileIndex(registry.getIndexParentDir(), folder), IndexAction.CREATE);
		// The other rejections just mean that the work is already queued
		if (rejection == Rejection.OVERLAP_WITH_REGISTRY || rejection == Rejection.OVERLAP_WITH_QUEUE)
			Util.printErr("Auto-indexing skipped, folder overlaps with another index: " + folder);
	}

	private void update(@NotNull LuceneIndex index) {
		if (isAvailable(index.getCanonicalRootFile()))
			registry.getQueue().addTask(index, IndexAction.UPDATE);
	}

	/**
	 * Returns false if the given folder is empty or the given file is missing.
	 * This most likely means that the disk or network share behind it isn't
	 * mounted right now. Updating the index anyway would remove all documents
	 * from it.
	 */
	private static boolean isAvailable(@NotNull File root) {
		if (root.isFile())
			return true;
		String[] children = root.list();
		if (children != null && children.length > 0)
			return true;
		Util.printErr("Auto-indexing skipped, folder is missing, unreadable or empty: " + root);
		return false;
	}

	@Nullable
	private static LuceneIndex findIndex(@NotNull List<LuceneIndex> indexes, @NotNull File folder) {
		File canonical = Util.getCanonicalFile(folder);
		for (LuceneIndex index : indexes)
			if (!index.isEmailIndex() && index.getCanonicalRootFile().equals(canonical))
				return index;
		return null;
	}

	@NotNull
	static List<File> parseFolders(@Nullable String value) {
		List<File> folders = new ArrayList<File>();
		if (value != null)
			for (String part : value.split(File.pathSeparator))
				if (!part.trim().isEmpty())
					folders.add(new File(part.trim()));
		return folders;
	}

	static int parseInterval(@Nullable String value) {
		if (value == null || value.trim().isEmpty())
			return DEFAULT_INTERVAL;
		try {
			return Math.max(0, Integer.parseInt(value.trim()));
		}
		catch (NumberFormatException e) {
			Util.printErr("Ignoring invalid " + ENV_INTERVAL + ": " + value);
			return DEFAULT_INTERVAL;
		}
	}

}
