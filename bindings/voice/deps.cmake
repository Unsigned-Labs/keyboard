# Pinned build-time source of the speech engine (a lockfile: exact commit + SHA-256 of the GitHub
# source archive), like bindings/translate/deps.cmake. whisper.cpp at
# b028db2ee0a4cba654c1699b0f5400d515227365 (MIT). Update the commit and hash together; a mismatch
# fails the build.
set(UNSIGNED_whisper_URL "https://github.com/ggml-org/whisper.cpp/archive/b028db2ee0a4cba654c1699b0f5400d515227365.tar.gz")
set(UNSIGNED_whisper_SHA256 "e66c504acf0fbcf693752c4fd09360e240d9e30ba159b9597fc7d094382c7a93")
