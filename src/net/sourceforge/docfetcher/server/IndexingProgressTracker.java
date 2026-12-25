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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

import net.sourceforge.docfetcher.model.LuceneIndex;
import net.sourceforge.docfetcher.model.TreeNode;
import net.sourceforge.docfetcher.model.index.DelegatingReporter.ExistingMessagesHandler;
import net.sourceforge.docfetcher.model.index.IndexingError;
import net.sourceforge.docfetcher.model.index.IndexingInfo;
import net.sourceforge.docfetcher.model.index.IndexingQueue;
import net.sourceforge.docfetcher.model.index.IndexingQueue.ExistingTasksHandler;
import net.sourceforge.docfetcher.model.index.IndexingReporter;
import net.sourceforge.docfetcher.model.index.Task;
import net.sourceforge.docfetcher.model.index.Task.CancelAction;
import net.sourceforge.docfetcher.model.index.Task.CancelHandler;
import net.sourceforge.docfetcher.util.Event;

/**
 * The server's integration point with the {@link IndexingQueue}. It does three
 * things for every task that enters the queue:
 * <ul>
 * <li>marks it {@code READY} so it runs immediately - the desktop app defers
 * this until the user confirms the indexing dialog, but the server has no such
 * step and indexes with default settings;</li>
 * <li>removes it from the queue when it has finished with errors;</li>
 * <li>keeps a snapshot of its progress, so the web UI can poll
 * {@code /api/indexing/status}.</li>
 * </ul>
 *
 * @author Tran Nam Quang
 */
final class IndexingProgressTracker {

	enum Phase {
		QUEUED, RUNNING, DONE, DONE_WITH_ERRORS, CANCELLED
	}

	static final class TaskProgress {
		volatile String indexId;
		volatile String indexName;
		volatile String action;
		volatile Phase phase = Phase.QUEUED;
		volatile int filesProcessed;
		volatile String currentFile = "";
		volatile long startTime;
		volatile long endTime;
		final ConcurrentLinkedQueue<Map<String, Object>> errors = new ConcurrentLinkedQueue<>();

		// The polling snapshot carries only compact errors; stack traces and
		// exception chains are fetched on demand via errorsFor().
		Map<String, Object> toJson() {
			List<Object> compact = new ArrayList<Object>();
			for (Map<String, Object> full : errors)
				compact.add(compactError(full));
			return Json.obj(
				"indexId", indexId,
				"indexName", indexName,
				"action", action,
				"phase", phase.name(),
				"filesProcessed", filesProcessed,
				"currentFile", currentFile,
				"startTime", startTime,
				"endTime", endTime,
				"errorCount", errors.size(),
				"errors", compact);
		}
	}

	private static Map<String, Object> compactError(Map<String, Object> full) {
		return Json.obj(
			"type", full.get("type"),
			"name", full.get("name"),
			"path", full.get("path"),
			"message", full.get("message"),
			"time", full.get("time"),
			"hasDetail", full.containsKey("exception") || full.containsKey("trace"));
	}

	/** Notified when a task reaches a terminal state, so caches derived from the index can be dropped. */
	interface FinishListener {
		void taskFinished(String indexId);
	}

	private volatile FinishListener finishListener;

	void setFinishListener(FinishListener listener) {
		this.finishListener = listener;
	}

	private void fireFinished(String indexId) {
		FinishListener l = finishListener;
		if (l != null)
			l.taskFinished(indexId);
	}

	/** Full error detail (including stack traces) for the most recent task of one index. */
	List<Object> errorsFor(String indexId) {
		TaskProgress progress = byIndex.get(indexId);
		if (progress == null)
			return new ArrayList<Object>();
		return new ArrayList<Object>(progress.errors);
	}

	private static final int MAX_ERRORS_KEPT = 50;

	// Keyed by index id; keeps the most recent task per index.
	private final ConcurrentHashMap<String, TaskProgress> byIndex = new ConcurrentHashMap<>();

	private final Event.Listener<Task> addedListener = new Event.Listener<Task>() {
		public void update(Task task) {
			onTaskAdded(task);
		}
	};

	private final Event.Listener<Task> removedListener = new Event.Listener<Task>() {
		public void update(Task task) {
			onTaskRemoved(task);
		}
	};

	void attachTo(IndexingQueue queue) {
		queue.addListeners(new ExistingTasksHandler() {
			public void handleExistingTasks(List<Task> tasks) {
				for (Task task : tasks)
					onTaskAdded(task);
			}
		}, addedListener, removedListener);
	}

	List<Object> snapshot() {
		List<Object> list = new ArrayList<Object>();
		for (TaskProgress progress : byIndex.values())
			list.add(progress.toJson());
		return list;
	}

	private void onTaskAdded(final Task task) {
		final LuceneIndex index = task.getLuceneIndex();
		final String indexId = WebServer.indexId(index);

		final TaskProgress progress = new TaskProgress();
		progress.indexId = indexId;
		progress.indexName = index.getRootFolder().getDisplayName();
		progress.action = actionName(task);
		byIndex.put(indexId, progress);

		task.attachReporter(new IndexingReporter() {
			public void setStartTime(long time) {
				progress.phase = Phase.RUNNING;
				progress.startTime = time;
			}

			public void setEndTime(long time) {
				progress.endTime = time;
			}

			public void info(IndexingInfo info) {
				progress.filesProcessed = info.getNumber();
				progress.currentFile = info.getTreeNode().getDisplayName();
			}

			public void fail(IndexingError error) {
				addError(progress, describe(error));
			}
		}, new ExistingMessagesHandler() {
			public void handleMessages(List<IndexingInfo> infos, List<IndexingError> errors) {
				if (!infos.isEmpty()) {
					IndexingInfo last = infos.get(infos.size() - 1);
					progress.filesProcessed = last.getNumber();
					progress.currentFile = last.getTreeNode().getDisplayName();
				}
				for (IndexingError error : errors)
					addError(progress, describe(error));
			}
		});

		task.evtFinished.add(new Event.Listener<Boolean>() {
			public void update(Boolean hadErrors) {
				progress.endTime = System.currentTimeMillis();
				progress.phase = Boolean.TRUE.equals(hadErrors)
					? Phase.DONE_WITH_ERRORS : Phase.DONE;
				fireFinished(indexId);

				/*
				 * Create and rebuild tasks that had errors stay in the queue
				 * until the desktop app's indexing dialog is closed. Remove
				 * them here, otherwise all later requests to create or rebuild
				 * an index for the same folder would be rejected.
				 */
				task.remove(new CancelHandler() {
					public CancelAction cancel() {
						return null; // not called, the task isn't running anymore
					}
				});
			}
		});

		/*
		 * Create and rebuild tasks enter the queue in NOT_READY state and wait
		 * for the desktop app's indexing dialog to be confirmed. There is no
		 * such dialog here, so start them right away. Update tasks are already
		 * READY and setReady() is a no-op for them.
		 */
		task.setReady();
	}

	private void onTaskRemoved(Task task) {
		TaskProgress progress = byIndex.get(WebServer.indexId(task.getLuceneIndex()));
		if (progress != null && progress.phase != Phase.DONE
				&& progress.phase != Phase.DONE_WITH_ERRORS) {
			progress.phase = Phase.CANCELLED;
			progress.endTime = System.currentTimeMillis();
			fireFinished(progress.indexId);
		}
	}

	private static void addError(TaskProgress progress, Map<String, Object> error) {
		progress.errors.add(error);
		while (progress.errors.size() > MAX_ERRORS_KEPT)
			progress.errors.poll();
	}

	private static String actionName(Task task) {
		for (Task.IndexAction action : Task.IndexAction.values())
			if (task.is(action))
				return action.name();
		return "UNKNOWN";
	}

	private static Map<String, Object> describe(IndexingError error) {
		TreeNode node = error.getTreeNode();

		String path = "";
		if (node != null) {
			try {
				path = node.getPath().getPath();
			}
			catch (Exception e) {
				path = node.getName();
			}
		}

		Map<String, Object> m = Json.obj(
			"type", error.getErrorType().name(),
			"name", node != null ? node.getDisplayName() : "?",
			"path", path,
			"message", error.getLocalizedMessage(),
			"time", System.currentTimeMillis());

		Throwable t = error.getThrowable();
		if (t != null) {
			m.put("exception", throwableLine(t));

			Throwable root = t;
			int guard = 0;
			while (root.getCause() != null && root.getCause() != root && guard++ < 20)
				root = root.getCause();
			if (root != t)
				m.put("cause", throwableLine(root));

			List<Object> trace = new ArrayList<Object>();
			StackTraceElement[] frames = t.getStackTrace();
			for (int i = 0; i < frames.length && i < 15; i++)
				trace.add(frames[i].toString());
			if (frames.length > 15)
				trace.add("... " + (frames.length - 15) + " more");
			m.put("trace", trace);
		}
		return m;
	}

	private static String throwableLine(Throwable t) {
		String msg = t.getMessage();
		return msg != null && !msg.isEmpty()
			? t.getClass().getName() + ": " + msg
			: t.getClass().getName();
	}

}
