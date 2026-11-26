// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/people.dart';
import 'package:light_view/domain/models/smart_features.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/infrastructure/engine/fake_smart_features.dart';
import 'package:light_view/main.dart';
import 'package:light_view/presentation/people/faces.dart';
import 'package:light_view/presentation/people/people_text.dart';
import 'package:light_view/ui/components/highlight_ring.dart';
import 'package:light_view/ui/components/media_tile.dart';

void main() {
  late FakeEngine engine;
  const asha = 'person-0';

  Future<void> tap(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  /// Opens People over a fake engine with People on, [namedPeople] of its people named.
  Future<void> openPeople(WidgetTester tester, {int namedPeople = 6}) async {
    final features = FakeSmartFeatures(stepTime: Duration.zero);
    await features.acceptLicence(Feature.people);
    // Its steps wait on real timers, which the test's clock doesn't run.
    await tester.runAsync(() => features.download(Feature.people));
    engine = FakeEngine(itemCount: 400, smartFeatures: features, namedPeople: namedPeople);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('People'));
  }

  /// Opens People's Show all, every group not named yet.
  Future<void> showAll(WidgetTester tester) async {
    final link = find.textContaining('Show all');
    await tester.scrollUntilVisible(link, 300, scrollable: find.byType(Scrollable).last);
    await tap(tester, link);
  }

  /// The faces of people not named yet in the page's list, leaving out its title.
  Finder unnamedFaces() => find.descendant(of: find.byType(Scrollable), matching: find.bySemanticsLabel(notNamedYet));

  /// Opens the first person not named yet.
  Future<void> openUnnamed(WidgetTester tester) async {
    await showAll(tester);
    await tap(tester, unnamedFaces().first);
  }

  /// Names the open person [name]: tap the name, type, Enter.
  Future<void> name(WidgetTester tester, String name) async {
    await tap(tester, find.text('Add a name'));
    await tester.enterText(find.byType(TextField), name);
    await tester.pumpAndSettle();
  }

  Future<void> enter(WidgetTester tester) async {
    await tester.testTextInput.receiveAction(TextInputAction.done);
    await tester.pumpAndSettle();
  }

  testWidgets('the analysis line turns from finding faces to looking closer when the first pass is done', (
    tester,
  ) async {
    await openPeople(tester);
    final features = engine.smartFeatures;

    features.analysing(Feature.people, left: 3120);
    await tester.pumpAndSettle();
    expect(find.text('Finding faces · 3,120 photos left'), findsOneWidget);

    features.analysing(Feature.people, left: 3120, firstPassDone: true);
    await tester.pumpAndSettle();
    expect(find.text('Looking closer · 3,120 photos left'), findsOneWidget);
    expect(find.textContaining('Finding faces'), findsNothing);
  });

  testWidgets('naming someone shows the name on their page', (tester) async {
    await openPeople(tester);
    await openUnnamed(tester);

    await name(tester, 'Zara');
    await enter(tester);

    expect(find.text('Zara'), findsOneWidget);
    expect(engine.people.now.where((p) => p.name == 'Zara'), hasLength(1));
  });

  testWidgets('a name someone has offers to merge, and Merge makes them one', (tester) async {
    await openPeople(tester);
    await openUnnamed(tester);
    final before = engine.people.now.length;

    await name(tester, 'Ravi');
    await tap(
      tester,
      find.descendant(of: find.textContaining('has this name', findRichText: true), matching: find.text('Merge')),
    );

    expect(engine.people.now, hasLength(before - 1));
    expect(engine.people.now.where((p) => p.name == 'Ravi'), hasLength(1));
  });

  testWidgets('saving a name someone has keeps the two apart', (tester) async {
    await openPeople(tester);
    await openUnnamed(tester);
    final before = engine.people.now.length;

    await name(tester, 'Ravi');
    await enter(tester);

    expect(engine.people.now, hasLength(before));
    expect(engine.people.now.where((p) => p.name == 'Ravi'), hasLength(2));
  });

  testWidgets('merged people leave People, and Undo brings them back', (tester) async {
    await openPeople(tester);
    await tap(tester, find.byIcon(Icons.more_vert));
    await tap(tester, find.text('Merge people'));
    await tap(tester, find.text('Asha'));
    await tap(tester, find.text('Ravi'));
    await tap(tester, find.widgetWithText(TextButton, 'Merge'));

    expect(find.text('Ravi'), findsNothing);
    await tap(tester, find.text('Undo'));
    expect(find.text('Ravi'), findsOneWidget);
  });

  testWidgets('a person tapped in Hide people leaves People once Done', (tester) async {
    await openPeople(tester);
    await tap(tester, find.byIcon(Icons.more_vert));
    await tap(tester, find.text('Hide people'));
    await tap(tester, find.text('Maa'));
    await tap(tester, find.text('Done'));

    expect(find.text('Maa'), findsNothing);
    expect(find.text('Ravi'), findsOneWidget);
  });

  testWidgets('Show all lists the small groups that People leaves out', (tester) async {
    await openPeople(tester);
    await showAll(tester);
    await tester.drag(find.byType(CustomScrollView), const Offset(0, -5000));
    await tester.pumpAndSettle();
    await tap(tester, unnamedFaces().last);

    expect(find.text('2 photos'), findsOneWidget);
  });

  testWidgets('back from Review shows the group that became a person', (tester) async {
    await openPeople(tester);
    await openUnnamed(tester);
    await tap(tester, find.widgetWithText(ActionChip, 'Review'));
    await tap(tester, find.text('Yes'));

    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();

    expect(find.text(personNotFound), findsNothing);
    expect(find.text('Add a name'), findsOneWidget);
  });

  group('Review', () {
    Future<Suggestion> openReview(WidgetTester tester) async {
      await openPeople(tester);
      final first = (await engine.people.suggestions(asha)).first;
      await tap(tester, find.text('Asha'));
      await tap(tester, find.widgetWithText(ActionChip, 'Review'));
      return first;
    }

    bool shown(String id) => engine.people.now.any((p) => p.id == id);

    testWidgets('Yes makes the whole group theirs', (tester) async {
      final group = await openReview(tester);

      await tap(tester, find.text('Yes'));

      expect(shown(group.group), isFalse);
      expect(group.faces.every((f) => engine.people.holds(asha, f.itemId)), isTrue);
    });

    testWidgets('Some of them keeps the faces tapped out of the person', (tester) async {
      final group = await openReview(tester);

      await tap(tester, find.text('Some of them'));
      await tap(tester, find.bySemanticsLabel(aFace).at(0));
      await tap(tester, find.bySemanticsLabel(aFace).at(1));
      await tap(tester, find.text('Done'));

      expect(engine.people.now.firstWhere((p) => p.id == group.group).photos, 2);
      expect((await engine.people.suggestions(asha)).map((s) => s.group), isNot(contains(group.group)));
    });

    Future<String> skipToSamePerson(WidgetTester tester) async {
      final other = (await engine.people.suggestions(asha)).firstWhere((s) => s.person).group;
      while (find.textContaining('Same person as').evaluate().isEmpty) {
        await tap(tester, find.text('Skip'));
      }
      return other;
    }

    testWidgets('Yes to another person merges them, and the reviewed person keeps their name', (tester) async {
      await openReview(tester);
      final other = await skipToSamePerson(tester);

      await tap(tester, find.text('Yes'));

      expect(shown(other), isFalse);
      expect(engine.people.now.firstWhere((p) => p.id == asha).name, 'Asha');
    });

    testWidgets('No to another person keeps them apart and asks no more', (tester) async {
      await openReview(tester);
      final other = await skipToSamePerson(tester);

      await tap(tester, find.text('No'));

      expect(shown(other), isTrue);
      expect((await engine.people.suggestions(asha)).map((s) => s.group), isNot(contains(other)));
    });

    testWidgets('Undo after an answer takes it back', (tester) async {
      final group = await openReview(tester);
      final position = find.textContaining(RegExp(r'^\d+ of \d+$'));
      final place = tester.widget<Text>(position).data;
      await tap(tester, find.text('Yes'));
      expect(shown(group.group), isFalse);

      await tap(tester, find.text('Undo'));

      expect(tester.widget<Text>(position).data, place);
      expect(shown(group.group), isTrue);
      expect((await engine.people.suggestions(asha)).map((s) => s.group), contains(group.group));
    });
  });

  group('Not Asha', () {
    Future<int> notAsha(WidgetTester tester) async {
      await openPeople(tester);
      final before = engine.people.now.firstWhere((p) => p.id == asha).photos;
      await tap(tester, find.text('Asha'));
      await tester.longPress(find.byType(MediaTile).first);
      await tester.pumpAndSettle();
      await tap(tester, find.text('Not Asha'));
      expect(find.text('Who is this?'), findsOneWidget);
      return before;
    }

    testWidgets('takes the photo off her, and Cancel leaves it with no one', (tester) async {
      final before = await notAsha(tester);
      await tap(tester, find.text('Cancel'));

      expect(find.text('Removed 1 photo'), findsOneWidget);
      expect(find.text(photosText(before - 1)), findsOneWidget);
    });

    testWidgets('her grid no longer shows the photo', (tester) async {
      await openPeople(tester);
      await tap(tester, find.text('Asha'));
      final photo = tester.widget<MediaTile>(find.byType(MediaTile).first).label;
      await tester.longPress(find.byType(MediaTile).first);
      await tester.pumpAndSettle();
      await tap(tester, find.text('Not Asha'));
      await tap(tester, find.text('Cancel'));

      expect(find.bySemanticsLabel(photo), findsNothing);
    });

    testWidgets('typing a new name offers New person; a name someone has offers no new one', (tester) async {
      await notAsha(tester);
      await tester.enterText(find.descendant(of: find.byType(Dialog), matching: find.byType(TextField)), 'ravi');
      await tester.pumpAndSettle();

      expect(find.descendant(of: find.byType(Dialog), matching: find.text('Ravi')), findsOneWidget);
      expect(find.textContaining('New person'), findsNothing);

      await tester.enterText(find.descendant(of: find.byType(Dialog), matching: find.byType(TextField)), 'Kab');
      await tester.pumpAndSettle();
      await tap(tester, find.text('New person "Kab"'));

      expect(find.text('Moved to Kab'), findsOneWidget);
    });
  });

  testWidgets('a face of a group nobody named counts among the others, not the named', (tester) async {
    await openPeople(tester);
    await openUnnamed(tester);
    await tap(tester, find.byType(MediaTile).first);
    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();
    expect(find.text('More'), findsOneWidget);

    await tap(tester, find.byTooltip('Edit faces'));

    expect(find.textContaining('Not named yet · '), findsOneWidget);
  });

  group('Faces in a photo', () {
    final face = find.widgetWithText(FaceTile, 'Asha');

    /// Opens the details sheet on Asha's first photo.
    Future<void> openDetails(WidgetTester tester) async {
      await openPeople(tester);
      await tap(tester, find.text('Asha'));
      await tap(tester, find.byType(MediaTile).first);
      await tester.drag(find.byType(PageView), const Offset(0, -300));
      await tester.pumpAndSettle();
      expect(face, findsOneWidget);
    }

    testWidgets('holding a face rings it on the photo until it lets go', (tester) async {
      await openDetails(tester);

      final touch = await tester.startGesture(tester.getCenter(face));
      await tester.pump(const Duration(seconds: 1));
      expect(find.descendant(of: find.byType(HighlightRing), matching: find.text('Asha')), findsOneWidget);
      await touch.up();
      await tester.pumpAndSettle();

      expect(find.byType(HighlightRing), findsNothing);
    });

    testWidgets('Not a face, the last line of the picker, takes the face away, and Undo brings it back', (
      tester,
    ) async {
      await openDetails(tester);
      await tap(tester, find.byTooltip('Edit faces'));
      await tap(tester, face);
      await tester.scrollUntilVisible(
        find.text('Not a face'),
        100,
        scrollable: find.descendant(of: find.byType(Dialog), matching: find.byType(Scrollable)).last,
      );
      await tap(tester, find.text('Not a face'));
      expect(face, findsNothing);
      await tap(tester, find.text('Undo'));

      expect(face, findsOneWidget);
    });
  });
}
