// SPDX-License-Identifier: GPL-3.0-or-later

/// Kinds this version doesn't know arrive as [other], with the engine's label.
enum RepairKind { rederive, previewAgain, extraPreviews, other }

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
