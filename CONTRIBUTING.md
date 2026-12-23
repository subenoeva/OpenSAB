# Contributing to OpenSAB

Want to use another navigation app or music player? [Open an app support request](../../issues/new?template=app_support_request.yml).
If you already have a small change, open a pull request and tell us how you tested it.
For a larger feature, open an issue first so we can talk through it before you spend time writing code.

Write a failing test first, then make it pass. Navigation readers live in
[`NavigationReaders.kt`](domain/src/main/kotlin/com/opensab/domain/nav/NavigationReaders.kt),
and [their tests](domain/src/test/kotlin/com/opensab/domain/nav/NavigationReadersTest.kt)
show how to add a notification example.

Run `./gradlew unitTests` and make sure it passes before opening your pull request.
Leave `.github/workflows` alone in your PR.

Before posting notifications or traces, remove addresses, names and phone numbers.
Keep the notification layout so we can see what the reader needs to handle.
The Contributing Traces page in the wiki explains how to check a log before sharing it.

## Shared code and the iOS app

The iOS app is experimental. If your change touches code that both apps use, or anything in `ios/`:

- **License.** Say in the pull request that you wrote it or have the right to submit it, that you license it under
  GPL-3.0-or-later and that you grant the [App Store permission](APP-STORE-PERMISSION.md). A new shared or iOS source
  file starts with the same two-line notice as the ones in `sab/protocol`.
- **Where things go.** Code both apps need lives in the Kotlin modules, such as `sab/protocol`. What only the iPhone
  needs lives in `ios/`, and what only Android needs in `app/`. Use the shared modules from `ios/` instead of copying
  Android code into it.
- **Kotlin.** Use the version in [`libs.versions.toml`](gradle/libs.versions.toml), the same one for everything.
- **Android stays as it is.** Sharing a module must not change what the Android app does, and `./gradlew unitTests`
  still has to pass.
- **Dependencies.** List each new one in the pull request with its license. GPL code from others can't go into the
  App Store build unless its authors give a similar permission.
- Write comments and documentation in English.
