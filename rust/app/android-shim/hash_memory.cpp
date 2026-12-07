// Skia's prebuilt Android binaries come from a newer libc++ than the NDK's, which has
// std::__hash_memory (the hash behind std::hash of strings and memory). Define it here with the
// NDK's own murmur2/cityhash: the values only need to be consistent within this process.
#include <cstddef>
#include <functional>

namespace std {
inline namespace __ndk1 {
[[gnu::visibility("default")]] size_t __hash_memory(const void* ptr, size_t size) noexcept {
    return __murmur2_or_cityhash<size_t>()(ptr, size);
}
}  // namespace __ndk1
}  // namespace std
