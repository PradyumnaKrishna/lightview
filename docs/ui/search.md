# Search

Search is a page over the tabs, opened by the round **Search** button beside the nav pill (`home_shell.dart`). It is the only search screen: Photo search has no tab or screen of its own, and once it is ready the same words also match what is in a photo. The page is `presentation/search/search_page.dart`; its state and commands are `searchProvider` (`providers/search_providers.dart`).

## The screen

- **The field** searches on submit, with the keyboard's search key, never as you type. Its hint says what the words match: "Describe a photo" while Photo search is ready, "Places, cameras, albums, file names" otherwise. ✕ clears the words and returns to the start, or to the filters' results if a filter is set.
- **The filter chips** (Place, Camera, Date, Type, and a chip for each person chosen) narrow either kind of search. While People is on, a People row under them filters by name as you type; tapping a face makes a chip and clears words typed to find them.
- **Before a search** the start view shows:
  - while Photo search is ready and the field is empty, **TRY** and three example searches, drawn from nine when the page opens and kept until it closes. Tapping one fills the field with its words and runs it. They hide once there are words in the field, and come back when the words are cleared;
  - the quick links: Recently taken, Videos, Favorites;
  - while Photo search isn't ready (off, its text pack still to download, downloading, or unable to load), a centered link in the accent blue, **Search by what's in a photo**, with nothing under it. It opens Settings › Smart features › Photo search, where its switch, size and progress live. It never shows over results.

  The quick links and the link stay while words are typed, until the search runs. There are no recent searches.

## What the words match

| Photo search | Words | Results |
|---|---|---|
| Ready | Names and meaning | Name matches first, newest first, then photos by how well they match, each once, above the engine's score floor. No day headers and no date scrubber. |
| Not ready | Names: file, folder, camera, lens, description, place and album | The timeline's grid, by date |
| Either | No words, only filters | The timeline's grid, by date |

The UI shows the engine's order as it comes (`LightViewEngine.photoSearch`); it doesn't merge or rank. Hidden items never match; archived ones do.

## Results

- **"N results"** heads both kinds. Under it, muted lines: "Still reading N photos' details" while places and cameras are still being read, and for ranked results "Still indexing N photos: more may match" while Photo search hasn't compared every photo.
- **Ranked results are a snapshot.** They are taken when the search runs and stay until the next search, even as indexing goes on; searching again picks up new photos. An item hidden or deleted from here leaves the grid and the selection, as in any grid. A new search starts at the top.
- **The grid is the timeline's**: its tiles, column count, pinch and selection. Ranked results are an undated list (`ScopeKind.ranked`), so there are no headers and no scrubber, whose dates would read as an order that isn't there. The list is read in slices of 500 as they scroll into view, as the timeline reads a month at a time; when the library changes, only the slices still held are read again.
- **The viewer** opened from results swipes through them in their order. It looks as it does anywhere else: no score or rank. Back returns to the results at the same scroll, with the words and filters kept.
- **Nothing found:** "Nothing matches", with "Try other words, or fewer filters." for ranked results, or what names match for results by name.
- **The text tower fails to open** for a search while Photo search was ready: "Photo search can't load", with **Open Photo search** leading to its page. The feature then shows as unable to load, and later searches match names. A search that fails in the host or the bridge shows the same.

## Waiting

The page asks the engine to ready Photo search when it opens, and again if Photo search becomes ready while it is open (`prepareSearch`), so the text tower usually loads while the words are typed. A search that still waits shows nothing new for 400 ms; after that a thin progress line runs under the chips while the last content stays. There is no spinner and no title.

## Wording

The strings are in `app_en.arb` under `search…`. The nine examples are one select, `searchExample`; the first three (dog, cake, snow) also fill Photo search's description in Settings (`smartFeaturesAbout`), so the phrases match in every language. Translate each as a phrase someone would type to find such a photo.
