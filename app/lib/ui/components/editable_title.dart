// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import '../typography.dart';

/// A title edited where it is shown: tapping it turns it into a text field. Enter or tapping
/// away calls [onSave] with the trimmed text (an empty one takes the value away), which shows
/// until [onSave] ends: by then [value] has it, or it was refused. Back cancels. Text left
/// unchanged saves nothing.
///
/// [below], given what is typed, may show a widget under the field while it is edited, floating
/// over the page as suggestions do, so nothing on it moves as the text changes; taps in it don't
/// count as tapping away, and its `use` saves a value picked there.
class EditableTitle extends StatefulWidget {
  const EditableTitle({
    super.key,
    required this.value,
    required this.placeholder,
    required this.style,
    required this.onSave,
    this.below,
  });

  final String? value;
  final String placeholder;
  final TextStyle? style;
  final Future<void> Function(String) onSave;
  final Widget? Function(String typed, ValueChanged<String> use)? below;

  @override
  State<EditableTitle> createState() => _EditableTitleState();
}

class _EditableTitleState extends State<EditableTitle> {
  final _text = TextEditingController();
  final _focus = FocusNode();
  final _link = LayerLink();
  final _below = OverlayPortalController();
  bool _editing = false;

  /// What [EditableTitle.onSave] is saving.
  String? _saving;

  @override
  void initState() {
    super.initState();
    _focus.addListener(() {
      if (!_focus.hasFocus) _finish(save: true);
    });
  }

  @override
  void dispose() {
    _text.dispose();
    _focus.dispose();
    super.dispose();
  }

  void _edit() {
    _text.text = widget.value ?? '';
    setState(() => _editing = true);
    if (widget.below != null) _below.show();
  }

  void _finish({required bool save}) {
    if (!mounted || !_editing) return;
    final typed = _text.text.trim();
    if (_below.isShowing) _below.hide();
    setState(() => _editing = false);
    if (save && typed != (widget.value ?? '')) _save(typed);
  }

  Future<void> _save(String typed) async {
    setState(() => _saving = typed);
    try {
      await widget.onSave(typed);
    } finally {
      if (mounted) setState(() => _saving = null);
    }
  }

  @override
  Widget build(BuildContext context) {
    final style = widget.style;
    if (!_editing) {
      final value = switch (_saving) {
        null => widget.value,
        '' => null,
        final saving => saving,
      };
      return InkWell(
        onTap: _edit,
        child: Text(
          value ?? widget.placeholder,
          style: value == null ? style?.merge(context.textStyles.muted) : style,
          maxLines: 1,
          overflow: TextOverflow.ellipsis,
        ),
      );
    }
    return PopScope(
      canPop: false,
      onPopInvokedWithResult: (_, _) {
        _finish(save: false);
        _focus.unfocus();
      },
      child: LayoutBuilder(
        builder: (context, constraints) => OverlayPortal(
          controller: _below,
          overlayChildBuilder: (context) => _floating(context, constraints.maxWidth),
          child: CompositedTransformTarget(
            link: _link,
            child: TextField(
              controller: _text,
              focusNode: _focus,
              autofocus: true,
              maxLength: 100,
              style: style,
              textCapitalization: TextCapitalization.words,
              decoration: const InputDecoration(isDense: true, counterText: ''),
              onSubmitted: (_) => _finish(save: true),
              onTapOutside: (_) => _finish(save: true),
            ),
          ),
        ),
      ),
    );
  }

  Widget _floating(BuildContext context, double width) => CompositedTransformFollower(
    link: _link,
    targetAnchor: Alignment.bottomLeft,
    showWhenUnlinked: false,
    child: Align(
      alignment: Alignment.topLeft,
      child: ListenableBuilder(
        listenable: _text,
        builder: (context, _) {
          final below = widget.below?.call(_text.text.trim(), (value) {
            _text.text = value;
            _finish(save: true);
          });
          if (below == null) return const SizedBox.shrink();
          return TextFieldTapRegion(
            child: SizedBox(
              width: width,
              child: Material(
                color: context.palette.raised,
                elevation: 3,
                borderRadius: BorderRadius.circular(Radii.m),
                clipBehavior: Clip.antiAlias,
                child: ConstrainedBox(
                  constraints: BoxConstraints(maxHeight: MediaQuery.sizeOf(context).height * 0.4),
                  child: SingleChildScrollView(child: below),
                ),
              ),
            ),
          );
        },
      ),
    ),
  );
}
