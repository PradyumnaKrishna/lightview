# Search

Search is a page over the tabs, opened by the round **Search** button beside the nav pill (`home_shell.dart`). It is the only search screen: Photo search has no tab or screen of its own, and once it is ready the same words also match what is in a photo. The page is `presentation/search/search_page.dart`, with its state in `providers/search_providers.dart`. An answer to a search a newer one replaced is never shown.

## The screen

- **The field** searches on submit, with the keyboard's search key, never as you type. Its hint says what the words match: "Describe a photo" while Photo search is ready, "Places, cameras, albums, file names" otherwise. ✕ clears the words and returns to the start, or to the filters' results if a filter is set.
- **The chips** in force show under the field once a search runs, in a row that wraps onto more lines rather than scrolling sideways: one per filter read from the words, and one for the people chosen by hand. A chip set by hand and one read from the words look the same, filled, but for a guess and words naming several things (below); one leaving photos out is red and says "Not". A chip read from the words lasts while the field still holds its words as whole words: editing them away, or on into another word, drops it until the next search. People read from the words keep a chip each, as ✕ on it takes back that reading; a long press on a person chip shows the full name and photo count.
- **Before a search** the start view shows:
  - while People is on and the field is empty, **PEOPLE**: the named people, most photos first, in at most two rows of as many faces as fit the width. A tap on a face searches for that person, set by hand; a long press shows the full name and photo count;
  - while Photo search is ready and the field is empty, **TRY** and three example searches, drawn from nine when the page opens and kept until it closes. Tapping one fills the field with its words and runs it. They hide once there are words in the field, and come back when the words are cleared;
  - the quick links: Recently taken, Videos, Favorites;
  - while Photo search isn't ready (off, its text pack still to download, downloading, or unable to load), a centered link in the accent blue, **Search by what's in a photo**, with nothing under it. It opens Settings › Smart features › Photo search, where its switch, size and progress live. It never shows over results.

  The quick links and the link stay while words are typed, until the search runs. There are no recent searches.

## What the words match

| Photo search | Words | Results |
|---|---|---|
| Ready | Names and meaning | Name matches first, newest first, then photos by how well they match, each once, above the engine's score floor. No day headers and no date scrubber. |
| Not ready | Names: file, folder, camera, lens, description, place and album | Name matches, newest first, in the same undated grid |
| Either | No words, only filters | The timeline's grid, by date; for a city, its photos then, under "Nearby", those around it, as for words |

**Words fill filters.** The words are read as English.

- **What fills a filter:** a person's name or part of it ("reuben" for Reuben Stephen), a place or one of its other names (Bangalore for Bengaluru), a camera or the start of its name ("iphone", "pixel 9a"), a word for a type ("videos", "screenshots"), or dates in words ("2023", "2019-2021", "march 2022", "last year", "last summer", "summer 2023", a month alone for every year). Seasons fall where each photo was taken: "last summer" is June to August in Paris and March to June in Delhi. A date joined to another word without a space ("img_2023") stays a word. Its chip lights up as if chosen by hand, and the field keeps what was typed.
- **What is left** matches names and, once Photo search is ready, what is in a photo. Words that only ask for photos ("pics of Ammu", "goa photos") are dropped. Words none of the filters' photos match leave the filters' photos rather than nothing.
- **"or" and "not":** "or" joins two values of one kind into one chip holding either ("Goa or Kerala"); "not", "without" or "except" before a name, date or type leaves those photos out under a chip of its own ("Not Screenshots"), and before any other word ranks photos that look like it lower ("beach without people").
- **Guesses:** a reading that may be wrong (a typo, a place stepped up) is only outlined.
- **Words naming several things:** two people, places or cameras of one name, or a person and a month ("june"), make one dashed, undecided chip ("Priya · 2 people", "Paris · 2 places", "June · 2 meanings"). Of one kind it holds any of them; a person and a month hold the person meanwhile, and the words are searched as words too. Tapping it opens a short dialog offering each of them; what is chosen holds for those words until Search closes. After "in" a month is meant, with no question.
- **Taking back:** ✕ on a chip read from the words takes that reading back; its words are searched as words, and the next search doesn't fill it again. ✕ on a chip set by hand removes it. A filter chosen by hand wins over the words, but people add up.
- **A place with no photos** ("trip to hampi" with only Bengaluru's) lights the region or else the country around it that has some, with one muted line above the results: "No photos in Ho Chi Minh City · showing Vietnam". Only words after "in", "at", "from", "near", "to" or "around", or a whole search of two words or more, are tried as such a place.
- **A city** gives the photos inside its area first, then, under a quiet "Nearby" header, those around it; words searched as words after them come under "Other matches".
- **Filters that together hold nothing** find nothing ("goa 2019" with no Goa photos from 2019).

A word matches names at the start of one of their words, separators (`_ - / . ,`) included, with case and Latin accents folded: "berl" finds Berlin, "sao paulo" finds São_Paulo.jpg and "img_2023" finds IMG_2023.jpg, but "in" doesn't match Berlin. Hidden items never match; archived ones do.

## Results

- **No count heads the results;** more load as you scroll. Muted lines above them say "Still reading N photos' details" while places and cameras are still being read, and for ranked results "Still indexing N photos: more may match" while Photo search hasn't compared every photo.
- **Ranked results are a snapshot.** They are taken when the search runs and stay until the next search, even as indexing goes on; searching again picks up new photos. An item hidden or deleted from here leaves the grid and the selection, as in any grid. A new search starts at the top. A search by date keeps its clauses the same way, until the next search.
- **The grid is the timeline's**: its tiles, column count, pinch and selection. Ranked results are an undated list (`RankedScope`), so there are no day headers and no scrubber, whose dates would read as an order that isn't there; only a section of its own ("Nearby", "Other matches") has a header. The list is read in slices as they scroll into view, as the timeline reads a month at a time.
- **The viewer** opened from results swipes through them in their order. It looks as it does anywhere else: no score or rank. Back returns to the results at the same scroll, with the words and filters kept.
- **Nothing found:** "Nothing matches", with "Try other words, or fewer filters." for ranked results, or what names match for results by name.
- **The text tower fails to open** for a search while Photo search was ready: what names and filters found still shows; with nothing found, "Photo search can't load", with **Open Photo search** leading to its page. The feature then shows as unable to load, and later searches match names. A search that fails in the host or the bridge shows the same page.

## Waiting

The page asks the engine to ready Photo search when it opens, and again if Photo search becomes ready while it is open (`prepareSearch`), so the text tower usually loads while the words are typed. A search that still waits shows nothing new for 400 ms; after that a thin progress line runs under the chips while the last content stays. There is no spinner and no title.

## Wording

The strings are in `app_en.arb` under `search…`. Chips are worded from their typed value: seasons and months are selects over the engine's enums (`searchSeason`, `searchMonth`), and a range of days is a year, a month or its days. The nine examples are one select, `searchExample`; the first three (dog, cake, snow) also fill Photo search's description in Settings (`smartFeaturesAbout`), so the phrases match in every language. Translate each as a phrase someone would type to find such a photo.
