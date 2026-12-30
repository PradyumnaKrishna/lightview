// SPDX-License-Identifier: GPL-3.0-or-later

class SelectionSummary {
  const SelectionSummary({
    required this.count,
    required this.bytes,
    this.favorites = 0,
    this.onPhone = 0,
    this.archived = 0,
    this.trashed = 0,
  });

  final int count;
  final int bytes;

  /// When all are, Favorite unfavorites.
  final int favorites;

  /// The phone's own: they go to the Trash, where the others are archived.
  final int onPhone;
  final int archived;

  /// In Android's trash: they can only be restored or deleted.
  final int trashed;
}
