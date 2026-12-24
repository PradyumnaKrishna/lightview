// SPDX-License-Identifier: GPL-3.0-or-later
//
// Regenerate: dart run pigeon --input pigeons/accounts.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/accounts.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/accounts/Accounts.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.accounts'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
enum CauseMessage { offline, signedOut, noPermission, noSpace, unreadable, unknown }

sealed class SignInMessage {}

class SignedInMessage extends SignInMessage {
  SignedInMessage({required this.email});
  String email;
}

class SignInCancelledMessage extends SignInMessage {}

/// No Google client is set up yet: Settings › Google client comes first.
class SignInNoClientMessage extends SignInMessage {}

/// Google refused the user's client: deleted, disabled or mistyped in their project.
class SignInClientRefusedMessage extends SignInMessage {}

class SignInFailedMessage extends SignInMessage {
  SignInFailedMessage({required this.cause});
  CauseMessage cause;
}

/// [label] is what the user calls it on this phone, null for none. Signed out, its folders wait for it.
class AccountMessage {
  AccountMessage({required this.email, required this.signedIn, this.label});
  String email;
  bool signedIn;
  String? label;
}

/// The Google accounts the library's Drive folders read through.
@HostApi()
abstract class AccountsApi {
  /// Those signed in, then those only folders still name. On a cold start it waits for the engine to open.
  @async
  List<AccountMessage> accounts();

  /// A file with the account's Google picture; null while it has none. The first time, it is fetched.
  @async
  String? accountPhoto(String email);

  /// Read-only Drive access for [account], or null for the one the user picks on Google's page.
  @async
  SignInMessage signIn(String? account);

  /// Blank goes back to the email.
  @async
  void renameAccount(String email, String label);

  @async
  void signOut(String email);

  /// Takes its folders out of the library on every device, and signs it out.
  @async
  void removeAccount(String email);
}
