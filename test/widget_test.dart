import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

import 'package:grabit/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  setUp(() {
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(
      const MethodChannel('grabit/engine'),
      (call) async {
        switch (call.method) {
          case 'autoUpdate':
            return 'SKIPPED';
          case 'dataDir':
            return ''; // no persistence in widget tests
          case 'activeDownloads':
          case 'takeResults':
            return <dynamic>[];
          default:
            return true;
        }
      },
    );
    // The progress EventChannel is listened to on start-up; accept listen/cancel.
    messenger.setMockMethodCallHandler(
      const MethodChannel('grabit/progress'),
      (call) async => null,
    );
  });

  testWidgets('shows the empty state and the download controls', (tester) async {
    await tester.pumpWidget(const GrabitApp());
    await tester.pump();

    expect(find.text('Paste a link to start'), findsOneWidget);
    expect(find.text('Download'), findsOneWidget);
    expect(find.text('Video'), findsOneWidget);
    expect(find.text('MP3'), findsOneWidget);
  });

  testWidgets('rejects text without a link', (tester) async {
    await tester.pumpWidget(const GrabitApp());
    await tester.pump();

    await tester.enterText(find.byType(TextField), 'not a link');
    await tester.tap(find.text('Download'));
    await tester.pump();

    expect(find.text('Paste a valid link first'), findsOneWidget);
    expect(find.text('Paste a link to start'), findsOneWidget);
  });
}
