# Contributing to OpenSAB

Want to use another navigation app or music player? [Open an app support request](../../issues/new?template=app_support_request.yml).
Found a bug, or want to work on something? Read this first, it is short.

## How the project works

- **One project.** The Android app, the iOS app and the code they share live in this repository. Work in your own fork
  of it, not in another contributor's, and send your pull requests here.
- **One maintainer.** The owner of this repository decides what goes in, in what order and when it is
  released, and is the only one who merges and publishes.
- **Issue first, then code.** Open an issue saying what you want to do and wait until it is approved and assigned to you.
  That way nobody writes something that won't go in, and no two people do the same work. A typo or a small fix can go
  straight to a pull request. Anything else without an approved issue may be closed without a review.
- **If you can't go on with an issue**, say so and someone else can take it. Nobody here owes anyone their free time.

## Pull requests

- **One thing per pull request**, small enough to review, with a link to its issue. Split large work into several.
- **Say how you tested it.** Changes to the connection, the handlebar controls or what the dash shows have to be tried on
  a real motorcycle before they are released. If you can't do that, say so and we will find someone who can.
- **AI tools are fine.** You still answer for what you send: understand it, test it and be ready to explain it.
- **Write a failing test first**, then make it pass. Navigation readers live in
  [`NavigationReaders.kt`](domain/src/main/kotlin/com/opensab/domain/nav/NavigationReaders.kt),
  and [their tests](domain/src/test/kotlin/com/opensab/domain/nav/NavigationReadersTest.kt)
  show how to add a notification example.
- Run `./gradlew unitTests` and make sure it passes.
- Leave `.github/workflows` alone unless that is what your issue is about.
- Write code, comments and documentation in English.

## Shared code and the iOS app

There is no iOS release yet, and its code will start to go in after the next Android release.

- **Where things go.** Code both apps need lives in the Kotlin modules, such as `sab/protocol`. What only the iPhone
  needs lives in `ios/`, and what only Android needs in `app/`. Use the shared modules from `ios/` instead of copying or
  rewriting them there.
- **Kotlin.** Use the version in [`libs.versions.toml`](gradle/libs.versions.toml), the same one for everything.
- **Android stays as it is.** Sharing a module must not change what the Android app does.

## Where the apps are published

- **Android:** GitHub Releases, and F-Droid as the only store we plan to be in. Not Google Play.
- **iOS:** an IPA in GitHub Releases, to install with [SideStore](https://sidestore.io) and your own Apple ID. Not the
  App Store.
- Official builds come only from this repository. The license lets you share your own, but make it clear that they are
  not official.

## License and credit

- Everything is under [GPL-3.0-or-later](LICENSE). By sending a pull request you confirm that you wrote the code or have
  the right to submit it, and that you license it that way. You keep your copyright.
- By sending it you also grant the [additional permission for the App Store](APP-STORE-PERMISSION.md) on your code. It
  allows OpenSAB, or a version someone else makes from it, to be published there under Apple's terms, with the source
  still available under the GPL. There are no plans to publish it there, but asking everyone later would be much harder.
- List any code or dependency that comes from somewhere else in the pull request, with its license, and keep its notices.
- Contributors are credited. Tell us which name to use, or that you would rather not appear.

## Before you share logs

Before posting notifications or traces, remove addresses, names and phone numbers.
Keep the notification layout so we can see what the reader needs to handle.
The Contributing Traces page in the wiki explains how to check a log before sharing it.
