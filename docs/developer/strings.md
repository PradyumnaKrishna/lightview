# Add or change user-visible text

This guide shows you how to add text the app shows. The Flutter UI's lives in `app/lib/l10n/app_en.arb` and is read through the generated `AppLocalizations`. What Android code shows lives in `engine/android/src/main/res/values/strings.xml`: see [Text Android shows](#text-android-shows).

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

## Text Android shows

Notifications, their channels and actions, and the diagnostics share subject are posted by Android code, often with no Flutter engine running, so their text can't come from the arb. It lives in `engine/android/src/main/res/values/strings.xml`, for both Android modules.

1. Add a `<string>`, or a `<plurals>` for a count. Name the key `lv_` then snake_case with the area first, such as `lv_sync_problem_drive_full_title`; `lv_notification_channel_` is only for channels. The prefix keeps the engine's resources from colliding with the Flutter plugins'.
2. Add a `<!-- comment -->` above it when the meaning isn't obvious, and say what each placeholder holds.
3. Use positional arguments (`%1$s`, `%2$s`). A count is always `%1$s`, written by the locale's number format: read it with the `plural` helpers in `notices/Notifications.kt`, which pass the count as the quantity and its formatted text as `%1$s`. Where English hides the number for exactly one ("the photo"), add a `_one` string for one and use the plural for the rest.
4. Escape `'` as `\'`. Curly quotes need nothing.
5. Read it with `context.getString(R.string.…)`, or the `plural` helpers.

If a sentence also shows in the Flutter UI, keep the English the same in both files. A notice posted once is keyed by what it is about, never by its text. `PostedOnce` still takes the text an older build stored as the same notice (`shownAs`, for sync's notice); remove that comparison before the first translation ships, as the text then follows the language. `NoticeWordingArchitectureTest` fails on a sentence or label left as a Kotlin literal in a file that builds a notification or a share. The diagnostics report stays English, for support.
