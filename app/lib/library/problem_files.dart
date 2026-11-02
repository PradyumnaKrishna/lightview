// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:package_info_plus/package_info_plus.dart';
import 'package:share_plus/share_plus.dart';

import '../browse/thumb_hash.dart';
import '../browse/timeline_items.dart';
import '../common/toast.dart';
import '../engine/engine_api.g.dart';
import '../formatting.dart';
import '../viewer/viewer_page.dart';
import 'settings_page.dart';

/// "N files need attention" on the Library page, shown only when there are some;
/// opens [ProblemFilesPage].
class ProblemFilesTile extends StatelessWidget {
  const ProblemFilesTile({super.key, required this.api, required this.statusStream, required this.count});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final int count;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    return Card.outlined(
      child: ListTile(
        leading: Icon(Icons.report_outlined, color: colors.error),
        title: Text(count == 1 ? '1 file needs attention' : '$count files need attention'),
        subtitle: const Text('Files that failed, were set aside, or can’t be shown on this phone'),
        trailing: const Icon(Icons.chevron_right),
        onTap: () => Navigator.of(context).push(
          MaterialPageRoute<void>(
            builder: (_) => ProblemFilesPage(api: api, statusStream: statusStream),
          ),
        ),
      ),
    );
  }
}

/// Every folder the latest listing could not read, and every file the engine is
/// retrying, has set aside, or cannot use, grouped by what the user can do about it,
/// with Retry and Ignore. Reloads when the status reports different counts. Hidden
/// files appear only as a count.
class ProblemFilesPage extends StatefulWidget {
  const ProblemFilesPage({super.key, required this.api, required this.statusStream});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  @override
  State<ProblemFilesPage> createState() => _ProblemFilesPageState();
}

class _ProblemFilesPageState extends State<ProblemFilesPage> {
  List<ProblemMessage>? _problems;
  List<UnlistedFolderMessage> _folders = const [];
  StreamSubscription<StatusMessage>? _status;
  (int, int)? _counts;

  @override
  void initState() {
    super.initState();
    _load();
    _status = widget.statusStream.listen((status) {
      final counts = (status.problemFiles, status.unlistedFolders);
      if (_counts != null && counts != _counts) _load();
      _counts = counts;
    });
  }

  @override
  void dispose() {
    _status?.cancel();
    super.dispose();
  }

  Future<void> _load() async {
    final (problems, folders) = await (widget.api.problems(), widget.api.unlistedFolders()).wait;
    if (mounted) {
      setState(() {
        _problems = problems;
        _folders = folders;
      });
    }
  }

  Future<void> _act(Future<void> Function() action) async {
    await action();
    await _load();
  }

  Future<void> _listAgain() async {
    await widget.api.indexNow();
    if (mounted) showToast(context, 'Listing the library again');
  }

  @override
  Widget build(BuildContext context) {
    final problems = _problems;
    final retryable = problems?.any((p) => !p.ignored) ?? false;
    return Scaffold(
      appBar: AppBar(
        title: const Text('Sync issues'),
        actions: [
          if (retryable) TextButton(onPressed: () => _act(widget.api.retryAllProblems), child: const Text('Retry all')),
          if (problems != null && problems.isNotEmpty)
            IconButton(
              tooltip: 'Share report',
              icon: const Icon(Icons.share_outlined),
              // Hidden files are named only behind the device credential, never in a report.
              onPressed: () => unawaited(
                shareProblemReport([
                  for (final p in problems)
                    if (!p.hidden) p,
                ]),
              ),
            ),
        ],
      ),
      body: switch (problems) {
        null => const Center(child: CircularProgressIndicator()),
        [] when _folders.isEmpty => const Center(child: Text('Nothing needs attention.')),
        final problems => ListView(
          padding: const EdgeInsets.only(bottom: 32),
          children: [
            // A divider only between sections, none before the first.
            for (final (i, section) in [
              _folderSection(context),
              for (final group in _Group.values) _section(context, group, problems.where(group.holds).toList()),
            ].where((section) => section.isNotEmpty).indexed) ...[if (i > 0) const Divider(height: 32), ...section],
          ],
        ),
      },
    );
  }

  List<Widget> _section(BuildContext context, _Group group, List<ProblemMessage> problems) {
    if (problems.isEmpty) return const [];
    final shown = problems.where((p) => !p.hidden).toList();
    final hidden = problems.where((p) => p.hidden).toList();
    final rows = [
      for (final problem in shown) _ProblemRow(problem: problem, onTap: () => unawaited(_showProblem(problem))),
      if (hidden.isNotEmpty)
        ListTile(
          leading: const SizedBox.square(dimension: 56, child: Icon(Icons.visibility_off_outlined)),
          title: Text(hidden.length == 1 ? '1 hidden item' : '${hidden.length} hidden items'),
          subtitle: const Text('Names are shown on the Hidden page only'),
          trailing: group == _Group.ignored
              ? null
              : TextButton(
                  onPressed: () => _act(() => widget.api.syncAgain([for (final p in hidden) p.id])),
                  child: const Text('Sync again'),
                ),
        ),
    ];
    if (group == _Group.ignored) {
      return [
        ExpansionTile(
          title: Text('${group.title} (${problems.length})'),
          subtitle: Text(group.explanation),
          children: rows,
        ),
      ];
    }
    return [
      SettingGroupTitle(title: '${group.title} · ${problems.length}', subtitle: group.explanation, divider: false),
      ...rows,
    ];
  }

  List<Widget> _folderSection(BuildContext context) {
    if (_folders.isEmpty) return const [];
    return [
      ListTile(
        contentPadding: const EdgeInsets.fromLTRB(20, 8, 12, 0),
        title: Text(
          'Folders that couldn’t be listed · ${_folders.length}',
          style: Theme.of(context).textTheme.titleMedium?.copyWith(fontWeight: FontWeight.w600),
        ),
        subtitle: const Text('Changes in them are found once they are listed.'),
        trailing: TextButton(onPressed: _listAgain, child: const Text('Retry')),
      ),
      for (final folder in _folders)
        ListTile(
          leading: const SizedBox.square(dimension: 56, child: Icon(Icons.folder_off_outlined)),
          title: Text(
            folder.path.isEmpty ? folder.folderName : folder.path,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          ),
          subtitle: Text(
            folder.path.isEmpty ? listingReason(folder.cause) : '${folder.folderName} · ${listingReason(folder.cause)}',
          ),
        ),
    ];
  }

  /// Opens the item in the viewer, as far as this phone can show it.
  Future<void> _open(ProblemMessage problem) async {
    final details = await widget.api.itemDetails(problem.id);
    if (!mounted) return;
    if (details == null) {
      showToast(context, 'This file is no longer in the library.');
      return;
    }
    await Navigator.of(context)
        .push(viewerRoute(ViewerPage(api: widget.api, items: ListViewerItems([details.item]), initialIndex: 0)));
  }

  /// One problem's sheet, where everything about it can be done; each action closes it
  /// first. Swiping it down or tapping outside closes it too.
  Future<void> _showProblem(ProblemMessage problem) => showModalBottomSheet<void>(
    context: context,
    showDragHandle: true,
    isScrollControlled: true,
    useSafeArea: true,
    builder: (sheet) {
      void then(void Function() action) {
        Navigator.pop(sheet);
        action();
      }

      return _ProblemSheet(
        problem: problem,
        onSyncAgain: problem.ignored
            ? null
            : () => then(() => unawaited(_act(() => widget.api.syncAgain([problem.id])))),
        onOpen: () => then(() => unawaited(_open(problem))),
        onIgnore: () => then(
          () => unawaited(
            _act(
              () =>
                  problem.ignored ? widget.api.unignoreProblems([problem.id]) : widget.api.ignoreProblems([problem.id]),
            ),
          ),
        ),
        onShare: () => then(() => unawaited(shareProblemReport([problem]))),
      );
    },
  );
}

/// The page's sections, in order. A problem the user ignores is listed only under [ignored].
enum _Group {
  waiting('Waiting to retry', 'Tried again automatically.'),
  setAside('Set aside', 'Tried again when you sync them again or the file changes.'),
  unreadable('Details can’t be read', 'Shown by their file date.'),
  undecodable('No preview', 'No preview could be made on this phone.'),
  ignored('Ignored', 'Not counted as a sync issue, and not retried.');

  const _Group(this.title, this.explanation);

  final String title;
  final String explanation;

  bool holds(ProblemMessage p) => switch (this) {
    ignored => p.ignored,
    waiting => !p.ignored && p.kind == ProblemKind.waiting,
    setAside => !p.ignored && p.kind == ProblemKind.setAside,
    unreadable => !p.ignored && p.kind == ProblemKind.unreadable,
    undecodable => !p.ignored && p.kind == ProblemKind.undecodable,
  };
}

/// One problem in the list: the file, what is wrong, and where it is. Tapping it
/// opens its sheet ([_ProblemSheet]).
class _ProblemRow extends StatelessWidget {
  const _ProblemRow({required this.problem, required this.onTap});

  final ProblemMessage problem;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    // What is wrong stands out in colour (amber while it will be retried, red when
    // it is stuck); where the file is stays small and quiet beneath it.
    final retrying = problem.kind == ProblemKind.waiting;
    return ListTile(
      leading: SizedBox.square(dimension: 56, child: _Thumbnail(problem: problem)),
      title: Text(problem.name, maxLines: 1, overflow: TextOverflow.ellipsis),
      subtitle: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            problemHeadline(problem, DateTime.now()),
            style: theme.textTheme.bodyMedium?.copyWith(color: retrying ? Colors.amber.shade700 : colors.error),
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
          ),
          Text(
            _where(problem),
            style: theme.textTheme.bodySmall?.copyWith(color: colors.onSurfaceVariant),
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          ),
        ],
      ),
      isThreeLine: true,
      onTap: onTap,
    );
  }
}

String _where(ProblemMessage p) => p.folder.isEmpty ? formatBytes(p.size) : '${p.folder} · ${formatBytes(p.size)}';

/// A problem's sheet: the file, one sentence on what went wrong and what happens next,
/// the technical message folded away, and the actions: Sync again first, Open beside
/// it, and the rare ones (Ignore, Share details) in the corner menu.
class _ProblemSheet extends StatelessWidget {
  const _ProblemSheet({
    required this.problem,
    required this.onSyncAgain,
    required this.onOpen,
    required this.onIgnore,
    required this.onShare,
  });

  final ProblemMessage problem;

  /// Null for an ignored problem, which is not retried.
  final VoidCallback? onSyncAgain;
  final VoidCallback onOpen;
  final VoidCallback onIgnore;
  final VoidCallback onShare;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final quiet = theme.textTheme.bodySmall?.copyWith(color: theme.colorScheme.onSurfaceVariant);
    final last = problem.lastAttemptAtMillis;
    final next = problem.nextAttemptAtMillis;
    final attempts = problem.attempts;
    final tries = [
      if (attempts != null) 'Tried $attempts of ${problem.maxAttempts} times',
      if (last != null) 'last ${formatMoment(context, last)}',
      if (next != null && problem.kind == ProblemKind.waiting) 'next ${formatMoment(context, next)}',
    ].join(' · ');
    final detail = problem.detail;
    return Padding(
      padding: const EdgeInsets.fromLTRB(24, 0, 8, 16),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              SizedBox.square(dimension: 48, child: _Thumbnail(problem: problem)),
              const SizedBox(width: 16),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      problem.name,
                      style: theme.textTheme.titleMedium,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                    ),
                    Text(_where(problem), style: quiet, maxLines: 1, overflow: TextOverflow.ellipsis),
                  ],
                ),
              ),
              PopupMenuButton<VoidCallback>(
                tooltip: 'More',
                onSelected: (action) => action(),
                itemBuilder: (context) => [
                  PopupMenuItem(value: onIgnore, child: Text(problem.ignored ? 'Stop ignoring' : 'Ignore')),
                  PopupMenuItem(value: onShare, child: const Text('Share details')),
                ],
              ),
            ],
          ),
          Padding(
            padding: const EdgeInsets.only(top: 16, right: 16),
            child: Text(problemReason(problem, DateTime.now()), style: theme.textTheme.bodyLarge),
          ),
          if (tries.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(top: 8),
              child: Text(tries, style: quiet),
            ),
          if (detail != null)
            Theme(
              // An expansion tile draws dividers above and below by default.
              data: theme.copyWith(dividerColor: Colors.transparent),
              child: ExpansionTile(
                tilePadding: const EdgeInsets.only(right: 16),
                childrenPadding: const EdgeInsets.only(right: 16, bottom: 8),
                expandedCrossAxisAlignment: CrossAxisAlignment.start,
                title: Text('Technical details', style: theme.textTheme.bodyMedium),
                children: [SelectableText(detail, style: quiet)],
              ),
            )
          else
            const SizedBox(height: 16),
          Padding(
            padding: const EdgeInsets.only(right: 16),
            child: Row(
              mainAxisAlignment: MainAxisAlignment.end,
              children: [
                TextButton(onPressed: onOpen, child: const Text('Open')),
                if (onSyncAgain case final syncAgain?) ...[
                  const SizedBox(width: 8),
                  FilledButton.icon(
                    onPressed: syncAgain,
                    icon: const Icon(Icons.sync_rounded),
                    label: const Text('Sync again'),
                  ),
                ],
              ],
            ),
          ),
        ],
      ),
    );
  }
}

/// What went wrong and what happens next, in a few words for a row: "Couldn't read
/// from the cloud · retrying in 2 h", "Set aside after 6 tries", "Can't be shown on
/// this phone". The full sentence is [problemReason].
String problemHeadline(ProblemMessage p, DateTime now) {
  final cause = switch (p.cause) {
    ProblemCause.notFound => 'No longer in the cloud',
    ProblemCause.changed => 'Changed while it was read',
    ProblemCause.readFailed => 'Couldn’t read from the cloud',
    ProblemCause.interrupted => 'The app stopped while working on it',
    ProblemCause.other || null => 'The cloud returned an error',
  };
  return switch (p.kind) {
    ProblemKind.waiting => '$cause · retrying ${_inTime(p.nextAttemptAtMillis, now)}',
    ProblemKind.setAside => '$cause · set aside after ${p.attempts} tries',
    ProblemKind.unreadable => _androidLeftover(p) ?? 'Details can’t be read · shown by its file date',
    ProblemKind.undecodable => p.isVideo ? 'No preview frame · it may still play' : 'Can’t be shown on this phone',
  };
}

/// What an Android leftover file is, by its name; null for any other file.
String? _androidLeftover(ProblemMessage p) => p.name.startsWith('.pending-')
    ? 'An unfinished Android capture'
    : p.name.startsWith('.trashed-')
    ? 'A file deleted on an Android phone'
    : null;

/// One line saying what went wrong and what happens next, e.g. "Making the preview
/// failed: reading it from the cloud failed. Trying again in 2 h (attempt 3 of 6)."
String problemReason(ProblemMessage p, DateTime now) {
  final work = switch (p.stage) {
    ProblemStage.details => 'Reading its details',
    ProblemStage.preview => 'Making its preview',
  };
  final cause = switch (p.cause) {
    ProblemCause.notFound => 'it is no longer in the cloud',
    ProblemCause.changed => 'it changed while it was read',
    ProblemCause.readFailed => 'reading it from the cloud failed',
    ProblemCause.interrupted => 'the app was closed or ran out of memory while working on it',
    ProblemCause.other || null => 'the cloud returned an error',
  };
  return switch (p.kind) {
    ProblemKind.waiting =>
      '$work failed: $cause. Trying again ${_inTime(p.nextAttemptAtMillis, now)} '
          '(attempt ${(p.attempts ?? 0) + 1} of ${p.maxAttempts}).',
    ProblemKind.setAside => '$work failed ${p.attempts} times; last: $cause.',
    ProblemKind.unreadable =>
      _androidLeftover(p) == null
          ? 'Its details can’t be read, so it shows by its file date.'
          : '${_androidLeftover(p)}: Android names files this way while a camera still writes them, '
                'or after they are deleted, and sync tools copy them along. It can be deleted from the cloud.',
    ProblemKind.undecodable =>
      p.isVideo
          ? 'No preview frame could be made from this video. It may still play: tap Open. Retry downloads it again.'
          : 'This phone can’t decode this photo, so it has no preview.',
  };
}

/// Why a folder could not be listed, in a few words.
String listingReason(ListingCause cause) => switch (cause) {
  ListingCause.notFound => 'It is no longer in the cloud',
  ListingCause.noAccess => 'The cloud refused access to it',
  ListingCause.unreachable => 'The cloud couldn’t be reached',
  ListingCause.other => 'The cloud returned an error',
};

String _inTime(int? atMillis, DateTime now) {
  if (atMillis == null) return 'soon';
  final wait = DateTime.fromMillisecondsSinceEpoch(atMillis).difference(now);
  if (wait.inMinutes < 1) return 'soon';
  if (wait.inHours < 1) return 'in ${wait.inMinutes} min';
  if (wait.inDays < 1) return 'in ${wait.inHours} h';
  return 'in ${wait.inDays} d';
}

class _Thumbnail extends StatelessWidget {
  const _Thumbnail({required this.problem});

  final ProblemMessage problem;

  @override
  Widget build(BuildContext context) {
    final path = problem.thumbnailPath;
    final hash = problem.thumbHash;
    final fallback = ColoredBox(
      color: Theme.of(context).colorScheme.surfaceContainerHighest,
      child: Icon(problem.isVideo ? Icons.movie_outlined : Icons.image_outlined),
    );
    final placeholder = hash == null ? fallback : Image(image: ThumbHashImage(hash), fit: BoxFit.cover);
    return ClipRRect(
      borderRadius: BorderRadius.circular(8),
      child: path == null
          ? placeholder
          : Image.file(
              File(path),
              fit: BoxFit.cover,
              cacheWidth: (56 * MediaQuery.devicePixelRatioOf(context)).round(),
              errorBuilder: (context, error, stack) => placeholder,
            ),
    );
  }
}

/// Shares [problems] as plain text through the system share sheet, for a bug report:
/// what failed, where, how often and the technical message, with the app's version.
Future<void> shareProblemReport(List<ProblemMessage> problems) async {
  final version = (await PackageInfo.fromPlatform()).version;
  String? moment(int? millis) => millis == null ? null : DateTime.fromMillisecondsSinceEpoch(millis).toIso8601String();
  final report = [
    'Light View $version · sync issues · ${DateTime.now().toIso8601String()}',
    for (final p in problems)
      [
        '',
        '${p.folder.isEmpty ? '' : '${p.folder}/'}${p.name} (${p.size} bytes${p.isVideo ? ', video' : ''})',
        '${p.kind.name} while ${p.stage.name}${p.cause == null ? '' : ': ${p.cause!.name}'}',
        if (p.attempts != null) 'attempts: ${p.attempts} of ${p.maxAttempts}',
        if (moment(p.lastAttemptAtMillis) case final last?) 'last tried: $last',
        if (moment(p.nextAttemptAtMillis) case final next?) 'next try: $next',
        if (p.ignored) 'ignored',
        if (p.detail case final detail?) 'detail: $detail',
      ].join('\n'),
  ].join('\n');
  await SharePlus.instance.share(ShareParams(text: report, subject: 'Light View sync issues'));
}
