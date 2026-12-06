# Add or change user-visible text

This guide shows you how to add text the app shows. All of it lives in `app/lib/l10n/app_en.arb` and is read through the generated `AppLocalizations`.

## Add a string

1. Add an entry to `app/lib/l10n/app_en.arb`. Name the key in lowerCamel case with the area first, such as `people…`, `backup…` or `common…` for text shared across areas.
2. Add an `@` entry with a `description` when the meaning isn't obvious from the text, and declare every placeholder with its type:

   ```json
   "choicesArchived": "{count, plural, =1{Archived} other{Archived {count}}}",
   "@choicesArchived": {
     "placeholders": {"count": {"type": "int"}}
   }
   ```

3. Run `flutter pub get` in `app/` to regenerate `AppLocalizations` (configured in `app/l10n.yaml`). `flutter gen-l10n` does the same on demand. The generated `app_localizations*.dart` files are git-ignored; don't commit them.
4. Read the string in a widget through `context.l10n`, from `lib/l10n/l10n.dart`:

   ```dart
   Text(context.l10n.choicesArchived(count))
   ```

## Write the message

- Use an ICU `plural` for a count, never two keys or an `if` in Dart.
- Use an ICU `select` for variants of one message. The engine sends reasons as enums, and the app passes the enum's `name` to a `select`, as `healthCause` does for `Cause`.
- Use placeholders instead of joining strings, so a translation can reorder the parts.

## Don't

- Don't put user-visible text in Dart string constants.
- Don't build a message from fragments of other messages.
