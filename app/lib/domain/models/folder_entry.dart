// SPDX-License-Identifier: GPL-3.0-or-later

/// A folder of the library as Drive has it: its [path] below the library folder, and
/// how many visible items it holds directly.
class FolderEntry {
  const FolderEntry({required this.path, required this.items, this.label});

  /// What opens it: a path, or the engine's key for it.
  final String path;
  final int items;

  /// Its name when [path] is a key that doesn't end in it.
  final String? label;

  /// Its name: [label], or the last part of [path].
  String get name => label ?? path.substring(path.lastIndexOf('/') + 1);
}
