// SPDX-License-Identifier: GPL-3.0-or-later

/// A folder of the library as Drive has it: its [path] below the library folder, and
/// how many visible items it holds directly.
class FolderEntry {
  const FolderEntry({required this.path, required this.items});

  final String path;
  final int items;

  /// The last part of [path].
  String get name => path.substring(path.lastIndexOf('/') + 1);
}
