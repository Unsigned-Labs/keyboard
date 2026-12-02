# Pinned build-time sources of the translation engine (a lockfile: exact commit + SHA-256 of the
# GitHub source archive). CTranslate2 v4.9.1 and the submodule commits it records; cpuinfo is
# ruy's submodule commit. SentencePiece v0.2.1 (self-contained: bundled protobuf-lite and absl subset). Update all of them together and record the new
# hashes; a mismatch fails the build.
set(UNSIGNED_ctranslate2_URL "https://github.com/OpenNMT/CTranslate2/archive/88e735ac42a2a97c7c10daec4e7ce9db49edf562.tar.gz")
set(UNSIGNED_ctranslate2_SHA256 "95f2476e6627e5b75ded4b28a8b6491c3d2a66c5bf61429a1da93bb6f899bf4d")
set(UNSIGNED_ruy_URL "https://github.com/google/ruy/archive/363f252289fb7a1fba1703d99196524698cb884d.tar.gz")
set(UNSIGNED_ruy_SHA256 "3c2181c9134896784d5d0494e2638c43127de4da2ddf81b3a64c06311fb17432")
set(UNSIGNED_cpuinfo_URL "https://github.com/pytorch/cpuinfo/archive/082deffc80ce517f81dc2f3aebe6ba671fcd09c9.tar.gz")
set(UNSIGNED_cpuinfo_SHA256 "4379348ec3127b37e854a0a66f85ea1d3c606e5f3a6dce235dc9c69ce663c026")
set(UNSIGNED_cpu_features_URL "https://github.com/google/cpu_features/archive/8a494eb1e158ec2050e5f699a504fbc9b896a43b.tar.gz")
set(UNSIGNED_cpu_features_SHA256 "9b2019dae7608630ab985129a5c3263fc788e4f82e26965a8d8c33b8c035802e")
set(UNSIGNED_spdlog_URL "https://github.com/gabime/spdlog/archive/76fb40d95455f249bd70824ecfcae7a8f0930fa3.tar.gz")
set(UNSIGNED_spdlog_SHA256 "4530d53b86d45228a5b8982a8f4fe7d95d3ba8e1944858d3f663732c7e949cb7")
set(UNSIGNED_sentencepiece_URL "https://github.com/google/sentencepiece/archive/31646a467d2051eb904e0b45de3a73e91fe1c1e3.tar.gz")
set(UNSIGNED_sentencepiece_SHA256 "b4eb17e6bea5c9380ddd79d04d01d6aa5e280be8f3e3cef1f745a80e6d9451ce")
