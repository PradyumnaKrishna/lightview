// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/search_query.dart';
import '../../l10n/l10n.dart';
import '../../ui/format.dart';

extension SearchKindLook on SearchKind {
  /// Its icon, and the [label] that names the kind.
  ({IconData icon, String label}) look(AppLocalizations l10n) => switch (this) {
    SearchKind.person => (icon: Icons.person_outline, label: l10n.peopleTitle),
    SearchKind.place => (icon: Icons.place_outlined, label: l10n.searchPlace),
    SearchKind.dates => (icon: Icons.calendar_today_outlined, label: l10n.searchDate),
    SearchKind.camera => (icon: Icons.photo_camera_outlined, label: l10n.searchCamera),
    SearchKind.type => (icon: Icons.photo_library_outlined, label: l10n.searchType),
    SearchKind.mark => (icon: Icons.favorite_border, label: l10n.searchFavorites),
  };
}

/// How a filter is shown: its kind's icon, and its wording from [name], what the engine or a picker
/// calls it.
extension SearchFilterLook on SearchFilter {
  ({IconData icon, String name}) look(AppLocalizations l10n, String? name) => (
    icon: switch (this) {
      MarkFilter(mark: SearchMark.archived) => Icons.archive_outlined,
      _ => kind.look(l10n).icon,
    },
    name: switch (this) {
      PersonFilter() => name ?? l10n.peopleNotNamedYet,
      PlaceFilter(:final id) => name ?? id,
      CameraFilter(name: final camera) => camera,
      TypeFilter(:final type) => l10n.searchTypeName(type.name),
      MarkFilter(mark: SearchMark.favorite) => l10n.searchFavorites,
      MarkFilter(mark: SearchMark.archived) => l10n.searchArchived,
      DaysFilter(:final from, :final to) => _days(l10n, from, to),
      SeasonFilter(:final season, year: null) => l10n.searchSeason(season.name),
      SeasonFilter(:final season, :final year?) => l10n.searchSeasonOfYear(season.name, year),
      MonthFilter(:final month, year: null) => l10n.searchMonth(month.name),
      MonthFilter(:final month, :final year?) => l10n.searchMonthOfYear(month.name, year),
    },
  );
}

/// A year or a month when the days are a whole one, else the days.
String _days(AppLocalizations l10n, DateTime from, DateTime to) {
  final next = to.add(const Duration(days: 1));
  if (from.day == 1 && next.day == 1) {
    if (from.month == 1 && next == DateTime.utc(from.year + 1)) {
      return l10n.searchInYear(from.year);
    }
    if (next == DateTime.utc(from.year, from.month + 1)) return formatMonth(l10n, from);
  }
  return formatDays(l10n, from, to);
}
