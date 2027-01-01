# Temporary, see scroll-compare.yml.
set -e
adb install -r -g /tmp/apks/old.apk
python3 tools/scroll_test.py --fill --moving > /dev/null
for round in 1 2 3; do
  for build in old new; do
    adb uninstall app.darkloom > /dev/null; adb install -r -g /tmp/apks/$build.apk > /dev/null
    python3 tools/scroll_test.py > /dev/null   # fills the cache of thumbnails
    echo "MEASURED $round $build"; python3 tools/scroll_test.py
  done
done
