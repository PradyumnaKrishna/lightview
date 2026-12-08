// SPDX-License-Identifier: GPL-3.0-or-later

/// [needsDownload]: on, but its text pack isn't on this phone yet.
enum PhotoSearchUnavailable { off, needsDownload, downloading, cantLoad }

sealed class PhotoSearchOutcome {
  const PhotoSearchOutcome();
}

/// The library's own search by name stands instead.
final class PhotoSearchNotAvailable extends PhotoSearchOutcome {
  const PhotoSearchNotAvailable(this.why);
  final PhotoSearchUnavailable why;
}

/// [ids] are items whose names match, newest first, then those whose photo matches, best first: a
/// snapshot that indexing doesn't change. [indexingLeft] photos couldn't be compared yet.
final class PhotoSearchResults extends PhotoSearchOutcome {
  const PhotoSearchResults(this.ids, this.indexingLeft);
  final List<String> ids;
  final int indexingLeft;
}

/// Example searches for Photo search; [dog], [cake] and [snow] also describe it in Settings.
enum SearchExample { dog, cake, snow, beach, cat, bicycle, food, car, park }
