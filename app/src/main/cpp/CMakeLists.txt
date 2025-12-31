cmake_minimum_required(VERSION 3.10.2)

project("hdmiinput_jni")

add_library(
        hdmiinput_jni
        SHARED
        native.cpp
)

find_library(
        log-lib
        log
)

target_link_libraries(
        hdmiinput_jni
        ${log-lib}
)

target_link_options(hdmiinput_jni PRIVATE "-Wl,-z,max-page-size=16384")
