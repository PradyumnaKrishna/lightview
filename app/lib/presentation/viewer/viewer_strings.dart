// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/opened.dart';

/// The viewer's wording.
abstract final class ViewerStrings {
  static const back = 'Back';
  static const favorite = 'Favorite';
  static const more = 'More';
  static const repair = 'Repair…';
  static const share = 'Share';
  static const hide = 'Hide';
  static const archive = 'Archive';
  static const unhide = 'Unhide';
  static const addToAlbum = 'Add to album';
  static const save = 'Save';
  static const play = 'Play';
  static const pause = 'Pause';
  static const seek = 'Seek';
  static const mute = 'Mute';
  static const cantPlay = 'Can\'t play this video here';
  static const unarchive = 'Unarchive';
  static const hd = 'HD';
  static const details = 'Details';
  static const taken = 'Taken';
  static const size = 'Size';
  static const duration = 'Duration';
  static const loading = 'Loading';

  static String notOpened(NotOpenedReason reason) => switch (reason) {
    NotOpenedReason.waitingForWifi => 'Waiting for Wi-Fi to download',
    NotOpenedReason.undecodable => 'This phone can\'t show this file',
    NotOpenedReason.noAccess => 'Light View can\'t read Drive: sign in again in Settings',
    NotOpenedReason.unavailable => 'Can\'t reach Drive',
    NotOpenedReason.gone => 'No longer in Drive',
  };

  /// "4000 × 3000".
  static String dimensions(int width, int height) => '$width × $height';

  /// "1:05".
  static String length(Duration d) => '${d.inMinutes}:${(d.inSeconds % 60).toString().padLeft(2, '0')}';

  /// "09:14".
  static String time(DateTime at) => '${at.hour.toString().padLeft(2, '0')}:${at.minute.toString().padLeft(2, '0')}';
}
