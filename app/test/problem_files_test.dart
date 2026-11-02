// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/library/problem_files.dart';

ProblemMessage problem(String id, ProblemKind kind, {bool hidden = false}) => ProblemMessage(
  id: id,
  kind: kind,
  stage: ProblemStage.preview,
  name: '$id.jpg',
  folder: '2024',
  size: 4000000,
  isVideo: false,
  thumbnailPath: null,
  thumbHash: null,
  attempts: kind == ProblemKind.setAside ? 6 : null,
  maxAttempts: 6,
  cause: kind == ProblemKind.setAside ? ProblemCause.readFailed : null,
  detail: null,
  lastAttemptAtMillis: null,
  nextAttemptAtMillis: null,
  ignored: false,
  hidden: hidden,
);

/// Serves a fixed problem list and records retries.
class _ProblemApi extends EngineHostApi {
  _ProblemApi(this.list);

  final List<ProblemMessage> list;
  final retried = <List<String>>[];

  @override
  Future<List<ProblemMessage>> problems() async => list;

  @override
  Future<List<UnlistedFolderMessage>> unlistedFolders() async => [];

  @override
  Future<int> syncAgain(List<String> ids) async {
    retried.add(ids);
    return ids.length;
  }
}

void main() {
  testWidgets('problem files are grouped, hidden ones only counted, and can be synced again', (tester) async {
    final api = _ProblemApi([
      problem('stuck', ProblemKind.setAside),
      problem('private', ProblemKind.setAside, hidden: true),
      problem('odd', ProblemKind.undecodable),
    ]);
    await tester.pumpWidget(
      MaterialApp(
        home: ProblemFilesPage(api: api, statusStream: const Stream.empty()),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('Set aside · 2'), findsOneWidget);
    expect(find.text('No preview · 1'), findsOneWidget);
    expect(find.text('private.jpg'), findsNothing);
    expect(find.text('1 hidden item'), findsOneWidget);

    await tester.tap(find.text('stuck.jpg'));
    await tester.pumpAndSettle();
    // The sheet's button; the hidden items' row has a button of the same name.
    await tester.tap(find.text('Sync again').last);
    await tester.pumpAndSettle();

    expect(api.retried, [
      ['stuck'],
    ]);
  });
}
