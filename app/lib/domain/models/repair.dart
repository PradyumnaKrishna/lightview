// SPDX-License-Identifier: GPL-3.0-or-later

/// Kinds this version doesn't know arrive as [other], with the engine's label.
enum RepairKind { rederive, previewAgain, other }

/// What it downloads stays within the daily limit. [recommended] ones start ticked.
class RepairOffer {
  const RepairOffer({
    required this.id,
    required this.kind,
    required this.label,
    required this.files,
    required this.recommended,
    this.downloadBytes = 0,
  });

  final String id;
  final RepairKind kind;

  final String label;
  final int files;
  final bool recommended;
  final int downloadBytes;
}
