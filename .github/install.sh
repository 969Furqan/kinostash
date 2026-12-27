#!/bin/bash
# Installs packages on GitHub's Linux: install.sh ffmpeg aria2 …
# Now and then the nearest mirror doesn't answer, or crawls: nobody waits for it longer than this, what has come in is kept, and in
# the end it's another one's turn.
for n in 1 2 3 4; do
  [ $n -lt 3 ] || [ ! -f /etc/apt/apt-mirrors.txt ] || sudo sed -i '/azure/d' /etc/apt/apt-mirrors.txt
  o="-o Acquire::http::Timeout=10 -o Acquire::https::Timeout=10 -o Acquire::Retries=2"
  sudo timeout 100 apt-get $o update -q > /dev/null && sudo timeout 150 apt-get $o install -yq "$@" > /dev/null && exit 0
  echo "$* didn't come in (try $n)"; sudo dpkg --configure -a; sleep 5
done
echo "::error::$* couldn't be installed: this says nothing about the app"; exit 1
