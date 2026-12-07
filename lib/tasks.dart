import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'engine.dart';

enum TaskStatus { fetching, downloading, done, failed, cancelled }

class DownloadTask {
  DownloadTask({
    required this.id,
    required this.url,
    required this.audioOnly,
    required this.maxHeight,
  });

  final String id;
  final String url;
  final bool audioOnly;
  final int maxHeight;

  String title = '';
  String? thumbnail;
  int streams = 1;
  double progress = 0;
  int? eta;
  String? file;
  String? error;
  TaskStatus status = TaskStatus.fetching;

  bool get isActive => status == TaskStatus.fetching || status == TaskStatus.downloading;

  Map<String, dynamic> toJson() => {
        'id': id,
        'url': url,
        'audioOnly': audioOnly,
        'maxHeight': maxHeight,
        'title': title,
        'thumbnail': thumbnail,
        'streams': streams,
        'progress': progress,
        'file': file,
        'error': error,
        'status': status.name,
      };

  factory DownloadTask.fromJson(Map<String, dynamic> j) => DownloadTask(
        id: j['id'] as String,
        url: j['url'] as String,
        audioOnly: j['audioOnly'] as bool? ?? false,
        maxHeight: (j['maxHeight'] as num?)?.toInt() ?? 1080,
      )
        ..title = j['title'] as String? ?? ''
        ..thumbnail = j['thumbnail'] as String?
        ..streams = (j['streams'] as num?)?.toInt() ?? 1
        ..progress = (j['progress'] as num?)?.toDouble() ?? 0
        ..file = j['file'] as String?
        ..error = j['error'] as String?
        ..status = TaskStatus.values.firstWhere(
          (s) => s.name == j['status'],
          orElse: () => TaskStatus.failed,
        );
}

/// Applies a native event (live, or recorded while the UI was closed) to a task.
void applyEvent(DownloadTask t, DownloadEvent e) {
  switch (e.type) {
    case 'progress':
      if (t.status == TaskStatus.cancelled) return;
      t.status = TaskStatus.downloading;
      t.progress = (e.progress ?? t.progress).clamp(0, 100).toDouble();
      t.eta = e.eta;
    case 'done':
      t.status = TaskStatus.done;
      t.progress = 100;
      t.file = e.file;
      t.error = null;
    case 'error':
      if (t.status == TaskStatus.cancelled || e.cancelled) {
        t.status = TaskStatus.cancelled;
      } else {
        t.status = TaskStatus.failed;
        t.error = e.message;
      }
  }
}

const interruptedMessage = 'Interrupted: the app was stopped before this finished';

/// After the app starts, tasks saved as "running" may have finished, kept running, or died.
/// [active] is what the native side is still downloading, [results] what ended meanwhile.
void reconcileTasks(
  List<DownloadTask> tasks, {
  required Map<String, double> active,
  required List<DownloadEvent> results,
}) {
  final byId = {for (final r in results) r.id: r};
  for (final t in tasks) {
    if (!t.isActive) continue;
    final result = byId[t.id];
    if (active.containsKey(t.id)) {
      t.status = TaskStatus.downloading;
      t.progress = active[t.id]!;
    } else if (result != null) {
      applyEvent(t, result);
    } else {
      t.status = TaskStatus.failed;
      t.error = interruptedMessage;
    }
  }
}

/// Keeps the task list in a JSON file so it survives closing the app.
class TaskStore {
  TaskStore(String dir) : _file = File('$dir/tasks.json');

  final File _file;
  Future<void> _queue = Future.value();

  Future<List<DownloadTask>> load() async {
    try {
      if (!await _file.exists()) return [];
      final data = jsonDecode(await _file.readAsString()) as List<dynamic>;
      return [for (final j in data) DownloadTask.fromJson(j as Map<String, dynamic>)];
    } catch (_) {
      return []; // a corrupt file must not stop the app from starting
    }
  }

  /// Writes are queued so two quick saves can never overlap.
  Future<void> save(List<DownloadTask> tasks) {
    final json = jsonEncode([for (final t in tasks) t.toJson()]);
    _queue = _queue.then((_) async {
      try {
        final tmp = File('${_file.path}.tmp');
        await tmp.writeAsString(json, flush: true);
        await tmp.rename(_file.path);
      } catch (_) {
        // best effort: losing one save is better than crashing a download
      }
    });
    return _queue;
  }
}
