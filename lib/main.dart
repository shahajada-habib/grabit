import 'dart:async';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import 'engine.dart';

void main() {
  runApp(const GrabitApp());
}

class GrabitApp extends StatelessWidget {
  const GrabitApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Grabit',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(seedColor: const Color(0xFFFF7A1A)),
        useMaterial3: true,
      ),
      darkTheme: ThemeData(
        colorScheme: ColorScheme.fromSeed(
          seedColor: const Color(0xFFFF7A1A),
          brightness: Brightness.dark,
        ),
        useMaterial3: true,
      ),
      home: const HomePage(),
    );
  }
}

enum TaskStatus { fetching, downloading, done, failed, cancelled }

class DownloadTask {
  DownloadTask({required this.id, required this.url, required this.audioOnly});

  final String id;
  final String url;
  final bool audioOnly;
  String title = '';
  String? thumbnail;
  double progress = 0;
  int? eta;
  String? file;
  String? error;
  TaskStatus status = TaskStatus.fetching;
}

class HomePage extends StatefulWidget {
  const HomePage({super.key});

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  final _link = TextEditingController();
  final _tasks = <DownloadTask>[];
  late final StreamSubscription<DownloadEvent> _sub;

  bool _audioOnly = false;
  int _maxHeight = 1080;
  String? _engineError;
  var _counter = 0;

  @override
  void initState() {
    super.initState();
    _sub = Engine.events.listen(_onEvent);
    _startEngine();
  }

  Future<void> _startEngine() async {
    try {
      await Engine.init();
    } on PlatformException catch (e) {
      if (mounted) setState(() => _engineError = e.message ?? '$e');
      return;
    }
    // Keep yt-dlp fresh: sites break often. Failing (e.g. offline) is not worth bothering the user.
    try {
      final status = await Engine.autoUpdate();
      if (status == 'DONE' && mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(content: Text('yt-dlp updated to the latest version')),
        );
      }
    } on PlatformException {
      // ignore
    }
  }

  @override
  void dispose() {
    _sub.cancel();
    _link.dispose();
    super.dispose();
  }

  void _onEvent(DownloadEvent e) {
    final i = _tasks.indexWhere((t) => t.id == e.id);
    if (i < 0) return;
    final t = _tasks[i];
    setState(() {
      switch (e.type) {
        case 'progress':
          t.status = TaskStatus.downloading;
          t.progress = (e.progress ?? t.progress).clamp(0, 100).toDouble();
          t.eta = e.eta;
        case 'done':
          t.status = TaskStatus.done;
          t.progress = 100;
          t.file = e.file;
        case 'error':
          if (t.status != TaskStatus.cancelled) {
            t.status = TaskStatus.failed;
            t.error = e.message;
          }
      }
    });
  }

  Future<void> _paste() async {
    final data = await Clipboard.getData(Clipboard.kTextPlain);
    final text = data?.text?.trim();
    if (text != null && text.isNotEmpty) {
      _link.text = text;
    }
  }

  Future<void> _add() async {
    final url = _extractUrl(_link.text);
    if (url == null) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('Paste a valid link first')),
      );
      return;
    }
    FocusScope.of(context).unfocus();
    _link.clear();

    final task = DownloadTask(
      id: 'dl${DateTime.now().millisecondsSinceEpoch}_${_counter++}',
      url: url,
      audioOnly: _audioOnly,
    )..title = url;
    setState(() => _tasks.insert(0, task));

    try {
      final info = await Engine.getInfo(url);
      setState(() {
        task.title = info.title;
        task.thumbnail = info.thumbnail;
        task.status = TaskStatus.downloading;
      });
      await Engine.download(
        id: task.id,
        url: url,
        title: task.title,
        audioOnly: task.audioOnly,
        maxHeight: _maxHeight,
      );
    } on PlatformException catch (e) {
      setState(() {
        task.status = TaskStatus.failed;
        task.error = e.message;
      });
    }
  }

  Future<void> _cancel(DownloadTask t) async {
    setState(() => t.status = TaskStatus.cancelled);
    await Engine.cancel(t.id);
  }

  Future<void> _updateEngine() async {
    final messenger = ScaffoldMessenger.of(context);
    messenger.showSnackBar(const SnackBar(content: Text('Updating yt-dlp…')));
    try {
      final status = await Engine.updateEngine();
      messenger.showSnackBar(SnackBar(
        content: Text(status == 'ALREADY_UP_TO_DATE' ? 'yt-dlp is up to date' : 'yt-dlp updated'),
      ));
    } on PlatformException catch (e) {
      messenger.showSnackBar(SnackBar(content: Text('Update failed: ${e.message}')));
    }
  }

  static String? _extractUrl(String text) {
    final m = RegExp(r'https?://\S+').firstMatch(text);
    return m?.group(0);
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Scaffold(
      appBar: AppBar(
        title: const Text('Grabit'),
        actions: [
          IconButton(
            tooltip: 'Update yt-dlp',
            icon: const Icon(Icons.system_update_alt),
            onPressed: _updateEngine,
          ),
        ],
      ),
      body: Column(
        children: [
          if (_engineError != null)
            MaterialBanner(
              content: Text('Engine failed to start: $_engineError'),
              actions: [
                TextButton(
                  onPressed: () => setState(() => _engineError = null),
                  child: const Text('Dismiss'),
                ),
              ],
            ),
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 8, 16, 0),
            child: Column(
              children: [
                TextField(
                  controller: _link,
                  keyboardType: TextInputType.url,
                  textInputAction: TextInputAction.go,
                  onSubmitted: (_) => _add(),
                  decoration: InputDecoration(
                    border: const OutlineInputBorder(),
                    hintText: 'Paste a video or file link',
                    suffixIcon: IconButton(
                      tooltip: 'Paste',
                      icon: const Icon(Icons.content_paste),
                      onPressed: _paste,
                    ),
                  ),
                ),
                const SizedBox(height: 12),
                Row(
                  children: [
                    SegmentedButton<bool>(
                      showSelectedIcon: false,
                      segments: const [
                        ButtonSegment(value: false, label: Text('Video'), icon: Icon(Icons.movie)),
                        ButtonSegment(value: true, label: Text('MP3'), icon: Icon(Icons.music_note)),
                      ],
                      selected: {_audioOnly},
                      onSelectionChanged: (s) => setState(() => _audioOnly = s.first),
                    ),
                    const SizedBox(width: 12),
                    if (!_audioOnly)
                      DropdownButton<int>(
                        value: _maxHeight,
                        items: const [
                          DropdownMenuItem(value: 480, child: Text('480p')),
                          DropdownMenuItem(value: 720, child: Text('720p')),
                          DropdownMenuItem(value: 1080, child: Text('1080p')),
                          DropdownMenuItem(value: 2160, child: Text('4K')),
                        ],
                        onChanged: (v) => setState(() => _maxHeight = v ?? 1080),
                      ),
                  ],
                ),
                const SizedBox(height: 12),
                SizedBox(
                  width: double.infinity,
                  child: FilledButton.icon(
                    onPressed: _add,
                    icon: const Icon(Icons.download),
                    label: const Text('Download'),
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 8),
          Expanded(
            child: _tasks.isEmpty
                ? Center(
                    child: Text(
                      'Paste a link to start',
                      style: TextStyle(color: scheme.outline),
                    ),
                  )
                : ListView.builder(
                    itemCount: _tasks.length,
                    itemBuilder: (_, i) => _TaskTile(task: _tasks[i], onCancel: _cancel),
                  ),
          ),
        ],
      ),
    );
  }
}

class _TaskTile extends StatelessWidget {
  const _TaskTile({required this.task, required this.onCancel});

  final DownloadTask task;
  final void Function(DownloadTask) onCancel;

  @override
  Widget build(BuildContext context) {
    final t = task;
    final active = t.status == TaskStatus.fetching || t.status == TaskStatus.downloading;

    String subtitle;
    switch (t.status) {
      case TaskStatus.fetching:
        subtitle = 'Getting info…';
      case TaskStatus.downloading:
        final eta = t.eta;
        subtitle = '${t.progress.toStringAsFixed(0)}%'
            '${eta != null && eta > 0 ? ' · ${eta}s left' : ''}';
      case TaskStatus.done:
        subtitle = 'Saved to ${t.file}';
      case TaskStatus.failed:
        subtitle = 'Failed: ${t.error ?? 'unknown error'}';
      case TaskStatus.cancelled:
        subtitle = 'Cancelled';
    }

    return Card(
      margin: const EdgeInsets.symmetric(horizontal: 16, vertical: 6),
      child: Padding(
        padding: const EdgeInsets.all(12),
        child: Row(
          children: [
            ClipRRect(
              borderRadius: BorderRadius.circular(8),
              child: SizedBox(
                width: 96,
                height: 54,
                child: t.thumbnail == null
                    ? ColoredBox(
                        color: Theme.of(context).colorScheme.surfaceContainerHighest,
                        child: Icon(t.audioOnly ? Icons.music_note : Icons.movie),
                      )
                    : Image.network(
                        t.thumbnail!,
                        fit: BoxFit.cover,
                        errorBuilder: (_, _, _) => const Icon(Icons.broken_image),
                      ),
              ),
            ),
            const SizedBox(width: 12),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(t.title, maxLines: 2, overflow: TextOverflow.ellipsis),
                  const SizedBox(height: 4),
                  Text(
                    subtitle,
                    maxLines: 5,
                    overflow: TextOverflow.ellipsis,
                    style: Theme.of(context).textTheme.bodySmall,
                  ),
                  if (active) ...[
                    const SizedBox(height: 6),
                    LinearProgressIndicator(
                      value: t.status == TaskStatus.downloading && t.progress > 0
                          ? t.progress / 100
                          : null,
                    ),
                  ],
                ],
              ),
            ),
            if (active)
              IconButton(
                tooltip: 'Cancel',
                icon: const Icon(Icons.close),
                onPressed: () => onCancel(t),
              ),
          ],
        ),
      ),
    );
  }
}
