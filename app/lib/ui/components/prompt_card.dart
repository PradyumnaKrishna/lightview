// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import 'panel.dart';

enum PromptTone { plain, action, failed }

/// Something a page suggests doing, among its content: the whole card opens it. [tone] colours the [subtitle]: what a
/// tap does is an action, not a description.
class PromptCard extends StatelessWidget {
  const PromptCard({
    super.key,
    required this.leading,
    required this.title,
    required this.subtitle,
    required this.onTap,
    this.tone = PromptTone.plain,
    this.margin = const EdgeInsets.fromLTRB(Space.l, Space.xs, Space.l, Space.s),
  });

  final Widget leading;
  final String title;
  final String subtitle;
  final PromptTone tone;
  final VoidCallback onTap;
  final EdgeInsets margin;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final text = Theme.of(context).textTheme;
    return Panel(
      margin: margin,
      padding: EdgeInsets.zero,
      child: MergeSemantics(
        child: Semantics(
          button: true,
          child: InkWell(
            onTap: onTap,
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.m),
              child: Row(
                spacing: Space.l,
                children: [
                  leading,
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(title, style: text.bodyLarge),
                        Text(
                          subtitle,
                          style: switch (tone) {
                            PromptTone.plain => text.bodyMedium?.copyWith(color: palette.muted),
                            PromptTone.action => text.labelLarge?.copyWith(color: palette.accent),
                            PromptTone.failed => text.bodyMedium?.copyWith(color: palette.danger),
                          },
                        ),
                      ],
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

/// [value] of a circle around [icon]; the text beside it says how far it has come.
class ProgressRing extends StatelessWidget {
  const ProgressRing({super.key, required this.value, required this.icon});

  final double value;
  final IconData icon;

  @override
  Widget build(BuildContext context) => ExcludeSemantics(
    child: SizedBox.square(
      dimension: FaceSizes.tile,
      child: Stack(
        fit: StackFit.expand,
        children: [
          CircularProgressIndicator(
            value: value,
            strokeAlign: CircularProgressIndicator.strokeAlignInside,
            color: context.palette.accent,
            backgroundColor: context.palette.divider,
          ),
          Icon(icon, color: context.palette.accent),
        ],
      ),
    ),
  );
}
