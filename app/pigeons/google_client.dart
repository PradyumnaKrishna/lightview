// SPDX-License-Identifier: GPL-3.0-or-later
//
// Regenerate: dart run pigeon --input pigeons/google_client.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/google_client.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/googleclient/GoogleClient.g.kt',
    // `in` is a Kotlin keyword; Pigeon writes the package verbatim.
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.googleclient'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
/// The user's own Google client; the secret stays in the engine.
class GoogleClientMessage {
  GoogleClientMessage({required this.id});

  String id;
}

enum ClientImportMessage { imported, notDesktop, unreadable, cancelled }

/// The client every Google account signs in through. Changing or forgetting it signs out: tokens are
/// only good with the client that issued them.
@HostApi()
abstract class GoogleClientApi {
  @async
  GoogleClientMessage? googleClient();

  /// Reads the client JSON the Cloud Console downloads, from a file the user picks.
  @async
  ClientImportMessage importGoogleClient();

  /// False when [id] isn't a Google client ID.
  @async
  bool setGoogleClient(String id, String secret);

  @async
  void forgetGoogleClient();
}
