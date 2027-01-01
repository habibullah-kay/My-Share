cmake_minimum_required(VERSION 3.22)
project(myshare_engine CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(myshare_engine SHARED
    src/control.cpp
    src/receive.cpp
    src/resume_state.cpp
    src/send.cpp
    src/session.cpp
    src/sha256.cpp
    src/wire.cpp
    $<$<BOOL:${ANDROID}>:src/jni_bridge.cpp>)
target_include_directories(myshare_engine PUBLIC include)
target_compile_options(myshare_engine PRIVATE -Wall -Wextra -O2)
if(ANDROID)
    target_link_libraries(myshare_engine log)
else()
    find_package(Threads REQUIRED)
    target_link_libraries(myshare_engine Threads::Threads)
    enable_testing()
    add_executable(engine_test tests/engine_test.cpp)
    target_link_libraries(engine_test myshare_engine)
    add_test(NAME engine_test COMMAND engine_test)
endif()
