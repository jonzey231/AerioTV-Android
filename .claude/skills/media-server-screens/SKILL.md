---
name: media-server-screens
description: Rules and building blocks for anything people see of the media server feature - title pages, play buttons, badges, server names in text, request buttons, sign-in rows, loading and unreachable states, and TV remote focus. Use when adding or changing a screen, row, label or button that shows or plays a Plex, Emby, Jellyfin or Seerr title.
---
# Media server screens

`docs/MediaServers.md` sections 5a and 7 hold the rules; this is how to apply them.

## Before building
- Badges and play buttons that follow the existing rules can be added. Anything else people would
  notice (a new row, page, layout, setting or wording) needs a mockup, phone and TV, and the
  maintainer's yes before any code.
- Look at how the playlist does it first. A server title should look and act like any other title.

## One title page
- Every movie opens `MovieDetailScreen` and every show `SeriesDetailScreen`, whether from the
  playlist, a server or both. Never add a page, episode list or header for server titles.
- With a server key in hand, go to `Routes.movieDetail` with `ServerKeys.movieId(key)`, or
  `Routes.seriesDetail` with the id from `MediaServerLibrary.seriesIdOf`. When you do not know what
  the key names (a deep link, a request), `ServerRoutes.item(key)` reads it and hands over.
- `ServerTitleSource` turns a server's answer into the shapes those pages draw. When a page needs
  something new from a server, add it there, not in the page.
- Buttons and badges come from `rememberMovieDetailParts` and `rememberSeriesDetailParts`, once for
  phone and TV.

## Words
| Text | From |
|---|---|
| Where a title plays from ("On Emby", "In Playlist", "Plex + Playlist") | `SourceBadge.of` |
| Play buttons ("Resume S2 E4 from Plex") | `PlayLabels`, named by `PlayLabels.nameOf` |
| "The media server" in general | `ServerNaming.name`: the server's name with one, "Media Server" with several |
| Request button and its states | `DetailCopy`, `TitleAction` |

- Never write a server's name as a literal where the title may come from another one.
- With several servers there is one play button per server that has the title, alphabetical, and all
  of a show's buttons name the same episode (`ServerNextEpisode.pick`). The request button is a plain
  "Request" unless the request server has said which server it adds to.
- A new badge text gets its color in `BadgeKind.of`, with a test.
- Same wording in the Android, Apple and Roku apps. US spelling. User-facing copy says AerioTV.

## States
A screen that reads a server has all of these, each tested:
- **Loading**, only while nothing is shown yet. A re-read keeps what is on screen.
- **Empty**, only when the server answered with none (an empty list).
- **Unreachable** (`null`), with a Retry the remote can reach that asks with `reconnect = true`. Never
  a spinner without end, never "no episodes" for a server that did not answer.
- **Another account**: collect `MediaScope.owner`, or drop what was kept when `MediaScope.ownerNow()`
  moved, and check it again after each request.
- **Back from the player**: read positions again after a moment, since the server hears of the stop as
  the player closes (`OnDemandViewModel.loadServerEpisodes` takes `afterMs`).
- **Nothing signed in**: no row, no text, no request.

Badges and copies for a list are read in one query for the whole list (`copiesOfAll`,
`linkedItemKeys`), never from inside an item. Lists have stable keys. Posters are stored references
(`ServerKeys.poster`); no address or token is kept in screen state for them.

## TV remote
- Every action is reachable with D-pad and Back alone, and everything focusable shows its focus
  (`dpadFocusRing`, `tvFocusScale`). Rows that can outgrow the screen must scroll.
- A page of stacked rows uses `tvFocusRow` with a `TvFocusRow` each, so Up and Down go one row at a
  time. An item that is not composed cannot take focus: `TvKeepEntryOnScreen`.
- When the focused control goes away (a step changes, Retry works, a button turns into a status),
  wait a frame and ask for focus on what replaces it, as `rememberStepFocus` does. Otherwise it falls
  to the Settings rail or the tab bar, which can cancel what the person was doing.
- Only a change seen on screen may move the remote, never appearing. A section scrolled off a list starts
  over when it returns: its remembered values are gone unless saved, and its effects run again. Test by
  scrolling away and back, also with a sign-in half done (`EmbySettingsSectionTest`).
- Coming back to a grid returns to the poster that was opened.

## Prove it
- Compose tests with Robolectric, beside the screen's others: `ServerScreensTest`,
  `ServerComposablesTest`, `ServerSetupStepScreenTest`, and `TvShowRowFocusTest` for remote keys.
- Then the emulator with the fake server (media-server-debugging skill, section 4): phone, and TV with
  D-pad keys only. Tests do not show where Settings sends lost focus; `adb logcat -s AerioFocus:I` does.
- Put before and after pictures in the PR, phone and TV, made with the fake server's titles.
