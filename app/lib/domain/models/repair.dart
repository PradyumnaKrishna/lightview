// SPDX-License-Identifier: GPL-3.0-or-later

enum RepairKind {
  rederive,

  /// The preview downloaded again.
  previewAgain,

  /// Kept data of files gone from Drive (after a complete walk) removed.
  goneFiles,

  /// Previews outside the preview setting removed.
  extraPreviews,

  other,
}

/// Where a repair applies: some items, or the whole library.
sealed class RepairTarget {
  const RepairTarget();
}

final class ItemsTarget extends RepairTarget {
  const ItemsTarget(this.ids);
  final Set<String> ids;
}

final class LibraryTarget extends RepairTarget {
  const LibraryTarget();
}

/// What it downloads stays within the daily limit. [recommended] ones start ticked.
class RepairOffer {
  const RepairOffer({
    required this.id,
    required this.kind,
    required this.label,
    required this.files,
    required this.recommended,
    this.downloadBytes = 0,
    this.freedBytes = 0,
    this.comesBackBytes = 0,
  });

  final String id;
  final RepairKind kind;

  final String label;
  final int files;
  final bool recommended;
  final int downloadBytes;
  final int freedBytes;
  final int comesBackBytes;
}
