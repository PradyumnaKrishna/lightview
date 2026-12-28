// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_riverpod/misc.dart' show Override;
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/people.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/domain/models/smart_features.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/infrastructure/engine/fake_smart_features.dart';
import 'package:light_view/l10n/l10n.dart';
import 'package:light_view/presentation/people/people_page.dart';
import 'package:light_view/presentation/people/person_page.dart';
import 'package:light_view/presentation/timeline/item_tile.dart';
import 'package:light_view/presentation/viewer/details/details_people.dart';
import 'package:light_view/presentation/viewer/details/faces_sheet.dart';
import 'package:light_view/presentation/viewer/viewer_page.dart';
import 'package:light_view/presentation/viewer/widgets/asset_page.dart';
import 'package:light_view/presentation/viewer/widgets/face_menu.dart';
import 'package:light_view/presentation/viewer/widgets/face_targets.dart';
import 'package:light_view/providers/folders_providers.dart';
import 'package:light_view/providers/people_providers.dart';
import 'package:light_view/providers/selection_provider.dart';
import 'package:light_view/providers/smart_features_providers.dart';
import 'package:light_view/ui/components/faces.dart';
import 'package:light_view/ui/components/media_tile.dart';
import 'package:light_view/ui/components/tile_grid.dart';
import 'package:light_view/ui/tokens.dart';

import 'pump_app.dart';

void main() {
  late FakeEngine engine;
  const asha = 'person-0';

  Future<void> tap(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  Future<void> openPeople(WidgetTester tester, {int namedPeople = 6, List<Override> overrides = const []}) async {
    final features = FakeSmartFeatures(stepTime: Duration.zero);
    // Its steps wait on real timers, which the test's clock doesn't run.
    await tester.runAsync(() => features.download(Feature.people));
    engine = FakeEngine(itemCount: 400, smartFeatures: features, namedPeople: namedPeople);
    await pumpApp(tester, engine, overrides: overrides);
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('View all'));
  }

  Future<void> viewAll(WidgetTester tester) async {
    final link = find.textContaining('View all');
    await tester.scrollUntilVisible(link, 300, scrollable: find.byType(Scrollable).last);
    await tap(tester, link);
  }

  Finder unnamedFaces() =>
      find.descendant(of: find.byType(Scrollable), matching: find.bySemanticsLabel('Not named yet'));

  Future<void> openUnnamed(WidgetTester tester) async {
    await viewAll(tester);
    await tap(tester, unnamedFaces().first);
  }

  Future<void> name(WidgetTester tester, String name) async {
    await tap(tester, find.text('Add a name'));
    await tester.enterText(find.byType(TextField), name);
    await tester.pumpAndSettle();
  }

  Future<void> enter(WidgetTester tester) async {
    await tester.testTextInput.receiveAction(TextInputAction.done);
    await tester.pumpAndSettle();
  }

  testWidgets('People fits more faces across a wider screen', (tester) async {
    addTearDown(tester.view.reset);
    Future<int> across(double width) async {
      tester.view.physicalSize = Size(width, 800) * tester.view.devicePixelRatio;
      await tester.pumpAndSettle();
      final tops = tester.widgetList(find.byType(FaceTile)).map((t) => tester.getTopLeft(find.byWidget(t)).dy);
      return tops.where((y) => y == tops.first).length;
    }

    await openPeople(tester);
    expect(await across(360), 3);
    expect(await across(600), 5);
  });

  testWidgets('a page on a group follows it once named, and back to the group with Undo', (tester) async {
    await openPeople(tester);
    await openUnnamed(tester);

    await name(tester, 'Zara');
    await enter(tester);
    final named = find.text('Zara').evaluate().length;
    await tap(tester, find.text('Undo'));

    expect(named, 1);
    expect(find.text('Add a name'), findsOneWidget);
    expect(engine.people.now.where((p) => p.name == 'Zara'), isEmpty);
  });

  testWidgets('a name someone has offers to merge, and Merge makes them one', (tester) async {
    await openPeople(tester);
    await openUnnamed(tester);
    final before = engine.people.now.length;

    await name(tester, 'Ravi');
    await tap(tester, find.text('Same person? Merge'));

    expect(engine.people.now, hasLength(before - 1));
    expect(engine.people.now.where((p) => p.name == 'Ravi'), hasLength(1));
  });

  group('Choose cover', () {
    Face cover() => engine.people.now.firstWhere((p) => p.id == asha).cover;

    Future<void> openCover(WidgetTester tester) async {
      await openPeople(tester);
      await tap(tester, find.text('Asha'));
      await tap(tester, find.byIcon(Icons.more_vert));
      await tap(tester, find.text('Choose cover'));
    }

    String shown(WidgetTester tester) =>
        tester.widget<PersonFace>(find.byWidgetPredicate((w) => w is PersonFace && w.size == FaceSizes.cover)).face.key;

    testWidgets('a photo tapped shows their face in it, and only Done makes it the cover', (tester) async {
      await openCover(tester);
      final before = cover();
      expect(shown(tester), before.key);

      await tap(tester, find.byType(MediaTile).at(3));
      final picked = shown(tester);
      expect(picked, isNot(before.key));
      expect(cover(), before);

      await tap(tester, find.text('Done'));
      expect(cover().key, picked);
      expect(find.text('Done'), findsNothing);
    });

    testWidgets('one photo held on their page can become it, with Undo; two offer no such thing', (tester) async {
      tester.view.physicalSize = const Size(412, 915) * tester.view.devicePixelRatio;
      addTearDown(tester.view.reset);
      await openPeople(tester);
      await tap(tester, find.text('Asha'));
      final before = cover();
      await tester.longPress(find.byType(MediaTile).at(3));
      await tester.pumpAndSettle();
      Future<void> toggleNext() async {
        await tester.tap(find.byType(MediaTile).at(4));
        await tester.pump(summaryAfter);
        await tester.pumpAndSettle();
      }

      await toggleNext();
      expect(find.text('Use as cover'), findsNothing);

      await toggleNext();
      await tap(tester, find.text('Use as cover'));
      expect(cover(), isNot(before));

      await tap(tester, find.text('Undo'));
      expect(cover(), before);
    });
  });

  testWidgets('saving a name someone has asks: different people keeps the two apart', (tester) async {
    await openPeople(tester);
    await openUnnamed(tester);
    final before = engine.people.now.length;

    await name(tester, 'Ravi');
    await enter(tester);
    await tap(tester, find.text('Different people'));

    expect(engine.people.now, hasLength(before));
    expect(engine.people.now.where((p) => p.name == 'Ravi'), hasLength(2));
  });

  testWidgets('saving a name someone has asks: merge makes them one', (tester) async {
    await openPeople(tester);
    await openUnnamed(tester);
    final before = engine.people.now.length;

    await name(tester, 'Ravi');
    await enter(tester);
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

    expect(find.text('Ravi'), findsNothing);
    await tap(tester, find.text('Undo'));
    expect(find.text('Ravi'), findsOneWidget);
  });

  testWidgets('people show their full names, short names being for search chips', (tester) async {
    await openPeople(tester);
    await engine.people.rename(asha, 'Priya Sharma');
    await engine.people.rename('person-1', 'Priya Nair');
    await tester.pumpAndSettle();

    expect(find.text('Priya Sharma'), findsOneWidget);
    expect(find.text('Priya N.'), findsNothing);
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

  testWidgets('View all lists the small groups that People leaves out', (tester) async {
    await openPeople(tester);
    await viewAll(tester);
    await tester.drag(find.byType(CustomScrollView), const Offset(0, -5000));
    await tester.pumpAndSettle();
    await tap(tester, unnamedFaces().last);

    expect(find.text('2 photos'), findsOneWidget);
  });

  testWidgets('Don\'t know hides the group, which leaves Do you know them?', (tester) async {
    await openPeople(tester);
    Future<int> strangers() async {
      await tester.drag(find.byType(CustomScrollView), const Offset(0, -5000));
      await tester.pumpAndSettle();
      return unnamedFaces().evaluate().length;
    }

    final before = await strangers();
    await tap(tester, unnamedFaces().first);
    await tap(tester, find.text('Don\'t know'));

    expect(engine.people.now.where((p) => p.hidden), hasLength(1));
    expect(await strangers(), before - 1);
  });

  testWidgets('back from Review shows the group that became a person', (tester) async {
    await openPeople(tester);
    await openUnnamed(tester);
    await tap(tester, find.widgetWithText(ActionChip, 'Review'));
    await tap(tester, find.text('Yes'));

    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();

    expect(find.text('Couldn\'t find this person'), findsNothing);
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

    testWidgets('Yes to the rest keeps the faces marked out of the person', (tester) async {
      final group = await openReview(tester);

      await tester.longPress(find.bySemanticsLabel('Face').at(0));
      await tester.pumpAndSettle();
      await tap(tester, find.bySemanticsLabel('Face').at(1));
      await tap(tester, find.text('Yes to the rest'));

      expect(engine.people.now.firstWhere((p) => p.id == group.group).photos, 2);
      expect((await engine.people.suggestions(asha)).map((s) => s.group), isNot(contains(group.group)));
    });

    testWidgets('a tapped face opens its photo, and Back returns to the same question', (tester) async {
      await openReview(tester);
      final position = find.textContaining(RegExp(r'^\d+ of \d+$'));
      await tap(tester, find.text('Skip'));
      final place = tester.widget<Text>(position).data;

      await tap(tester, find.bySemanticsLabel('Face').at(0));
      expect(find.byType(ViewerPage), findsOneWidget);
      await tester.pageBack();
      await tester.pumpAndSettle();

      expect(tester.widget<Text>(position).data, place);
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

    testWidgets('Skip is disabled while an answer is still recording', (tester) async {
      await openReview(tester);
      final position = find.textContaining(RegExp(r'^\d+ of \d+$'));
      final before = tester.widget<Text>(position).data;
      final hold = Completer<void>();
      engine.people.holdAnswer = hold;

      await tester.tap(find.text('Yes'));
      await tester.pump();
      await tester.tap(find.text('Skip'));
      await tester.pump();
      expect(tester.widget<Text>(position).data, before);

      hold.complete();
      await tester.pumpAndSettle();
      expect(tester.widget<Text>(position).data, startsWith('2 of '));
    });
  });

  group('Not Asha', () {
    Future<int> notAsha(WidgetTester tester) async {
      // Tall, so the picker's rows all fit.
      tester.view
        ..physicalSize = const Size(800, 2000)
        ..devicePixelRatio = 1;
      addTearDown(tester.view.reset);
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
      expect(find.text(lookupAppLocalizations(const Locale('en')).peoplePhotos(before - 1)), findsOneWidget);
    });

    testWidgets('her grid is not read again while analysis finds faces that change no one', (tester) async {
      await openPeople(tester);
      await tap(tester, find.text('Asha'));
      int asked() => engine.daysAsked.where((s) => s == const PersonScope(asha)).length;
      final reads = asked();

      engine.people.analysed();
      await tester.pumpAndSettle();
      expect(asked(), reads);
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

    group('names from contacts', () {
      final field = find.descendant(of: find.byType(Dialog), matching: find.byType(TextField));
      Finder row(String name) => find.descendant(of: find.byType(ListTile), matching: find.text(name));

      testWidgets('without contacts allowed, the picker offers to ask and lists no contact', (tester) async {
        await notAsha(tester);
        await tester.enterText(field, 'Ra');
        await tester.pumpAndSettle();

        expect(find.byIcon(Icons.contacts_outlined), findsOneWidget);
        expect(row('Rahul Sharma'), findsNothing);
      });

      testWidgets('once allowed, contacts that match follow the people who do', (tester) async {
        await notAsha(tester);
        await tap(tester, find.byIcon(Icons.contacts_outlined));
        await tester.enterText(field, 'Ra');
        await tester.pumpAndSettle();

        final ravi = tester.getTopLeft(row('Ravi')).dy;
        expect(tester.getTopLeft(row('Rahul Sharma')).dy, greaterThan(ravi));
        expect(row('Ravi'), findsOneWidget, reason: 'a contact with a person\'s name is that person');
      });
    });
  });

  group('Faces in a photo', () {
    final menu = find.byType(FaceMenu);
    Finder onMenu(String action) => find.descendant(of: menu, matching: find.text(action));
    final unnamed = find.descendant(
      of: find.byType(FacesSheet),
      matching: find.byWidgetPredicate((w) => w is FaceTile && w.mark == FaceMark.unknown),
    );

    Future<void> openDetails(WidgetTester tester, {List<Override> overrides = const []}) async {
      // Tall, so the photo above the sheet is clear of the top bar.
      tester.view
        ..physicalSize = const Size(800, 2000)
        ..devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      await openPeople(tester, overrides: overrides);
      await tester.binding.handlePopRoute();
      await tester.pumpAndSettle();
      await tap(tester, find.bySemanticsLabel('Photos'));
      await tap(tester, find.byType(MediaTile).first);
      await tester.drag(find.byType(PageView), const Offset(0, -300));
      await tester.pumpAndSettle();
    }

    Finder onPhoto(String label) => find
        .descendant(
          of: find.byType(FaceTargets),
          matching: find.byWidgetPredicate((w) => w is Semantics && w.properties.label == label),
        )
        .hitTestable()
        .first;

    Future<void> tapPhoto(WidgetTester tester, Finder face) async {
      await tester.tap(face);
      // A tap on the photo waits out the double-tap that zooms it.
      await tester.pump(kDoubleTapTimeout);
      await tester.pumpAndSettle();
    }

    testWidgets('More tells how many the row leaves out but the faces at the back', (tester) async {
      await openDetails(tester);
      // Narrow, so the row can't hold every named person.
      tester.view.physicalSize = const Size(400, 2000);
      await tester.pumpAndSettle();
      final row = find.descendant(of: find.byType(DetailsPeople), matching: find.byType(FaceTile));
      final faces = await engine.people.facesIn(tester.widget<FaceTile>(row.first).face.itemId);
      final named = faces.where((f) => f.name != null).length;
      final counted = faces.where((f) => !f.atBack).length;

      expect(row.evaluate().length, lessThan(named));
      expect(counted, lessThan(faces.length), reason: 'the photo has faces at the back, which it leaves out');
      expect(find.bySemanticsLabel('${counted - row.evaluate().length} more faces'), findsOneWidget);
    });

    testWidgets('a person in the row, or a face on the photo, is selected with the actions for who it is', (
      tester,
    ) async {
      await openDetails(tester);
      await tap(tester, find.widgetWithText(FaceTile, 'Asha'));
      expect(find.byType(FacesSheet), findsOneWidget);
      expect(onMenu('Someone else'), findsOneWidget);

      await tapPhoto(tester, onPhoto('Not named yet'));
      expect(onMenu('Assign'), findsOneWidget);
      expect(onMenu('Someone else'), findsNothing);
    });

    testWidgets('Remove takes a named face off the person, and Undo gives it back', (tester) async {
      await openDetails(tester);
      final face = tester.widget<FaceTile>(find.widgetWithText(FaceTile, 'Asha')).face;

      await tap(tester, find.widgetWithText(FaceTile, 'Asha'));
      await tap(tester, onMenu('Remove'));
      expect(engine.people.holds(asha, face.itemId), isFalse);
      expect(onMenu('Assign'), findsOneWidget, reason: 'the face stays selected, not named');

      await tap(tester, find.text('Undo'));
      expect(engine.people.holds(asha, face.itemId), isTrue);
    });

    testWidgets('Remove says a face nobody named is not a face, and Undo brings it back', (tester) async {
      await openDetails(tester);
      await tap(tester, find.byType(MoreFaces));
      await tap(tester, find.textContaining('small faces at the back'));
      final before = unnamed.evaluate().length;

      await tap(tester, unnamed.first);
      await tap(tester, onMenu('Remove'));
      expect(unnamed.evaluate().length, before - 1);

      await tap(tester, find.text('Undo'));
      expect(unnamed.evaluate().length, before);
    });

    testWidgets('Open opens the person, and so does tapping the selected face again', (tester) async {
      await openDetails(tester);
      await tap(tester, find.widgetWithText(FaceTile, 'Asha'));

      await tap(tester, onMenu('Open'));
      expect(find.byType(PersonPage), findsOneWidget);

      await tester.binding.handlePopRoute();
      await tester.pumpAndSettle();
      await tapPhoto(tester, onPhoto('Asha'));
      expect(find.byType(PersonPage), findsOneWidget);
    });

    testWidgets('Assign on a face of a group names the whole group, and Undo puts it back', (tester) async {
      await openDetails(tester);
      final groups = engine.people.now.where((p) => p.name == null).length;

      await tapPhoto(tester, onPhoto('Not named yet'));
      await tap(tester, onMenu('Assign'));
      await tester.enterText(find.descendant(of: find.byType(Dialog), matching: find.byType(TextField)), 'Zara');
      await tester.pumpAndSettle();
      await tap(tester, find.text('New person "Zara"'));
      expect(engine.people.now.where((p) => p.name == 'Zara'), hasLength(1));
      expect(engine.people.now.where((p) => p.name == null), hasLength(groups - 1));

      await tap(tester, find.text('Undo'));
      expect(engine.people.now.where((p) => p.name == 'Zara'), isEmpty);
      expect(engine.people.now.where((p) => p.name == null), hasLength(groups));
    });

    testWidgets('an open photo is read again when the name of someone in it changes, not for others', (tester) async {
      tester.view
        ..physicalSize = const Size(800, 2000)
        ..devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      await openPeople(tester);
      await tester.binding.handlePopRoute();
      await tester.pumpAndSettle();
      await tap(tester, find.bySemanticsLabel('Photos'));
      // The first photo holds everyone; this one, only Asha.
      final tile = find.byType(ItemTile).at(3);
      final inPhoto = {for (final f in await engine.people.facesIn(tester.widget<ItemTile>(tile).item.id)) f.personId};
      final other = engine.people.now.firstWhere((p) => !inPhoto.contains(p.id));
      await tap(tester, tile);
      await tester.drag(find.byType(PageView), const Offset(0, -300));
      await tester.pumpAndSettle();
      final reads = engine.readied.length;

      await engine.people.rename(other.id, 'Zara');
      await tester.pumpAndSettle();
      expect(engine.readied.length, reads);

      await engine.people.rename(asha, 'Asha Rao');
      await tester.pumpAndSettle();
      expect(find.descendant(of: find.byType(DetailsPeople), matching: find.text('Asha Rao')), findsOneWidget);
    });

    testWidgets('a name given shows on the sheet as soon as the change answers', (tester) async {
      // The sheet reads the photo's faces again itself: here the people stream never sends the change.
      await openDetails(tester, overrides: [peopleProvider.overrideWith(_FirstPeopleOnly.new)]);
      await tapPhoto(tester, onPhoto('Not named yet'));
      await tap(tester, onMenu('Assign'));
      await tester.enterText(find.descendant(of: find.byType(Dialog), matching: find.byType(TextField)), 'Zara');
      await tester.pumpAndSettle();
      await tap(tester, find.text('New person "Zara"'));

      expect(find.descendant(of: find.byType(FacesSheet), matching: find.text('Zara')), findsOneWidget);
      // The wait for People to show the change gives up.
      await tester.pump(const Duration(seconds: 1));
    });

    testWidgets('naming a group from a photo on its page keeps the photo, with Undo', (tester) async {
      tester.view
        ..physicalSize = const Size(800, 2000)
        ..devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      await openPeople(tester);
      await openUnnamed(tester);
      final group = tester.widget<PersonPage>(find.byType(PersonPage)).id;
      await tap(tester, find.byType(MediaTile).at(1));
      final shown = tester.widget<AssetPage>(find.byType(AssetPage).hitTestable().first).item.id;
      final faces = await engine.people.facesIn(shown);
      final face = faces.firstWhere((f) => f.personId == group).face;
      final other = engine.people.now.firstWhere((p) => p.name != null && faces.every((f) => f.personId != p.id));
      await tester.drag(find.byType(PageView), const Offset(0, -300));
      await tester.pumpAndSettle();
      await tap(tester, find.byType(MoreFaces));
      await tap(
        tester,
        find.descendant(
          of: find.byType(FacesSheet),
          matching: find.byWidgetPredicate((w) => w is FaceTile && w.face.key == face.key),
        ),
      );
      await tap(tester, onMenu('Assign'));
      await tester.enterText(find.descendant(of: find.byType(Dialog), matching: find.byType(TextField)), other.name!);
      await tester.pumpAndSettle();
      await tap(tester, find.descendant(of: find.byType(ListTile), matching: find.text(other.name!)));
      await tester.pumpAndSettle();
      expect(find.text('Undo'), findsOneWidget);
      expect(tester.widget<AssetPage>(find.byType(AssetPage).hitTestable().first).item.id, shown);
    });

    testWidgets('picking a name from contacts names the face', (tester) async {
      await openDetails(tester);
      await tapPhoto(tester, onPhoto('Not named yet'));
      await tap(tester, onMenu('Assign'));
      await tap(tester, find.byIcon(Icons.contacts_outlined));
      await tester.enterText(find.descendant(of: find.byType(Dialog), matching: find.byType(TextField)), 'rahul');
      await tester.pumpAndSettle();
      await tap(tester, find.text('Rahul Sharma'));

      expect(engine.people.now.where((p) => p.name == 'Rahul Sharma'), hasLength(1));
    });
  });

  testWidgets('HomeShell warms Library, Folders and People after the first frame', (tester) async {
    final features = FakeSmartFeatures(stepTime: Duration.zero);
    await tester.runAsync(() => features.download(Feature.people));
    engine = FakeEngine(itemCount: 400, smartFeatures: features, namedPeople: 6);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();

    final container = ProviderScope.containerOf(tester.element(find.byType(MaterialApp)));
    expect(container.read(smartFeaturesProvider).hasValue, isTrue);
    expect(container.read(libraryFoldersProvider).hasValue, isTrue);
    expect(container.read(peopleProvider).value?.people, isNotEmpty);
  });

  group('the People row in Library', () {
    Future<void> openLibrary(WidgetTester tester, List<Person> people, {int questions = 0}) async {
      final features = FakeSmartFeatures(stepTime: Duration.zero);
      await tester.runAsync(() => features.download(Feature.people));
      engine = FakeEngine(itemCount: 400, smartFeatures: features);
      final shown = (people: people, moves: const <String, String>{}, changes: 0, questionCount: questions);
      await pumpApp(
        tester,
        engine,
        overrides: [peopleProvider.overrideWith(() => _ControlledPeople(Stream.value(shown)))],
      );
      await tester.pumpAndSettle();
      await tap(tester, find.bySemanticsLabel('Library'));
    }

    List<Person> some(int count) {
      final one = FakeEngine(itemCount: 400).people.now.first;
      return [
        for (var i = 0; i < count; i++)
          (id: 'p$i', name: 'P$i', shortName: null, hidden: false, cover: one.cover, photos: 9),
      ];
    }

    testWidgets('ends after seven people with More, which opens everyone', (tester) async {
      await openLibrary(tester, some(30));
      expect(find.text('View all'), findsOneWidget);

      final row = find.descendant(of: find.byType(FaceStrip<Person>), matching: find.byType(Scrollable));
      await tester.scrollUntilVisible(find.byType(MoreFaces), 300, scrollable: row);
      await tester.pumpAndSettle();
      expect(find.text('P6'), findsOneWidget);
      expect(find.text('P7'), findsNothing);

      await tap(tester, find.byType(MoreFaces));
      expect(find.byType(PeoplePage), findsOneWidget);
    });

    testWidgets('shows neither way to everyone when all are on screen, unless the People page has something to do', (
      tester,
    ) async {
      await openLibrary(tester, some(3));
      expect(find.text('View all'), findsNothing);
      expect(find.byType(MoreFaces), findsNothing);

      await tester.pumpWidget(const SizedBox.shrink());
      await openLibrary(tester, some(3), questions: 2);
      expect(find.text('View all'), findsOneWidget);
    });
  });

  testWidgets('Library asks the next question under People, and what was answered in Review is not asked again', (
    tester,
  ) async {
    await openPeople(tester);
    await tester.pageBack();
    await tester.pumpAndSettle();
    final [first, second, ...] = await engine.people.questions();
    final photos = {for (final f in first.suggestion.faces) f.itemId}.length;
    expect(find.text('$photos photos to check'), findsOneWidget);

    await tap(tester, find.text('$photos photos to check'));
    await tap(tester, find.text('Yes'));
    await tester.tap(find.byType(CloseButton));
    await tester.pumpAndSettle();

    final container = ProviderScope.containerOf(tester.element(find.byType(TileGrid)));
    final asked = container.read(questionsProvider).requireValue;
    expect(asked.map(Answered.keyOf), isNot(contains(Answered.keyOf(first))));
    expect(asked.first.suggestion.group, second.suggestion.group);
  });

  testWidgets('a group that gains photos is asked about again as it is now, even once answered', (tester) async {
    await openPeople(tester);
    await tester.pageBack();
    await tester.pumpAndSettle();
    final (personId: _, suggestion: (:group, :faces, person: _)) = (await engine.people.questions()).first;
    final items = await engine.itemsBetween(timelineScope, DateTime.utc(2000), DateTime.utc(2100));
    final others = items.map((i) => i.id).where((id) => !faces.any((f) => f.itemId == id)).toList();
    engine.people.found(group, others[0]);
    await tester.pumpAndSettle();
    expect(find.text('${faces.length + 1} photos to check'), findsOneWidget);

    await tap(tester, find.textContaining('to check'));
    await tap(tester, find.text('No'));
    await tester.tap(find.byType(CloseButton));
    await tester.pumpAndSettle();
    engine.people.found(group, others[1]);
    await tester.pumpAndSettle();
    final asked = ProviderScope.containerOf(tester.element(find.byType(TileGrid))).read(questionsProvider).requireValue;
    expect(asked.map((q) => q.suggestion.group), contains(group));
  });

  testWidgets('an answer undone in Review brings its question back to Library', (tester) async {
    await openPeople(tester);
    await tester.pageBack();
    await tester.pumpAndSettle();
    final first = (await engine.people.questions()).first;
    await tap(tester, find.textContaining('to check'));
    await tap(tester, find.text('Yes'));
    await tap(tester, find.text('Undo'));
    await tester.tap(find.byType(CloseButton));
    await tester.pumpAndSettle();

    final asked = ProviderScope.containerOf(tester.element(find.byType(TileGrid))).read(questionsProvider).requireValue;
    expect(Answered.keyOf(asked.first), Answered.keyOf(first));
  });

  testWidgets('Library reserves the People strip height while people are loading', (tester) async {
    final features = FakeSmartFeatures(stepTime: Duration.zero);
    await tester.runAsync(() => features.download(Feature.people));
    engine = FakeEngine(itemCount: 400, smartFeatures: features, namedPeople: 6);
    final controller = StreamController<PeopleShown>();
    addTearDown(controller.close);
    await pumpApp(tester, engine, overrides: [peopleProvider.overrideWith(() => _ControlledPeople(controller.stream))]);
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));

    expect(find.byType(FaceStripPlaceholder), findsOneWidget);
    final tilesBefore = tester.getTopLeft(find.byType(TileGrid)).dy;

    final (:people, :moves, :changes, questionCount: _) = await engine.people.people().first;
    controller.add((people: people, moves: moves, changes: changes, questionCount: 0));
    await tester.pumpAndSettle();

    expect(find.byType(FaceStripPlaceholder), findsNothing);
    expect(find.byType(FaceStrip<Person>), findsOneWidget);
    expect(tester.getTopLeft(find.byType(TileGrid)).dy, tilesBefore);
  });

  testWidgets('Review pre-warms the next question faces while showing the first', (tester) async {
    final asked = <String>{};
    await openPeople(
      tester,
      overrides: [
        faceImageProvider.overrideWith((ref, face) async {
          asked.add(face.key);
          return null;
        }),
      ],
    );
    final questions = await engine.people.questions();
    expect(questions.length, greaterThanOrEqualTo(2));

    await tap(tester, find.textContaining('Review all'));

    expect(asked, contains(questions[1].suggestion.faces.first.key));
  });
}

class _ControlledPeople extends People {
  _ControlledPeople(this._stream);

  final Stream<PeopleShown> _stream;

  @override
  Stream<PeopleShown> build() => _stream;
}

class _FirstPeopleOnly extends People {
  @override
  Stream<PeopleShown> build() => super.build().take(1);
}
