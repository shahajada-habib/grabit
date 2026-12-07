import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:grabit/engine.dart';
import 'package:grabit/tasks.dart';

DownloadTask task(String id, TaskStatus status, {double progress = 0}) =>
    DownloadTask(id: id, url: 'https://example.com/$id', audioOnly: false, maxHeight: 1080)
      ..title = 'Title $id'
      ..status = status
      ..progress = progress;

void main() {
  group('applyEvent', () {
    test('progress moves a task to downloading and clamps the value', () {
      final t = task('a', TaskStatus.fetching);
      applyEvent(t, DownloadEvent(id: 'a', type: 'progress', progress: 140, eta: 12));
      expect(t.status, TaskStatus.downloading);
      expect(t.progress, 100);
      expect(t.eta, 12);
    });

    test('done stores the saved file', () {
      final t = task('a', TaskStatus.downloading, progress: 60);
      applyEvent(t, DownloadEvent(id: 'a', type: 'done', file: 'Downloads/Grabit/x.mp4'));
      expect(t.status, TaskStatus.done);
      expect(t.progress, 100);
      expect(t.file, 'Downloads/Grabit/x.mp4');
    });

    test('error after the user cancelled stays cancelled', () {
      final t = task('a', TaskStatus.cancelled);
      applyEvent(t, DownloadEvent(id: 'a', type: 'error', message: 'killed'));
      expect(t.status, TaskStatus.cancelled);
      expect(t.error, isNull);
    });

    test('a cancelled error from the engine marks the task cancelled', () {
      final t = task('a', TaskStatus.downloading);
      applyEvent(t, DownloadEvent(id: 'a', type: 'error', message: 'x', cancelled: true));
      expect(t.status, TaskStatus.cancelled);
    });

    test('a real error marks the task failed with the message', () {
      final t = task('a', TaskStatus.downloading);
      applyEvent(t, DownloadEvent(id: 'a', type: 'error', message: 'HTTP Error 404'));
      expect(t.status, TaskStatus.failed);
      expect(t.error, 'HTTP Error 404');
    });

    test('late progress does not revive a cancelled task', () {
      final t = task('a', TaskStatus.cancelled);
      applyEvent(t, DownloadEvent(id: 'a', type: 'progress', progress: 50));
      expect(t.status, TaskStatus.cancelled);
    });
  });

  group('reconcileTasks', () {
    test('keeps tasks that are still running natively and takes their progress', () {
      final t = task('a', TaskStatus.downloading, progress: 10);
      reconcileTasks([t], active: {'a': 55.0}, results: []);
      expect(t.status, TaskStatus.downloading);
      expect(t.progress, 55.0);
    });

    test('applies results recorded while the UI was closed', () {
      final done = task('a', TaskStatus.downloading);
      final failed = task('b', TaskStatus.downloading);
      reconcileTasks(
        [done, failed],
        active: {},
        results: [
          DownloadEvent(id: 'a', type: 'done', file: 'Downloads/Grabit/a.mp4'),
          DownloadEvent(id: 'b', type: 'error', message: 'boom'),
        ],
      );
      expect(done.status, TaskStatus.done);
      expect(done.file, 'Downloads/Grabit/a.mp4');
      expect(failed.status, TaskStatus.failed);
      expect(failed.error, 'boom');
    });

    test('marks tasks with no trace as interrupted', () {
      final fetching = task('a', TaskStatus.fetching);
      final running = task('b', TaskStatus.downloading);
      reconcileTasks([fetching, running], active: {}, results: []);
      expect(fetching.status, TaskStatus.failed);
      expect(fetching.error, interruptedMessage);
      expect(running.status, TaskStatus.failed);
    });

    test('leaves finished tasks alone', () {
      final t = task('a', TaskStatus.done, progress: 100);
      reconcileTasks([t], active: {}, results: [DownloadEvent(id: 'a', type: 'error', message: 'x')]);
      expect(t.status, TaskStatus.done);
    });
  });

  group('TaskStore', () {
    late Directory dir;
    setUp(() => dir = Directory.systemTemp.createTempSync('grabit_test_'));
    tearDown(() => dir.deleteSync(recursive: true));

    test('round-trips tasks through the file', () async {
      final store = TaskStore(dir.path);
      final t = task('a', TaskStatus.done, progress: 100)
        ..thumbnail = 'https://example.com/t.jpg'
        ..streams = 2
        ..file = 'Downloads/Grabit/a.mp4';
      await store.save([t, task('b', TaskStatus.failed)..error = 'nope']);

      final loaded = await TaskStore(dir.path).load();
      expect(loaded.map((e) => e.id), ['a', 'b']);
      expect(loaded[0].status, TaskStatus.done);
      expect(loaded[0].streams, 2);
      expect(loaded[0].file, 'Downloads/Grabit/a.mp4');
      expect(loaded[0].thumbnail, 'https://example.com/t.jpg');
      expect(loaded[1].error, 'nope');
    });

    test('loads an empty list when there is no file or it is corrupt', () async {
      expect(await TaskStore(dir.path).load(), isEmpty);
      File('${dir.path}/tasks.json').writeAsStringSync('{not json');
      expect(await TaskStore(dir.path).load(), isEmpty);
    });

    test('quick successive saves end with the last one', () async {
      final store = TaskStore(dir.path);
      store.save([task('a', TaskStatus.fetching)]);
      store.save([task('a', TaskStatus.downloading)]);
      await store.save([task('a', TaskStatus.done)]);
      expect((await store.load()).single.status, TaskStatus.done);
    });
  });
}
