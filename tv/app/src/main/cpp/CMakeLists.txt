cmake_minimum_required(VERSION 3.22.1)
project(airplay C CXX)

find_package(openssl REQUIRED CONFIG)

set(UX ${CMAKE_CURRENT_SOURCE_DIR}/uxplay)
set(LP ${CMAKE_CURRENT_SOURCE_DIR}/libplist)

file(GLOB UX_SRCS ${UX}/*.c ${UX}/playfair/*.c ${UX}/fairplay_v2/*.c ${UX}/llhttp/*.c ${UX}/mdnsd/*.c)
file(GLOB LP_SRCS ${LP}/src/*.c)
list(APPEND LP_SRCS ${LP}/libcnary/node.c ${LP}/libcnary/node_list.c)

set(AL ${CMAKE_CURRENT_SOURCE_DIR}/alac)
set(AL_SRCS ${AL}/ALACDecoder.cpp ${AL}/ALACBitUtilities.c ${AL}/EndianPortable.c ${AL}/ag_dec.c ${AL}/dp_dec.c ${AL}/matrix_dec.c)

add_library(airplay SHARED airplay_jni.c alac_jni.cpp ${UX_SRCS} ${LP_SRCS} ${AL_SRCS})

target_include_directories(airplay PRIVATE
    ${UX} ${UX}/playfair ${UX}/fairplay_v2 ${UX}/llhttp ${UX}/mdnsd
    ${LP}/include ${LP}/src ${LP}/libcnary/include ${AL})

target_compile_definitions(airplay PRIVATE
    NOHOLD PLIST_210 PLIST_230 OPENSSL_API_COMPAT=0x10101000L _REENTRANT
    HAVE_STRNDUP=1 HAVE_GMTIME_R=1 HAVE_LOCALTIME_R=1 HAVE_TIMEGM=1
    PACKAGE_VERSION="2.6.0")

target_compile_options(airplay PRIVATE -O2 -w -fvisibility=default)
# route the core's exit() calls through a logger (not for our own bridge file)
set_source_files_properties(${UX_SRCS} PROPERTIES COMPILE_FLAGS "-include ${CMAKE_CURRENT_SOURCE_DIR}/uxplay_exit.h")

target_link_libraries(airplay openssl::crypto log android)
