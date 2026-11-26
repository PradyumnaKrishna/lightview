// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../typography.dart';

/// A title edited where it is shown: tapping it turns it into a text field. Enter or tapping
/// away calls [onSave] with the trimmed text (an empty one takes the value away); back
/// cancels. Text left unchanged saves nothing.
///
/// [below], given what is typed, may show a widget under the field while it is edited; taps
/// in it don't count as tapping away.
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
  final ValueChanged<String> onSave;
  final Widget? Function(String typed)? below;

  @override
  State<EditableTitle> createState() => _EditableTitleState();
}

class _EditableTitleState extends State<EditableTitle> {
  final _text = TextEditingController();
  final _focus = FocusNode();
  bool _editing = false;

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
  }

  void _finish({required bool save}) {
    if (!mounted || !_editing) return;
    final typed = _text.text.trim();
    setState(() => _editing = false);
    if (save && typed != (widget.value ?? '')) widget.onSave(typed);
  }

  @override
  Widget build(BuildContext context) {
    final style = widget.style;
    if (!_editing) {
      final value = widget.value;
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
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          TextField(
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
          if (widget.below case final below?)
            ListenableBuilder(
              listenable: _text,
              builder: (context, _) => switch (below(_text.text.trim())) {
                final line? => TextFieldTapRegion(child: line),
                null => const SizedBox.shrink(),
              },
            ),
        ],
      ),
    );
  }
}
