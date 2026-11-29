# Messy-filename test set — 6.2 (T006)

**Date**: 2026-11-29 (Lane 6) | **Read by**: `SuggestionEngineTest` (T022, SC-6.2)
**Bar**: ≥90% exact-or-acceptable, 0 auto-applies, 0 crashes.

**Correction 2026-11-29 (Lane 6, Chunk 3):** the folder column originally
used category names from the spec (Videos, Music, Documents, Images,
Apps, Other). The real seeded categories (`Migrations.kt`
`seedPhase3ReferenceData`) are General, Compressed, Documents, Music,
Programs, Video — there is NO Images or Apps or Other category, and
`.zip`/`.tar.gz` resolve to Compressed, `.iso`/`.jpg`/`.png` to General
(the resolver's General fallback, SC-3.2.2). The column below now
carries the real categories; the name column is unchanged. No
name-hint override exists: the category comes from extension/MIME
only (contract §3.2), never from words in the file name.

Format: pipe-delimited table. Columns: `input URL | Content-Disposition (or -) | expected name | expected folder/category (or -) | reason`.
The test parses rows starting with `| `, splits on `|`, trims each cell.
`-` means "no value". Expected folder uses category names from the app
(Videos, Music, Documents, Images, Apps, Other); `-` means no category
suggestion (withheld, never guessed).

| input URL | Content-Disposition | expected name | expected folder | reason |
| https://files.example.com/movies/Inception.2010.1080p.BluRay.x264-WatchOnlineFree.mp4 | - | Inception (2010).mp4 | Video | removed site suffix |
| https://cdn.example.org/songs/Artist%20-%20Song%20Title%20%5BOfficial%20Video%5D.mp3 | - | Artist - Song Title.mp3 | Music | removed bracketed suffix |
| https://dl.example.net/Show.S01E02.The.Beginning.720p.WEB-DL.mkv | - | Show S01E02 - The Beginning.mkv | Video | episode pattern kept |
| https://dl.example.net/Show.S01E02.720p.WEB-DL.mkv | - | Show S01E02.mkv | Video | episode pattern kept |
| https://mirror.example.com/Ubuntu-24.04.3-desktop-amd64.iso | - | Ubuntu-24.04.3-desktop-amd64.iso | General | version kept |
| https://mirror.example.com/ubuntu-24.04.3-desktop-amd64.iso | - | ubuntu-24.04.3-desktop-amd64.iso | General | version kept |
| https://files.example.com/ebooks/Clean.Code.A.Handbook.of.Agile.Software.Craftsmanship.pdf | - | Clean Code - A Handbook of Agile Software Craftsmanship.pdf | Documents | dots to spaces, title kept |
| https://files.example.com/ebooks/clean-code.pdf | - | clean-code.pdf | Documents | nothing to clean |
| https://videos.example.com/watch/Documentary.2023.4K.HDR.HEVC-DownloadHub.mkv | - | Documentary (2023).mkv | Video | year kept, site suffix removed |
| https://videos.example.com/watch/Documentary.2023.mkv | - | Documentary (2023).mkv | Video | year kept |
| https://audio.example.com/01%20-%20Intro%20%28feat.%20Someone%29.flac | - | 01 - Intro (feat. Someone).flac | Music | track number kept |
| https://audio.example.com/album/Track%201%20-%20Song%20Name.mp3 | - | Track 1 - Song Name.mp3 | Music | track number kept |
| https://soft.example.com/apps/NeoDM-v1.2.0-arm64-v8a.apk | - | NeoDM-v1.2.0-arm64-v8a.apk | Programs | version + arch kept |
| https://soft.example.com/apps/app-release-v2.0.apk | - | app-release-v2.0.apk | Programs | version kept |
| https://img.example.com/photos/IMG_20261128_153045.jpg | - | IMG_20261128_153045.jpg | General | camera name kept |
| https://img.example.com/photos/Screenshot_2026-11-28-15-30-45.png | - | Screenshot_2026-11-28-15-30-45.png | General | screenshot name kept |
| https://files.example.com/docs/Report.Final.v3.DRAFT.docx | - | Report Final v3.docx | Documents | DRAFT suffix removed |
| https://files.example.com/docs/Report.Final.v3.docx | - | Report Final v3.docx | Documents | version kept |
| https://dl.example.com/The.Matrix.1999.REMASTERED.2160p.BluRay.REMUX-FREEHD.mp4 | - | The Matrix (1999).mp4 | Video | year kept, release tags removed |
| https://dl.example.com/movie.mp4?download=1&token=abc123 | attachment; filename="Big.Buck.Bunny.2008.720p.mp4" | Big Buck Bunny (2008).mp4 | Video | Content-Disposition wins |
| https://dl.example.com/get?id=42 | attachment; filename*=UTF-8''%E2%82%AC%20rates.pdf | € rates.pdf | Documents | RFC 5987 filename wins |
| https://dl.example.com/get?id=42 | - | get | - | bare id URL, no title invented |
| https://example.com/ | - | example.com | - | bare domain, no title invented |
| https://files.example.com/music/Artist.Album.2024.FLAC.24bit-96kHz.zip | - | Artist Album (2024).zip | Compressed | year kept, audio tags removed |
| https://files.example.com/music/Artist%20-%20Album%20%282024%29.zip | - | Artist - Album (2024).zip | Compressed | year kept |
| https://videos.example.com/Anime.Episode.12.Subbed.1080p.x265.mkv | - | Anime Episode 12.mkv | Video | episode number kept |
| https://videos.example.com/Anime.S02E05.1080p.mkv | - | Anime S02E05.mkv | Video | episode pattern kept |
| https://files.example.com/Installers/Setup%20v1.0%20%5Bwww.downloadsite.com%5D.exe | - | Setup v1.0.exe | Programs | bracketed site suffix removed |
| https://files.example.com/Installers/setup.exe | - | setup.exe | Programs | nothing to clean |
| https://docs.example.com/manuals/User%20Guide%20-%20Model%20X%20%28Rev%20B%29.pdf | - | User Guide - Model X (Rev B).pdf | Documents | revision kept |
| https://docs.example.com/manuals/user-guide.pdf | - | user-guide.pdf | Documents | nothing to clean |
| https://dl.example.com/Game.of.Thrones.S08E06.1080p.AMZN.WEB-DL.DDP5.1.H.264.mkv | - | Game of Thrones S08E06.mkv | Video | episode pattern kept |
| https://dl.example.com/Interstellar.2014.IMAX.2160p.BluRay.x265.10bit-PSA.mkv | - | Interstellar (2014).mkv | Video | year kept, release tags removed |
| https://audio.example.com/podcasts/Ep.123%20-%20The%20Future%20of%20AI.mp3 | - | Ep. 123 - The Future of AI.mp3 | Music | episode number kept |
| https://audio.example.com/podcasts/episode-123.mp3 | - | episode-123.mp3 | Music | nothing to clean |
| https://img.example.com/wallpapers/nature-mountains-3840x2160.jpg | - | nature-mountains-3840x2160.jpg | General | resolution kept |
| https://img.example.com/wallpapers/nature-mountains.jpg | - | nature-mountains.jpg | General | nothing to clean |
| https://files.example.com/archives/project-backup-2026-11-28.tar.gz | - | project-backup-2026-11-28.tar.gz | Compressed | date kept |
| https://files.example.com/archives/data.zip?x=1 | attachment; filename="data (1).zip" | data (1).zip | Compressed | Content-Disposition wins |
| https://soft.example.com/tools/ToolName_1.5.2_Windows_x64.zip | - | ToolName_1.5.2_Windows_x64.zip | Compressed | version + platform kept |
| https://soft.example.com/tools/toolname.zip | - | toolname.zip | Compressed | nothing to clean |
| https://videos.example.com/lectures/Physics.Lecture.07.Quantum.Mechanics.mp4 | - | Physics Lecture 07 - Quantum Mechanics.mp4 | Video | lecture number kept |
| https://videos.example.com/lectures/lecture-07.mp4 | - | lecture-07.mp4 | Video | nothing to clean |
| https://files.example.com/books/1984.George.Orwell.epub | - | 1984 - George Orwell.epub | Documents | year kept as title |
| https://files.example.com/books/1984.epub | - | 1984.epub | Documents | nothing to clean |
| https://dl.example.com/Song%20Title%20%28Official%20Audio%29%20-%20Artist.mp3 | - | Song Title - Artist.mp3 | Music | bracketed suffix removed |
| https://dl.example.com/artist-song.mp3 | - | artist-song.mp3 | Music | nothing to clean |
| https://files.example.com/docs/Invoice%20%2312345%20-%20Nov%202026.pdf | - | Invoice #12345 - Nov 2026.pdf | Documents | invoice number kept |
| https://files.example.com/docs/invoice.pdf | - | invoice.pdf | Documents | nothing to clean |
| https://videos.example.com/shorts/Funny.Cats.Compilation.2025.1080p.TikTok.mp4 | - | Funny Cats Compilation (2025).mp4 | Video | year kept, platform suffix removed |
| https://videos.example.com/shorts/funny-cats.mp4 | - | funny-cats.mp4 | Video | nothing to clean |
| https://dl.example.com/Windows.11.Pro.24H2.x64.en-US.iso | - | Windows 11 Pro 24H2 x64 en-US.iso | General | version + edition kept |
| https://dl.example.com/windows11.iso | - | windows11.iso | General | nothing to clean |
| https://files.example.com/music/Best%20of%202026%20-%20DJ%20Mix.mp3 | - | Best of 2026 - DJ Mix.mp3 | Music | year kept |
| https://files.example.com/music/mix.mp3 | - | mix.mp3 | Music | nothing to clean |
| https://example.com/download/file | - | file | - | bare path, no title invented |

Entries: 55. Coverage: site spam suffixes (WatchOnlineFree, DownloadHub, FREEHD, PSA,
TikTok, www.downloadsite.com, bracketed [Official Video]), S01E02/S02E05/Ep.123,
years (2010, 2023, 2024, 2025, 1999, 2014, 2008), versions (v1.2.0, v2.0, v3,
24H2, 1.5.2), Content-Disposition (plain, RFC 5987), bare-domain / bare-id URLs
(no invented title), MIME/extension/domain → category mapping.
