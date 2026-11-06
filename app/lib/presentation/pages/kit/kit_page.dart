// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../../ui/components/app_button.dart';
import '../../../ui/components/filter_pill.dart';
import '../../../ui/components/icon_action.dart';
import '../../../ui/components/list_row.dart';
import '../../../ui/components/media_tile.dart';
import '../../../ui/components/nav_pill.dart';
import '../../../ui/components/page_scaffold.dart';
import '../../../ui/components/progress_line.dart';
import '../../../ui/components/section_header.dart';
import '../../../ui/components/sheet.dart';
import '../../../ui/components/state_view.dart';
import '../../../ui/components/toast.dart';
import '../../../ui/tokens.dart';

class KitPage extends StatefulWidget {
  const KitPage({super.key});

  @override
  State<KitPage> createState() => _KitPageState();
}

class _KitPageState extends State<KitPage> {
  int _tab = 0;
  final _selected = <int>{1};
  bool _filter = true;

  @override
  Widget build(BuildContext context) => PageScaffold(
    title: 'Components',
    body: ListView(
      padding: const EdgeInsets.only(bottom: Space.xxl),
      children: [
        const SectionHeader('Nav pill'),
        Center(
          child: NavPill(
            destinations: const [
              (icon: Icons.photo_outlined, label: 'Photos'),
              (icon: Icons.photo_library_outlined, label: 'Library'),
            ],
            selected: _tab,
            onSelected: (i) => setState(() => _tab = i),
          ),
        ),
        const SectionHeader('Tiles (tap to select)'),
        GridView.count(
          crossAxisCount: 4,
          shrinkWrap: true,
          physics: const NeverScrollableScrollPhysics(),
          mainAxisSpacing: Space.gap,
          crossAxisSpacing: Space.gap,
          children: [
            for (var i = 0; i < 8; i++)
              MediaTile(
                label: 'Sample photo ${i + 1}',
                video: i == 2,
                duration: i == 2 ? '0:42' : null,
                selecting: _selected.isNotEmpty,
                selected: _selected.contains(i),
                onTap: () => setState(() => _selected.contains(i) ? _selected.remove(i) : _selected.add(i)),
              ),
          ],
        ),
        const SectionHeader('Rows'),
        const ListRow(title: 'Daily download limit', subtitle: '10 GB', icon: Icons.download_outlined),
        ListRow(
          title: 'Library health',
          icon: Icons.report_outlined,
          trailing: const Icon(Icons.chevron_right),
          onTap: () {},
        ),
        const ListRow(title: 'Remove folder', icon: Icons.delete_outline, destructive: true),
        const SectionHeader('Buttons'),
        Wrap(
          spacing: Space.s,
          alignment: WrapAlignment.center,
          children: [
            AppButton(label: 'Sync now', icon: Icons.sync, onPressed: () {}),
            AppButton(label: 'Pause', emphasis: ButtonEmphasis.secondary, onPressed: () {}),
            AppButton(label: 'Later', emphasis: ButtonEmphasis.plain, onPressed: () {}),
          ],
        ),
        const SectionHeader('Actions and filters'),
        Row(
          mainAxisAlignment: MainAxisAlignment.spaceEvenly,
          children: [
            IconAction(icon: Icons.share_outlined, label: 'Share', onPressed: () {}),
            IconAction(icon: Icons.favorite_border, label: 'Favorite', onPressed: () {}),
            FilterPill(
              label: 'Videos',
              icon: Icons.videocam_outlined,
              selected: _filter,
              onSelected: (v) => setState(() => _filter = v),
            ),
          ],
        ),
        const SectionHeader('Progress'),
        const Padding(
          padding: EdgeInsets.symmetric(horizontal: Space.l),
          child: Column(
            children: [
              ProgressLine(value: 0.6),
              SizedBox(height: Space.m),
              ProgressLine(),
            ],
          ),
        ),
        const SectionHeader('Sheet and toast'),
        Wrap(
          spacing: Space.s,
          alignment: WrapAlignment.center,
          children: [
            AppButton(
              label: 'Sheet',
              emphasis: ButtonEmphasis.secondary,
              onPressed: () => showSheet<void>(
                context,
                builder: (_) => const Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    ListRow(title: 'Share preview'),
                    ListRow(title: 'Share original'),
                  ],
                ),
              ),
            ),
            AppButton(
              label: 'Toast',
              emphasis: ButtonEmphasis.secondary,
              onPressed: () => showToast(context, 'Added to Goa'),
            ),
            AppButton(
              label: 'Error toast',
              emphasis: ButtonEmphasis.secondary,
              onPressed: () => showToast(context, 'Could not reach Drive', kind: ToastKind.error),
            ),
          ],
        ),
        const SectionHeader('States'),
        const SizedBox(
          height: 220,
          child: StateView.empty(
            icon: Icons.favorite_border,
            title: 'No favorites yet',
            message: 'Tap the heart on a photo.',
          ),
        ),
        const SizedBox(
          height: 220,
          child: StateView.error(title: 'Drive access was lost', message: 'Sign in again.'),
        ),
      ],
    ),
  );
}
