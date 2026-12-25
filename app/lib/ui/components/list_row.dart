// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import '../typography.dart';
import 'progress_line.dart';

enum _Control { none, checkbox, radio }

/// One line of a list. [value] is the row's current setting or count, in the one style for it, before any
/// [trailing] widget; [chevron] marks a row that opens a page, after both; [accent] marks a row
/// that adds something, such as the Add row at the end of a section. The [ListRow.checkbox] and
/// [ListRow.radio] forms put their mark at the end, and a tap anywhere on the row toggles or picks it.
///
/// Under a [subtitle], [progress] draws a line at that fraction; [busy] draws a moving one while there
/// is no fraction yet.
class ListRow extends StatelessWidget {
  const ListRow({
    super.key,
    required this.title,
    this.subtitle,
    this.progress,
    this.icon,
    this.iconColor,
    this.leading,
    this.value,
    this.trailing,
    this.chevron = false,
    this.onTap,
    this.onLongPress,
    this.enabled = true,
    this.destructive = false,
    this.accent = false,
    this.failed = false,
    this.busy = false,
    this.selectable = false,
    this.selected = false,
    this.padding = const EdgeInsets.symmetric(horizontal: Space.l),
  }) : assert(!selectable || onTap == null),
       _control = _Control.none,
       checked = false;

  /// [onTap] toggles the mark; null disables the row.
  const ListRow.checkbox({
    super.key,
    required this.title,
    this.subtitle,
    this.icon,
    this.leading,
    required this.checked,
    required this.onTap,
    this.padding = const EdgeInsets.symmetric(horizontal: Space.l),
  }) : _control = _Control.checkbox,
       enabled = true,
       progress = null,
       iconColor = null,
       value = null,
       trailing = null,
       chevron = false,
       onLongPress = null,
       destructive = false,
       accent = false,
       failed = false,
       busy = false,
       selectable = false,
       selected = false;

  /// One of a group where one is [checked]; [onTap] picks this one.
  const ListRow.radio({
    super.key,
    required this.title,
    this.subtitle,
    this.icon,
    this.leading,
    this.value,
    this.progress,
    this.failed = false,
    this.trailing,
    required this.checked,
    required this.onTap,
    this.padding = const EdgeInsets.symmetric(horizontal: Space.l),
  }) : _control = _Control.radio,
       enabled = true,
       iconColor = null,
       chevron = false,
       onLongPress = null,
       destructive = false,
       accent = false,
       busy = false,
       selectable = false,
       selected = false;

  final String title;
  final String? subtitle;
  final double? progress;
  final IconData? icon;

  final Color? iconColor;

  /// In place of [icon], for a face, a dot or a control.
  final Widget? leading;
  final String? value;
  final Widget? trailing;
  final bool chevron;
  final VoidCallback? onTap;
  final VoidCallback? onLongPress;

  /// The plain form only (the others disable with a null [onTap]): false greys the row out and ignores taps.
  final bool enabled;
  final bool destructive;
  final bool accent;
  final bool failed;
  final bool busy;

  /// Lets the [subtitle] be selected and copied, on a row that opens nothing.
  final bool selectable;

  /// The row whose page is open beside the list.
  final bool selected;
  final bool checked;
  final EdgeInsetsGeometry padding;
  final _Control _control;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final subtitle = this.subtitle;
    final subtitleStyle = failed ? context.textStyles.danger : context.textStyles.muted;
    final onTap = this.onTap;
    final tone = accent ? palette.accent : null;
    final mark = switch (_control) {
      _Control.none => chevron ? Icon(Icons.chevron_right, color: palette.muted) : null,
      _Control.checkbox => ExcludeSemantics(
        child: Checkbox(value: checked, onChanged: onTap == null ? null : (_) => onTap()),
      ),
      _Control.radio => Icon(
        checked ? Icons.radio_button_checked : Icons.radio_button_unchecked,
        color: checked ? palette.accent : palette.muted,
      ),
    };
    final value = this.value;
    final row = ListTile(
      contentPadding: padding,
      selected: selected,
      selectedTileColor: palette.raised,
      shape: selected ? const StadiumBorder() : null,
      leading:
          leading ??
          (icon == null
              ? null
              : Icon(icon, color: iconColor ?? (destructive ? palette.danger : tone ?? palette.muted))),
      title: Text(title, style: destructive ? context.textStyles.danger : TextStyle(color: tone ?? palette.text)),
      subtitle: switch (subtitle) {
        null => null,
        final text when progress == null && !busy =>
          selectable ? SelectableText(text, style: subtitleStyle) : Text(text, style: subtitleStyle),
        final text => Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          spacing: Space.s,
          children: [
            Text(text, style: subtitleStyle),
            ProgressLine(value: progress),
          ],
        ),
      },
      trailing: switch ((value, trailing, mark)) {
        (null, null, final only) || (null, final only, null) => only,
        _ => Row(
          mainAxisSize: MainAxisSize.min,
          spacing: Space.s,
          children: [
            if (value != null)
              Text(value, style: Theme.of(context).textTheme.bodyMedium?.copyWith(color: palette.muted)),
            ?trailing,
            ?mark,
          ],
        ),
      },
      onTap: onTap,
      onLongPress: onLongPress,
      enabled: _control == _Control.none ? enabled : onTap != null,
    );
    return switch (_control) {
      _Control.none when !enabled => Opacity(opacity: Opacities.disabled, child: row),
      _Control.none => row,
      _Control.checkbox => Semantics(checked: checked, child: row),
      _Control.radio => Semantics(checked: checked, inMutuallyExclusiveGroup: true, child: row),
    };
  }
}
