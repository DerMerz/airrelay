# openssl-cmake (third_party, not changed by us) skips the whole OpenSSL build, download and
# hash check included, as soon as its openssl-build directory exists (BuildOpenSSL.cmake:49).
# An OpenSSL left in receiver/.cxx by an earlier build would then go into the app unchecked.
# This check lets it be reused only when the tarball it was built from is still next to it and
# carries the pinned SHA-256 (D3, 01.12.2026). The store build removes receiver/.cxx anyway
# (tools/build_release.sh), so this covers the everyday builds.
#
#   airrelay_check_openssl_reuse(<binary dir of openssl-cmake> <version> <sha256>)
function(airrelay_check_openssl_reuse binary_dir version expected)
    if (NOT expected MATCHES "^[0-9a-f]+$")
        message(FATAL_ERROR "OPENSSL_BUILD_HASH is not set to a SHA-256; OpenSSL would be built from an unchecked download")
    endif()
    string(LENGTH "${expected}" length)
    if (NOT length EQUAL 64)
        message(FATAL_ERROR "OPENSSL_BUILD_HASH is not set to a SHA-256; OpenSSL would be built from an unchecked download")
    endif()
    if (NOT EXISTS "${binary_dir}/openssl-build")
        return()
    endif()
    set(tarball "${binary_dir}/openssl-prefix/src/openssl-${version}.tar.gz")
    if (NOT EXISTS "${tarball}")
        message(FATAL_ERROR "An earlier OpenSSL build is in ${binary_dir}/openssl-build, but the tarball it was built from (${tarball}) is gone, so it cannot be checked. Next step: delete receiver/.cxx and build again (OpenSSL is then downloaded and checked).")
    endif()
    file(SHA256 "${tarball}" actual)
    if (NOT actual STREQUAL expected)
        message(FATAL_ERROR "The earlier OpenSSL build in ${binary_dir}/openssl-build comes from ${tarball} with SHA-256 ${actual}, pinned is ${expected}. Next step: delete receiver/.cxx and build again (OpenSSL is then downloaded and checked).")
    endif()
endfunction()
