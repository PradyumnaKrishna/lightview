// SPDX-License-Identifier: GPL-3.0-or-later
//
// Laid out after Immich v3.3.5 (8303cb1), AGPL-3.0:
// mobile/lib/presentation/pages/search/search.page.dart (the search field, the row of
// filter chips, results inline, and quick links before a search).

import 'package:flutter/material.dart';

import '../browse/item_grid_page.dart';
import '../engine/engine_api.g.dart';
import 'search_filters.dart';

/// Search by words (names, folders, cameras, places, album names), narrowed by
/// location, camera, date and media type chips. Results show under the chips; before
/// a search, quick links lead to recent photos, videos and favorites.
class SearchPage extends StatefulWidget {
  const SearchPage({super.key, required this.api, required this.statusStream, this.onBack, this.active = true});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  /// Returns to Photos: Search is the one screen without the navigation pill.
  final VoidCallback? onBack;

  /// Search is on screen. It stays built behind the other tabs, so it takes the
  /// keyboard each time it is opened and lets it go when left.
  final bool active;

  @override
  State<SearchPage> createState() => _SearchPageState();
}

class _SearchPageState extends State<SearchPage> {
  final _field = TextEditingController();
  final _focus = FocusNode();

  @override
  void didUpdateWidget(SearchPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.active == oldWidget.active) return;
    if (widget.active) {
      _focus.requestFocus();
    } else {
      _focus.unfocus();
    }
  }

  String _text = '';
  PlaceMessage? _place;
  String? _camera;
  DateFilter? _date;
  Set<MediaType> _media = const {};

  @override
  void dispose() {
    _focus.dispose();
    _field.dispose();
    super.dispose();
  }

  bool get _searching => _text.isNotEmpty || _place != null || _camera != null || _date != null || _media.isNotEmpty;

  static String _day(DateTime d) =>
      '${d.year.toString().padLeft(4, '0')}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')}';

  SearchMessage get _query {
    final range = _date?.range(DateTime.now());
    return SearchMessage(
      text: _text,
      fromDate: range == null ? null : _day(range.start),
      toDate: range == null ? null : _day(range.end),
      mediaTypes: _sortedMedia,
      camera: _camera,
      place: _place,
    );
  }

  /// Changes whenever the search does, so the results page starts afresh.
  String get _signature => [
    _text,
    _place?.city,
    _place?.region,
    _place?.country,
    _camera,
    _date?.label(context),
    ..._sortedMedia.map((t) => t.name),
  ].join('|');

  static String _placeName(PlaceMessage p) => [p.city, p.region, p.country].nonNulls.join(', ');

  Future<void> _sheet(Widget Function(BuildContext) builder) =>
      showModalBottomSheet<void>(context: context, isScrollControlled: true, useSafeArea: true, builder: builder);

  Future<void> _pickLocation() async {
    final places = await widget.api.places();
    if (!mounted) return;
    await _sheet(
      (context) => FilterBottomSheetScaffold(
        title: 'Location',
        expanded: true,
        onClear: () => setState(() => _place = null),
        child: ChoicePicker<PlaceMessage>(
          choices: places,
          current: _place,
          label: _placeName,
          subtitle: (p) => '${p.count} ${p.count == 1 ? 'item' : 'items'}',
          empty: 'No places yet. Places come from the positions in your photos.',
          onSelect: (p) {
            setState(() => _place = p);
            Navigator.of(context).pop();
          },
        ),
      ),
    );
  }

  Future<void> _pickCamera() async {
    final cameras = await widget.api.cameras();
    if (!mounted) return;
    await _sheet(
      (context) => FilterBottomSheetScaffold(
        title: 'Camera',
        expanded: true,
        onClear: () => setState(() => _camera = null),
        child: ChoicePicker<String>(
          choices: cameras,
          current: _camera,
          label: (c) => c,
          empty: 'No cameras recorded yet.',
          onSelect: (c) {
            setState(() => _camera = c);
            Navigator.of(context).pop();
          },
        ),
      ),
    );
  }

  Future<void> _pickDate() async {
    final days = await widget.api.timelineDays(null);
    final years = {for (final d in days) DateTime.utc(1970, 1, 1 + d.epochDay).year}.toList();
    if (!mounted) return;
    await _sheet(
      (sheet) => FilterBottomSheetScaffold(
        title: 'Date',
        onClear: () => setState(() => _date = null),
        child: QuickDatePicker(
          current: _date,
          years: years,
          onSelect: (date) {
            setState(() => _date = date);
            Navigator.of(sheet).pop();
          },
          onRequestPicker: () async {
            Navigator.of(sheet).pop();
            final now = DateTime.now();
            final picked = await showDateRangePicker(
              context: context,
              firstDate: DateTime(1900),
              lastDate: now,
              initialDateRange: _date?.range(now),
            );
            if (picked != null) setState(() => _date = CustomDateFilter(picked.start, picked.end));
          },
        ),
      ),
    );
  }

  /// In the order the picker lists them, so equal selections make equal searches.
  List<MediaType> get _sortedMedia => [
    for (final (type, _, _) in mediaTypes)
      if (_media.contains(type)) type,
  ];

  /// The chip's value: the one type picked, or the first and how many more.
  String? get _mediaLabel {
    final picked = _sortedMedia;
    if (picked.isEmpty) return null;
    final first = mediaTypeLabel(picked.first);
    return picked.length == 1 ? first : '$first +${picked.length - 1}';
  }

  Future<void> _pickMedia() {
    var picked = _media;
    return _sheet(
      (context) => FilterBottomSheetScaffold(
        title: 'Media type',
        onClear: () => setState(() => _media = const {}),
        onApply: () => setState(() => _media = picked),
        child: MediaTypePicker(initial: _media, onChanged: (media) => picked = media),
      ),
    );
  }

  void _submit(String text) => setState(() => _text = text.trim());

  void _open(String title, Future<List<ItemMessage>> Function() load) => Navigator.of(context).push(
    MaterialPageRoute<void>(
      builder: (_) => ItemGridPage(api: widget.api, statusStream: widget.statusStream, title: title, load: load),
    ),
  );

  Widget get _searchField {
    final colors = Theme.of(context).colorScheme;
    return DecoratedBox(
      decoration: BoxDecoration(
        borderRadius: const BorderRadius.all(Radius.circular(24)),
        gradient: LinearGradient(
          colors: [
            colors.primary.withValues(alpha: 0.075),
            colors.primary.withValues(alpha: 0.09),
            colors.primary.withValues(alpha: 0.075),
          ],
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
        ),
      ),
      child: TextField(
        controller: _field,
        focusNode: _focus,
        textInputAction: TextInputAction.search,
        textAlignVertical: TextAlignVertical.center,
        onSubmitted: _submit,
        decoration: InputDecoration(
          isDense: true,
          contentPadding: const EdgeInsets.fromLTRB(20, 12, 4, 12),
          // At the end, as the search button that opened the page; clearing once there is text.
          suffixIcon: _text.isEmpty
              ? Icon(Icons.search_rounded, color: colors.primary)
              : IconButton(
                  tooltip: 'Clear',
                  icon: const Icon(Icons.close),
                  onPressed: () {
                    _field.clear();
                    _submit('');
                  },
                ),
          hintText: 'Places, cameras, albums, file names',
          border: InputBorder.none,
        ),
      ),
    );
  }

  Widget get _chips => SizedBox(
    height: 50,
    child: ListView(
      scrollDirection: Axis.horizontal,
      padding: const EdgeInsets.symmetric(horizontal: 16),
      children: [
        SearchFilterChip(
          icon: Icons.location_on_outlined,
          label: 'Location',
          current: _place?.city,
          onTap: _pickLocation,
        ),
        SearchFilterChip(icon: Icons.camera_alt_outlined, label: 'Camera', current: _camera, onTap: _pickCamera),
        SearchFilterChip(
          icon: Icons.date_range_outlined,
          label: 'Date',
          current: _date?.label(context),
          onTap: _pickDate,
        ),
        SearchFilterChip(
          icon: Icons.video_collection_outlined,
          label: 'Media type',
          current: _mediaLabel,
          onTap: _pickMedia,
        ),
      ],
    ),
  );

  @override
  Widget build(BuildContext context) {
    if (_searching) {
      final query = _query;
      return ItemGridPage(
        key: ValueKey(_signature),
        api: widget.api,
        statusStream: widget.statusStream,
        title: 'Search',
        titleWidget: _searchField,
        header: Padding(padding: const EdgeInsets.only(top: 12, bottom: 4), child: _chips),
        load: () => widget.api.search(query),
        empty: 'Nothing matches. Words match file names, folders, cameras, places and album names.',
      );
    }
    return Scaffold(
      appBar: AppBar(
        leading: widget.onBack == null ? null : BackButton(onPressed: widget.onBack),
        title: _searchField,
      ),
      body: ListView(
        children: [
          Padding(padding: const EdgeInsets.only(top: 12, bottom: 4), child: _chips),
          const SizedBox(height: 16),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 16),
            child: _QuickLinks(
              onRecent: () => _open('Recently taken', () => widget.api.search(_emptyQuery)),
              onVideos: () =>
                  _open('Videos', () => widget.api.search(SearchMessage(text: '', mediaTypes: [MediaType.video]))),
              onFavorites: () => _open('Favorites', () => widget.api.markedItems(MarkKind.favorite)),
            ),
          ),
        ],
      ),
    );
  }

  static final _emptyQuery = SearchMessage(text: '', mediaTypes: []);
}

/// Immich's quick links before a search, in one rounded card.
class _QuickLinks extends StatelessWidget {
  const _QuickLinks({required this.onRecent, required this.onVideos, required this.onFavorites});

  final VoidCallback onRecent;
  final VoidCallback onVideos;
  final VoidCallback onFavorites;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return DecoratedBox(
      decoration: BoxDecoration(
        borderRadius: const BorderRadius.all(Radius.circular(20)),
        border: Border.all(color: colors.outline.withAlpha(10)),
        gradient: LinearGradient(
          colors: [colors.primary.withAlpha(10), colors.primary.withAlpha(15), colors.primary.withAlpha(20)],
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
        ),
      ),
      child: Column(
        children: [
          _QuickLink(title: 'Recently taken', icon: Icons.schedule_outlined, onTap: onRecent, top: true),
          _QuickLink(title: 'Videos', icon: Icons.play_circle_outline_rounded, onTap: onVideos),
          _QuickLink(title: 'Favorites', icon: Icons.favorite_border_rounded, onTap: onFavorites, bottom: true),
        ],
      ),
    );
  }
}

class _QuickLink extends StatelessWidget {
  const _QuickLink({
    required this.title,
    required this.icon,
    required this.onTap,
    this.top = false,
    this.bottom = false,
  });

  final String title;
  final IconData icon;
  final VoidCallback onTap;
  final bool top;
  final bool bottom;

  @override
  Widget build(BuildContext context) {
    return ListTile(
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.vertical(
          top: Radius.circular(top ? 20 : 0),
          bottom: Radius.circular(bottom ? 20 : 0),
        ),
      ),
      leading: Icon(icon, size: 26),
      title: Text(title, style: Theme.of(context).textTheme.titleSmall?.copyWith(fontWeight: FontWeight.w500)),
      onTap: onTap,
    );
  }
}
