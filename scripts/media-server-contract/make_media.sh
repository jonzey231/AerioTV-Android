#!/usr/bin/env bash
# Builds the contract check's small library: one generated clip (no real film content), copied under
# real film and show names with NFO files, so Emby reads TMDB ids the way it does for a real library.
# Clips are six minutes long: Emby keeps a resume point only for items over five minutes.
# Posters, IMDb/TVDB ids and plots are there so the server's answers carry every field a real
# library's do (compare.py checks the fixtures against them). Plots are our own words.
set -euo pipefail
out="${1:?usage: make_media.sh <dir>}"
mkdir -p "$out/movies" "$out/shows"
clip="$out/.clip.mp4"
if [ ! -s "$clip" ]; then
  ffmpeg -loglevel error -y -f lavfi -i "testsrc2=size=320x180:rate=10" -f lavfi -i "sine=frequency=440:sample_rate=22050" \
    -t 360 -c:v libx264 -preset ultrafast -crf 38 -pix_fmt yuv420p -c:a aac -b:a 32k -shortest "$clip"
fi
poster="$out/.poster.jpg"
thumb="$out/.thumb.jpg"
ffmpeg -loglevel error -y -f lavfi -i "testsrc2=size=200x300" -frames:v 1 "$poster"
ffmpeg -loglevel error -y -f lavfi -i "testsrc2=size=320x180" -frames:v 1 "$thumb"

movie() { # folder name, title, year, tmdb id, imdb id (blank for none)
  local dir="$out/movies/$1"; mkdir -p "$dir"; cp "$clip" "$dir/$1.mp4"
  [ -n "$4" ] && cp "$poster" "$dir/poster.jpg"
  {
    echo '<?xml version="1.0" encoding="utf-8" standalone="yes"?>'
    echo "<movie><title>$2</title><plot>A generated test clip standing in for this title.</plot>"
    [ -n "$3" ] && echo "<year>$3</year>"
    [ -n "$4" ] && echo "<tmdbid>$4</tmdbid><uniqueid type=\"tmdb\" default=\"true\">$4</uniqueid>"
    [ -n "$5" ] && echo "<imdbid>$5</imdbid><uniqueid type=\"imdb\">$5</uniqueid>"
    echo "<lockdata>true</lockdata></movie>"
  } > "$dir/$1.nfo"
}
movie "The Matrix (1999) [tmdbid=603]" "The Matrix" 1999 603 tt0133093
movie "Inception (2010) [tmdbid=27205]" "Inception" 2010 27205 tt1375666
movie "Arrival (2016) [tmdbid=329865]" "Arrival" 2016 329865 tt2543164
movie "Spirited Away (2001) [tmdbid=129]" "Spirited Away" 2001 129 tt0245429
movie "Amélie (2001) [tmdbid=194]" "Amélie" 2001 194 tt0211915
movie "Contract Clip Without Ids" "Contract Clip Without Ids" "" "" ""

show="$out/shows/Breaking Bad (2008) [tmdbid=1396]"
mkdir -p "$show/Season 01" "$show/Season 02"
cat > "$show/tvshow.nfo" <<'NFO'
<?xml version="1.0" encoding="utf-8" standalone="yes"?>
<tvshow><title>Breaking Bad</title><year>2008</year><plot>A generated test show.</plot><tmdbid>1396</tmdbid><tvdbid>81189</tvdbid><imdb_id>tt0903747</imdb_id><uniqueid type="tmdb" default="true">1396</uniqueid><uniqueid type="tvdb">81189</uniqueid><lockdata>true</lockdata></tvshow>
NFO
cp "$poster" "$show/poster.jpg"
for e in S01E01 S01E02 S01E03 S02E01; do
  season="Season 0${e:2:1}"
  cp "$clip" "$show/$season/Breaking Bad - $e.mp4"
  cp "$thumb" "$show/$season/Breaking Bad - $e-thumb.jpg"
done
rm -f "$clip" "$poster" "$thumb"
find "$out" -type f | sort
