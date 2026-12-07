import 'dart:async';

import 'package:flutter/services.dart';

/// Basic info about a link, as reported by yt-dlp.
class LinkInfo {
  LinkInfo({
    required this.title,
    this.uploader,
    this.thumbnail,
    this.duration,
    this.streams = 1,
  });

  final String title;
  final String? uploader;
  final String? thumbnail;
  final int? duration; // seconds

  /// 2 when video and audio are separate streams that get merged, else 1.
  final int streams;

  factory LinkInfo.fromMap(Map<dynamic, dynamic> m) => LinkInfo(
        title: (m['title'] as String?) ?? 'Untitled',
        uploader: m['uploader'] as String?,
        thumbnail: m['thumbnail'] as String?,
        duration: (m['duration'] as num?)?.toInt(),
        streams: (m['streams'] as num?)?.toInt() ?? 1,
      );
}

/// Event sent by the native side while a download runs (or recorded when it ended).
class DownloadEvent {
  DownloadEvent({
    required this.id,
    required this.type,
    this.progress,
    this.eta,
    this.file,
    this.message,
    this.cancelled = false,
  });

  final String id;
  final String type; // progress | done | error
  final double? progress; // 0..100
  final int? eta; // seconds
  final String? file;
  final String? message;
  final bool cancelled;

  factory DownloadEvent.fromMap(Map<dynamic, dynamic> m) => DownloadEvent(
        id: m['id'] as String,
        type: m['type'] as String,
        progress: (m['progress'] as num?)?.toDouble(),
        eta: (m['eta'] as num?)?.toInt(),
        file: m['file'] as String?,
        message: m['message'] as String?,
        cancelled: m['cancelled'] == true,
      );
}

/// Thin wrapper over the Kotlin bridge (yt-dlp + ffmpeg on Android).
class Engine {
  Engine._();

  static const _methods = MethodChannel('grabit/engine');
  static const _events = EventChannel('grabit/progress');

  static final Stream<DownloadEvent> events = _events
      .receiveBroadcastStream()
      .map((e) => DownloadEvent.fromMap(e as Map<dynamic, dynamic>))
      .asBroadcastStream();

  static Future<void> init() => _methods.invokeMethod('init');

  /// App-private folder where the task list is stored. Empty when unavailable.
  static Future<String> dataDir() async =>
      (await _methods.invokeMethod<String>('dataDir')) ?? '';

  static Future<LinkInfo> getInfo(String url) async {
    final m = await _methods.invokeMapMethod<dynamic, dynamic>('getInfo', {'url': url});
    return LinkInfo.fromMap(m!);
  }

  static Future<void> download({
    required String id,
    required String url,
    required String title,
    required bool audioOnly,
    required int maxHeight,
    required int streams,
  }) =>
      _methods.invokeMethod('download', {
        'id': id,
        'url': url,
        'title': title,
        'audioOnly': audioOnly,
        'maxHeight': maxHeight,
        'streams': streams,
      });

  static Future<void> cancel(String id) => _methods.invokeMethod('cancel', {'id': id});

  /// Downloads that are running right now (they keep going while the UI is closed): id -> percent.
  static Future<Map<String, double>> activeDownloads() async {
    final list = await _methods.invokeListMethod<dynamic>('activeDownloads') ?? const [];
    return {
      for (final e in list)
        (e as Map<dynamic, dynamic>)['id'] as String: ((e['progress'] as num?) ?? 0).toDouble(),
    };
  }

  /// Results of downloads that ended since the last call (also while the UI was closed).
  static Future<List<DownloadEvent>> takeResults() async {
    final list = await _methods.invokeListMethod<dynamic>('takeResults') ?? const [];
    return [for (final e in list) DownloadEvent.fromMap(e as Map<dynamic, dynamic>)];
  }

  /// Updates yt-dlp itself right now. Returns DONE or ALREADY_UP_TO_DATE.
  static Future<String> updateEngine() async =>
      (await _methods.invokeMethod<String>('updateEngine')) ?? 'UNKNOWN';

  /// Updates yt-dlp at most once a day (the native side keeps the timestamp).
  /// Returns SKIPPED, DONE or ALREADY_UP_TO_DATE; throws if the update fails (e.g. offline).
  static Future<String> autoUpdate() async =>
      (await _methods.invokeMethod<String>('autoUpdate')) ?? 'UNKNOWN';
}
