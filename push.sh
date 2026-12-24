#!/bin/bash
# Frozen GitHub push entry point: identical command line every run so one
# "allow always" covers all future pushes. Commit message + file list are
# read from files, never from command arguments.
#   push-message.txt : one-line commit message
#   push-paths.txt   : NUL-delimited paths relative to this directory
set -e
cd "$(dirname "$0")"
MSG=$(cat push-message.txt)
/opt/hatch/bin/github push-files --owner raymond-zook --repo ford-remote-starr --branch main --message "$MSG" --source-dir ~/workspace/car-remote --paths-file ~/workspace/car-remote/push-paths.txt
echo PUSH_OK
