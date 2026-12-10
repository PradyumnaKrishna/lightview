// SPDX-License-Identifier: GPL-3.0-or-later
//
// Regenerate: dart run pigeon --input pigeons/choices.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/choices.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/choices/Choices.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.choices'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
enum MarkMessage { favorite, archived, hidden }

/// [changed]: items whose mark moved; [notReady]: items without details, left unchanged.
class ItemsChangeMessage {
  ItemsChangeMessage({required this.changed, required this.notReady});

  List<String> changed;
  List<String> notReady;
}

@HostApi()
abstract class ChoicesApi {
  @async
  ItemsChangeMessage setMark(List<String> itemIds, MarkMessage mark, bool on);
}
