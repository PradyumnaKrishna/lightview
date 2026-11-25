// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/people.dart';
import 'package:light_view/domain/models/smart_features.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/infrastructure/engine/fake_smart_features.dart';
import 'package:light_view/main.dart';
import 'package:light_view/presentation/people/people_text.dart';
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

  /// Names the open person [name] in the naming dialog.
  Future<void> name(WidgetTester tester, String name) async {
    await tap(tester, find.widgetWithText(ActionChip, 'Add a name'));
    await tester.enterText(find.byType(TextField), name);
    await tap(tester, find.text('Save'));
  }

  testWidgets('naming someone shows the name on their page', (tester) async {
    await openPeople(tester);
    await openUnnamed(tester);

    await name(tester, 'Zara');

    expect(find.text('Zara'), findsOneWidget);
    expect(engine.people.now.where((p) => p.name == 'Zara'), hasLength(1));
  });

  testWidgets('a name someone has asks whether they are one person, and Merge makes them one', (tester) async {
    await openPeople(tester);
    await openUnnamed(tester);
    final before = engine.people.now.length;

    await name(tester, 'Ravi');
    expect(find.text('Is this the same person as Ravi?'), findsOneWidget);
    await tap(tester, find.widgetWithText(FilledButton, 'Merge'));

    expect(engine.people.now, hasLength(before - 1));
    expect(engine.people.now.where((p) => p.name == 'Ravi'), hasLength(1));
  });

  testWidgets('merged people leave People, and Undo brings them back', (tester) async {
    await openPeople(tester);
    await tap(tester, find.byIcon(Icons.more_vert));
    await tap(tester, find.text('Merge people'));
    await tap(tester, find.text('Asha'));
    await tap(tester, find.text('Ravi'));
    await tap(tester, find.widgetWithText(TextButton, 'Merge'));
    await tap(tester, find.descendant(of: find.byType(Dialog), matching: find.text('Asha')));

    expect(find.text('Ravi'), findsNothing);
    await tap(tester, find.text('Undo'));
    expect(find.text('Ravi'), findsOneWidget);
  });

  testWidgets('merging people with different names keeps the one chosen', (tester) async {
    await openPeople(tester);
    await tap(tester, find.byIcon(Icons.more_vert));
    await tap(tester, find.text('Merge people'));
    await tap(tester, find.text('Asha'));
    await tap(tester, find.text('Ravi'));
    await tap(tester, find.widgetWithText(TextButton, 'Merge'));

    expect(find.text('Which name to keep?'), findsOneWidget);
    await tap(tester, find.descendant(of: find.byType(Dialog), matching: find.text('Ravi')));

    expect(engine.people.now.where((p) => p.id == asha).single.name, 'Ravi');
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
    expect(find.widgetWithText(ActionChip, 'Add a name'), findsOneWidget);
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

    testWidgets('Yes to another person merges them, keeping the name chosen', (tester) async {
      await openReview(tester);
      final other = await skipToSamePerson(tester);

      await tap(tester, find.text('Yes'));
      await tap(tester, find.descendant(of: find.byType(Dialog), matching: find.text('Asha')));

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

    testWidgets('History takes an answer back', (tester) async {
      final group = await openReview(tester);
      await tap(tester, find.text('Yes'));

      await tap(tester, find.byTooltip('History'));
      await tap(tester, find.text('Undo'));

      expect(find.text('Undone'), findsOneWidget);
      expect(shown(group.group), isTrue);
    });
  });

  testWidgets('Split moves the part chosen to the person picked', (tester) async {
    await openPeople(tester);
    final part = (await engine.people.parts(asha))[1].faces;
    await tap(tester, find.text('Asha'));
    await tap(tester, find.widgetWithText(ActionChip, 'Split'));

    await tap(tester, find.text('${part.length} photos'));
    await tap(tester, find.textContaining('Who is it?'));
    await tap(tester, find.descendant(of: find.byType(Dialog), matching: find.text('Ravi')));

    final ravi = engine.people.now.firstWhere((p) => p.name == 'Ravi').id;
    expect(part.every((f) => engine.people.holds(ravi, f.itemId) && !engine.people.holds(asha, f.itemId)), isTrue);
  });

  testWidgets("Who's who asks for the biggest groups' names, and a name given shows in People", (tester) async {
    await openPeople(tester, namedPeople: 0);
    await tap(tester, find.text('Start'));

    expect(find.text('Which one is you?'), findsOneWidget);
    await tester.enterText(find.byType(TextField), 'Asha');
    await tap(tester, find.text('Next'));
    expect(find.text('Who is this?'), findsOneWidget);
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();

    expect(find.text('Asha'), findsOneWidget);
    expect(find.text("Who's who?"), findsNothing);
  });

  group('Not Asha', () {
    Future<int> notAsha(WidgetTester tester) async {
      await openPeople(tester);
      final before = engine.people.now.firstWhere((p) => p.id == asha).photos;
      await tap(tester, find.text('Asha'));
      await tester.longPress(find.byType(MediaTile).first);
      await tester.pumpAndSettle();
      await tap(tester, find.text('Not Asha'));
      expect(find.text('Who is it?'), findsOneWidget);
      return before;
    }

    testWidgets('takes the photo off her, and Skip leaves it with no one', (tester) async {
      final before = await notAsha(tester);
      await tap(tester, find.text('Skip'));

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
      await tap(tester, find.text('Skip'));

      expect(find.bySemanticsLabel(photo), findsNothing);
    });

    testWidgets("a new person given someone's name moves the photo to them", (tester) async {
      await notAsha(tester);
      await tap(tester, find.text('New person'));
      await tester.enterText(find.descendant(of: find.byType(Dialog), matching: find.byType(TextField)).last, 'ravi');
      // The selection's own Save (to Downloads) sits under the dialog.
      await tap(tester, find.widgetWithText(FilledButton, 'Save'));

      expect(find.text('Moved to Ravi'), findsOneWidget);
    });
  });

  group('Edit faces', () {
    final face = find.descendant(of: find.byType(Stack), matching: find.text('Asha'));

    /// Opens Edit faces on Asha's first photo and taps her box.
    Future<void> tapAshasBox(WidgetTester tester) async {
      await openPeople(tester);
      await tap(tester, find.text('Asha'));
      await tap(tester, find.byType(MediaTile).first);
      await tester.drag(find.byType(PageView), const Offset(0, -300));
      await tester.pumpAndSettle();
      await tap(tester, find.text('Edit faces'));
      expect(face, findsOneWidget);
      // The name sits just under the box, which takes the tap: one node for both.
      await tap(tester, find.bySemanticsLabel('Asha'));
    }

    testWidgets('Not a face takes the face away, and Undo brings it back', (tester) async {
      await tapAshasBox(tester);
      await tap(tester, find.text('Not a face'));
      expect(face, findsNothing);
      await tap(tester, find.text('Undo'));

      expect(face, findsOneWidget);
    });

    testWidgets('Name… moves the face to someone new, a Recent pick', (tester) async {
      await tapAshasBox(tester);
      await tap(tester, find.text('Name…'));
      await tester.enterText(find.byType(TextField), 'Zara');
      await tap(tester, find.text('Save'));

      expect(find.text('Moved to Zara'), findsOneWidget);
      expect(find.descendant(of: find.byType(Stack), matching: find.text('Zara')), findsOneWidget);
      expect((await engine.settings().first).recentPeople, hasLength(1));
    });
  });
}
