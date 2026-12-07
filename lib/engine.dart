import 'dart:async';

import 'package:flutter/services.dart';

/// Basic info about a link, as reported by yt-dlp.
class LinkInfo {
  LinkInfo({required this.title, this.uploader, this.thumbnail, this.duration});

  final String title;
  final String? uploader;
  final String? thumbnail;
  final int? duration; // seconds

  factory LinkInfo.fromMap(Map<dynamic, dynamic> m) => LinkInfo(
        title: (m['title'] as String?) ?? 'Untitled',
        uploader: m['uploader'] as String?,
        thumbnail: m['thumbnail'] as String?,
        duration: (m['duration'] as num?)?.toInt(),
      );
}

/// Event sent by the native side while a download runs.
class DownloadEvent {
  DownloadEvent({
    required this.id,
    required this.type,
    this.progress,
    this.eta,
    this.file,
    this.message,
  });

  final String id;
  final String type; // progress | done | error
  final double? progress; // 0..100
  final int? eta; // seconds
  final String? file;
  final String? message;

  factory DownloadEvent.fromMap(Map<dynamic, dynamic> m) => DownloadEvent(
        id: m['id'] as String,
        type: m['type'] as String,
        progress: (m['progress'] as num?)?.toDouble(),
        eta: (m['eta'] as num?)?.toInt(),
        file: m['file'] as String?,
        message: m['message'] as String?,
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
  }) =>
      _methods.invokeMethod('download', {
        'id': id,
        'url': url,
        'title': title,
        'audioOnly': audioOnly,
        'maxHeight': maxHeight,
      });

  static Future<void> cancel(String id) => _methods.invokeMethod('cancel', {'id': id});

  /// Updates yt-dlp itself right now. Returns DONE or ALREADY_UP_TO_DATE.
  static Future<String> updateEngine() async =>
      (await _methods.invokeMethod<String>('updateEngine')) ?? 'UNKNOWN';

  /// Updates yt-dlp at most once a day (the native side keeps the timestamp).
  /// Returns SKIPPED, DONE or ALREADY_UP_TO_DATE; throws if the update fails (e.g. offline).
  static Future<String> autoUpdate() async =>
      (await _methods.invokeMethod<String>('autoUpdate')) ?? 'UNKNOWN';
}
