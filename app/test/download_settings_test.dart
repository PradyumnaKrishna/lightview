// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/library/download_settings.dart';

import 'library_page_test.dart' show scan, statusWith;

/// Estimates 20 GB of previews for everything, and records scope changes.
class _ScopeApi extends EngineHostApi {
  final scopes = <PreviewScopeChoice>[];

  @override
  Future<List<PreviewEstimateMessage>> previewEstimates() async => [
    PreviewEstimateMessage(
      scope: PreviewScopeChoice.all,
      items: 4000,
      downloadBytes: 20000000000,
      storageBytes: 400000000,
    ),
    PreviewEstimateMessage(
      scope: PreviewScopeChoice.lastYear,
      items: 500,
      downloadBytes: 2500000000,
      storageBytes: 50000000,
    ),
    PreviewEstimateMessage(scope: PreviewScopeChoice.opened, items: 0, downloadBytes: 0, storageBytes: 0),
  ];

  @override
  Future<void> setPreviewScope(PreviewScopeChoice scope) async => scopes.add(scope);
}

void main() {
  testWidgets('each preview choice says what it costs, and choosing one tells the engine', (tester) async {
    final api = _ScopeApi();
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: SingleChildScrollView(
            child: PreviewSettings(api: api, status: statusWith(scan(ScanState.complete))),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();

    // 20 GB at the 10 GB daily limit.
    expect(find.textContaining('4000 to download · about 20.0 GB once, 2 days at your limit'), findsOneWidget);

    await tester.tap(find.text('Last 12 months'));
    await tester.pump();

    expect(api.scopes, [PreviewScopeChoice.lastYear]);
  });
}
