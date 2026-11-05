// SPDX-License-Identifier: GPL-3.0-or-later

/// [coverId] is the chosen item, else the newest; null when empty.
class AlbumSummary {
  const AlbumSummary({required this.id, required this.name, required this.count, this.coverId});

  final String id;
  final String name;
  final int count;
  final String? coverId;
}

enum AlbumChange { done, gone, invalidName, notReady }
